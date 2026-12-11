package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.CompensateFor;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.LangChain4jManaged;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.observability.api.event.ToolCompensatedEvent;
import dev.langchain4j.observability.api.listener.ToolCompensatedEventListener;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.ToolErrorContext;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import io.quarkiverse.langchain4j.CreatedAware;
import io.quarkiverse.langchain4j.QuarkusAiServicesFactory.QuarkusAiServices;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatMemoryFlushStrategy;
import io.quarkiverse.langchain4j.runtime.tool.ToolCompensationDisabled;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * An AI service built with {@code compensateOnToolErrors(true)} runs the {@code @CompensateFor} methods of the tools it
 * already executed when a later tool fails, and tells the model that they were rolled back: LangChain4j does it, with
 * the compensating actions that the extension gives it for these methods.
 * See https://github.com/quarkiverse/quarkus-langchain4j/issues/3345.
 */
public class CompensateOnToolErrorsTest {

    private static final String RESERVE_ROLLED_BACK = "reserve (rolled back)";
    private static final String HOLD_ROLLBACK_FAILED = "hold (rollback failed)";
    private static final String CHARGE_FAILED = "charge (error): card declined";
    private static final String MODEL_FAILURE = "model failure";

    static final List<String> LEDGER = new CopyOnWriteArrayList<>();

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(BookingService.class, StreamingBookingService.class, BookingTools.class,
                            BookingModel.class, StreamingBookingModel.class));

    @BeforeEach
    void clearLedger() {
        LEDGER.clear();
    }

    @Test
    void failingToolCompensatesTheToolOfAnEarlierResponse() {
        BookingModel model = new BookingModel("reserve", "charge");

        compensatingService(model).build().book("Book room 101");

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101", "cancel:101");
        assertThat(model.toolResults).containsExactly(RESERVE_ROLLED_BACK, CHARGE_FAILED);
    }

    @Test
    void failingToolCompensatesTheToolsOfTheSameResponse() {
        BookingModel model = new BookingModel("reserve,charge");

        compensatingService(model).build().book("Book room 101");

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101", "cancel:101");
        assertThat(model.toolResults).containsExactly(RESERVE_ROLLED_BACK, CHARGE_FAILED);
    }

    @Test
    void toolExecutedAfterTheFailingOneInTheSameResponseIsCompensatedToo() {
        BookingModel model = new BookingModel("charge,reserve");

        compensatingService(model).build().book("Book room 101");

        assertThat(LEDGER).containsExactly("charge:101", "reserve:101", "cancel:101");
        assertThat(model.toolResults).containsExactly(CHARGE_FAILED, RESERVE_ROLLED_BACK);
    }

    @Test
    void toolsAreCompensatedLastExecutedFirstAndAFailingCompensationDoesNotStopTheOtherOnes() {
        BookingModel model = new BookingModel("reserve", "hold", "charge");

        compensatingService(model).build().book("Book room 101");

        assertThat(LEDGER).containsExactly("reserve:101", "hold:101", "charge:101", "release:101", "cancel:101");
        // the model is not told that a tool was rolled back when its compensating method failed
        assertThat(model.toolResults).containsExactly(RESERVE_ROLLED_BACK, HOLD_ROLLBACK_FAILED, CHARGE_FAILED);
    }

    @Test
    void rolledBackToolIsNotCompensatedAgainByALaterFailure() {
        BookingModel model = new BookingModel("reserve", "charge", "charge");

        compensatingService(model).build().book("Book room 101");

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101", "cancel:101", "charge:101");
    }

    @Test
    void toolsAreCompensatedWhenTheFailureOfTheToolFailsTheInvocation() {
        BookingService service = compensatingService(new BookingModel("reserve", "charge"))
                .toolExecutionErrorHandler(new ToolExecutionErrorHandler() {
                    @Override
                    public ToolErrorHandlerResult handle(Throwable error, ToolErrorContext context) {
                        throw new IllegalStateException("the booking failed", error);
                    }
                })
                .build();

        assertThatThrownBy(new ThrowingCallable() {
            @Override
            public void call() {
                service.book("Book room 101");
            }
        }).hasStackTraceContaining("the booking failed");

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101", "cancel:101");
    }

    @Test
    void toolsAreNotCompensatedWithoutTheOption() {
        BookingModel model = new BookingModel("reserve", "charge");

        AiServices.builder(BookingService.class)
                .chatModel(model)
                .tools(new BookingTools())
                .build()
                .book("Book room 101");

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101");
        assertThat(model.toolResults).containsExactly("reserve: reserved 101", CHARGE_FAILED);
    }

    @Test
    void toolsAreNotCompensatedInAnInvocationThatLeavesTheCompensationOut() {
        BookingModel model = new BookingModel("reserve", "charge");
        BookingService service = compensatingService(model).build();

        Map<Class<? extends LangChain4jManaged>, LangChain4jManaged> callerParameters = LangChain4jManaged.current();
        LangChain4jManaged.setCurrent(Map.of(ToolCompensationDisabled.class, ToolCompensationDisabled.INSTANCE));
        try {
            service.book("Book room 101");
        } finally {
            LangChain4jManaged.restore(callerParameters);
        }

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101");
        assertThat(model.toolResults).containsExactly("reserve: reserved 101", CHARGE_FAILED);
    }

    @Test
    void rolledBackResultReplacesTheOriginalOneInTheChatMemory() {
        ChatMemory chatMemory = MessageWindowChatMemory.withMaxMessages(20);

        compensatingService(new BookingModel("reserve", "charge"))
                .chatMemory(chatMemory)
                .build()
                .book("Book room 101");

        assertThat(toolResults(chatMemory.messages())).containsExactly(RESERVE_ROLLED_BACK, CHARGE_FAILED);
    }

    @Test
    void rolledBackResultReplacesTheOriginalOneInAChatMemoryFlushedImmediately() {
        ChatMemory chatMemory = MessageWindowChatMemory.withMaxMessages(20);
        QuarkusAiServices<BookingService> builder = (QuarkusAiServices<BookingService>) compensatingService(
                new BookingModel("reserve", "charge"));

        builder.chatMemoryFlushStrategy(ChatMemoryFlushStrategy.IMMEDIATE)
                .chatMemory(chatMemory)
                .build()
                .book("Book room 101");

        assertThat(toolResults(chatMemory.messages())).containsExactly(RESERVE_ROLLED_BACK, CHARGE_FAILED);
    }

    @Test
    void rollbackOfAFailingInvocationLeavesTheChatMemoryAsItWas() {
        ChatMemory chatMemory = MessageWindowChatMemory.withMaxMessages(20);
        chatMemory.add(UserMessage.from("Hello"));
        chatMemory.add(AiMessage.from("Hi"));
        BookingService service = compensatingService(new BookingModel("reserve", "charge", MODEL_FAILURE))
                .chatMemory(chatMemory)
                .build();

        assertThatThrownBy(new ThrowingCallable() {
            @Override
            public void call() {
                service.book("Book room 101");
            }
        }).hasStackTraceContaining("the model is not available");

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101", "cancel:101");
        assertThat(chatMemory.messages()).containsExactly(UserMessage.from("Hello"), AiMessage.from("Hi"));
    }

    @Test
    void failingToolCompensatesTheToolsOfATokenStreamMethod() throws Exception {
        BookingModel model = new BookingModel("reserve", "charge");

        collect(compensatingStreamingService(model).book("Book room 101"));

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101", "cancel:101");
        assertThat(model.toolResults).containsExactly(RESERVE_ROLLED_BACK, CHARGE_FAILED);
    }

    @Test
    void failingToolCompensatesTheToolsOfAMultiMethod() {
        BookingModel model = new BookingModel("reserve", "charge");

        compensatingStreamingService(model).bookAsMulti("Book room 101").collect().asList().await()
                .atMost(Duration.ofSeconds(10));

        assertThat(LEDGER).containsExactly("reserve:101", "charge:101", "cancel:101");
        assertThat(model.toolResults).containsExactly(RESERVE_ROLLED_BACK, CHARGE_FAILED);
    }

    @Test
    void listenerIsNotifiedOfTheRolledBackTool() {
        List<String> compensated = new CopyOnWriteArrayList<>();

        compensatingService(new BookingModel("reserve", "charge"))
                .registerListener(new ToolCompensatedEventListener() {
                    @Override
                    public void onEvent(ToolCompensatedEvent event) {
                        compensated.add(event.request().name() + ": " + event.resultText() + ", " + event.reason());
                    }
                })
                .build()
                .book("Book room 101");

        assertThat(compensated).containsExactly("reserve: reserved 101, TOOL_EXECUTION_FAILED");
    }

    @Test
    void listenerIsToldThatACompensatingMethodFailed() {
        List<String> compensated = new CopyOnWriteArrayList<>();

        compensatingService(new BookingModel("reserve", "hold", "charge"))
                .registerListener(new ToolCompensatedEventListener() {
                    @Override
                    public void onEvent(ToolCompensatedEvent event) {
                        Throwable error = event.compensationError();
                        compensated.add(event.request().name() + (error == null ? ": compensated" : ": " + error));
                    }
                })
                .build()
                .book("Book room 101");

        assertThat(compensated).containsExactlyInAnyOrder("reserve: compensated",
                "hold: java.lang.IllegalStateException: the hold cannot be released");
    }

    private static AiServices<BookingService> compensatingService(BookingModel model) {
        return AiServices.builder(BookingService.class)
                .chatModel(model)
                .tools(new BookingTools())
                .compensateOnToolErrors(true);
    }

    private static StreamingBookingService compensatingStreamingService(BookingModel model) {
        return AiServices.builder(StreamingBookingService.class)
                .streamingChatModel(new StreamingBookingModel(model))
                .tools(new BookingTools())
                .compensateOnToolErrors(true)
                .build();
    }

    private static void collect(TokenStream tokenStream) throws Exception {
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        tokenStream
                .onPartialResponse(new Consumer<String>() {
                    @Override
                    public void accept(String token) {
                    }
                })
                .onCompleteResponse(new Consumer<ChatResponse>() {
                    @Override
                    public void accept(ChatResponse response) {
                        done.complete(response);
                    }
                })
                .onError(new Consumer<Throwable>() {
                    @Override
                    public void accept(Throwable error) {
                        done.completeExceptionally(error);
                    }
                })
                .start();
        done.get(10, TimeUnit.SECONDS);
    }

    /**
     * Describes the results of the tools found in the given messages, in order.
     */
    private static List<String> toolResults(List<ChatMessage> messages) {
        List<String> toolResults = new ArrayList<>();
        for (ChatMessage message : messages) {
            if (message instanceof ToolExecutionResultMessage result) {
                if (!Boolean.TRUE.equals(result.isError())) {
                    toolResults.add(result.toolName() + ": " + result.text());
                } else if (result.text().contains("rollback failed")) {
                    // the wording is the one of LangChain4j
                    toolResults.add(result.toolName() + " (rollback failed)");
                } else if (result.text().contains("rolled back")) {
                    toolResults.add(result.toolName() + " (rolled back)");
                } else {
                    toolResults.add(result.toolName() + " (error): " + result.text());
                }
            }
        }
        return toolResults;
    }

    @CreatedAware
    public interface BookingService {

        String book(String request);
    }

    @CreatedAware
    public interface StreamingBookingService {

        TokenStream book(String request);

        Multi<String> bookAsMulti(String request);
    }

    public static class BookingTools {

        @Tool("Reserves a room")
        public String reserve(String room) {
            LEDGER.add("reserve:" + room);
            return "reserved " + room;
        }

        @CompensateFor("reserve")
        public void cancel(String room) {
            LEDGER.add("cancel:" + room);
        }

        @Tool("Holds a room for a day")
        public String hold(String room) {
            LEDGER.add("hold:" + room);
            return "held " + room;
        }

        @CompensateFor("hold")
        public void release(String room) {
            LEDGER.add("release:" + room);
            throw new IllegalStateException("the hold cannot be released");
        }

        @Tool("Charges the price of a room")
        public String charge(String room) {
            LEDGER.add("charge:" + room);
            throw new IllegalStateException("card declined");
        }
    }

    /**
     * Requests the given tools, the comma separated ones of each argument in one response, and then answers. It fails
     * instead of giving the response of a {@link #MODEL_FAILURE} argument. It keeps the tool results it is sent with its
     * last request, for the test to see what the model was told.
     */
    public static class BookingModel implements ChatModel {

        private final String[] toolsOfEachResponse;
        private int responses;
        final List<String> toolResults = new ArrayList<>();

        BookingModel(String... toolsOfEachResponse) {
            this.toolsOfEachResponse = toolsOfEachResponse;
        }

        @Override
        public ChatResponse doChat(ChatRequest chatRequest) {
            if (responses == toolsOfEachResponse.length) {
                toolResults.addAll(toolResults(chatRequest.messages()));
                return ChatResponse.builder().aiMessage(AiMessage.from("The room could not be booked")).build();
            }
            if (MODEL_FAILURE.equals(toolsOfEachResponse[responses])) {
                throw new IllegalStateException("the model is not available");
            }
            List<ToolExecutionRequest> requests = new ArrayList<>();
            for (String toolName : toolsOfEachResponse[responses].split(",")) {
                requests.add(ToolExecutionRequest.builder()
                        .id(toolName + "-" + responses)
                        .name(toolName)
                        .arguments("{\"room\":\"101\"}")
                        .build());
            }
            responses++;
            return ChatResponse.builder().aiMessage(AiMessage.from(requests)).build();
        }
    }

    /**
     * Streams the responses of a {@link BookingModel}, each one at once.
     */
    public static class StreamingBookingModel implements StreamingChatModel {

        private final BookingModel model;

        StreamingBookingModel(BookingModel model) {
            this.model = model;
        }

        @Override
        public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
            handler.onCompleteResponse(model.doChat(chatRequest));
        }
    }
}
