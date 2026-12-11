package io.quarkiverse.langchain4j.test.toolapproval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * Streamed AI service methods suspend and resume too: a {@code Multi<ChatEvent>} ends with a
 * {@link ChatEvent.ToolApprovalRequestedEvent}, and a {@link TokenStream} calls {@code onToolApprovalRequested}.
 */
public class StreamedToolApprovalTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(Assistant.class, BankTools.class, ToolCallingChatModel.class,
                            ToolCallingStreamingChatModel.class, ToolCallingStreamingChatModel.ModelSupplier.class));

    @RegisterAiService(streamingChatLanguageModelSupplier = ToolCallingStreamingChatModel.ModelSupplier.class, tools = BankTools.class)
    @ApplicationScoped
    public interface Assistant {

        Multi<ChatEvent> chat(@MemoryId String memoryId, @UserMessage String message);

        Multi<ChatEvent> resume(@MemoryId String memoryId, ToolApprovalResponse response);

        TokenStream chatTokens(@MemoryId String memoryId, @UserMessage String message);

        TokenStream resumeTokens(@MemoryId String memoryId, ToolApprovalResponse response);
    }

    @Inject
    Assistant assistant;

    @BeforeEach
    void reset() {
        BankTools.CALLS.clear();
    }

    @Test
    @ActivateRequestContext
    void multiEndsWithTheSuspensionAndResumes() {
        List<ChatEvent> suspended = assistant.chat("multi", "Send 50 EUR to Bob").collect().asList().await().indefinitely();

        assertThat(BankTools.CALLS).isEmpty();
        ChatEvent last = suspended.get(suspended.size() - 1);
        assertThat(last).isInstanceOf(ChatEvent.ToolApprovalRequestedEvent.class);
        ToolApprovalRequest request = ((ChatEvent.ToolApprovalRequestedEvent) last).getToolApprovalRequest();
        assertThat(request.pendingToolCalls()).hasSize(1);

        List<ChatEvent> resumed = assistant.resume("multi", request.approveAll()).collect().asList().await()
                .indefinitely();

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        ChatEvent completed = resumed.get(resumed.size() - 1);
        assertThat(completed).isInstanceOf(ChatEvent.ChatCompletedEvent.class);
        assertThat(((ChatEvent.ChatCompletedEvent) completed).getChatResponse().aiMessage().text())
                .isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }

    @Test
    @ActivateRequestContext
    void multiRejectedCallDoesNotRun() {
        List<ChatEvent> suspended = assistant.chat("multi-reject", "Send 50 EUR to Bob").collect().asList().await()
                .indefinitely();
        ToolApprovalRequest request = ((ChatEvent.ToolApprovalRequestedEvent) suspended.get(suspended.size() - 1))
                .getToolApprovalRequest();

        List<ChatEvent> resumed = assistant.resume("multi-reject", request.rejectAll("Not approved")).collect().asList()
                .await().indefinitely();

        assertThat(BankTools.CALLS).containsExactly("getBalance");
        assertThat(((ChatEvent.ChatCompletedEvent) resumed.get(resumed.size() - 1)).getChatResponse().aiMessage().text())
                .isEqualTo("[getBalance: 1250 EUR][transferMoney: Not approved]");
    }

    @Test
    @ActivateRequestContext
    void tokenStreamSuspendsAndResumes() throws Exception {
        Object suspended = run(assistant.chatTokens("tokens", "Send 50 EUR to Bob"));

        assertThat(BankTools.CALLS).isEmpty();
        assertThat(suspended).isInstanceOf(ToolApprovalRequest.class);

        Object resumed = run(assistant.resumeTokens("tokens", ((ToolApprovalRequest) suspended).approveAll()));

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed).isInstanceOf(ChatResponse.class);
        assertThat(((ChatResponse) resumed).aiMessage().text())
                .isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }

    @Test
    @ActivateRequestContext
    void aResumeMethodCanReturnAnotherKindOfStream() throws Exception {
        List<ChatEvent> suspended = assistant.chat("cross", "Send 50 EUR to Bob").collect().asList().await().indefinitely();
        ToolApprovalRequest request = ((ChatEvent.ToolApprovalRequestedEvent) suspended.get(suspended.size() - 1))
                .getToolApprovalRequest();

        // chat() returns a Multi, and is resumed as a TokenStream
        Object resumed = run(assistant.resumeTokens("cross", request.approveAll()));

        assertThat(BankTools.CALLS).containsExactly("getBalance", "transferMoney");
        assertThat(resumed).isInstanceOf(ChatResponse.class);
        assertThat(((ChatResponse) resumed).aiMessage().text())
                .isEqualTo("[getBalance: 1250 EUR][transferMoney: Transferred 50 EUR to Bob]");
    }

    /**
     * Starts the stream and returns what ends it: the complete response, or the tool calls to approve.
     */
    private static Object run(TokenStream tokenStream) throws Exception {
        CompletableFuture<Object> end = new CompletableFuture<>();
        tokenStream
                .onPartialResponse(new Consumer<String>() {
                    @Override
                    public void accept(String token) {
                    }
                })
                .onToolApprovalRequested(new Consumer<ToolApprovalRequest>() {
                    @Override
                    public void accept(ToolApprovalRequest request) {
                        end.complete(request);
                    }
                })
                .onCompleteResponse(new Consumer<ChatResponse>() {
                    @Override
                    public void accept(ChatResponse response) {
                        end.complete(response);
                    }
                })
                .onError(new Consumer<Throwable>() {
                    @Override
                    public void accept(Throwable error) {
                        end.completeExceptionally(error);
                    }
                })
                .start();
        return end.get(10, TimeUnit.SECONDS);
    }
}
