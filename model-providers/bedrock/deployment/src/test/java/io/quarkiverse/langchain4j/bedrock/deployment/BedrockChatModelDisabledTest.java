package io.quarkiverse.langchain4j.bedrock.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicReference;

import jakarta.inject.Inject;

import org.assertj.core.api.ThrowableAssert;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.model.ModelDisabledException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkus.test.QuarkusExtensionTest;

@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class BedrockChatModelDisabledTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.bedrock.enable-integration", "false");

    @Inject
    ChatModel chatModel;

    @Inject
    StreamingChatModel streamingChatModel;

    @Test
    void should_disable_chat_model() {
        // given

        // when
        ThrowableAssert.ThrowingCallable callable = () -> chatModel.chat("Hello, how are you today?");

        // then
        assertThatThrownBy(callable).isInstanceOf(ModelDisabledException.class);
    }

    @Test
    void should_disable_streaming_chat_model() {
        // given

        var error = new AtomicReference<Throwable>();

        // when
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

        // then
        assertThat(error.get()).isInstanceOf(ModelDisabledException.class);
    }
}
