package io.quarkiverse.langchain4j.chatscopes.internal;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkus.logging.Log;
import io.quarkus.runtime.annotations.Recorder;

@Recorder
public class EventTransformerRecorder {

    /**
     * Event transformer repositories by group.
     */
    public static final Map<String, EventTransfomerRepository> repositories = new ConcurrentHashMap<>();

    /**
     * @return the repository of the event transformer group, or {@code null} if the group has no transformer
     */
    public static EventTransfomerRepository repository(String group) {
        return repositories.get(group);
    }

    /**
     * Registers the event transformers declared by the classes. A class annotated with {@link EventTransformer}
     * contributes all its public instance methods that take one parameter and return a value. Otherwise, only the
     * methods annotated with {@link EventTransformer} are registered.
     * <p>
     * The classes and their methods are validated at build time.
     */
    public void register(List<Class<?>> transformerClasses) {
        repositories.clear();
        for (Class<?> transformerClass : transformerClasses) {
            String classGroup = group(transformerClass);
            for (Method method : transformerClass.getDeclaredMethods()) {
                String group = group(method);
                if (group == null) {
                    if (classGroup == null || !isImplicitTransformer(method)) {
                        continue;
                    }
                    group = classGroup;
                }
                ReflectiveEventTransformerExecutor executor = new ReflectiveEventTransformerExecutor(transformerClass,
                        method);
                EventTransfomerRepository repository = repositories.computeIfAbsent(group,
                        k -> new EventTransfomerRepository());
                Log.info("event transformer(" + executor.inputEventType() + ": " + method.toGenericString());
                repository.addEventTransformer(executor.inputEventType(), executor.inputClass(), executor);
            }
        }
    }

    private static boolean isImplicitTransformer(Method method) {
        int modifiers = method.getModifiers();
        return Modifier.isPublic(modifiers) && !Modifier.isStatic(modifiers) && !method.isSynthetic()
                && !method.isBridge() && method.getParameterCount() == 1 && !method.getReturnType().equals(void.class);
    }

    /**
     * @return the group declared by {@link EventTransformer}, directly or through an annotation annotated with it,
     *         or {@code null} if there is none
     */
    static String group(AnnotatedElement element) {
        EventTransformer direct = element.getAnnotation(EventTransformer.class);
        if (direct != null) {
            return direct.value();
        }
        for (Annotation annotation : element.getAnnotations()) {
            EventTransformer meta = annotation.annotationType().getAnnotation(EventTransformer.class);
            if (meta != null) {
                return meta.value();
            }
        }
        return null;
    }
}
