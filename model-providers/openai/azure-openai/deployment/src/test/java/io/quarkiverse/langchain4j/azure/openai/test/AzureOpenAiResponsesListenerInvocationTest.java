package io.quarkiverse.langchain4j.azure.openai.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.mockapi.ChatReply;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * In Responses mode, the listeners see the invocation id, the attributes and the provider as in the Chat Completions
 * mode ({@link AzureOpenAiListenerInvocationTest}): the calls are reported as {@link ModelProvider#AZURE_OPEN_AI}.
 */
public class AzureOpenAiResponsesListenerInvocationTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.api-key", "whatever")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.endpoint-style", "v1")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.chat-model.mode", "responses");

    @Inject
    ChatModel chatModel;

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    RecordingListener listener;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void setUp() {
        mock.reset();
        mock.chat().reply(ChatReply.text("Hi").usage(1, 1));
        listener.requests.clear();
        listener.responses.clear();
        listener.errors.clear();
    }

    @Test
    void listenerSeesAzureProviderInvocationIdAndAttributes() {
        UUID invocationId = UUID.randomUUID();

        ChatResponse response = chatModel.chat(request(), options(invocationId));

        assertThat(response.aiMessage().text()).isEqualTo("Hi");
        assertListenerNotified(invocationId);
    }

    @Test
    void listenerSeesAzureProviderInvocationIdAndAttributesWhenStreaming() throws Exception {
        UUID invocationId = UUID.randomUUID();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        streamingChatModel.chat(request(), options(invocationId), new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                done.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }
        });

        assertThat(done.get(30, TimeUnit.SECONDS).aiMessage().text()).isEqualTo("Hi");
        assertListenerNotified(invocationId);
    }

    private void assertListenerNotified(UUID invocationId) {
        assertThat(listener.requests).singleElement().satisfies(context -> {
            assertThat(context.invocationId()).isEqualTo(invocationId);
            assertThat(context.attributes()).containsEntry("tenant", "acme");
            assertThat(context.modelProvider()).isEqualTo(ModelProvider.AZURE_OPEN_AI);
        });
        assertThat(listener.responses).singleElement().satisfies(context -> {
            assertThat(context.invocationId()).isEqualTo(invocationId);
            assertThat(context.modelProvider()).isEqualTo(ModelProvider.AZURE_OPEN_AI);
            assertThat(context.chatResponse().aiMessage().text()).isEqualTo("Hi");
        });
        assertThat(listener.errors).isEmpty();
    }

    private static ChatRequest request() {
        return ChatRequest.builder().messages(UserMessage.from("hello")).build();
    }

    private static ChatRequestOptions options(UUID invocationId) {
        return ChatRequestOptions.builder()
                .invocationId(invocationId)
                .addListenerAttribute("tenant", "acme")
                .build();
    }

    @Singleton
    public static class RecordingListener implements ChatModelListener {

        final List<ChatModelRequestContext> requests = new CopyOnWriteArrayList<>();
        final List<ChatModelResponseContext> responses = new CopyOnWriteArrayList<>();
        final List<ChatModelErrorContext> errors = new CopyOnWriteArrayList<>();

        @Override
        public void onRequest(ChatModelRequestContext requestContext) {
            requests.add(requestContext);
        }

        @Override
        public void onResponse(ChatModelResponseContext responseContext) {
            responses.add(responseContext);
        }

        @Override
        public void onError(ChatModelErrorContext errorContext) {
            errors.add(errorContext);
        }
    }
}
