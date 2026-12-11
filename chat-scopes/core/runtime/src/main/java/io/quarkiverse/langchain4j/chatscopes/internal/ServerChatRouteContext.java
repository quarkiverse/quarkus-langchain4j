package io.quarkiverse.langchain4j.chatscopes.internal;

import java.util.Stack;
import java.util.function.Function;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.spi.ConnectorContext;

/**
 * SPI for chat route connectors
 */
final public class ServerChatRouteContext implements ChatRouteContext {
    protected final ConnectorContext delegate;
    protected final ServerResponseChannel wrapper = new ServerResponseChannel();
    protected final Stack<EventTransfomerRepository> transformers = new Stack<>();

    public ServerChatRouteContext(ConnectorContext delegate) {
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
    public ServerResponseChannel response() {
        return wrapper;
    }

    public class ServerResponseChannel implements ResponseChannel, ConnectorContext.ConnectorResponse {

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
