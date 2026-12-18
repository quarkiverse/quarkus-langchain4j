package io.quarkiverse.langchain4j.chatscopes.deployment;

import static io.quarkus.deployment.annotations.ExecutionTime.RUNTIME_INIT;
import static io.quarkus.deployment.annotations.ExecutionTime.STATIC_INIT;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.inject.Singleton;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationTransformation;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.Type;
import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteExceptionHandler;
import io.quarkiverse.langchain4j.chatscopes.ChatScoped;
import io.quarkiverse.langchain4j.chatscopes.DefaultChatRoute;
import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.InvocationScoped;
import io.quarkiverse.langchain4j.chatscopes.PerChatScoped;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatRouteEventBus;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatRouteRecorder;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatScopeDefaultMemoryIdProvider;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatScopeInjectableContext;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatScopeThreadContextProvider;
import io.quarkiverse.langchain4j.chatscopes.internal.EventTransformerRecorder;
import io.quarkiverse.langchain4j.chatscopes.internal.InternalWireInvocationScoped;
import io.quarkiverse.langchain4j.chatscopes.internal.InvocationScopeDefaultMemoryIdProvider;
import io.quarkiverse.langchain4j.chatscopes.internal.InvocationScopeInjectableContext;
import io.quarkiverse.langchain4j.chatscopes.internal.InvocationScopeInterceptor;
import io.quarkiverse.langchain4j.chatscopes.internal.InvocationScopeThreadContextProvider;
import io.quarkiverse.langchain4j.chatscopes.internal.PerChatScopeInjectableContext;
import io.quarkiverse.langchain4j.chatscopes.internal.RequestScopedChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.internal.RequestScopedRequest;
import io.quarkiverse.langchain4j.chatscopes.internal.RequestScopedResponseChannel;
import io.quarkiverse.langchain4j.chatscopes.internal.SessionThreadContextProvider;
import io.quarkiverse.langchain4j.chatscopes.internal.transformers.MarkdownToAnsiTransformer;
import io.quarkiverse.langchain4j.chatscopes.internal.transformers.MarkdownToHtmlTransformer;
import io.quarkiverse.langchain4j.deployment.DeclarativeAiServiceBuildItem;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.AnnotationsTransformerBuildItem;
import io.quarkus.arc.deployment.ArcConfig;
import io.quarkus.arc.deployment.BeanContainerBuildItem;
import io.quarkus.arc.deployment.ContextRegistrationPhaseBuildItem;
import io.quarkus.arc.deployment.ContextRegistrationPhaseBuildItem.ContextConfiguratorBuildItem;
import io.quarkus.arc.deployment.CustomScopeBuildItem;
import io.quarkus.arc.deployment.UnremovableBeanBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.recording.RecorderContext;
import io.quarkus.logging.Log;
import io.quarkus.smallrye.context.deployment.spi.ThreadContextProviderBuildItem;
import io.quarkus.vertx.core.deployment.IgnoredContextLocalDataKeysBuildItem;
import io.quarkus.vertx.deployment.VertxBuildConfig;

public class ChatScopeProcessor {
    static Logger log = Logger.getLogger(ChatScopeProcessor.class);
    private static final DotName DEFAULT_CHAT_ROUTE = DotName.createSimple(DefaultChatRoute.class);
    private static final DotName MULTI = DotName.createSimple("io.smallrye.mutiny.Multi");
    public static final DotName CHAT_ROUTE = DotName.createSimple(ChatRoute.class.getName());
    public static final DotName CHAT_SCOPED = DotName.createSimple(ChatScoped.class.getName());
    public static final DotName INVOCATION_SCOPED = DotName.createSimple(InvocationScoped.class.getName());
    public static final DotName PER_CHAT_SCOPED = DotName.createSimple(PerChatScoped.class.getName());
    public static final DotName EVENT_TRANSFORMER = DotName.createSimple(EventTransformer.class);
    private static final DotName SINGLETON = DotName.createSimple(Singleton.class);
    public static final DotName INVOCATION_SCOPE_DEFAULT_MEMORY_ID_PROVIDER = DotName
            .createSimple(InvocationScopeDefaultMemoryIdProvider.class.getName());
    public static final DotName CHAT_SCOPE_DEFAULT_MEMORY_ID_PROVIDER = DotName
            .createSimple(ChatScopeDefaultMemoryIdProvider.class.getName());

