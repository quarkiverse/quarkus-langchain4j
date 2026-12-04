package io.quarkiverse.langchain4j.runtime.listeners;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jboss.logging.Logger;

import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkus.arc.ClientProxy;
import io.smallrye.common.annotation.Experimental;

/**
 * Tells {@link ChatModelListener}s when the first chunk of a streamed model response arrives, which
 * {@link ChatModelListener} has no callback for.
 * <p>
 * A streamed call made through {@link #chat(StreamingChatModel, ChatRequest, StreamingChatResponseHandler)} is observed:
 * a listener that calls {@link #onFirstChunk(ChatModelRequestContext, Runnable)} from its
 * {@link ChatModelListener#onRequest onRequest} gets its callback run once, when the model first delivers non-empty
 * output. That is text, reasoning, or a tool call, partial or complete, as the GenAI semantic conventions define a
 * chunk. A response delivered without partial output has no first chunk. The callback runs on the thread delivering
 * the chunk, before the chunk is passed on to the handler.
 * <p>
 * The notifier reaches the listeners of the observed call in their attributes, which the model gets as the listener
 * attributes of the {@link ChatRequestOptions}. Only the listeners of that call see it, on whichever thread the model
 * notifies them, so a model called from within the streamed call gets no first chunk, unless it is passed the options.
 * <p>
 * A call without options on a model that overrides
 * {@link StreamingChatModel#chat(ChatRequest, StreamingChatResponseHandler)} is made through that method, as is, and is
 * not observed, as the notifier cannot reach the listeners. The callback is never run for streamed calls made directly
 * on the model.
 */
@Experimental("This feature is experimental and the API is subject to change")
public final class FirstChunkNotifier {

    private static final Logger log = Logger.getLogger(FirstChunkNotifier.class);

    private static final String ATTRIBUTE = FirstChunkNotifier.class.getName();

    // whether the chat method without options is the one of LangChain4j, which calls the one with options
    private static final ClassValue<Boolean> PASSES_OPTIONS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("chat", ChatRequest.class, StreamingChatResponseHandler.class)
                        .getDeclaringClass() == StreamingChatModel.class;
            } catch (Throwable e) {
                // the method cannot be looked up, as in a native image without its reflection metadata
                log.debugf(e, "Streamed calls on %s are not observed for their first chunk", type.getName());
                return false;
            }
        }
    };

    private final List<Runnable> callbacks = new CopyOnWriteArrayList<>();
    private final AtomicBoolean notified = new AtomicBoolean();

    private FirstChunkNotifier() {
    }

    /**
     * Makes a streamed call on the model, running the callbacks registered by its listeners when the first chunk
     * arrives.
     */
    public static void chat(StreamingChatModel model, ChatRequest request, StreamingChatResponseHandler handler) {
        chat(model, request, null, handler);
    }

    /**
     * Makes a streamed call on the model with the given options, running the callbacks registered by its listeners when
     * the first chunk arrives.
     */
    public static void chat(StreamingChatModel model, ChatRequest request, ChatRequestOptions options,
            StreamingChatResponseHandler handler) {
        if (options == null && !PASSES_OPTIONS.get(ClientProxy.unwrap(model).getClass())) {
            model.chat(request, handler);
            return;
        }
        FirstChunkNotifier notifier = new FirstChunkNotifier();
        Map<Object, Object> attributes = new HashMap<>();
        ChatRequestOptions.Builder observedOptions = ChatRequestOptions.builder();
        if (options != null) {
            attributes.putAll(options.listenerAttributes());
            observedOptions.invocationId(options.invocationId());
        }
        attributes.put(ATTRIBUTE, notifier);
        model.chat(request, observedOptions.listenerAttributes(attributes).build(), notifier.new ObservingHandler(handler));
    }

    /**
     * Registers a callback to run when the first chunk of the streamed call of the request context arrives. Meant to be
     * called from {@link ChatModelListener#onRequest onRequest}. Does nothing when the call is not observed.
     */
    public static void onFirstChunk(ChatModelRequestContext requestContext, Runnable callback) {
        FirstChunkNotifier notifier = observing(requestContext);
        if (notifier != null) {
            notifier.callbacks.add(callback);
        }
    }

    /**
     * Whether a callback registered now by {@link #onFirstChunk(ChatModelRequestContext, Runnable)} may run, that is
     * whether the model call of the request context is an observed streamed call whose first chunk has not arrived
     * yet. Lets a listener skip preparing a callback.
     */
    public static boolean isObserving(ChatModelRequestContext requestContext) {
        return observing(requestContext) != null;
    }

    private static FirstChunkNotifier observing(ChatModelRequestContext requestContext) {
        Map<Object, Object> attributes = requestContext.attributes();
        if (attributes != null && attributes.get(ATTRIBUTE) instanceof FirstChunkNotifier notifier
                && !notifier.notified.get()) {
            return notifier;
        }
        return null;
    }

    private void chunk() {
        if (!notified.compareAndSet(false, true)) {
            return;
        }
        for (Runnable callback : callbacks) {
            try {
                callback.run();
            } catch (Exception e) {
                log.warn("Failure in a first chunk callback", e);
            }
        }
    }

    private static boolean isEmpty(String text) {
        return text == null || text.isEmpty();
    }

    private class ObservingHandler implements StreamingChatResponseHandler {

        private final StreamingChatResponseHandler delegate;

        private ObservingHandler(StreamingChatResponseHandler delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onPartialResponse(String partialResponse) {
            if (!isEmpty(partialResponse)) {
                chunk();
            }
            delegate.onPartialResponse(partialResponse);
        }

        @Override
        public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
            if (!isEmpty(partialResponse.text())) {
                chunk();
            }
            delegate.onPartialResponse(partialResponse, context);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking) {
            if (!isEmpty(partialThinking.text())) {
                chunk();
            }
            delegate.onPartialThinking(partialThinking);
        }

        @Override
        public void onPartialThinking(PartialThinking partialThinking, PartialThinkingContext context) {
            if (!isEmpty(partialThinking.text())) {
                chunk();
            }
            delegate.onPartialThinking(partialThinking, context);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall) {
            // a tool call always carries the tool name
            chunk();
            delegate.onPartialToolCall(partialToolCall);
        }

        @Override
        public void onPartialToolCall(PartialToolCall partialToolCall, PartialToolCallContext context) {
            // a tool call always carries the tool name
            chunk();
            delegate.onPartialToolCall(partialToolCall, context);
        }

        @Override
        public void onCompleteToolCall(CompleteToolCall completeToolCall) {
            // a tool call always carries the tool name
            chunk();
            delegate.onCompleteToolCall(completeToolCall);
        }

        @Override
        public void onUnmappedRawEvent(Object rawEvent) {
            delegate.onUnmappedRawEvent(rawEvent);
        }

        @Override
        public void onCompleteResponse(ChatResponse completeResponse) {
            delegate.onCompleteResponse(completeResponse);
        }

        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }
    }
}
