package io.quarkiverse.langchain4j.chatscopes.internal;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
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
    public static final Map<String, EventTransformerRepository> repositories = new ConcurrentHashMap<>();

    /**
     * The repositories of the groups applied to every chat route, in order of precedence.
     */
    public static volatile List<EventTransformerRepository> activeRepositories = List.of();

    /**
     * Activates the event transformer groups, in order of precedence.
     */
    private void activateGroups(List<String> groups) {
        List<EventTransformerRepository> active = new ArrayList<>();
        for (String group : groups) {
            EventTransformerRepository repository = repositories.get(group);
            if (repository != null) {
                active.add(repository);
            }
        }
        activeRepositories = List.copyOf(active);
    }

    /**
     * @return the repository of the event transformer group, or {@code null} if the group has no transformer
     */
    public static EventTransformerRepository repository(String group) {
        return repositories.get(group);
    }

    /**
     * Registers the event transformers declared by the classes. A class annotated with {@link EventTransformer}
     * contributes all its public instance methods that take one parameter and return a value. Otherwise, only the
     * methods annotated with {@link EventTransformer} are registered.
     * <p>
     * The classes and their methods are validated at build time.
     *
     * @param transformerClasses the classes declaring event transformers
     * @param activeGroups the groups applied to every chat route, in order of precedence
     */
    public void register(List<Class<?>> transformerClasses, List<String> activeGroups) {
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
                EventTransformerRepository repository = repositories.computeIfAbsent(group,
                        k -> new EventTransformerRepository());
                Log.info("event transformer(" + executor.inputEventType() + ": " + method.toGenericString());
                repository.addEventTransformer(executor.inputEventType(), executor.inputClass(), executor);
            }
        }
        activateGroups(activeGroups);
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
