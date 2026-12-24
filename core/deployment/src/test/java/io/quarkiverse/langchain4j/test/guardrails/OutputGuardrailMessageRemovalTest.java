package io.quarkiverse.langchain4j.test.guardrails;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.guardrail.OutputGuardrailException;
import dev.langchain4j.guardrail.OutputGuardrailRequest;
import dev.langchain4j.guardrail.OutputGuardrailResult;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.guardrails.OutputGuardrailAccumulator;
import io.quarkiverse.langchain4j.guardrails.OutputTokenAccumulator;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * An answer that an output guardrail rejects with {@code failureWithMessageRemoval} is not kept in the chat memory, and
 * the conversation before it is.
 */
public class OutputGuardrailMessageRemovalTest {

    private static final String ID = "ada";
    private static final ChatMessage INTRODUCTION = dev.langchain4j.data.message.UserMessage.from("My name is Ada");
    private static final ChatMessage GREETING = AiMessage.from("Hello Ada");
    private static final String QUESTION = "What is the door code?";
    private static final List<String> ANSWER = List.of("The code is ", "1234", ", keep it safe");

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive root) {
                    root.addClasses(Assistant.class, NoDoorCode.class, StartOver.class, EachToken.class, ModelSupplier.class,
                            StreamingModelSupplier.class, Memories.class);
                }
            });

    @Inject
    Assistant assistant;

    private ChatMemory memory;

    @BeforeEach
    void startConversation() {
        memory = MessageWindowChatMemory.withMaxMessages(10);
        memory.add(INTRODUCTION);
        memory.add(GREETING);
        Memories.MEMORIES.put(ID, memory);
    }

    @Test
    @ActivateRequestContext
    void aBlockingMethodKeepsTheConversation() {
        assertRejected(new ThrowingCallable() {
            @Override
            public void call() {
                assistant.chat(ID, QUESTION);
            }
        });

        // as for any invocation that fails, nothing of it is stored
        assertThat(memory.messages()).containsExactly(INTRODUCTION, GREETING);
    }

    @Test
    @ActivateRequestContext
    void aMultiKeepsTheConversationAndTheQuestion() {
        assertRejected(new ThrowingCallable() {
            @Override
            public void call() {
                await(assistant.stream(ID, QUESTION));
            }
        });

        assertThat(memory.messages()).containsExactly(INTRODUCTION, GREETING, question());
    }

    @Test
    @ActivateRequestContext
    void theAnswerBeforeStaysWhenAPartOfAStreamedAnswerIsRejected() {
        assertRejected(new ThrowingCallable() {
            @Override
            public void call() {
                await(assistant.streamTokens(ID, QUESTION));
            }
        });

        assertThat(memory.messages()).containsExactly(INTRODUCTION, GREETING, question());
    }

    @Test
    @ActivateRequestContext
    void aGuardrailCanStillClearTheMemory() {
        assertRejected(new ThrowingCallable() {
            @Override
            public void call() {
                assistant.chatOrStartOver(ID, QUESTION);
            }
        });

        assertThat(memory.messages()).isEmpty();
    }

    private static void assertRejected(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(OutputGuardrailException.class).hasMessageContaining("door code");
    }

    private static void await(Multi<String> answer) {
        answer.collect().asList().await().atMost(Duration.ofSeconds(10));
    }

    private static ChatResponse response() {
        return ChatResponse.builder().aiMessage(AiMessage.from(String.join("", ANSWER))).build();
    }

    private static ChatMessage question() {
        return dev.langchain4j.data.message.UserMessage.from(QUESTION);
    }

    @RegisterAiService(chatLanguageModelSupplier = ModelSupplier.class, streamingChatLanguageModelSupplier = StreamingModelSupplier.class, chatMemoryProviderSupplier = Memories.class)
    public interface Assistant {

        @OutputGuardrails(NoDoorCode.class)
        String chat(@MemoryId String id, @UserMessage String message);

        @OutputGuardrails(NoDoorCode.class)
        Multi<String> stream(@MemoryId String id, @UserMessage String message);

        @OutputGuardrails(NoDoorCode.class)
        @OutputGuardrailAccumulator(EachToken.class)
        Multi<String> streamTokens(@MemoryId String id, @UserMessage String message);

        @OutputGuardrails(StartOver.class)
        String chatOrStartOver(@MemoryId String id, @UserMessage String message);
    }

    @ApplicationScoped
    public static class NoDoorCode implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(AiMessage answer) {
            return answer.text().contains("1234") ? failureWithMessageRemoval("Gives the door code") : success();
        }
    }

    @ApplicationScoped
    public static class StartOver implements OutputGuardrail {
        @Override
        public OutputGuardrailResult validate(OutputGuardrailRequest request) {
            request.requestParams().chatMemory().clear();
            return failure("Gives the door code");
        }
    }

    @ApplicationScoped
    public static class EachToken implements OutputTokenAccumulator {
        @Override
        public Multi<String> accumulate(Multi<String> tokens) {
            return tokens;
        }
    }

    public static class ModelSupplier implements Supplier<ChatModel> {
        @Override
        public ChatModel get() {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    return response();
                }
            };
        }
    }

    public static class StreamingModelSupplier implements Supplier<StreamingChatModel> {
        @Override
        public StreamingChatModel get() {
            return new StreamingChatModel() {
                @Override
                public void doChat(ChatRequest request, StreamingChatResponseHandler handler) {
                    for (String token : ANSWER) {
                        handler.onPartialResponse(token);
                    }
                    handler.onCompleteResponse(response());
                }
            };
        }
    }

    public static class Memories implements Supplier<ChatMemoryProvider> {

        static final Map<Object, ChatMemory> MEMORIES = new ConcurrentHashMap<>();

        @Override
        public ChatMemoryProvider get() {
            return new ChatMemoryProvider() {
                @Override
                public ChatMemory get(Object id) {
                    return MEMORIES.get(id);
                }
            };
        }
    }
}
