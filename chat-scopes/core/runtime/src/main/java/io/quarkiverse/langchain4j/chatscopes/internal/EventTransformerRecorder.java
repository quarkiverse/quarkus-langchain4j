package io.quarkiverse.langchain4j.chatscopes.internal;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkus.runtime.annotations.Recorder;

@Recorder
public class EventTransformerRecorder {
    static Logger log = Logger.getLogger(EventTransformerRecorder.class);

    /**
     * Event transformer repositories by group.
     */
    public static final Map<String, EventTransformerRepository> repositories = new ConcurrentHashMap<>();

    /**
     * The repositories of the default groups, applied to the chat routes of every connector, in order of precedence.
     */
    public static volatile List<EventTransformerRepository> activeRepositories = List.of();

    /**
     * The repositories applied to the chat routes of a connector that has groups of its own, by connector name: the
     * groups of the connector, then the default groups, in order of precedence.
     */
    public static volatile Map<String, List<EventTransformerRepository>> connectorRepositories = Map.of();

    /**
     * @param connector the name of the connector, see {@link io.quarkiverse.langchain4j.chatscopes.spi.ConnectorContext#name()}
     * @return the repositories applied to the chat routes of the connector, in order of precedence
     */
    public static List<EventTransformerRepository> activeTransformers(String connector) {
        List<EventTransformerRepository> active = connector == null ? null : connectorRepositories.get(connector);
        return active != null ? active : activeRepositories;
    }

    /**
     * @return the repositories of the groups that declare transformers, in order of precedence
     */
    private static List<EventTransformerRepository> resolve(List<String> groups) {
        List<EventTransformerRepository> active = new ArrayList<>();
        for (String group : groups) {
            EventTransformerRepository repository = repositories.get(group);
            if (repository != null) {
                active.add(repository);
            }
        }
        return List.copyOf(active);
    }

    static List<String> trim(List<String> groups) {
        List<String> trimmed = new ArrayList<>();
        for (String group : groups) {
            trimmed.add(group.trim());
        }
        return trimmed;
    }

    /**
     * Activates the event transformer groups, in order of precedence.
     */
    private void activateGroups(List<String> defaultGroups, Map<String, List<String>> connectorGroups) {
        defaultGroups = trim(defaultGroups);
        activeRepositories = resolve(defaultGroups);
        Map<String, List<EventTransformerRepository>> byConnector = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : connectorGroups.entrySet()) {
            // the groups of the connector first, then the default groups the connector does not list
            List<String> groups = trim(entry.getValue());
            for (String group : defaultGroups) {
                if (!groups.contains(group)) {
                    groups.add(group);
                }
            }
            byConnector.put(entry.getKey(), resolve(groups));
        }
        connectorRepositories = Map.copyOf(byConnector);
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
     * @param defaultGroups the groups applied to the chat routes of every connector, in order of precedence
     * @param connectorGroups the groups applied to the chat routes of a connector, by connector name, in order of
     *        precedence. They are applied in addition to {@code defaultGroups}, and take precedence over them.
     */
    public void register(List<Class<?>> transformerClasses, List<String> defaultGroups,
            Map<String, List<String>> connectorGroups) {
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
                log.info("Adding event transformer: " + executor);
                repository.addEventTransformer(executor.inputEventType(), executor.inputClass(), executor);
            }
        }
        activateGroups(defaultGroups, connectorGroups);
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
