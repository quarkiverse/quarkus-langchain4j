package io.quarkiverse.langchain4j.runtime;

import static io.quarkiverse.langchain4j.QuarkusAiServicesFactory.InstanceHolder.INSTANCE;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.enterprise.util.TypeLiteral;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.image.ImageModel;
import dev.langchain4j.model.moderation.ModerationModel;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.policy.ToolCallApprover;
import dev.langchain4j.service.tool.policy.ToolCallPolicy;
import dev.langchain4j.service.tool.search.ToolSearchStrategy;
import io.quarkiverse.langchain4j.DefaultToolExecutionErrorHandler;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.observability.AiServiceEvents;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceClassCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceMethodCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceMethodImplementationSupport;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatMemoryFlushStrategy;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatMemorySeeder;
import io.quarkiverse.langchain4j.runtime.aiservice.DeclarativeAiServiceCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.QuarkusAiServiceContext;
import io.quarkiverse.langchain4j.runtime.aiservice.SystemMessageProvider;
import io.quarkiverse.langchain4j.runtime.aiservice.SystemMessageProviderWithContext;
import io.quarkiverse.langchain4j.runtime.aiservice.ThinkingHandler;
import io.quarkiverse.langchain4j.runtime.aiservice.ToolApprovalSupport;
import io.quarkiverse.langchain4j.runtime.skills.SkillsConfigurator;
import io.quarkiverse.langchain4j.runtime.tool.LoggingToolExecutionErrorHandler;
import io.quarkiverse.langchain4j.spi.DefaultMemoryIdProvider;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.arc.SyntheticCreationalContext;
import io.quarkus.arc.runtime.BeanContainer;
import io.quarkus.runtime.annotations.Recorder;

@Recorder
public class AiServicesRecorder {
    private static final TypeLiteral<Instance<RetrievalAugmentor>> RETRIEVAL_AUGMENTOR_TYPE_LITERAL = new TypeLiteral<>() {
    };

    private static final TypeLiteral<Instance<ToolProvider>> TOOL_PROVIDER_TYPE_LITERAL = new TypeLiteral<>() {
    };

    private static final TypeLiteral<Instance<ToolSearchStrategy>> TOOL_SEARCH_STRATEGY_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ToolCallPolicy>> TOOL_CALL_POLICY_TYPE_LITERAL = new TypeLiteral<>() {
    };
    private static final TypeLiteral<Instance<ToolCallApprover>> TOOL_CALL_APPROVER_TYPE_LITERAL = new TypeLiteral<>() {
    };

    // the key is the interface's class name
    private static final Map<String, AiServiceClassCreateInfo> metadata = new HashMap<>();

    public void setMetadata(Map<String, AiServiceClassCreateInfo> metadata) {
        AiServicesRecorder.metadata.putAll(metadata);
    }

    public static Map<String, AiServiceClassCreateInfo> getMetadata() {
        return metadata;
    }

    public static void clearMetadata() {
        metadata.clear();
    }

    @SuppressWarnings("unused") // called from the implementation of each AiService method
    public static AiServiceMethodCreateInfo getAiServiceMethodCreateInfo(String className, String methodId) {
        AiServiceClassCreateInfo classCreateInfo = metadata.get(className);
        if (classCreateInfo == null) {
            throw new RuntimeException("Quarkus was not able to determine class '" + className
                    + "' as an AiService at build time. Consider annotating the clas with @CreatedAware");
        }
        AiServiceMethodCreateInfo methodCreateInfo = classCreateInfo.methodMap().get(methodId);
        if (methodCreateInfo == null) {
            throw new IllegalStateException("Unable to locate method metadata for descriptor '" + methodId
                    + "'. Please report this issue to the maintainers");
        }
        populateToolMetadata(methodCreateInfo);
        return methodCreateInfo;
    }

