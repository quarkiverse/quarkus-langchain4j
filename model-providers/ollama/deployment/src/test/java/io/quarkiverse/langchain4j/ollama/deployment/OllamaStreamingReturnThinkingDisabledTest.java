package io.quarkiverse.langchain4j.ollama.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkiverse.langchain4j.mockapi.RawResponse;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.mutiny.Multi;

/**
 * {@code return-thinking=false} must be honoured by the streaming model exactly as the blocking model (langchain4j's
 * {@code OllamaChatModel}) honours it: the {@code thinking} field of the Ollama response is neither streamed as partial
 * thinking nor stored in the final {@code AiMessage}.
 */
public class OllamaStreamingReturnThinkingDisabledTest {

    // same stream as OllamaStreamingReturnThinkingDefaultTest (test classes cannot share code: the archive is per test)
    private static final String THINKING_STREAM = """
            {"model":"qwen3:1.7b","created_at":"2024-12-11T15:21:23.422542932Z","message":{"role":"assistant","content":"","thinking":"Let me "},"done":false}
            {"model":"qwen3:1.7b","created_at":"2024-12-11T15:21:23.522542932Z","message":{"role":"assistant","content":"","thinking":"think."},"done":false}
            {"model":"qwen3:1.7b","created_at":"2024-12-11T15:21:23.622542932Z","message":{"role":"assistant","content":"Hello"},"done":false}
            {"model":"qwen3:1.7b","created_at":"2024-12-11T15:21:23.722542932Z","message":{"role":"assistant","content":"!"},"done":false}
            {"model":"qwen3:1.7b","created_at":"2024-12-11T15:21:23.822542932Z","message":{"role":"assistant","content":""},"done_reason":"stop","done":true,"prompt_eval_count":11,"eval_count":10}""";

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.ollama.chat-model.model-options.think", "true")
            .overrideConfigKey("quarkus.langchain4j.ollama.chat-model.model-options.return-thinking", "false")
            .overrideConfigKey("quarkus.langchain4j.devservices.enabled", "false");

    @Singleton
    @RegisterAiService
    interface AIService {
        Multi<ChatEvent> streamingEvents(@dev.langchain4j.service.UserMessage String text);
    }

    @Inject
    AIService aiService;

    @Inject
    MockModelServer mock;

    @BeforeEach
    void reset() {
        mock.reset();
    }

    @Test
    void thinkingIsNotReturnedWhenDisabled() {
        mock.raw().on("POST", "/ollama/api/chat").replies(RawResponse.of(200, Map.of("Content-Type", "application/x-ndjson"),
                THINKING_STREAM));

        List<ChatEvent> events = aiService.streamingEvents("Hello").collect().asList().await().indefinitely();

        assertThat(events).noneMatch(e -> e instanceof ChatEvent.PartialThinkingEvent);
        assertThat(events).hasSize(3);
        assertThat(((ChatEvent.PartialResponseEvent) events.get(0)).getChunk()).isEqualTo("Hello");
        assertThat(((ChatEvent.PartialResponseEvent) events.get(1)).getChunk()).isEqualTo("!");

        ChatEvent.ChatCompletedEvent completed = (ChatEvent.ChatCompletedEvent) events.get(2);
        assertThat(completed.getChatResponse().aiMessage().text()).isEqualTo("Hello!");
        assertThat(completed.getChatResponse().aiMessage().thinking()).isNull();
        assertThat(mock.requests()).singleElement().satisfies(r -> assertThat(r.path()).isEqualTo("/ollama/api/chat"));
    }
}
