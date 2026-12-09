package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Function;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.declarative.ChatModelSupplier;
import dev.langchain4j.agentic.declarative.ToolsSupplier;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A CDI bean of type {@code Function<ToolExecutionRequest, ToolExecutionResultMessage>} is the
 * {@code hallucinatedToolNameStrategy} of every declarative agent: the model gets its result for a tool name it made
 * up, instead of the call ending with an exception.
 */
public class AgentHallucinatedToolNameStrategyTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(CalculatorTool.class, GhostToolAgent.class, GhostToolChatModel.class,
                            UnknownToolStrategy.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    public static class CalculatorTool {

        @Tool("Add two numbers")
        public double add(double a, double b) {
            return a + b;
        }
    }

    @ApplicationScoped
    public static class UnknownToolStrategy implements Function<ToolExecutionRequest, ToolExecutionResultMessage> {

        @Override
        public ToolExecutionResultMessage apply(ToolExecutionRequest request) {
            return ToolExecutionResultMessage.from(request, "unknown tool: " + request.name());
        }
    }

    public static class GhostToolChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest request) {
            for (ChatMessage message : request.messages()) {
                if (message instanceof ToolExecutionResultMessage toolResult) {
                    return ChatResponse.builder().aiMessage(new AiMessage(toolResult.text())).build();
                }
            }
            ToolExecutionRequest toolRequest = ToolExecutionRequest.builder()
                    .id("call_1")
                    .name("does_not_exist")
                    .arguments("{}")
                    .build();
            return ChatResponse.builder().aiMessage(AiMessage.from(toolRequest)).build();
        }
    }

    public interface GhostToolAgent {

        @UserMessage("Use your tools to fulfill: {{request}}.")
        @Agent(description = "An assistant with tools", outputKey = "answer")
        String assist(@V("request") String request);

        @ToolsSupplier
        static Object tools() {
            return new CalculatorTool();
        }

        @ChatModelSupplier
        static ChatModel chatModel() {
            return new GhostToolChatModel();
        }
    }

    @Inject
    GhostToolAgent agent;

    @Test
    void the_strategy_bean_answers_a_tool_name_the_model_made_up() {
        assertThat(agent.assist("anything")).isEqualTo("unknown tool: does_not_exist");
    }
}