    @BuildStep
    public void registerScopeConfigurators(ContextRegistrationPhaseBuildItem contextRegistrationPhase,
            BuildProducer<ContextConfiguratorBuildItem> producer) {
        producer.produce(new ContextConfiguratorBuildItem(contextRegistrationPhase.getContext()
                .configure(ChatScoped.class).normal().contextClass(ChatScopeInjectableContext.class)));
        producer.produce(new ContextConfiguratorBuildItem(contextRegistrationPhase.getContext()
                .configure(PerChatScoped.class).normal().contextClass(PerChatScopeInjectableContext.class)));
        producer.produce(new ContextConfiguratorBuildItem(contextRegistrationPhase.getContext()
                .configure(InvocationScoped.class).normal().contextClass(InvocationScopeInjectableContext.class)));
    }

    @BuildStep
    public void registerScope(BuildProducer<CustomScopeBuildItem> producer) {
        producer.produce(new CustomScopeBuildItem(ChatScoped.class));
        producer.produce(new CustomScopeBuildItem(PerChatScoped.class));
        producer.produce(new CustomScopeBuildItem(InvocationScoped.class));
    }

    @BuildStep
    void registerContextPropagation(ArcConfig config,
            BuildProducer<ThreadContextProviderBuildItem> threadContextProvider) {
        if (config.contextPropagation().enabled()) {
            threadContextProvider.produce(new ThreadContextProviderBuildItem(SessionThreadContextProvider.class));
            threadContextProvider.produce(new ThreadContextProviderBuildItem(ChatScopeThreadContextProvider.class));
            threadContextProvider.produce(new ThreadContextProviderBuildItem(InvocationScopeThreadContextProvider.class));
        }
    }

    @BuildStep
    void dontPropagateCdiContext(BuildProducer<IgnoredContextLocalDataKeysBuildItem> ignoredContextKeysProducer,
            VertxBuildConfig buildConfig) {
        if (buildConfig.customizeArcContext()) {
            ignoredContextKeysProducer
                    .produce(new IgnoredContextLocalDataKeysBuildItem(ChatRouteRecorder.ignoredArcContextKeys()));
        }
    }

    @BuildStep
    void invocationScopeAnnotationTransformer(BuildProducer<AnnotationsTransformerBuildItem> producer) {
        producer.produce(new AnnotationsTransformerBuildItem(new AnnotationTransformation() {
            @Override
            public void apply(TransformationContext ctx) {
                if (ctx.hasAnnotation(INVOCATION_SCOPED)) {
                    ctx.add(InternalWireInvocationScoped.class);
                }
            }
        }));
    }

    @BuildStep
    void addDefaultMemoryIdProviders(List<DeclarativeAiServiceBuildItem> services,
            BuildProducer<AdditionalBeanBuildItem> additionalBeanProducer) {
        for (DeclarativeAiServiceBuildItem service : services) {
            if (service.getCdiScope().equals(CHAT_SCOPED) || service.getCdiScope().equals(PER_CHAT_SCOPED)) {
                service.setDefaultMemoryIdProviderClassDotName(CHAT_SCOPE_DEFAULT_MEMORY_ID_PROVIDER);
            }
            if (service.getCdiScope().equals(INVOCATION_SCOPED)) {
                service.setDefaultMemoryIdProviderClassDotName(INVOCATION_SCOPE_DEFAULT_MEMORY_ID_PROVIDER);
            }
        }
    }

    @BuildStep
    public void collectExceptionHandlers(BuildProducer<ExceptionHandlerBuildItem> handlers,
            CombinedIndexBuildItem combinedIndexBuildItem) {
        IndexView index = combinedIndexBuildItem.getIndex();
        Collection<AnnotationInstance> funqs = index.getAnnotations(ChatRouteExceptionHandler.class);
        for (AnnotationInstance funqMethod : funqs) {
            MethodInfo method = funqMethod.target().asMethod();
            ClassInfo declaringClass = method.declaringClass();
            String className = declaringClass.name().toString();
            String methodName = method.name();
            if (Modifier.isAbstract(method.flags()) && !Modifier.isInterface(declaringClass.flags())) {
                throw new RuntimeException(
                        String.format(
                                "Method '%s' annotated with '@ChatRouteExceptionHandler' declared in the class '%s' is abstract.",
                                methodName, className));
            }
            if (!Modifier.isPublic(method.flags())) {
                throw new RuntimeException(
                        String.format(
                                "Method '%s' annotated with '@ChatRouteExceptionHandler' declared in the class '%s' is not public.",
                                methodName, className));
            }
            List<String> routes = new ArrayList<>();
            if (funqMethod.value() != null) {
                routes.addAll(Arrays.asList(funqMethod.value().asStringArray()));
            }
            handlers.produce(new ExceptionHandlerBuildItem(routes, className, methodName));
        }
    }

