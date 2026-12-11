package io.quarkiverse.langchain4j.chatscopes.internal;

import java.util.Stack;
import java.util.function.Function;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.spi.ServerChatRouteContext;

/**
 * SPI for chat route connectors
 */
final public class ServerContextWrapper implements ChatRouteContext {
    protected final ServerChatRouteContext delegate;
    protected final ResponseWrapper wrapper = new ResponseWrapper();
    protected final Stack<EventTransfomerRepository> transformers = new Stack<>();

    public ServerContextWrapper(ServerChatRouteContext delegate) {
        this.delegate = delegate;
    }

    @Override
    public Request request() {
        return delegate.request();
    }

    public void pushTransformers(EventTransfomerRepository transformers) {
        this.transformers.push(transformers);
    }

    public void popTransformers() {
        this.transformers.pop();
    }

    @Override
    public ResponseWrapper response() {
        return wrapper;
    }

    public class ResponseWrapper implements ResponseChannel, ServerChatRouteContext.ServerResponseChannel {

        public void stream(String packet) {
            event(ChatRouteConstants.STREAM, packet);
        }

        @Override
        public final void error(String msg) {
            event(ChatRouteConstants.ERROR, msg);
        }

        @Override
        public final void thinking(String msg) {
            event(ChatRouteConstants.THINKING, msg);
        }

        @Override
        public final void objectMessage(Object data) {
            event(ChatRouteConstants.OBJECT_MESSAGE, data);
        }

        @Override
        public final void console(String msg) {
            event(ChatRouteConstants.CONSOLE, msg);
        }

        @Override
        public final void message(String msg) {
            event(ChatRouteConstants.MESSAGE, msg);
        }

        @Override
        public void completed(String scopeId) {
            delegate.response().completed(scopeId);
        }

        @Override
        public void failed(String msg) {
            delegate.response().failed(msg);
        }

        @Override
        public void event(String eventType, Object data) {
            Function<Object, ChatRouteEvent> transformer = null;
            for (EventTransfomerRepository rep : transformers) {
                transformer = rep.getEventTransformer(eventType, data);
                if (transformer != null) {
                    break;
                }
            }
            if (transformer != null) {
                ChatRouteEvent event = transformer.apply(data);
                if (event != null) {
                    delegate.response().event(event.type(), event.event());
                }
            } else {
                delegate.response().event(eventType, data);
            }
        }
    }

}
