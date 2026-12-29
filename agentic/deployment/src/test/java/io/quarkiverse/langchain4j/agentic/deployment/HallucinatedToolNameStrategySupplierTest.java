package io.quarkiverse.langchain4j.agentic.deployment;

import static org.assertj.core.api.Assertions.assertThat;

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
import dev.langchain4j.agentic.declarative.HallucinatedToolNameStrategySupplier;
import dev.langchain4j.agentic.declarative.ToolsSupplier;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.quarkiverse.langchain4j.agentic.runtime.CdiBean;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The answer of the {@code @HallucinatedToolNameStrategySupplier} method is sent back to the model that called a tool
 * that does not exist, and the agent goes on.
 */
public class HallucinatedToolNameStrategySupplierTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(CalculatorTool.class, UnknownTools.class, GhostToolAgent.class, GhostToolChatModel.class))
            .overrideRuntimeConfigKey("quarkus.langchain4j.openai.api-key", "whatever")
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true");

    public static class CalculatorTool {

        @Tool("Add two numbers")
        public double add(double a, double b) {
            return a + b;
        }
    }

    @ApplicationScoped
    public static class UnknownTools {

        String answer(String toolName) {
            return "There is no tool named " + toolName;
        }
    }

    public static class GhostToolChatModel implements ChatModel {

        @Override
        public ChatResponse doChat(ChatRequest request) {
            for (ChatMessage message : request.messages()) {
                if (message instanceof ToolExecutionResultMessage result) {
                    return ChatResponse.builder().aiMessage(AiMessage.from("The model was told: " + result.text())).build();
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

        @HallucinatedToolNameStrategySupplier
        static ToolExecutionResultMessage onUnknownTool(ToolExecutionRequest request, @CdiBean UnknownTools unknownTools) {
            return ToolExecutionResultMessage.from(request, unknownTools.answer(request.name()));
        }
    }

    @Inject
    GhostToolAgent agent;

    @Test
    void modelIsToldThatTheToolDoesNotExist() {
        assertThat(agent.assist("anything")).isEqualTo("The model was told: There is no tool named does_not_exist");
    }
}