    @BuildStep
    public void collectChatRoutes(BuildProducer<ChatRouteBuildItem> chatRouteProducer,
            CombinedIndexBuildItem combinedIndexBuildItem,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClass,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<UnremovableBeanBuildItem> unremovableBeans) {
        IndexView index = combinedIndexBuildItem.getIndex();
        Collection<AnnotationInstance> defaultRoutes = index.getAnnotations(DEFAULT_CHAT_ROUTE);
        if (defaultRoutes.size() > 1) {
            throw new RuntimeException("Can only have one @DefaultChatRoute in your application");
        }
        Collection<AnnotationInstance> funqs = index.getAnnotations(CHAT_ROUTE);
        Set<String> beans = new HashSet<>();
        log.debugf("Found %d chat routes", funqs.size());
        ChatRouteBuildItem defaultRoute = null;
        for (AnnotationInstance funqMethod : funqs) {
            MethodInfo method = funqMethod.target().asMethod();
            ClassInfo declaringClass = method.declaringClass();
            String className = declaringClass.name().toString();
            String methodName = method.name();
            String routeName = className + "::" + methodName;
            if (funqMethod.value() != null) {
                routeName = funqMethod.value().asString();
            }
            ChatRouteBuildItem buildItem = createRoute(reflectiveClass, unremovableBeans, method, declaringClass, beans, index,
                    routeName);

            if (buildItem.isDefaultRoute()) {
                defaultRoute = buildItem;
            }
            chatRouteProducer.produce(buildItem);
        }
        if (defaultRoute == null) {
            // allows for no @ChatRoute, but method has a @DefaultChatRoute defined on it.
            if (defaultRoutes.size() > 0) {
                MethodInfo method = defaultRoutes.iterator().next().target().asMethod();
                ClassInfo declaringClass = method.declaringClass();
                String className = declaringClass.name().toString();
                String methodName = method.name();
                String routeName = className + "::" + methodName;
                ChatRouteBuildItem buildItem = createRoute(reflectiveClass, unremovableBeans, method, declaringClass, beans,
                        index, routeName);
                chatRouteProducer.produce(buildItem);
            }
        } else {
            defaultRoute.defaultRoute(true);
        }
        if (!beans.isEmpty()) {
            additionalBeans.produce(AdditionalBeanBuildItem.builder().addBeanClasses(beans)
                    .setDefaultScope(CHAT_SCOPED).setUnremovable().build());
        }
    }

    private static ChatRouteBuildItem createRoute(BuildProducer<ReflectiveClassBuildItem> reflectiveClass,
            BuildProducer<UnremovableBeanBuildItem> unremovables, MethodInfo method, ClassInfo declaringClass,
            Set<String> beans, IndexView index, String routeName) {
        String className = declaringClass.name().toString();
        String methodName = method.name();
        if (Modifier.isAbstract(method.flags()) && !Modifier.isInterface(declaringClass.flags())) {
            throw new RuntimeException(
                    String.format("Method '%s' annotated with '@ChatRoute' declared in the class '%s' is abstract.",
                            methodName, className));
        }

        if (Modifier.isAbstract(declaringClass.flags()) && !Modifier.isInterface(declaringClass.flags())) {
            throw new RuntimeException(
                    String.format(
                            "@ChatRoute is not allowed within abstract classes. Method '%s' annotated with '@ChatRoute' is declared within the class '%s'.",
                            methodName, className));
        }

        if (!Modifier.isPublic(method.flags())) {
            throw new RuntimeException(
                    String.format(
                            "Method '%s' annotated with '@ChatRoute' declared in the class '%s' is not public.",
                            methodName, className));
        }
        reflectiveClass.produce(ReflectiveClassBuildItem.builder(className).methods().build());
        if (!Modifier.isInterface(declaringClass.flags())) {
            beans.add(className);
        } else if (!declaringClass.hasAnnotation(RegisterAiService.class)) {
            ClassInfo beanClass = null;
            for (ClassInfo classInfo : index.getAllKnownImplementations(declaringClass.name())) {
                if (Modifier.isAbstract(classInfo.flags())) {
                    continue;
                }
                if (beanClass != null) {
                    throw new RuntimeException(
                            String.format(
                                    "Multiple bean classes implementing interface &s that has a @ChatRoute. Only one bean class is allowed per interface.",
                                    declaringClass.name().toString()));
                }
                beanClass = classInfo;

            }
            if (beanClass != null) {
                beans.add(beanClass.name().toString());
            }
        } else {
            unremovables
                    .produce(UnremovableBeanBuildItem.beanTypes(declaringClass.name()));
        }

        boolean defaultRoute = method.hasAnnotation(DEFAULT_CHAT_ROUTE);
        boolean streaming = method.returnType().name().equals(MULTI);
        log.debugf("Create build item for chat route: %s::%s", className, methodName);
        ChatRouteBuildItem buildItem = new ChatRouteBuildItem(routeName, className, methodName, defaultRoute, streaming);
        return buildItem;
    }

