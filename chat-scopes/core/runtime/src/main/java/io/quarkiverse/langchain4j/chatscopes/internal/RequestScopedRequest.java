package io.quarkiverse.langchain4j.chatscopes.internal;

import java.lang.reflect.Type;

import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.Default;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;

@RequestScoped
@Default
public class RequestScopedRequest implements ChatRouteContext.Request {

    ChatRouteContext delegate;

    public void setDelegate(ChatRouteContext delegate) {
        this.delegate = delegate;
    }

    public ChatRouteContext.Request request() {
        return delegate.request();
    }

    @Override
    public String userMessage() {
        return request().userMessage();
    }

    @Override
    public <T> T data(String key, Type type) {
        return request().data(key, type);
    }
}
