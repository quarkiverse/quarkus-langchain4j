package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.internal.InternalStreamingChatResponseHandlerUtils;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatModelStreamingEvent;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.service.tool.ToolExecutor;
import io.quarkiverse.langchain4j.runtime.ToolCallsLimitExceededException;
import io.quarkiverse.langchain4j.runtime.tool.QuarkusToolExecutor;
import io.quarkiverse.langchain4j.runtime.tool.ToolMethodCreateInfo;
import io.quarkus.virtual.threads.VirtualThreadsRecorder;
import io.smallrye.common.vertx.VertxContext;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;

/**
 * Streaming model of one invocation of a streaming AI service method, which returns a {@code TokenStream} or a
 * {@code Multi}. These methods are implemented by the LangChain4j {@code AiServiceTokenStream} and
 * {@code AiServiceStreamingResponseHandler}, which call this model and execute the requested tools on the thread that
 * delivers the response. That thread is an event loop for the Vert.x based model clients, so a response requesting
 * tools is handed to the thread required by these tools: it stays on the event loop when they can run there, and goes
 * to a virtual thread when they all run on virtual threads, or to a worker thread otherwise, including for the tools
 * that are not known in advance, such as the ones of a dynamic {@code ToolProvider}.
 * A response is never handled on the event loop when the AI service has a dynamic {@code ToolProvider}, as it is
 * re-evaluated after the tools are executed, nor when the chat memory may block, as it is read and written after the
 * tools are executed. When the tools are executed concurrently, the response is handed to a virtual thread, unless
 * they are disabled, whatever the execution model of the tools, as it then only waits for them.
 * A response without tool calls is handed to a worker thread when the caller was on one: what follows it, such as
 * writing it to the chat memory, may block, as the caller could.
 * <p>
 * This model also applies what the tool loop of LangChain4j does not know about: the limit on the tool calls of a
 * response, the reset of a forced tool choice after a round of tools, the reprompt of the output guardrails of a
 * {@code Multi}, which the chat memory does not hold, and the cancellation of the subscription of a {@code Multi}, after
 * which the callbacks of the model are dropped and no request is sent any more.
 */
public class ToolExecutionDispatchingStreamingChatModel implements StreamingChatModel {

    private final StreamingChatModel delegate;
    private final QuarkusAiServiceContext context;
    private final AiServiceMethodCreateInfo methodCreateInfo;
    private final Map<String, ToolExecutor> toolExecutors;
    private final boolean dynamicToolProvider;
    private final Context vertxContext;
    private final boolean callerOnWorkerThread;
    private final AtomicBoolean cancelled;
    private volatile StreamingHandle streamingHandle;
    private List<ChatMessage> reprompt = List.of();
    private int toolRoundsAfterReprompt;
    private volatile List<ChatMessage> messagesAfterTools;

    /**
     * @param toolExecutors the executors of the tools of the invocation that are known when it starts
     * @param dynamicToolProvider whether the invocation has a dynamic tool provider
     * @param vertxContext the context to handle a response on when it has to leave the event loop, or {@code null} to
     *        use a duplicate of the context that delivers the response
     * @param callerOnWorkerThread whether the caller was on a worker thread, so that a response without tool calls
     *        leaves the event loop as well
     * @param cancelled set when the invocation is cancelled, or {@code null} if it cannot be cancelled
     */
    public ToolExecutionDispatchingStreamingChatModel(StreamingChatModel delegate, QuarkusAiServiceContext context,
            AiServiceMethodCreateInfo methodCreateInfo, Map<String, ToolExecutor> toolExecutors, boolean dynamicToolProvider,
            Context vertxContext, boolean callerOnWorkerThread, AtomicBoolean cancelled) {
        this.delegate = delegate;
        this.context = context;
        this.methodCreateInfo = methodCreateInfo;
        this.toolExecutors = toolExecutors;
        this.dynamicToolProvider = dynamicToolProvider;
        this.vertxContext = vertxContext;
        this.callerOnWorkerThread = callerOnWorkerThread;
        this.cancelled = cancelled;
    }

    /**
     * @param reprompt the answer that the output guardrails rejected and their reprompt, which the first request ends
     *        with, or an empty list if they did not reprompt
     */
    void reprompt(List<ChatMessage> reprompt) {
        this.reprompt = reprompt;
    }

    /**
     * The messages of the last request that carried the results of a round of tools, or {@code null} if there was none.
     */
    List<ChatMessage> messagesAfterTools() {
        return messagesAfterTools;
    }