    /**
     * The tools of the {@code @SkillToolBox}es of the method by skill name, resolved the first time the method is called.
     */
    public static Map<String, List<AiServiceTool>> skillTools(AiServiceMethodCreateInfo methodCreateInfo) {
        Map<String, List<AiServiceTool>> skillTools = methodCreateInfo.getSkillTools();
        if (skillTools != null) {
            return skillTools;
        }
        synchronized (methodCreateInfo) {
            skillTools = methodCreateInfo.getSkillTools();
            if (skillTools == null) {
                skillTools = new LinkedHashMap<>();
                for (Map.Entry<String, Map<String, AnnotationLiteral<?>>> entry : methodCreateInfo.getSkillToolClassInfo()
                        .entrySet()) {
                    List<ToolSpecification> specifications = new ArrayList<>();
                    Map<String, ToolExecutor> executors = new HashMap<>();
                    ToolsRecorder.populateToolMetadata(toolBeans(entry.getValue()), specifications, executors);
                    List<AiServiceTool> tools = new ArrayList<>(specifications.size());
                    for (ToolSpecification specification : specifications) {
                        tools.add(ToolApprovalSupport.aiServiceTool(specification, executors.get(specification.name()), null));
                    }
                    skillTools.put(entry.getKey(), tools);
                }
                methodCreateInfo.setSkillTools(skillTools);
            }
            return skillTools;
        }
    }

