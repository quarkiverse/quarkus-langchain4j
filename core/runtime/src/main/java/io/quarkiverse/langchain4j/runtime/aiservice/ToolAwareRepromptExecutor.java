package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.List;
import java.util.function.Function;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.guardrail.ChatExecutor;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatExchange;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.ToolServiceContext;
import dev.langchain4j.service.tool.ToolServiceResult;

/**
 * The {@link ChatExecutor} with which the output guardrails of a blocking AI service method reprompt the model.
 * <p>
 * An output guardrail validates the answer of the model, so it must not get a response that only requests tools. When
 * the model answers a reprompt with tool execution requests, the tool loop of LangChain4j executes them and calls the
 * model with their results until it answers, and the guardrail gets that answer. The AI services of LangChain4j do the
 * same with their own {@code ToolAwareRepromptExecutor}, which is not public.
 * <p>
 * Like the reprompt, the messages of this tool loop are not added to the chat memory: the answer that the output
 * guardrails accept replaces the last AI message of the memory.
 */
final class ToolAwareRepromptExecutor implements ChatExecutor {

    private final ChatExecutor delegate;
    private final QuarkusAiServiceContext context;
    private final String aiServiceName;
    private final Object memoryId;
    private final ChatRequestParameters parameters;
    private final InvocationContext invocationContext;
    private final ToolServiceContext toolServiceContext;
    private final Function<ChatRequest, ChatResponse> chatModelInvoker;

    /**
     * @param delegate the executor that sends the reprompt to the model
     * @param parameters the parameters of the requests that follow a round of tools
     * @param chatModelInvoker what calls the model with the results of a round of tools, like in the tool loop of the
     *        invocation
     */
    ToolAwareRepromptExecutor(ChatExecutor delegate, QuarkusAiServiceContext context, String aiServiceName,
            Object memoryId, ChatRequestParameters parameters, InvocationContext invocationContext,
            ToolServiceContext toolServiceContext, Function<ChatRequest, ChatResponse> chatModelInvoker) {
        this.delegate = delegate;
        this.context = context;
        this.aiServiceName = aiServiceName;
        this.memoryId = memoryId;
        this.parameters = parameters;
        this.invocationContext = invocationContext;
        this.toolServiceContext = toolServiceContext;
        this.chatModelInvoker = chatModelInvoker;
    }

    @Override
    public ChatResponse execute() {
        return delegate.execute();
    }

    @Override
    public ChatResponse execute(List<ChatMessage> chatMessages) {
        return exchange(chatMessages).response();
    }

    @Override
    public ChatExchange exchange(List<ChatMessage> chatMessages) {
        ChatExchange reprompt = delegate.exchange(chatMessages);
        ChatResponse response = reprompt.response();
        if (!response.aiMessage().hasToolExecutionRequests()) {
            return reprompt;
        }
        // the limit applies to every response of the invocation, and the model invoker only checks the responses of
        // the tool loop
        AiServiceMethodImplementationSupport.ensureToolCallsWithinLimit(context, response);

        ToolServiceResult toolServiceResult = context.toolService.executeInferenceAndToolsLoop(context, memoryId,
                response, parameters, chatMessages, null, invocationContext, toolServiceContext, chatModelInvoker);
        if (toolServiceResult.toolApprovalRequest() != null) {
            // the reprompt is not stored, so the invocation cannot be suspended and resumed later from the chat memory
            throw new UnsupportedFeatureException("The model of the AI service '" + aiServiceName
                    + "' called a tool that requires approval while an output guardrail reprompted it. A reprompt cannot"
                    + " suspend the invocation, so the invocation fails instead of running the call without approval");
        }
        ChatRequest lastRequest = toolServiceResult.lastChatRequest() != null ? toolServiceResult.lastChatRequest()
                : reprompt.request();
        return new ChatExchange(lastRequest, toolServiceResult.aggregateResponse());
    }
}