    /**
     * Cancels the response that the model is streaming, if the model lets it be cancelled. It is called once the
     * invocation is cancelled.
     */
    void cancelStreaming() {
        StreamingHandle handle = streamingHandle;
        if (handle != null) {
            handle.cancel();
        }
    }

    private boolean isCancelled() {
        return cancelled != null && cancelled.get();
    }

    @Override
    public void chat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
        if (isCancelled()) {
            return;
        }
        ChatRequest request = requestToSend(chatRequest);
        delegate.chat(request, new ToolExecutionDispatchingHandler(handler, executesToolCalls(request)));
    }

    @Override
    public void chat(ChatRequest chatRequest, ChatRequestOptions options, StreamingChatResponseHandler handler) {
        if (isCancelled()) {
            return;
        }
        ChatRequest request = requestToSend(chatRequest);
        delegate.chat(request, options, new ToolExecutionDispatchingHandler(handler, executesToolCalls(request)));
    }

    @Override
    public void doChat(ChatRequest chatRequest, StreamingChatResponseHandler handler) {
        if (isCancelled()) {
            return;
        }
        ChatRequest request = requestToSend(chatRequest);
        delegate.doChat(request, new ToolExecutionDispatchingHandler(handler, executesToolCalls(request)));
    }

    /**
     * A request that carries the results of a round of tools gets the parameters of the requests that follow a round
     * of tools, and the reprompt that these tools were called in reply to. Any other request is sent as it is.
     */
    private ChatRequest requestToSend(ChatRequest chatRequest) {
        List<ChatMessage> messages = chatRequest.messages();
        if (!(messages.get(messages.size() - 1) instanceof ToolExecutionResultMessage)) {
            return chatRequest;
        }
        ChatRequestParameters parameters = AiServiceMethodImplementationSupport.parametersAfterToolExecution(context,
                delegate.defaultRequestParameters(), chatRequest.parameters());
        if (!reprompt.isEmpty() && context.hasChatMemory()) {
            toolRoundsAfterReprompt++;
            messages = withReprompt(messages);
        }
        messagesAfterTools = messages;
        if (parameters == chatRequest.parameters() && messages == chatRequest.messages()) {
            return chatRequest;
        }
        return chatRequest.toBuilder().messages(messages).parameters(parameters).build();
    }

    /**
     * Adds the reprompt to messages that come from the chat memory, before the rounds of tools that followed it.
     */
    private List<ChatMessage> withReprompt(List<ChatMessage> messages) {
        int position = messages.size();
        int toolRounds = 0;
        // the chat memory can have evicted some of the rounds, but it keeps the system message
        while (toolRounds < toolRoundsAfterReprompt && position > 0
                && !(messages.get(position - 1) instanceof SystemMessage)) {
            position--;
            if (messages.get(position) instanceof AiMessage) {
                toolRounds++;
            }
        }
        List<ChatMessage> result = new ArrayList<>(messages);
        result.addAll(position, reprompt);
        return result;
    }

    /**
     * Upstream executes the tools of the reported tool calls before it checks {@code maxToolCallingRoundTrips}, so the
     * tool calls of a response exceeding the limit are not reported. The previous round trips of the invocation are
     * the responses requesting tools since its user message, fewer being counted if the chat memory evicted some.
     */
    private boolean executesToolCalls(ChatRequest chatRequest) {
        if (!context.executeToolsConcurrently) {
            return false;
        }
        if (context.maxToolCallsPerResponse != null && context.maxToolCallsPerResponse > 0) {
            // the tool calls of a response are only executed once the response is known to be within the limit
            return false;
        }
        List<ChatMessage> messages = chatRequest.messages();
        int roundTrips = 0;
        for (int index = messages.size() - 1; index >= 0; index--) {
            ChatMessage message = messages.get(index);
            if (message instanceof UserMessage) {
                break;
            }
            if (message instanceof AiMessage aiMessage && aiMessage.hasToolExecutionRequests()) {
                roundTrips++;
            }
        }
        return roundTrips < context.toolService.maxToolCallingRoundTrips();
    }

    @Override
    public Flow.Publisher<ChatModelStreamingEvent> chat(ChatRequest chatRequest) {
        return delegate.chat(chatRequest);
    }

    @Override
    public Flow.Publisher<ChatModelStreamingEvent> doChat(ChatRequest chatRequest) {
        return delegate.doChat(chatRequest);
    }

    @Override
    public ChatRequestParameters defaultRequestParameters() {
        return delegate.defaultRequestParameters();
    }

    @Override
    public List<ChatModelListener> listeners() {
        return delegate.listeners();
    }

    @Override
    public ModelProvider provider() {
        return delegate.provider();
    }

    @Override
    public Set<Capability> supportedCapabilities() {
        return delegate.supportedCapabilities();
    }

    /**
     * The thread executing the requested tools, from the most restrictive to the most permissive one.
     */
    private enum ToolThread {
        EVENT_LOOP,
        VIRTUAL_THREAD,
        WORKER_THREAD
    }

    private ToolThread toolThread(List<ToolExecutionRequest> toolExecutionRequests) {
        ToolThread toolThread = ToolThread.EVENT_LOOP;
        for (ToolExecutionRequest toolExecutionRequest : toolExecutionRequests) {
            toolThread = mostPermissive(toolThread, toolThread(toolExecutionRequest.name()));
        }
        if (toolThread == ToolThread.EVENT_LOOP
                && (methodCreateInfo.isChatMemoryMayBlock() || dynamicToolProvider)) {
            // the chat memory is written and read, and the dynamic tool providers are re-evaluated, on this thread after
            // the tools are executed, and both may block
            return ToolThread.WORKER_THREAD;
        }
        return toolThread;
    }

    /**
     * A tool that is not known in advance, such as the one of a dynamic tool provider, may block.
     */
    private ToolThread toolThread(String toolName) {
        ToolThread toolThread = toolThread(toolExecutors.get(toolName));
        return toolThread != null ? toolThread : ToolThread.WORKER_THREAD;
    }

    private static ToolThread mostPermissive(ToolThread first, ToolThread second) {
        if (first == null) {
            return second;
        }
        if (second == null || first.compareTo(second) >= 0) {
            return first;
        }
        return second;
    }

    private static ToolThread toolThread(ToolExecutor toolExecutor) {
        if (toolExecutor == null) {
            return null;
        }
        if (toolExecutor instanceof QuarkusToolExecutor quarkusToolExecutor
                && quarkusToolExecutor.getMethodCreateInfo() != null) {
            ToolMethodCreateInfo methodCreateInfo = quarkusToolExecutor.getMethodCreateInfo();
            if (methodCreateInfo.canRunOnEventLoop()) {
                return ToolThread.EVENT_LOOP;
            }
            if (methodCreateInfo.executionModel() == ToolMethodCreateInfo.ExecutionModel.VIRTUAL_THREAD) {
                return ToolThread.VIRTUAL_THREAD;
            }
        }
        return ToolThread.WORKER_THREAD;
    }

    private class ToolExecutionDispatchingHandler implements StreamingChatResponseHandler {

        private final StreamingChatResponseHandler delegate;
        private final boolean executesToolCalls;
        private final Set<Integer> receivedToolCallIndexes = new HashSet<>();

        /**
         * @param executesToolCalls whether the tools of the tool calls are executed concurrently, as soon as the tool
         *        calls are received
         */
        ToolExecutionDispatchingHandler(StreamingChatResponseHandler delegate, boolean executesToolCalls) {
            this.delegate = delegate;
            this.executesToolCalls = executesToolCalls;
        }

        @Override
        public void onCompleteResponse(ChatResponse completeResponse) {
            if (isCancelled()) {
                return;
            }
            try {
                AiServiceMethodImplementationSupport.ensureToolCallsWithinLimit(context, completeResponse);
            } catch (ToolCallsLimitExceededException e) {
                delegate.onError(e);
                return;
            }
            AiMessage aiMessage = completeResponse.aiMessage();
            if (executesToolCalls && aiMessage.hasToolExecutionRequests()) {
                notifyUnreportedToolCalls(aiMessage.toolExecutionRequests());
            }
            if (!Context.isOnEventLoopThread() || (!aiMessage.hasToolExecutionRequests() && !callerOnWorkerThread)) {
                delegate.onCompleteResponse(completeResponse);
                return;
            }
            if (!aiMessage.hasToolExecutionRequests()) {
                // in order, so that it stays behind the events that were handed to a worker thread before it
                executeOnWorkerThread(completeResponse, true);
                return;
            }
            ToolThread toolThread = context.executeToolsConcurrently ? waitingThread()
                    : toolThread(aiMessage.toolExecutionRequests());
            switch (toolThread) {
                case EVENT_LOOP:
                    delegate.onCompleteResponse(completeResponse);
                    break;
                case VIRTUAL_THREAD:
                    executeOnVirtualThread(completeResponse);
                    break;
                default:
                    executeOnWorkerThread(completeResponse, false);
            }
        }

        private ToolThread waitingThread() {
            return AiServiceMethodImplementationSupport.areVirtualThreadsEnabled() ? ToolThread.VIRTUAL_THREAD
                    : ToolThread.WORKER_THREAD;
        }

        /**
         * Upstream executes the tools concurrently only from the tool calls reported with
         * {@link StreamingChatResponseHandler#onCompleteToolCall}, which some models do not report.
         */
        private void notifyUnreportedToolCalls(List<ToolExecutionRequest> toolExecutionRequests) {
            for (int index = 0; index < toolExecutionRequests.size(); index++) {
                if (!receivedToolCallIndexes.contains(index)) {
                    delegate.onCompleteToolCall(new CompleteToolCall(index, toolExecutionRequests.get(index)));
                }
            }
        }

        /**
         * Uses the context of the invocation if it has one. Otherwise it uses a duplicated context, so that the tools do
         * not share the context locals of the root context the response may be delivered on.
         */
        private void executeOnWorkerThread(ChatResponse completeResponse, boolean ordered) {
            Context duplicatedContext = vertxContext != null ? vertxContext : VertxContext.getOrCreateDuplicatedContext();
            if (duplicatedContext == null) {
                execute(Infrastructure.getDefaultWorkerPool(), completeResponse);
                return;
            }
            duplicatedContext.executeBlocking(new Callable<Void>() {
                @Override
                public Void call() {
                    completeUnlessCancelled(completeResponse);
                    return null;
                }
            }, ordered).onFailure(new Handler<Throwable>() {
                @Override
                public void handle(Throwable error) {
                    delegate.onError(error);
                }
            });
        }

        /**
         * The virtual thread runs on the context it is submitted from, so it is submitted from the context of the
         * invocation, or from a duplicated context if the invocation has none.
         */
        private void executeOnVirtualThread(ChatResponse completeResponse) {
            Context currentContext = Vertx.currentContext();
            Context duplicatedContext = vertxContext != null ? vertxContext : VertxContext.getOrCreateDuplicatedContext();
            if (duplicatedContext == null || duplicatedContext == currentContext) {
                execute(VirtualThreadsRecorder.getCurrent(), completeResponse);
                return;
            }
            duplicatedContext.runOnContext(new Handler<Void>() {
                @Override
                public void handle(Void ignored) {
                    execute(VirtualThreadsRecorder.getCurrent(), completeResponse);
                }
            });
        }

        private void execute(Executor executor, ChatResponse completeResponse) {
            try {
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        completeUnlessCancelled(completeResponse);
                    }
                });
            } catch (RejectedExecutionException e) {
                delegate.onError(e);
            }
        }

        /**
         * The invocation can have been cancelled while the response was handed over, for instance because the output
         * guardrails rejected a part of it. It must not be added to the chat memory then.
         */
        private void completeUnlessCancelled(ChatResponse completeResponse) {
            if (!isCancelled()) {
                InternalStreamingChatResponseHandlerUtils.onCompleteResponse(delegate, completeResponse);
            }
        }

        @Override
        public void onError(Throwable error) {
            if (isCancelled()) {
                // a model usually reports the response that was cancelled as an error
                return;
            }
            delegate.onError(error);
        }

        /**
         * Keeps the handle that cancels the response being streamed, and uses it if the invocation is cancelled already.
         *
         * @return whether the invocation is cancelled, in which case the callback of the model is dropped
         */
        private boolean cancelled(StreamingHandle handle) {
            streamingHandle = handle;
            if (isCancelled()) {
                handle.cancel();
                return true;
            }
            return false;
        }

        @Override
        public void onPartialResponse(String partialResponse) {
            if (!isCancelled()) {
                delegate.onPartialResponse(partialResponse);
            }
        }

        @Override
        public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
            if (!cancelled(context.streamingHandle())) {
                delegate.onPartialResponse(partialResponse, context);
            }
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking) {
            if (!isCancelled()) {
                delegate.onPartialThinking(partialThinking);
            }
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking, PartialThinkingContext context) {
            if (!cancelled(context.streamingHandle())) {
                delegate.onPartialThinking(partialThinking, context);
            }
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall) {
            if (!isCancelled()) {
                delegate.onPartialToolCall(partialToolCall);
            }
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall, PartialToolCallContext context) {
            if (!cancelled(context.streamingHandle())) {
                delegate.onPartialToolCall(partialToolCall, context);
            }
        }

        @Override
        public void onCompleteToolCall(CompleteToolCall completeToolCall) {
            receivedToolCallIndexes.add(completeToolCall.index());
            if (!isCancelled() && (executesToolCalls || !context.executeToolsConcurrently)) {
                delegate.onCompleteToolCall(completeToolCall);
            }
        }

        @Override
        public void onUnmappedRawEvent(Object rawEvent) {
            if (!isCancelled()) {
                delegate.onUnmappedRawEvent(rawEvent);
            }
        }
    }
}