    @BuildStep
    public void collectEventTransformers(CombinedIndexBuildItem combinedIndexBuildItem,
            BuildProducer<EventTransformerBuildItem> transformerProducer,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClass,
            BuildProducer<AdditionalBeanBuildItem> additionalBeanProducer) {
        IndexView index = combinedIndexBuildItem.getIndex();
        // the annotations @EventTransformer is a meta-annotation of, with the group they declare
        Map<DotName, String> metaAnnotations = new HashMap<>();
        for (AnnotationInstance instance : index.getAnnotations(EVENT_TRANSFORMER)) {
            if (instance.target().kind() == AnnotationTarget.Kind.CLASS
                    && instance.target().asClass().isAnnotation()) {
                metaAnnotations.put(instance.target().asClass().name(), eventTransformerGroup(instance));
            }
        }
        Set<DotName> annotations = new LinkedHashSet<>();
        annotations.add(EVENT_TRANSFORMER);
        annotations.addAll(metaAnnotations.keySet());

        Map<String, ClassInfo> classes = new LinkedHashMap<>();
        for (DotName annotation : annotations) {
            for (AnnotationInstance instance : index.getAnnotations(annotation)) {
                ClassInfo transformerClass;
                if (instance.target().kind() == AnnotationTarget.Kind.CLASS) {
                    transformerClass = instance.target().asClass();
                    if (transformerClass.isAnnotation()) {
                        continue;
                    }
                } else if (instance.target().kind() == AnnotationTarget.Kind.METHOD) {
                    transformerClass = instance.target().asMethod().declaringClass();
                } else {
                    continue;
                }
                classes.put(transformerClass.name().toString(), transformerClass);
            }
        }
        if (classes.isEmpty()) {
            return;
        }
        for (ClassInfo transformerClass : classes.values()) {
            validateEventTransformerClass(transformerClass, metaAnnotations);
        }
        for (String className : classes.keySet()) {
            reflectiveClass.produce(ReflectiveClassBuildItem.builder(className).methods().build());
            transformerProducer.produce(new EventTransformerBuildItem(className));
        }
        additionalBeanProducer.produce(AdditionalBeanBuildItem.builder().addBeanClasses(classes.keySet())
                .setDefaultScope(SINGLETON).setUnremovable().build());

        // defaults:
        transformerProducer.produce(new EventTransformerBuildItem(MarkdownToAnsiTransformer.class.getName()));
        transformerProducer.produce(new EventTransformerBuildItem(MarkdownToHtmlTransformer.class.getName()));
    }

    private static void validateEventTransformerClass(ClassInfo transformerClass, Map<DotName, String> metaAnnotations) {
        String className = transformerClass.name().toString();
        if (transformerClass.isInterface() || Modifier.isAbstract(transformerClass.flags())) {
            throw new RuntimeException(String.format(
                    "@EventTransformer is not allowed on interfaces or abstract classes: '%s'", className));
        }
        eventTransformerGroup(transformerClass.declaredAnnotations(), metaAnnotations, "class '" + className + "'");
        for (MethodInfo method : transformerClass.methods()) {
            String where = "method '" + method.name() + "' of class '" + className + "'";
            String group = eventTransformerGroup(method.declaredAnnotations(), metaAnnotations, where);
            if (group == null) {
                continue;
            }
            if (!Modifier.isPublic(method.flags()) || Modifier.isStatic(method.flags())) {
                throw new RuntimeException(String.format(
                        "Event transformer %s must be a public instance method", where));
            }
            if (method.parametersCount() != 1) {
                throw new RuntimeException(String.format(
                        "Event transformer %s must take exactly one parameter", where));
            }
            if (method.returnType().kind() == Type.Kind.VOID) {
                throw new RuntimeException(String.format("Event transformer %s must return a value", where));
            }
        }
    }

