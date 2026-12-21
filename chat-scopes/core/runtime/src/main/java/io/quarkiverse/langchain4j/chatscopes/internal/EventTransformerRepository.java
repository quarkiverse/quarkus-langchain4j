package io.quarkiverse.langchain4j.chatscopes.internal;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public class EventTransformerRepository {
    Map<String, Map<Class<?>, Function<Object, ChatRouteEvent>>> eventTransformers = new ConcurrentHashMap<>();

    /**
     * @return the transformer registered for the event type and the class of the event, or for the closest
     *         superclass of the event, or {@code null} if there is none
     */
    public Function<Object, ChatRouteEvent> getEventTransformer(String type, Object event) {
        if (event == null) {
            return null;
        }
        Map<Class<?>, Function<Object, ChatRouteEvent>> eventMap = eventTransformers.get(type);
        if (eventMap == null) {
            return null;
        }
        Class<?> clazz = event.getClass();
        while (clazz != null) {
            Function<Object, ChatRouteEvent> transformer = eventMap.get(clazz);
            if (transformer != null) {
                return transformer;
            }
            clazz = clazz.getSuperclass();
        }
        return null;
    }

    public void addEventTransformer(String type, Class<?> eventClass, Function<Object, ChatRouteEvent> eventTransformer) {
        Map<Class<?>, Function<Object, ChatRouteEvent>> eventMap = eventTransformers.get(type);
        if (eventMap == null) {
            eventMap = new ConcurrentHashMap<>();
            Map<Class<?>, Function<Object, ChatRouteEvent>> existing = eventTransformers.putIfAbsent(type, eventMap);
            if (existing != null) {
                eventMap = existing;
            }
        }
        Function<Object, ChatRouteEvent> previous = eventMap.putIfAbsent(eventClass, eventTransformer);
        if (previous != null) {
            throw new IllegalStateException("Duplicate event transformer for event type '" + type + "' and "
                    + eventClass.getName() + ": " + previous + " and " + eventTransformer);
        }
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
