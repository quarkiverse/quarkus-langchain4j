package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationEnd;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.observability.api.event.AiServiceCancelledEvent;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.policy.ToolApprovalRequest;
import io.smallrye.common.vertx.VertxContext;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.operators.AbstractMulti;
import io.smallrye.mutiny.operators.multi.processors.UnicastProcessor;
import io.smallrye.mutiny.subscription.MultiSubscriber;
import io.vertx.core.Context;

/**
 * Adapts the token stream of LangChain4j, which runs the invocation of a streaming AI service method, to a
 * {@code Multi}. Each subscription runs the invocation again, on a new token stream.
 */
class TokenStreamMulti extends AbstractMulti<ChatEvent> implements Multi<ChatEvent> {

    /**
     * Creates the token stream of a subscription.
     */
    interface TokenStreamFactory {

        /**
         * @param streamingChatModel the model that the token stream calls
         * @param cancelled set when the subscription is cancelled
         */
        TokenStream create(ToolExecutionDispatchingStreamingChatModel streamingChatModel, AtomicBoolean cancelled);
    }

    private final QuarkusAiServiceContext context;
    private final InvocationContext invocationContext;
    private final AiServiceMethodCreateInfo methodCreateInfo;
    private final Object[] methodArgs;
    private final Map<String, ToolExecutor> toolExecutors;
    private final boolean dynamicToolProvider;
    private final boolean hasRetrievedContents;
    private final boolean switchToWorkerThreadForToolExecution;
    private final boolean isCallerRunningOnWorkerThread;
    private final TokenStreamFactory tokenStreamFactory;

    /**
     * @param hasRetrievedContents whether contents were retrieved for the invocation, possibly none
     */
    TokenStreamMulti(QuarkusAiServiceContext context, InvocationContext invocationContext,
            AiServiceMethodCreateInfo methodCreateInfo, Object[] methodArgs, Map<String, ToolExecutor> toolExecutors,
            boolean dynamicToolProvider, boolean hasRetrievedContents, boolean switchToWorkerThreadForToolExecution,
            boolean isCallerRunningOnWorkerThread, TokenStreamFactory tokenStreamFactory) {
        // We need to pass and store the parameters to the constructor because we need to re-create a stream on every subscription.
        this.context = context;
        this.invocationContext = invocationContext;
        this.methodCreateInfo = methodCreateInfo;
        this.methodArgs = methodArgs;
        this.toolExecutors = toolExecutors;
        this.dynamicToolProvider = dynamicToolProvider;
        this.hasRetrievedContents = hasRetrievedContents;
        this.switchToWorkerThreadForToolExecution = switchToWorkerThreadForToolExecution;
        this.isCallerRunningOnWorkerThread = isCallerRunningOnWorkerThread;
        this.tokenStreamFactory = tokenStreamFactory;
    }

    @Override
    public void subscribe(MultiSubscriber<? super ChatEvent> subscriber) {
        UnicastProcessor<ChatEvent> processor = UnicastProcessor.create();

        // Create context once, used for both stream creation and execution
        Context vertxContext = null;
        if (switchToWorkerThreadForToolExecution || isCallerRunningOnWorkerThread) {
            vertxContext = VertxContext.getOrCreateDuplicatedContext();
        }

        // Shared cancellation flag: set when the subscription is cancelled, and checked by the model of the invocation
        // before it passes on a response or sends a request, and by the tools before they are executed
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicReference<ToolExecutionDispatchingStreamingChatModel> streamingChatModel = new AtomicReference<>();

        // Wire cancellation: when the subscription is cancelled, the tool loop stops, and the response that the model
        // is streaming is cancelled.
        Multi<ChatEvent> cancellableMulti = processor.onCancellation().invoke(new Runnable() {
            @Override
            public void run() {
                cancelled.set(true);
                ToolExecutionDispatchingStreamingChatModel model = streamingChatModel.get();
                if (model != null) {
                    model.cancelStreaming();
                }
                fireCancelledEvent();
            }
        });

        cancellableMulti.subscribe(subscriber);

        // Start the stream (fires the HTTP request)
        startTokenStream(streamingChatModel, cancelled, new Emitter(processor, vertxContext), vertxContext);
    }

    /**
     * Reports the end of this invocation with an {@link AiServiceCancelledEvent}, mirroring upstream
     * {@code dev.langchain4j.service.TerminalEvents#fireCancelled}. Without it a cancelled subscription ended the
     * invocation with no terminal event at all, so an observer pairing
     * {@code AiServiceStartedEvent} with a completed/error event never saw this invocation finish.
     * <p>
     * {@link InvocationEnd} keeps it to exactly one terminal event per invocation, so a completion or a provider
     * error that lands after the cancellation is dropped rather than fired on top of this one.
     */
    private void fireCancelledEvent() {
        if (!InvocationEnd.markEnded(invocationContext)) {
            return;
        }
        context.eventListenerRegistrar.fireEvent(AiServiceCancelledEvent.builder()
                .invocationContext(invocationContext)
                .build());
    }

