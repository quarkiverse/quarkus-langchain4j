package io.quarkiverse.langchain4j.chatscopes.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Stack;
import java.util.function.Function;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.spi.ConnectorContext;

/**
 * SPI for chat route connectors
 */
final public class ServerChatRouteContext implements ChatRouteContext {
    static Logger log = Logger.getLogger(ServerChatRouteContext.class);

    protected final ConnectorContext delegate;
    protected final ServerResponseChannel wrapper = new ServerResponseChannel();
    /**
     * Event transformers, by level. Only the top level applies, and its repositories are searched in the order they
     * were added.
     */
    protected final Stack<List<EventTransformerRepository>> transformers = new Stack<>();

    public ServerChatRouteContext(ConnectorContext delegate) {
        this.delegate = delegate;
    }

    @Override
    public Request request() {
        return delegate.request();
    }

    /**
     * Pushes a new level of event transformers, which replaces the levels below it until it is popped.
     */
    public void pushTransformers(EventTransformerRepository... transformers) {
        List<EventTransformerRepository> level = new ArrayList<>(transformers.length);
        for (EventTransformerRepository repository : transformers) {
            level.add(repository);
        }
        this.transformers.push(level);
    }

    /**
     * Adds event transformers to the current level, after the repositories already there. Creates the level when the
     * stack is empty.
     */
    public void addTransformers(EventTransformerRepository transformers) {
        if (this.transformers.isEmpty()) {
            this.transformers.push(new ArrayList<>());
        }
        this.transformers.peek().add(transformers);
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
            log.info("event: " + eventType + " data: " + data);
            Function<Object, ChatRouteEvent> transformer = null;
            if (!transformers.isEmpty()) {
                for (EventTransformerRepository rep : transformers.peek()) {
                    transformer = rep.getEventTransformer(eventType, data);
                    if (transformer != null) {
                        break;
                    }
                }
            }
            if (transformer != null) {
                log.info("transforming event");
                ChatRouteEvent event = transformer.apply(data);
                if (event != null) {
                    log.info("transformed event to: " + event.type());
                    delegate.response().event(event.type(), event.event());
                } else {
                    log.info("transformer ignored event");
                }
            } else {
                log.info("sending original event");
                delegate.response().event(eventType, data);
            }
        }
    }

}
