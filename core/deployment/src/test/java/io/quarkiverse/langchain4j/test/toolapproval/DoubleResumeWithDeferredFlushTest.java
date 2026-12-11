package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolApprovalStateException;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An AI service keeps the messages of an invocation to itself and writes them to the chat memory store when the
 * invocation ends (the default, deferred flush). The suspension is the exception: a resume takes it off the store
 * before any call runs, so a second resume with the same response fails, also while the first one is still running
 * and has written nothing else.
 */
public class DoubleResumeWithDeferredFlushTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, SlowBankTools.class, JsonChatMemoryStore.class,
                            ToolCallingChatModel.class, ToolCallingChatModel.ModelSupplier.class));

    // application scoped: a request scoped AI service clears its chat memory when the request ends
    @RegisterAiService(chatLanguageModelSupplier = ToolCallingChatModel.ModelSupplier.class, tools = SlowBankTools.class)
    @ApplicationScoped
    public interface Assistant {

        Result<String> chat(@MemoryId String memoryId, @UserMessage String message);

        Result<String> resume(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @ApplicationScoped
    public static class SlowBankTools {

        static final List<String> CALLS = new CopyOnWriteArrayList<>();
        static volatile CountDownLatch transferStarted;
        static volatile CountDownLatch transferMayFinish;

        @Tool("Returns the balance of the account")
        public String getBalance() {
            CALLS.add("getBalance");
            return "1250 EUR";
        }

        @Tool(value = "Transfers money to another account", requiresApproval = true)
        public String transferMoney(String recipient, int amount) throws InterruptedException {
            CALLS.add("transferMoney");
            transferStarted.countDown();
            if (!transferMayFinish.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The test did not let the transfer finish");
            }
            return "Transferred " + amount + " EUR to " + recipient;
        }
    }

    /**
     * Keeps the messages as JSON, as a store outside the application does: what is read is a copy of what was written.
     */
    @ApplicationScoped
    public static class JsonChatMemoryStore implements ChatMemoryStore {

        private final Map<Object, String> messages = new ConcurrentHashMap<>();

        @Override
        public List<ChatMessage> getMessages(Object memoryId) {
            String json = messages.get(memoryId);
            return json == null ? List.of() : ChatMessageDeserializer.messagesFromJson(json);
        }

        @Override
        public void updateMessages(Object memoryId, List<ChatMessage> messages) {
            this.messages.put(memoryId, ChatMessageSerializer.messagesToJson(messages));
        }

        @Override
        public void deleteMessages(Object memoryId) {
            messages.remove(memoryId);
        }
    }

    @Inject
    Assistant assistant;

    @Inject
    JsonChatMemoryStore store;

    @BeforeEach
    void reset() {
        SlowBankTools.CALLS.clear();
        SlowBankTools.transferStarted = new CountDownLatch(1);
        SlowBankTools.transferMayFinish = new CountDownLatch(1);
    }

    @Test
    void aSecondResumeFailsWhileTheFirstOneHasNotWrittenItsMessages() throws Exception {
        Result<String> suspended = assistant.chat("double", "Send 50 EUR to Bob");
        final ToolApprovalResponse response = suspended.toolApprovalRequest().approveAll();

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Result<String>> firstResume = executor.submit(new Callable<Result<String>>() {
                @Override
                public Result<String> call() {
                    return assistant.resume("double", response);
                }
            });
            assertThat(SlowBankTools.transferStarted.await(30, TimeUnit.SECONDS)).isTrue();

            // the first resume is in its approved call: the results of its calls are not in the store yet
            assertThat(store.getMessages("double")).noneMatch(DoubleResumeWithDeferredFlushTest::isToolResult);

            try {
                assistant.resume("double", response);
                fail("A second resume must fail while the first one runs");
            } catch (ToolApprovalStateException expected) {
                // the first resume took the suspension off the store when it started
                assertThat(expected.kind()).isEqualTo(ToolApprovalStateException.Kind.NOTHING_TO_RESUME);
            }

            SlowBankTools.transferMayFinish.countDown();
            Result<String> resumed = firstResume.get(30, TimeUnit.SECONDS);
            assertThat(resumed.content()).isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
        } finally {
            SlowBankTools.transferMayFinish.countDown();
            executor.shutdownNow();
        }

        try {
            assistant.resume("double", response);
            fail("A resume after the first one ended must fail");
        } catch (ToolApprovalStateException expected) {
            assertThat(expected.kind()).isEqualTo(ToolApprovalStateException.Kind.NOTHING_TO_RESUME);
        }
        assertThat(SlowBankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(store.getMessages("double")).filteredOn(DoubleResumeWithDeferredFlushTest::isToolResult).hasSize(2);
    }

    private static boolean isToolResult(ChatMessage message) {
        return message instanceof ToolExecutionResultMessage;
    }
}
