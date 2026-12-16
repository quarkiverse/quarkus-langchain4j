package io.quarkiverse.langchain4j.chatscopes.email.internal;

import java.lang.reflect.Type;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.ChatScope;
import io.quarkiverse.langchain4j.chatscopes.email.IncomingEmail;
import io.quarkiverse.langchain4j.chatscopes.spi.ConnectorContext;

/**
 * One chat route invocation for one email. An email gets one answer, so the response is collected and sent as
 * a single reply when the route completes. A route that fails sends no reply.
 */
class EmailConnectorContext implements ConnectorContext {

    private static final Logger log = Logger.getLogger(EmailConnectorContext.class);

    private final InboundEmail inbound;
    private final EmailChatRouteHandler handler;
    private final RequestImpl request;
    private final ResponseImpl response = new ResponseImpl();
    private final StringBuilder body = new StringBuilder();
    private String topScopeId;
    private String failure;

    EmailConnectorContext(InboundEmail inbound, IncomingEmail email, EmailChatRouteHandler handler) {
        this.inbound = inbound;
        this.handler = handler;
        this.request = new RequestImpl(email);
    }

    @Override
    public String name() {
        return "email";
    }

    @Override
    public ChatRouteContext.Request request() {
        return request;
    }

    @Override
    public ConnectorResponse response() {
        return response;
    }

    /**
     * @return the top level scope of the conversation, which owns the scope the route completed in
     */
    String topScopeId() {
        return topScopeId;
    }

    String failure() {
        return failure;
    }

    record RequestImpl(IncomingEmail email) implements ChatRouteContext.Request {
        @Override
        public String userMessage() {
            return email.text();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T data(String key, Type type) {
            Object value = null;
            if (IncomingEmail.KEY.equals(key)) {
                value = email;
            } else if ("userMessage".equals(key)) {
                value = email.text();
            }
            if (value != null && type instanceof Class<?> && !((Class<?>) type).isInstance(value)) {
                return null;
            }
            return (T) value;
        }
    }

    class ResponseImpl implements ConnectorResponse {
        @Override
        public void event(String eventType, Object data) {
            if (data == null) {
                return;
            }
            switch (eventType) {
                case ChatRouteConstants.MESSAGE -> {
                    if (!body.isEmpty()) {
                        body.append("\n\n");
                    }
                    body.append(data);
                }
                case ChatRouteConstants.STREAM -> body.append(data);
                default -> throw new UnsupportedOperationException(
                        "Chat Route event type  " + eventType + " is not supported by email connector");
            }
        }

        @Override
        public void completed(String scopeId) {
            ChatScope scope = ChatScope.current();
            while (scope.parent() != null) {
                scope = scope.parent();
            }
            topScopeId = scope.getId();

            String text = body.toString().strip();
            if (text.isEmpty()) {
                log.debugf("The chat route sent no message for the email %s, nothing to reply", inbound.messageId());
                return;
            }
            // the scope the route completed in is the one the next email of the thread continues
            handler.reply(inbound, text, scopeId);
        }

        @Override
        public void failed(String msg) {
            failure = msg;
        }
    }
}
