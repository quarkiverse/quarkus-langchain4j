package io.quarkiverse.langchain4j.chatscopes.internal;

import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.Default;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;

@RequestScoped
@Default
public class RequestScopedResponseChannel implements ChatRouteContext.ResponseChannel {

    ChatRouteContext delegate;

    public void setDelegate(ChatRouteContext delegate) {
        this.delegate = delegate;
    }

    public ChatRouteContext.ResponseChannel response() {
        return delegate.response();
    }

    @Override
    public void event(String eventType, Object data) {
        response().event(eventType, data);
    }

    @Override
    public void event(Object data) {
        response().event(data);
    }

    @Override
    public void error(String msg) {
        response().error(msg);
    }

    @Override
    public void thinking(String msg) {
        response().thinking(msg);
    }

    @Override
    public void objectMessage(Object data) {
        response().objectMessage(data);
    }

    @Override
    public void console(String msg) {
        response().console(msg);
    }

    @Override
    public void message(String msg) {
        response().message(msg);
    }
}
