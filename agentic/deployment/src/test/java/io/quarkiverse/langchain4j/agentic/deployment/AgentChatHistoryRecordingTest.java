package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.agentic.declarative.SequenceAgent;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.ChatHistoryStore;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * Verifies that the global chat history recording flag does not record the interface agents of the agentic module.
 */
public class AgentChatHistoryRecordingTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.chat-history-enabled", "true");

    @ApplicationScoped
    public static class Store implements ChatHistoryStore {
        final List<String> calls = new CopyOnWriteArrayList<>();

        @Override
        public void onUserMessage(InvocationContext context, dev.langchain4j.data.message.UserMessage userMessage) {
            calls.add("user:" + userMessage.singleText());
        }

        @Override
        public void onAgentMessage(InvocationContext context, String agentMessage) {
            calls.add("agent:" + agentMessage);
        }

        @Override
        public void onCompleted(InvocationContext context) {
            calls.add("completed");
        }
    }

    public interface Echo {

        @UserMessage("Echo {{text}}")
        @Agent(description = "Echoes the text", outputKey = "echo")
        String echo(@V("text") String text);

        @ChatModelSupplier
        static ChatModel model() {
            return new EchoModel();
        }
    }

    public static class EchoModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            var last = (dev.langchain4j.data.message.UserMessage) request.messages().get(request.messages().size() - 1);
            return ChatResponse.builder().aiMessage(new AiMessage(last.singleText())).build();
        }
    }

    public interface EchoSequence {
        @SequenceAgent(outputKey = "echo", subAgents = Echo.class)
        String echo(@V("text") String text);
    }

    @Inject
    EchoSequence sequence;

    @Inject
    Store store;

    @Test
    @ActivateRequestContext
    void agentsAreNotRecordedEvenWithTheGlobalFlag() {
        assertThat(sequence.echo("one")).isEqualTo("Echo one");
        assertThat(store.calls).isEmpty();
    }
}
