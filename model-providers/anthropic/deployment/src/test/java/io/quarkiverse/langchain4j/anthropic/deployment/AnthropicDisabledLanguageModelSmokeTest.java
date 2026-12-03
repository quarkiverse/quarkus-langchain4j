package io.quarkiverse.langchain4j.anthropic.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.concurrent.atomic.AtomicReference;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.ModelDisabledException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.DisabledChatModel;
import dev.langchain4j.model.chat.DisabledStreamingChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.QuarkusExtensionTest;

class AnthropicDisabledLanguageModelSmokeTest extends AnthropicSmokeTest {
    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.anthropic.enable-integration", "false");

    @Inject
    ChatModel chatModel;

    @Inject
    StreamingChatModel streamingChatModel;

    @Test
    void blocking() {
        assertThat(ClientProxy.unwrap(chatModel))
                .isInstanceOf(DisabledChatModel.class);

        assertThatExceptionOfType(ModelDisabledException.class)
                .isThrownBy(() -> chatModel.chat("Hello, how are you today?"))
                .withMessage("ChatModel is disabled");
    }

    @Test
    void streaming() {
        assertThat(ClientProxy.unwrap(streamingChatModel))
                .isInstanceOf(DisabledStreamingChatModel.class);

        var error = new AtomicReference<Throwable>();
        try {
            streamingChatModel.chat("Hello, how are you today?", new StreamingChatResponseHandler() {
                @Override
                public void onCompleteResponse(ChatResponse completeResponse) {
                }

                @Override
                public void onError(Throwable t) {
                    error.set(t);
                }
            });
        } catch (ModelDisabledException e) {
            // LangChain4j 1.24.0 throws it; since 1.25.0 it is reported to onError
            error.set(e);
        }

        assertThat(error.get())
                .isInstanceOf(ModelDisabledException.class)
                .hasMessage("StreamingChatModel is disabled");
    }
}
