package io.quarkiverse.langchain4j.chatscopes.internal;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.util.Optional;

import io.quarkiverse.langchain4j.chatscopes.EventType;

/**
 * Resolves the event type declared on a chat route method or on a class, either directly with {@link EventType}
 * or through an annotation that is itself annotated with {@link EventType}.
 */
public final class EventTypes {

    private static final ClassValue<Optional<String>> CLASS_EVENT_TYPES = new ClassValue<Optional<String>>() {
        @Override
        protected Optional<String> computeValue(Class<?> type) {
            return Optional.ofNullable(resolve(type));
        }
    };

    private EventTypes() {
    }

    /**
     * @return the event type declared on the class, or {@code null} if there is none
     */
    public static String forClass(Class<?> clazz) {
        return CLASS_EVENT_TYPES.get(clazz).orElse(null);
    }

    /**
     * @return the event type declared on the element, or {@code null} if there is none
     * @throws IllegalStateException if the element declares more than one distinct event type
     */
    public static String resolve(AnnotatedElement element) {
        EventType direct = element.getAnnotation(EventType.class);
        if (direct != null) {
            return direct.value();
        }
        String found = null;
        Annotation foundOn = null;
        for (Annotation annotation : element.getAnnotations()) {
            EventType meta = annotation.annotationType().getAnnotation(EventType.class);
            if (meta == null) {
                continue;
            }
            if (found != null && !found.equals(meta.value())) {
                throw new IllegalStateException("Ambiguous event type on " + element + ": @"
                        + foundOn.annotationType().getName() + " declares '" + found + "' and @"
                        + annotation.annotationType().getName() + " declares '" + meta.value() + "'");
            }
            found = meta.value();
            foundOn = annotation;
        }
        return found;
    }
}