    private static List<Object> toolBeans(Map<String, AnnotationLiteral<?>> toolsClassInfo) {
        List<Object> toolBeans = new ArrayList<>(toolsClassInfo.size());
        for (Map.Entry<String, AnnotationLiteral<?>> entry : toolsClassInfo.entrySet()) {
            Class<?> toolClass;
            try {
                toolClass = Thread.currentThread().getContextClassLoader().loadClass(entry.getKey());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
            AnnotationLiteral<?> qualifier = entry.getValue();
            Object tool = qualifier != null ? Arc.container().instance(toolClass, qualifier).get()
                    : Arc.container().instance(toolClass).get();
            if (tool == null) {
                throw new IllegalStateException("Unknown tool: " + entry.getKey());
            }
            toolBeans.add(tool);
        }
        return toolBeans;
    }

    public static void populateToolMetadata(AiServiceMethodCreateInfo methodCreateInfo) {
        Map<String, AnnotationLiteral<?>> toolsClassInfo = methodCreateInfo.getToolClassInfo();
        if ((toolsClassInfo != null) && !toolsClassInfo.isEmpty()) {
            // we need to make sure we populate toolSpecifications and toolExecutors only the first time the method is called
            if (methodCreateInfo.getToolSpecifications().isEmpty()) {
                synchronized (methodCreateInfo.getToolSpecifications()) {
                    if (methodCreateInfo.getToolSpecifications().isEmpty()) {
                        ToolsRecorder.populateToolMetadata(toolBeans(toolsClassInfo),
                                methodCreateInfo.getToolSpecifications(), methodCreateInfo.getToolExecutors());
                    }
                }
            }

        }
    }

    public Function<SyntheticCreationalContext<QuarkusAiServiceContext>, QuarkusAiServiceContext> createDeclarativeAiService(
            DeclarativeAiServiceCreateInfo info) {
        return new Function<>() {
            @SuppressWarnings("unchecked")
            @Override
            public QuarkusAiServiceContext apply(SyntheticCreationalContext<QuarkusAiServiceContext> creationalContext) {
                try {
                    Class<?> serviceClass = loadClass(info.serviceClassName());

                    QuarkusAiServiceContext aiServiceContext = new QuarkusAiServiceContext(serviceClass);
                    if (info.defaultMemoryIdProviderClassName() != null) {
                        aiServiceContext.defaultMemoryIdProvider = (DefaultMemoryIdProvider) Thread
                                .currentThread().getContextClassLoader().loadClass(info.defaultMemoryIdProviderClassName())
                                .getConstructor().newInstance();
                    }

                    // we don't really care about QuarkusAiServices here, all we care about is that it
                    // properly populates QuarkusAiServiceContext which is what we are trying to construct
                    var quarkusAiServices = INSTANCE.create(aiServiceContext);

                    // Populate the AI service listeners
                    for (AiServiceEvents event : AiServiceEvents.values()) {
                        if ((event == AiServiceEvents.INVOCATION_SUMMARY) && !info.registerInvocationSummaryListener()) {
                            // The registrar only retains an invocation's events while a summary listener is
                            // registered, so registering this one unconditionally would make every invocation of
                            // every AI service collect and hold all of its events for nothing.
                            continue;
                        }
                        quarkusAiServices.registerListener(event.createListener(serviceClass));
                    }

                    if (info.languageModelSupplierClassName() != null
                            || info.streamingChatLanguageModelSupplierClassName() != null) {
                        if (info.languageModelSupplierClassName() != null) {
                            Supplier<? extends ChatModel> supplier = createSupplier(
                                    info.languageModelSupplierClassName());
                            quarkusAiServices.chatModel(supplier.get());
                        }
                        if (info.streamingChatLanguageModelSupplierClassName() != null) {
                            Supplier<? extends StreamingChatModel> supplier = createSupplier(
                                    info.streamingChatLanguageModelSupplierClassName());
                            quarkusAiServices.streamingChatModel(supplier.get());
                        }
                    } else {
                        if (NamedConfigUtil.isDefault(info.chatModelName())) {
                            quarkusAiServices
                                    .chatModel(creationalContext.getInjectedReference(ChatModel.class));
                            if (info.needsStreamingChatModel()) {
                                quarkusAiServices
                                        .streamingChatModel(
                                                creationalContext.getInjectedReference(StreamingChatModel.class));
                            }

                        } else {

                            quarkusAiServices.chatModel(creationalContext.getInjectedReference(ChatModel.class,
                                    ModelName.Literal.of(info.chatModelName())));

                            if (info.needsStreamingChatModel()) {
                                quarkusAiServices.streamingChatModel(
                                        creationalContext.getInjectedReference(StreamingChatModel.class,
                                                ModelName.Literal.of(info.chatModelName())));
                            }
                        }
                    }

                    Map<String, AnnotationLiteral<?>> toolsClasses = info.toolsClassInfo();
                    boolean hasExplicitTools = (toolsClasses != null) && !toolsClasses.isEmpty();
                    if (hasExplicitTools) {
                        List<Object> tools = new ArrayList<>(toolsClasses.size());
                        for (var entry : toolsClasses.entrySet()) {
                            AnnotationLiteral<?> qualifier = entry.getValue();
                            Object tool;
                            if (qualifier != null) {
                                tool = creationalContext.getInjectedReference(
                                        loadClass(entry.getKey()),
                                        qualifier);
                            } else {
                                tool = creationalContext.getInjectedReference(
                                        loadClass(entry.getKey()));
                            }
                            if (tool == null) {
                                throw new IllegalStateException("Unknown tool: " + entry.getKey());
                            }
                            tools.add(tool);
                        }
                        quarkusAiServices.tools(tools);
                    }

                    if (info.toolHallucinationStrategyClassName() != null) {
                        Object toolHallucinationStrategy = creationalContext.getInjectedReference(
                                loadClass(info.toolHallucinationStrategyClassName()));
                        if (toolHallucinationStrategy == null) {
                            throw new IllegalStateException(
                                    "Unknown tool hallucination strategy: " + info.toolHallucinationStrategyClassName());
                        }
                        quarkusAiServices.toolHallucinationStrategy(toolHallucinationStrategy);
                    }

                    if (info.toolArgumentsErrorHandlerClassName() != null) {
                        ToolArgumentsErrorHandler toolArgumentsErrorHandler = (ToolArgumentsErrorHandler) creationalContext
                                .getInjectedReference(
                                        loadClass(info.toolArgumentsErrorHandlerClassName()));
                        quarkusAiServices.toolArgumentsErrorHandler(toolArgumentsErrorHandler);
                    }

                    ToolExecutionErrorHandler toolExecutionErrorHandler;
                    if (info.toolExecutionErrorHandlerClassName() != null) {
                        toolExecutionErrorHandler = (ToolExecutionErrorHandler) creationalContext
                                .getInjectedReference(
                                        loadClass(info.toolExecutionErrorHandlerClassName()));
                    } else {
                        InstanceHandle<ToolExecutionErrorHandler> instance = Arc.container()
                                .instance(ToolExecutionErrorHandler.class, DefaultToolExecutionErrorHandler.Literal.INSTANCE);
                        toolExecutionErrorHandler = instance.isAvailable() ? instance.get()
                                : new LoggingToolExecutionErrorHandler();
                    }
                    quarkusAiServices.toolExecutionErrorHandler((cause, ctx) -> {
                        if (ctx.rawError() instanceof PreventsErrorHandlerExecution) {
                            Exception raw = ctx.rawError();
                            if (raw instanceof RuntimeException re)
                                throw re;
                            throw new RuntimeException(raw);
                        }
                        return toolExecutionErrorHandler.handle(cause, ctx);
                    });

                    if (info.toolCallPolicySupplier() != null) {
                        ToolCallPolicy toolCallPolicy = null;
                        if (RegisterAiService.BeanIfExistsToolCallPolicySupplier.class.getName()
                                .equals(info.toolCallPolicySupplier())) {
                            Instance<ToolCallPolicy> instance = creationalContext
                                    .getInjectedReference(TOOL_CALL_POLICY_TYPE_LITERAL);
                            if (instance.isResolvable()) {
                                toolCallPolicy = instance.get();
                            }
                        } else {
                            Class<?> supplierClass = loadClass(info.toolCallPolicySupplier());
                            Supplier<? extends ToolCallPolicy> supplier = (Supplier<? extends ToolCallPolicy>) creationalContext
                                    .getInjectedReference(supplierClass);
                            toolCallPolicy = supplier.get();
                        }
                        if (toolCallPolicy != null) {
                            quarkusAiServices.toolCallPolicy(toolCallPolicy);
                        }
                    }

                    if (info.toolCallApproverSupplier() != null) {
                        ToolCallApprover toolCallApprover = null;
                        if (RegisterAiService.BeanIfExistsToolCallApproverSupplier.class.getName()
                                .equals(info.toolCallApproverSupplier())) {
                            Instance<ToolCallApprover> instance = creationalContext
                                    .getInjectedReference(TOOL_CALL_APPROVER_TYPE_LITERAL);
                            if (instance.isResolvable()) {
                                toolCallApprover = instance.get();
                            }
                        } else {
                            Class<?> supplierClass = loadClass(info.toolCallApproverSupplier());
                            Supplier<? extends ToolCallApprover> supplier = (Supplier<? extends ToolCallApprover>) creationalContext
                                    .getInjectedReference(supplierClass);
                            toolCallApprover = supplier.get();
                        }
                        if (toolCallApprover != null) {
                            quarkusAiServices.toolCallApprover(toolCallApprover);
                        }
                    }

                    // if no explicit tools are provided, check if we should use a tool provider
                    if (info.toolProviderSupplier() != null) {
                        if (!RegisterAiService.BeanIfExistsToolProviderSupplier.class.getName()
                                .equals(info.toolProviderSupplier())) {
                            // specific provider
                            Class<?> toolProviderClass = loadClass(info.toolProviderSupplier());
                            Supplier<? extends ToolProvider> toolProvider = (Supplier<? extends ToolProvider>) creationalContext
                                    .getInjectedReference(toolProviderClass);
                            quarkusAiServices.toolProvider(toolProvider.get());
                        } else {
                            // if-exists provider
                            Instance<ToolProvider> instance = creationalContext
                                    .getInjectedReference(TOOL_PROVIDER_TYPE_LITERAL);
                            if (instance.isResolvable()) {
                                quarkusAiServices.toolProvider(instance.get());
                            }
                        }
                    }

                    if (info.toolSearchStrategySupplier() != null) {
                        ToolSearchStrategy toolSearchStrategy = null;
                        if (RegisterAiService.BeanIfExistsToolSearchStrategySupplier.class.getName()
                                .equals(info.toolSearchStrategySupplier())) {
                            Instance<ToolSearchStrategy> instance = creationalContext
                                    .getInjectedReference(TOOL_SEARCH_STRATEGY_TYPE_LITERAL);
                            if (instance.isResolvable()) {
                                toolSearchStrategy = instance.get();
                            }
                        } else {
                            Class<?> supplierClass = loadClass(info.toolSearchStrategySupplier());
                            Supplier<? extends ToolSearchStrategy> supplier = (Supplier<? extends ToolSearchStrategy>) creationalContext
                                    .getInjectedReference(supplierClass);
                            toolSearchStrategy = supplier.get();
                        }
                        if (toolSearchStrategy != null) {
                            aiServiceContext.setToolSearchStrategy(toolSearchStrategy);
                        }
                    }

                    if (info.chatMemoryProviderSupplierClassName() != null) {
                        if (RegisterAiService.BeanChatMemoryProviderSupplier.class.getName()
                                .equals(info.chatMemoryProviderSupplierClassName())) {
                            quarkusAiServices.chatMemoryProvider(creationalContext.getInjectedReference(
                                    ChatMemoryProvider.class));
                        } else {
                            Supplier<? extends ChatMemoryProvider> supplier = createSupplier(
                                    info.chatMemoryProviderSupplierClassName());
                            quarkusAiServices.chatMemoryProvider(supplier.get());
                        }
                    }

                    if (info.retrievalAugmentorSupplierClassName() != null) {
                        if (RegisterAiService.BeanIfExistsRetrievalAugmentorSupplier.class.getName()
                                .equals(info.retrievalAugmentorSupplierClassName())) {
                            Instance<RetrievalAugmentor> instance = creationalContext
                                    .getInjectedReference(RETRIEVAL_AUGMENTOR_TYPE_LITERAL);
                            if (instance.isResolvable()) {
                                quarkusAiServices.retrievalAugmentor(instance.get());
                            }
                        } else {
                            try {
                                Supplier<RetrievalAugmentor> instance = (Supplier<RetrievalAugmentor>) creationalContext
                                        .getInjectedReference(loadClass(info.retrievalAugmentorSupplierClassName()));
                                quarkusAiServices.retrievalAugmentor(instance.get());
                            } catch (IllegalArgumentException e) {
                                // the provided Supplier is not a CDI bean, build it manually
                                Supplier<? extends RetrievalAugmentor> supplier = (Supplier<? extends RetrievalAugmentor>) loadClass(
                                        info.retrievalAugmentorSupplierClassName())
                                        .getConstructor().newInstance();
                                quarkusAiServices.retrievalAugmentor(supplier.get());
                            }
                        }
                    }

                    if (info.moderationModelSupplierClassName() != null && info.needsModerationModel()) {
                        if (RegisterAiService.BeanIfExistsModerationModelSupplier.class.getName()
                                .equals(info.moderationModelSupplierClassName())) {

                            if (NamedConfigUtil.isDefault(info.moderationModelName())) {
                                quarkusAiServices
                                        .moderationModel(creationalContext.getInjectedReference(ModerationModel.class));

                            } else {
                                quarkusAiServices.moderationModel(creationalContext.getInjectedReference(ModerationModel.class,
                                        ModelName.Literal.of(info.moderationModelName())));
                            }
                        } else {
                            Supplier<? extends ModerationModel> supplier = createSupplier(
                                    info.moderationModelSupplierClassName());
                            quarkusAiServices.moderationModel(supplier.get());
                        }
                    }

                    if (info.imageModelSupplierClassName() != null && info.needsImageModel()) {
                        if (RegisterAiService.BeanIfExistsImageModelSupplier.class.getName()
                                .equals(info.imageModelSupplierClassName())) {
                            if (NamedConfigUtil.isDefault(info.chatModelName())) {
                                quarkusAiServices
                                        .imageModel(creationalContext.getInjectedReference(ImageModel.class));

                            } else {
                                quarkusAiServices.imageModel(creationalContext.getInjectedReference(ImageModel.class,
                                        ModelName.Literal.of(info.chatModelName())));
                            }

                        } else {
                            Supplier<? extends ImageModel> supplier = createSupplier(info.imageModelSupplierClassName());
                            quarkusAiServices.imageModel(supplier.get());
                        }
                    }

                    if (info.chatMemorySeederClassName() != null) {
                        quarkusAiServices.chatMemorySeeder((ChatMemorySeeder) loadClass(
                                info.chatMemorySeederClassName())
                                .getConstructor().newInstance());
                    }

                    if (info.thinkingHandlerClassName() != null) {
                        quarkusAiServices.thinkingHandler((ThinkingHandler) loadClass(
                                info.thinkingHandlerClassName())
                                .getConstructor().newInstance());
                    }

                    if (info.systemMessageProviderClassName() != null) {
                        Object provider = loadClass(info.systemMessageProviderClassName())
                                .getConstructor().newInstance();
                        if (provider instanceof SystemMessageProviderWithContext withContext) {
                            quarkusAiServices.systemMessageProvider(withContext);
                        } else if (provider instanceof SystemMessageProvider memoryIdProvider) {
                            quarkusAiServices.systemMessageProvider(memoryIdProvider);
                        }
                    }

                    if (info.maxToolCallingRoundTrips() != null && info.maxToolCallingRoundTrips() > 0) {
                        quarkusAiServices.maxToolCallingRoundTrips(info.maxToolCallingRoundTrips());
                    }

                    if (info.maxToolCallsPerResponse() != null && info.maxToolCallsPerResponse() != 0) {
                        quarkusAiServices.maxToolCallsPerResponse(info.maxToolCallsPerResponse());
                    }

                    quarkusAiServices.allowContinuousForcedToolCalling(info.allowContinuousForcedToolCalling());

                    // a value set on the annotation wins, otherwise the global property applies
                    boolean executeToolsConcurrently = info.executeToolsConcurrently() != null
                            ? info.executeToolsConcurrently()
                            : AiServiceMethodImplementationSupport.isExecuteToolsConcurrentlyGloballyEnabled();
                    if (executeToolsConcurrently) {
                        quarkusAiServices.executeToolsConcurrently();
                    }

                    if (info.chatMemoryFlushStrategySupplierClassName() != null) {
                        Supplier<? extends ChatMemoryFlushStrategy> supplier = createSupplier(
                                info.chatMemoryFlushStrategySupplierClassName());
                        quarkusAiServices.chatMemoryFlushStrategy(supplier.get());
                    }

                    aiServiceContext.eventListenerRegistrar
                            .shouldThrowExceptionOnEventError(info.shouldThrowExceptionOnEventError());

                    quarkusAiServices.storeRetrievedContentInChatMemory(info.storeRetrievedContentInChatMemory());

                    // @Skills annotation support — store class-level names for per-method resolution in doImplement0()
                    if (info.skillNames() != null) {
                        aiServiceContext.classLevelSkillNames = info.skillNames();
                    }

                    aiServiceContext.applyConfiguredToolLimits();

                    AiServiceClassCreateInfo classCreateInfo = metadata.get(info.serviceClassName());
                    if (classCreateInfo != null) {
                        ToolApprovalSupport.validate(aiServiceContext, classCreateInfo.methodMap().values(),
                                info.requestScoped());
                    }

                    return aiServiceContext;
                } catch (ClassNotFoundException e) {
                    throw new IllegalStateException(e);
                } catch (InvocationTargetException | NoSuchMethodException | IllegalAccessException
                        | InstantiationException e) {
                    throw new RuntimeException(e);
                }
            }

            private static Class<?> loadClass(String info) throws ClassNotFoundException {
                return Thread.currentThread().getContextClassLoader()
                        .loadClass(info);
            }
        };
    }

    public void validateSkillNames(BeanContainer beanContainer, List<String> skillNames) {
        SkillsConfigurator configurator = beanContainer.beanInstance(SkillsConfigurator.class);
        if (configurator == null) {
            throw new IllegalStateException(
                    "@Skills annotation requires the quarkus-langchain4j-skills extension");
        }
        configurator.createToolProvider(skillNames);
    }

    @SuppressWarnings("unchecked")
    private static <T> Supplier<T> createSupplier(String className) throws InstantiationException, IllegalAccessException,
            InvocationTargetException, NoSuchMethodException, ClassNotFoundException {
        Class<?> clazz = Thread.currentThread().getContextClassLoader().loadClass(className);
        InstanceHandle<?> instance = Arc.container().instance(clazz);
        if (instance.isAvailable()) {
            return (Supplier<T>) instance.get();
        } else {
            return (Supplier<T>) clazz
                    .getConstructor().newInstance();
        }

    }

}