    private void startTokenStream(AtomicReference<ToolExecutionDispatchingStreamingChatModel> streamingChatModel,
            AtomicBoolean cancelled, Emitter emitter, Context vertxContext) {
        // This is equivalent to "run subscription on worker thread"
        if (switchToWorkerThreadForToolExecution && Context.isOnEventLoopThread()) {
            vertxContext.executeBlocking(new Callable<Void>() {
                @Override
                public Void call() {
                    createAndStartTokenStream(streamingChatModel, cancelled, emitter, vertxContext);
                    return null;
                }
            });
        } else {
            createAndStartTokenStream(streamingChatModel, cancelled, emitter, vertxContext);
        }
    }

    /**
     * The token stream is created where it starts, because creating it evaluates the dynamic tool providers, which may
     * block. A failure to create or to start it fails the subscription.
     */
    private void createAndStartTokenStream(AtomicReference<ToolExecutionDispatchingStreamingChatModel> streamingChatModel,
            AtomicBoolean cancelled, Emitter emitter, Context vertxContext) {
        try {
            ToolExecutionDispatchingStreamingChatModel model = new ToolExecutionDispatchingStreamingChatModel(
                    context.effectiveStreamingChatModel(methodCreateInfo, methodArgs), context, methodCreateInfo,
                    toolExecutors, dynamicToolProvider, vertxContext, isCallerRunningOnWorkerThread, cancelled);
            streamingChatModel.set(model);
            TokenStream stream = tokenStreamFactory.create(model, cancelled);
            if (hasRetrievedContents) {
                // the token stream also reports that nothing was retrieved when nothing was looked for
                stream.onRetrieved(new Consumer<List<Content>>() {
                    @Override
                    public void accept(List<Content> contents) {
                        emitter.emit(new ChatEvent.ContentFetchedEvent(contents));
                    }
                });
            }
            stream.onPartialResponse(new Consumer<String>() {
                @Override
                public void accept(String chunk) {
                    emitter.emit(new ChatEvent.PartialResponseEvent(chunk));
                }
            }).onPartialThinking(new Consumer<PartialThinking>() {
                @Override
                public void accept(PartialThinking thinking) {
                    emitter.emit(new ChatEvent.PartialThinkingEvent(thinking.text()));
                }
            }).onPartialToolCall(new Consumer<PartialToolCall>() {
                @Override
                public void accept(PartialToolCall toolCall) {
                    emitter.emit(new ChatEvent.PartialToolCallEvent(toolCall));
                }
            }).onCompleteResponse(new Consumer<ChatResponse>() {
                @Override
                public void accept(ChatResponse response) {
                    emitter.complete(new ChatEvent.ChatCompletedEvent(response));
                }
            }).onIntermediateResponse(new Consumer<ChatResponse>() {
                @Override
                public void accept(ChatResponse response) {
                    emitter.emit(new ChatEvent.IntermediateResponseEvent(response));
                }
            }).beforeToolExecution(new Consumer<BeforeToolExecution>() {
                @Override
                public void accept(BeforeToolExecution beforeExecution) {
                    emitter.emit(new ChatEvent.BeforeToolExecutionEvent(beforeExecution.request()));
                }
            }).onToolExecuted(new Consumer<ToolExecution>() {
                @Override
                public void accept(ToolExecution execution) {
                    emitter.emit(new ChatEvent.ToolExecutedEvent(execution));
                }
            }).onToolApprovalRequested(new Consumer<ToolApprovalRequest>() {
                @Override
                public void accept(ToolApprovalRequest toolApprovalRequest) {
                    // the invocation is suspended: the stream ends with the calls that wait for approval
                    emitter.complete(new ChatEvent.ToolApprovalRequestedEvent(toolApprovalRequest));
                }
            }).onError(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable error) {
                    emitter.fail(error);
                }
            }).start();
        } catch (Exception e) {
            emitter.fail(e);
        }
    }

    /**
     * Emits the events of a subscription, one at a time: tools that are executed concurrently report their events from
     * several threads.
     * <p>
     * When the caller was on a worker thread, what consumes the events may block. An event that comes on an event loop,
     * where the Vert.x based model clients deliver the responses, is then emitted on a worker thread, in order.
     */
    private final class Emitter {

        private final UnicastProcessor<ChatEvent> processor;
        private final Context vertxContext;

        private Emitter(UnicastProcessor<ChatEvent> processor, Context vertxContext) {
            this.processor = processor;
            this.vertxContext = vertxContext;
        }

        void emit(ChatEvent event) {
            execute(new Runnable() {
                @Override
                public void run() {
                    synchronized (processor) {
                        processor.onNext(event);
                    }
                }
            });
        }

        void complete(ChatEvent event) {
            execute(new Runnable() {
                @Override
                public void run() {
                    synchronized (processor) {
                        processor.onNext(event);
                        processor.onComplete();
                    }
                }
            });
        }

        void fail(Throwable error) {
            execute(new Runnable() {
                @Override
                public void run() {
                    synchronized (processor) {
                        processor.onError(error);
                    }
                }
            });
        }

        private void execute(Runnable emission) {
            if (!isCallerRunningOnWorkerThread || !Context.isOnEventLoopThread()) {
                emission.run();
                return;
            }
            Context emissionContext = vertxContext != null ? vertxContext : VertxContext.getOrCreateDuplicatedContext();
            emissionContext.executeBlocking(new Callable<Void>() {
                @Override
                public Void call() {
                    emission.run();
                    return null;
                }
            }, true);
        }
    }
}