    private static String eventTransformerGroup(AnnotationInstance eventTransformer) {
        return eventTransformer.value() == null ? EventTransformer.GLOBAL : eventTransformer.value().asString();
    }

    /**
     * @return the event transformer group declared on a class or a method, or {@code null} if there is none
     */
    private static String eventTransformerGroup(Collection<AnnotationInstance> declared,
            Map<DotName, String> metaAnnotations, String where) {
        String found = null;
        for (AnnotationInstance annotation : declared) {
            if (annotation.name().equals(EVENT_TRANSFORMER)) {
                // a direct @EventTransformer wins over meta-annotations
                return eventTransformerGroup(annotation);
            }
            String group = metaAnnotations.get(annotation.name());
            if (group == null) {
                continue;
            }
            if (found != null && !found.equals(group)) {
                throw new RuntimeException(String.format(
                        "Ambiguous event transformer group on %s: '%s' and '%s'", where, found, group));
            }
            found = group;
        }
        return found;
    }

    @BuildStep
    @Record(STATIC_INIT)
    public void registerEventTransformers(EventTransformerRecorder recorder, RecorderContext context,
            List<EventTransformerBuildItem> transformers, ChatRoutesTransformerConfig config) {
        if (transformers.isEmpty()) {
            return;
        }
        List<Class<?>> classes = new ArrayList<>();
        for (EventTransformerBuildItem transformer : transformers) {
            classes.add(context.classProxy(transformer.getClassName()));
        }
        Map<String, List<String>> connectorGroups = new HashMap<>();
        for (Map.Entry<String, List<String>> entry : config.connectorTransformers().entrySet()) {
            connectorGroups.put(entry.getKey(), new ArrayList<>(entry.getValue()));
        }
        recorder.register(classes, new ArrayList<>(config.transformers()), connectorGroups);
    }

    @BuildStep
    void registerBeans(BuildProducer<AdditionalBeanBuildItem> producer) {
        producer.produce(
                AdditionalBeanBuildItem.builder()
                        .addBeanClasses(InvocationScopeInterceptor.class, RequestScopedChatRouteContext.class,
                                RequestScopedRequest.class, RequestScopedResponseChannel.class,
                                MarkdownToAnsiTransformer.class, MarkdownToHtmlTransformer.class)
                        .setUnremovable()
                        .build());
        // removeable
        producer.produce(AdditionalBeanBuildItem.builder().addBeanClass(ChatRouteEventBus.class).build());
    }

    @BuildStep
    @Record(STATIC_INIT)
    public void registerExceptionHandlers(ChatRouteRecorder recorder, RecorderContext context,
            List<ExceptionHandlerBuildItem> handlers) {
        for (ExceptionHandlerBuildItem handler : handlers) {
            recorder.registerExceptionHandler(handler.getRoutes(), context.classProxy(handler.getClassName()),
                    handler.getMethodName());
        }
    }

    @BuildStep
    @Record(STATIC_INIT)
    public void registerChatRoutes(ChatRouteRecorder recorder, RecorderContext context,
            List<ChatRouteBuildItem> routes) {
        if (routes.size() == 1) {
            Log.debugf("There is only one chat route so setting default chat route to %s",
                    routes.get(0).getRouteName());
            ChatRouteBuildItem chatRoute = routes.get(0);
            recorder.registerRoute(chatRoute.getRouteName(), context.classProxy(chatRoute.getClassName()),
                    chatRoute.getMethodName(), true);
        } else {
            for (ChatRouteBuildItem chatRoute : routes) {
                Log.debugv("Registering chat route: {0}", chatRoute.getRouteName());
                if (chatRoute.isDefaultRoute()) {
                    Log.debugv("Default chat route: {0}", chatRoute.getRouteName());
                }
                recorder.registerRoute(chatRoute.getRouteName(), context.classProxy(chatRoute.getClassName()),
                        chatRoute.getMethodName(), chatRoute.isDefaultRoute());
            }
        }
    }

    @BuildStep
    @Record(RUNTIME_INIT)
    public void setContainer(ChatRouteRecorder recorder, BeanContainerBuildItem beanContainerBuildItem) {
        recorder.setContainer(beanContainerBuildItem.getValue());
    }
}
