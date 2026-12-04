package io.quarkiverse.langchain4j.azure.openai.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.auth.ModelAuthProvider;
import io.quarkiverse.langchain4j.mockapi.CapturedRequest;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A {@link ModelAuthProvider} qualified with the model's name is the only credential of a named model in Responses mode,
 * as it can be with the openai extension.
 */
public class AzureOpenAiResponsesNamedModelAuthProviderTest {

    @ApplicationScoped
    @ModelName("a1")
    public static class A1ModelAuthProvider implements ModelAuthProvider {
        @Override
        public String getAuthorization(Input input) {
            return "Bearer token-for-a1";
        }
    }

    // the empty api-keys keep the mock from filling one in: the ModelAuthProvider must be the only credential
    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class).addClasses(A1ModelAuthProvider.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.a1.chat-model.provider", "azure-openai")
            .overrideConfigKey("quarkus.langchain4j.azure-openai.api-key", "")
            .overrideConfigKey("quarkus.langchain4j.azure-openai.a1.api-key", "")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.a1.endpoint-style", "v1")
            .overrideRuntimeConfigKey("quarkus.langchain4j.azure-openai.a1.chat-model.mode", "responses");

    @Inject
    @ModelName("a1")
    ChatModel chatModel;

    @Inject
    @ModelName("a1")
    StreamingChatModel streamingChatModel;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void setUp() {
        mock.reset();
        mock.chat().reply("hello");
    }

    @Test
    void blockingRequestUsesTheNamedAuthProvider() {
        assertThat(chatModel.chat("hi")).isEqualTo("hello");

        assertAuthorizationFromProvider();
    }

    @Test
    void streamingRequestUsesTheNamedAuthProvider() throws Exception {
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        streamingChatModel.chat("hi", new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String token) {
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                done.complete(response);
            }
        });
        done.get(1, TimeUnit.MINUTES);

        assertAuthorizationFromProvider();
    }

    private void assertAuthorizationFromProvider() {
        CapturedRequest request = mock.chat().singleRequest();
        assertThat(request.path()).endsWith("/responses");
        assertThat(request.header("Authorization")).isEqualTo("Bearer token-for-a1");
        assertThat(request.header("api-key")).isNull();
    }
}
