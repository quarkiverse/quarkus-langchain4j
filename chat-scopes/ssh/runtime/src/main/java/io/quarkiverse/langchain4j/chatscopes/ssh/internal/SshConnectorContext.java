package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.lang.reflect.Type;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.ChatScope;
import io.quarkiverse.langchain4j.chatscopes.spi.ConnectorContext;
import io.quarkiverse.langchain4j.chatscopes.ssh.PromptChange;
import io.quarkiverse.langchain4j.chatscopes.ssh.SshSession;

/**
 * One chat route invocation for one line typed by the user. What the route sends is written to the terminal as it
 * comes.
 */
class SshConnectorContext implements ConnectorContext {

    private final RequestImpl request;
    private final SshConnectorResponse response = new SshConnectorResponse();
    private final TerminalWriter out;
    private String scopeId;
    private String topScopeId;
    private String failure;
    private String newConversation;
    private boolean promptChanged;
    private String prompt;

    SshConnectorContext(SshSession session, String userMessage, TerminalWriter out) {
        this.request = new RequestImpl(session, userMessage);
        this.out = out;
    }

    @Override
    public String name() {
        return "ssh";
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
     * @return the scope the route completed in, which the next line of the user continues, null when it failed
     */
    String scopeId() {
        return scopeId;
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

    /**
     * Records that the invocation started a new conversation, so that it is kept even when the route fails.
     */
    void newConversation(String topScopeId) {
        this.newConversation = topScopeId;
    }

    /**
     * @return the top level scope of the conversation the invocation started, null when it continued one
     */
    String newConversation() {
        return newConversation;
    }

    /**
     * @return whether the route sent a {@link PromptChange}
     */
    boolean promptChanged() {
        return promptChanged;
    }

    /**
     * @return the prompt of the last {@link PromptChange} the route sent, null or empty for the configured one
     */
    String prompt() {
        return prompt;
    }

    record RequestImpl(SshSession session, String userMessage) implements ChatRouteContext.Request {
        @Override
        @SuppressWarnings("unchecked")
        public <T> T data(String key, Type type) {
            Object value = null;
            if (SshSession.KEY.equals(key)) {
                value = session;
            } else if ("userMessage".equals(key)) {
                value = userMessage;
            }
            if (value != null && type instanceof Class<?> && !((Class<?>) type).isInstance(value)) {
                return null;
            }
            return (T) value;
        }
    }

    class SshConnectorResponse implements ConnectorResponse {
        @Override
        public void event(String eventType, Object data) {
            if (PromptChange.TYPE.equals(eventType)) {
                promptChanged = true;
                prompt = data instanceof PromptChange ? ((PromptChange) data).prompt()
                        : data != null ? data.toString() : null;
                return;
            }
            if (data == null) {
                return;
            }
            switch (eventType) {
                case ChatRouteConstants.MESSAGE, ChatRouteConstants.CONSOLE -> out.line(data.toString());
                case ChatRouteConstants.STREAM -> out.chunk(data.toString());
                case ChatRouteConstants.THINKING -> out.line(data.toString(), TerminalWriter.DIM);
                case ChatRouteConstants.ERROR -> out.line(data.toString(), TerminalWriter.RED);
                default -> out.line("[" + eventType + "] " + data, TerminalWriter.DIM);
            }
        }

        @Override
        public void completed(String scopeId) {
            ChatScope scope = ChatScope.current();
            while (scope.parent() != null) {
                scope = scope.parent();
            }
            topScopeId = scope.getId();
            SshConnectorContext.this.scopeId = scopeId;
            out.endLine();
        }

        @Override
        public void failed(String msg) {
            failure = msg;
            out.endLine();
        }
    }
}
