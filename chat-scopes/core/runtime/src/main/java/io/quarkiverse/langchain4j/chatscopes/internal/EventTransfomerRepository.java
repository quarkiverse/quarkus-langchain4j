package io.quarkiverse.langchain4j.chatscopes.internal;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public class EventTransfomerRepository {
    Map<String, Map<Class<?>, Function<Object, ChatRouteEvent>>> eventTransformers = new ConcurrentHashMap<>();

    public Function<Object, ChatRouteEvent> getEventTransformer(String type, Object event) {
        Map<Class<?>, Function<Object, ChatRouteEvent>> eventMap = eventTransformers.get(type);
        if (eventMap == null) {
            return null;
        }
        return eventMap.get(event.getClass());
    }

    public void addEventTransformer(String type, Object event, Function<Object, ChatRouteEvent> eventTransformer) {
        Map<Class<?>, Function<Object, ChatRouteEvent>> eventMap = eventTransformers.computeIfAbsent(type,
                k -> new ConcurrentHashMap<>());
        eventMap.put(event.getClass(), eventTransformer);
    }

    public ChatRouteEvent transform(String eventType, Object event) {
        if (event == null) {
            return null;
        }
        Function<Object, ChatRouteEvent> eventTransformer = getEventTransformer(eventType, event);
        if (eventTransformer == null) {
            return new ChatRouteEvent(eventType, event);
        }
        return eventTransformer.apply(event);
    }
}
