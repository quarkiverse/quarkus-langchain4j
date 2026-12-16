package io.quarkiverse.langchain4j.runtime.aiservice;

import static dev.langchain4j.internal.Exceptions.runtime;

import java.util.ArrayList;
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
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.service.tool.ToolExecution;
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
 * <p>
 * The reprompts are part of the invocation. Their tool loops share its limit on tool calling round trips, their model
 * calls count in its token usage, their tool executions are reported with its own, and the answer to the last reprompt
 * is its final response. A tool that returns immediately ends the invocation, as it does outside a reprompt.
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
    private final ToolServiceResult invocationResult;
    private final int maxRoundTrips;
    private int roundTrips;
    private final List<ToolExecution> repromptToolExecutions = new ArrayList<>();
    private final List<ChatResponse> repromptIntermediateResponses = new ArrayList<>();
    private TokenUsage repromptTokenUsage;
    private ChatResponse lastResponse;

    /**
     * @param delegate the executor that sends the reprompt to the model
     * @param parameters the parameters of the requests that follow a round of tools
     * @param chatModelInvoker what calls the model with the results of a round of tools, like in the tool loop of the
     *        invocation
     * @param invocationResult the result of the tool loop of the invocation, which gave the answer to validate
     * @param roundTrips the round trips that the tool loop of the invocation made, one for each response of the model
     *        that it handled
     */
    ToolAwareRepromptExecutor(ChatExecutor delegate, QuarkusAiServiceContext context, String aiServiceName,
            Object memoryId, ChatRequestParameters parameters, InvocationContext invocationContext,
            ToolServiceContext toolServiceContext, Function<ChatRequest, ChatResponse> chatModelInvoker,
            ToolServiceResult invocationResult, int roundTrips) {
        this.delegate = delegate;
        this.context = context;
        this.aiServiceName = aiServiceName;
        this.memoryId = memoryId;
        this.parameters = parameters;
        this.invocationContext = invocationContext;
        this.toolServiceContext = toolServiceContext;
        this.chatModelInvoker = chatModelInvoker;
        this.invocationResult = invocationResult;
        this.maxRoundTrips = context.toolService.maxToolCallingRoundTrips();
        this.roundTrips = roundTrips;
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
            // a reprompt that the model answers without tools is bounded by the retries of the guardrails instead
            answered(response, response.tokenUsage());
            return reprompt;
        }
        // the limit applies to every response of the invocation, and the model invoker only checks the responses of
        // the tool loop
        AiServiceMethodImplementationSupport.ensureToolCallsWithinLimit(context, response);
        // the tool loop handles this response, so it is a round trip of the invocation
        countRoundTrip();

        ToolServiceResult toolServiceResult = context.toolService.executeInferenceAndToolsLoop(context, memoryId,
                response, parameters, chatMessages, null, invocationContext, toolServiceContext,
                new Function<ChatRequest, ChatResponse>() {
                    @Override
                    public ChatResponse apply(ChatRequest request) {
                        // the tool loop of LangChain4j has a limit of its own, which starts again with each loop
                        countRoundTrip();
                        return chatModelInvoker.apply(request);
                    }
                });
        if (toolServiceResult.toolApprovalRequest() != null) {
            // the reprompt is not stored, so the invocation cannot be suspended and resumed later from the chat memory
            throw new UnsupportedFeatureException("The model of the AI service '" + aiServiceName
                    + "' called a tool that requires approval while an output guardrail reprompted it. A reprompt cannot"
                    + " suspend the invocation, so the invocation fails instead of running the call without approval");
        }
        repromptToolExecutions.addAll(toolServiceResult.toolExecutions());
        repromptIntermediateResponses.addAll(toolServiceResult.intermediateResponses());
        answered(toolServiceResult.finalResponse(), toolServiceResult.aggregateTokenUsage());
        if (toolServiceResult.immediateToolReturn()) {
            // There is no answer for the guardrails to validate, and reprompting again would run the tool again. The
            // invocation ends with the result of the tool, as it does when no guardrail reprompted.
            throw new ImmediateToolReturn(ToolServiceResult.builder()
                    .intermediateResponses(intermediateResponses())
                    .finalResponse(toolServiceResult.finalResponse())
                    .toolExecutions(toolExecutions())
                    .aggregateTokenUsage(tokenUsage())
                    .immediateToolReturn(true)
                    .build());
        }
        ChatRequest lastRequest = toolServiceResult.lastChatRequest() != null ? toolServiceResult.lastChatRequest()
                : reprompt.request();
        return new ChatExchange(lastRequest, toolServiceResult.aggregateResponse());
    }

    /**
     * The tool executions of the invocation, in the order in which they ran: those of the tool loop of the invocation,
     * then those of the reprompts.
     */
    List<ToolExecution> toolExecutions() {
        if (repromptToolExecutions.isEmpty()) {
            return invocationResult.toolExecutions();
        }
        List<ToolExecution> toolExecutions = new ArrayList<>(invocationResult.toolExecutions());
        toolExecutions.addAll(repromptToolExecutions);
        return toolExecutions;
    }

    /**
     * The responses of the model with tool execution requests that the invocation handled, in order, those of the
     * reprompts included.
     */
    List<ChatResponse> intermediateResponses() {
        if (repromptIntermediateResponses.isEmpty()) {
            return invocationResult.intermediateResponses();
        }
        List<ChatResponse> intermediateResponses = new ArrayList<>(invocationResult.intermediateResponses());
        intermediateResponses.addAll(repromptIntermediateResponses);
        return intermediateResponses;
    }

    /**
     * The token usage of the calls to the model that the invocation made, those of the reprompts included.
     */
    TokenUsage tokenUsage() {
        return TokenUsage.sum(invocationResult.aggregateTokenUsage(), repromptTokenUsage);
    }

    /**
     * The last response of the model, as the model gave it: the answer to the last reprompt, or the answer of the tool
     * loop of the invocation when the guardrails did not reprompt. A guardrail that rewrites the answer changes what the
     * method returns, not this response.
     */
    ChatResponse finalResponse() {
        return lastResponse != null ? lastResponse : invocationResult.finalResponse();
    }

    /**
     * Records how a reprompt was answered.
     *
     * @param response the last response of the model to the reprompt
     * @param tokenUsage the token usage of all the calls to the model for the reprompt
     */
    private void answered(ChatResponse response, TokenUsage tokenUsage) {
        lastResponse = response;
        repromptTokenUsage = TokenUsage.sum(repromptTokenUsage, tokenUsage);
    }

    private void countRoundTrip() {
        // the same limit as in the tool loop of LangChain4j, where a negative one is never reached
        if (maxRoundTrips >= 0 && ++roundTrips > maxRoundTrips) {
            throw runtime("Something is wrong, exceeded %s tool calling round trips (maxToolCallingRoundTrips)",
                    maxRoundTrips);
        }
    }

    /**
     * Thrown through the output guardrails when a tool that the model called in reply to a reprompt returned
     * immediately, which ends the invocation.
     */
    static final class ImmediateToolReturn extends RuntimeException {

        private final transient ToolServiceResult toolServiceResult;

        private ImmediateToolReturn(ToolServiceResult toolServiceResult) {
            super(null, null, false, false);
            this.toolServiceResult = toolServiceResult;
        }

        /**
         * The result of the tool loop that ended the invocation, with the tool executions and the intermediate
         * responses of the whole invocation.
         */
        ToolServiceResult toolServiceResult() {
            return toolServiceResult;
        }
    }
}
