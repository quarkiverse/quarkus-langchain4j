package io.quarkiverse.langchain4j.chatscopes.internal;

import jakarta.enterprise.context.ContextNotActiveException;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.ChatScope;
import io.quarkiverse.langchain4j.chatscopes.HandledApplicationException;
import io.quarkiverse.langchain4j.chatscopes.RouteNotFound;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatScopeManagedContext.ChatScopeImpl;
import io.quarkiverse.langchain4j.chatscopes.spi.ConnectorContext;
import io.smallrye.mutiny.Uni;

public class ChatRouter {
    static Logger log = Logger.getLogger(ChatRouter.class);

    public String connect(String route) {
        if (route == null) {
            route = ChatRouteRecorder.defaultRoute;
        }
        if (route == null) {
            throw new RouteNotFound();
        }
        if (!ChatRouteRecorder.routes.containsKey(route)) {
            throw new RouteNotFound();
        }
        String id = ChatScopeManagedContext.INSTANCE.createTopScope(route);
        return id;
    }

    public static void executeCurrent(ChatScopeImpl scope) {
        log.debugf("Executing chat route: %s::%s", scope.getId(), scope.getRoute());
        String route = scope.getRoute();
        if (route == null) {
            throw new RouteNotFound();
        }
        executeRoute(route);
    }

    public static ChatRouteExecution routeExecution(String route) {
        return ChatRouteRecorder.routes.get(route);
    }

    public static void executeRoute(String route) {
        ChatRouteExecution execution = ChatRouteRecorder.routes.get(route);
        if (execution == null) {
            throw new RouteNotFound();
        }
        Uni<Void> result = execution.execute();
        if (result != null) {
            result.await().indefinitely();
        }
    }

    public void execute(String scopeId, ConnectorContext ctx) {
        ServerChatRouteContext wrapper = new ServerChatRouteContext(ctx);
        for (EventTransformerRepository repository : EventTransformerRecorder.activeTransformers(ctx.name())) {
            log.info("------- registering repository for: " + ctx.name());
            wrapper.addTransformers(repository);
        }
        try {
            log.debugf("Attaching to chat scope: %s", scopeId);
            ChatScopeImpl scope = ChatScopeManagedContext.INSTANCE.activate(scopeId);
            RequestScopedChatRouteContext delegate = ChatRouteRecorder.CONTAINER
                    .beanInstance(RequestScopedChatRouteContext.class);
            delegate.setDelegate(wrapper);
            RequestScopedRequest request = ChatRouteRecorder.CONTAINER
                    .beanInstance(RequestScopedRequest.class);
            request.setDelegate(wrapper);
            RequestScopedResponseChannel response = ChatRouteRecorder.CONTAINER
                    .beanInstance(RequestScopedResponseChannel.class);
            response.setDelegate(wrapper);
            log.debugf("Executing chat route: %s::%s", scope.getId(), scope.getRoute());
            executeCurrent(scope);
            log.debugv("Returning from router");
            wipeMemoryIfScheduled();
            ctx.response().completed(ChatScope.id());
        } catch (HandledApplicationException e) {
            wipeMemoryIfScheduled();
            ctx.response().completed(ChatScope.id());
        } catch (ContextNotActiveException e) {
            log.error("Session not active", e);
            wipeMemoryIfScheduled();
            wrapper.response().sessionNotActive();
        } catch (UnhandledApplicationException unhandled) {
            ExceptionMapper.Handler handler = null;
            try {
                handler = ExceptionMapper.handle(unhandled);
                if (handler != null) {
                    try {
                        handler.handle(unhandled.getCause(), wrapper);
                        wipeMemoryIfScheduled();
                        ctx.response().completed(ChatScope.id());
                        return;
                    } catch (Exception e) {
                        log.error("Error handling exception", e);
                    }
                } else if (unhandled.getCause() instanceof HandledApplicationException) {
                    wipeMemoryIfScheduled();
                    ctx.response().completed(ChatScope.id());
                    return;
                }
            } catch (Exception e) {
                log.error("Error mapping exception", e);
            }

            log.error("Unhandled application exception", unhandled.getCause());
            wipeMemoryIfScheduled();
            wrapper.response().serverError();
        } catch (Exception e) {
            log.error("Error executing chat route", e);
            wipeMemoryIfScheduled();
            wrapper.response().serverError();
        } finally {
            ChatScopeManagedContext.INSTANCE.deactivate();
        }
    }

    private void wipeMemoryIfScheduled() {
        ChatScopeMemoryImpl.executeScheduledWipes();
    }
}
