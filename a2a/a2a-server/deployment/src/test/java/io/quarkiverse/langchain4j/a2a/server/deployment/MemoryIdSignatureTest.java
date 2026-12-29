package io.quarkiverse.langchain4j.a2a.server.deployment;

import static io.quarkiverse.langchain4j.a2a.server.deployment.JsonRpc.sendMessage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import java.util.ArrayList;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.a2a.server.ExposeA2AAgent;
import io.quarkiverse.langchain4j.mockapi.ChatRequestView.Message;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * An AI Service taking a memory id alongside the message is served end to end: the generated executor fills the
 * memory id from the request's {@code contextId} and the message from its text.
 * <p>
 * That mapping is what makes an A2A conversation a conversation. The client never names a memory, it names a
 * context, and the two have to be the same thing for the agent to remember what was said and to keep separate
 * clients apart.
 * <p>
 * The AI Service here is {@link ApplicationScoped} on purpose. One left in the default request scope has its chat
 * memory cleared when the request that created it ends, which is fine for one-shot calls but leaves an agent
 * unable to hold a conversation across A2A messages, each of which arrives on a request of its own.
 */
public class MemoryIdSignatureTest {

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest().withApplicationRoot(jar -> jar
            .addClasses(JsonRpc.class, TestAgent.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideRuntimeConfigKey("quarkus.langchain4j.a2a.server.name", "Weather Agent")
            .overrideRuntimeConfigKey("a2a.authorization.required", "false");

    @Inject
    MockModelServer mock;

    @ApplicationScoped
    @RegisterAiService
    @ExposeA2AAgent(skills = @ExposeA2AAgent.Skill(id = "chat", name = "Chat", description = "Chats", tags = "chat"))
    public interface TestAgent {

        String chat(@MemoryId String conversationId, @UserMessage String question);
    }

    /**
     * These tests send more than one message and always assert on the request the model received last, so each of
     * them starts from an empty request log.
     */
    @BeforeEach
    public void forgetEarlierRequests() {
        mock.reset();
    }

    @Test
    public void testTheAgentAnswersWhenAMemoryIdIsPresent() {
        mock.chat().reply("Noted.");

        sendMessage("my name is John Doe").contextId("context-from-a2a").post()
                .body("error", nullValue())
                .body("result.task.artifacts[0].parts[0].text", equalTo("Noted."))
                .body("result.task.status.state", equalTo("TASK_STATE_COMPLETED"));

        // the message parameter must still receive the client's text, not the memory id
        assertThat(lastRequestTexts()).containsExactly("my name is John Doe");
    }

    /**
     * Two messages sharing a {@code contextId} are one conversation, so the second call has to carry what was said
     * in the first. Without this the agent would meet every message as if it were the first.
     */
    @Test
    public void testMessagesSharingAContextAreOneConversation() {
        mock.chat().reply("Noted.");
        send("shared-context", "message-1", "my name is John Doe");

        mock.reset();
        mock.chat().reply("You are John Doe.");
        send("shared-context", "message-2", "what is my name?");

        assertThat(lastRequestTexts()).containsExactly("my name is John Doe", "Noted.", "what is my name?");
    }

    /**
     * The other half of the same contract: two contexts are two conversations. A client must not reach what another
     * one said by sending a message of its own.
     */
    @Test
    public void testASecondContextStartsWithNoHistory() {
        mock.chat().reply("Noted.");
        send("first-context", "message-1", "my name is Jane Roe");

        mock.reset();
        mock.chat().reply("I do not know.");
        send("second-context", "message-2", "what is my name?");

        assertThat(lastRequestTexts()).containsExactly("what is my name?");
    }

    /**
     * The text of every message the model received in the only request since the last reset.
     */
    private List<String> lastRequestTexts() {
        List<String> texts = new ArrayList<>();
        for (Message message : mock.chat().singleRequest().asChat().messages()) {
            texts.add(message.text());
        }
        return texts;
    }

    private static void send(String contextId, String messageId, String text) {
        sendMessage(text).contextId(contextId).messageId(messageId).post()
                .body("error", nullValue());
    }
}
