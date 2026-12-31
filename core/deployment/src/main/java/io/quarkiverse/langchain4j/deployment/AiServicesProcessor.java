package io.quarkiverse.langchain4j.deployment;

import static dev.langchain4j.service.IllegalConfigurationException.illegalConfiguration;
import static io.quarkiverse.langchain4j.deployment.ExceptionUtil.illegalConfigurationForMethod;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.BEAN_IF_EXISTS_RETRIEVAL_AUGMENTOR_SUPPLIER;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.MEMORY_ID;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.NO_RETRIEVAL_AUGMENTOR_SUPPLIER;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.REGISTER_AI_SERVICES;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.SEED_MEMORY;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.TOOL_INPUT_GUARDRAIL;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.TOOL_INPUT_GUARDRAILS;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.TOOL_OUTPUT_GUARDRAIL;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.TOOL_OUTPUT_GUARDRAILS;
import static io.quarkiverse.langchain4j.deployment.LangChain4jDotNames.V;
import static io.quarkiverse.langchain4j.deployment.MethodParameterAsTemplateVariableAllowance.FORCE_ALLOW;
import static io.quarkiverse.langchain4j.deployment.MethodParameterAsTemplateVariableAllowance.IGNORE;
import static io.quarkiverse.langchain4j.deployment.MethodParameterAsTemplateVariableAllowance.OPTIONAL_DENY;
import static io.quarkiverse.langchain4j.deployment.ObjectSubstitutionUtil.registerJsonSchema;
import static io.quarkiverse.langchain4j.runtime.types.TypeUtil.isMultiOrFlowPublisher;
import static io.quarkus.arc.processor.DotNames.DISPOSES;
import static io.quarkus.arc.processor.DotNames.INJECT;
import static io.quarkus.arc.processor.DotNames.NAMED;
import static io.quarkus.arc.processor.DotNames.OBSERVES;
import static io.quarkus.arc.processor.DotNames.OBSERVES_ASYNC;
import static io.quarkus.arc.processor.DotNames.PRODUCES;
import static io.quarkus.arc.processor.DotNames.SINGLETON;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.inject.Vetoed;
import jakarta.enterprise.inject.spi.DeploymentException;
import jakarta.enterprise.util.AnnotationLiteral;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.interceptor.InterceptorBinding;

import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationTransformation;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.ClassType;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.MethodParameterInfo;
import org.jboss.jandex.ParameterizedType;
import org.jboss.jandex.Type;
import org.jboss.logging.Logger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.AnalyzerException;

import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.guardrail.OutputGuardrail;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.observability.api.event.AiServiceInvocationSummaryEvent;
import dev.langchain4j.service.IllegalConfigurationException;
import dev.langchain4j.service.Moderate;
import dev.langchain4j.service.memory.ChatMemoryAccess;
import dev.langchain4j.service.output.ServiceOutputParser;
import dev.langchain4j.service.tool.ToolArgumentsErrorHandler;
import dev.langchain4j.service.tool.ToolErrorContext;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import dev.langchain4j.spi.classloading.ClassInstanceFactory;
import dev.langchain4j.spi.classloading.ClassMetadataProviderFactory;
import dev.langchain4j.spi.guardrail.config.OutputGuardrailsConfigBuilderFactory;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.SharedMemory;
import io.quarkiverse.langchain4j.ToolBox;
import io.quarkiverse.langchain4j.deployment.DeclarativeAiServiceBuildItem.DeclarativeAiServiceInputGuardrails;
import io.quarkiverse.langchain4j.deployment.DeclarativeAiServiceBuildItem.DeclarativeAiServiceOutputGuardrails;
import io.quarkiverse.langchain4j.deployment.config.LangChain4jBuildConfig;
import io.quarkiverse.langchain4j.deployment.devui.ToolProviderInfo;
import io.quarkiverse.langchain4j.deployment.items.AiServicesMethodBuildItem;
import io.quarkiverse.langchain4j.deployment.items.MethodParameterAllowedAnnotationsBuildItem;
import io.quarkiverse.langchain4j.deployment.items.MethodParameterIgnoredAnnotationsBuildItem;
import io.quarkiverse.langchain4j.deployment.items.SelectedChatModelProviderBuildItem;
import io.quarkiverse.langchain4j.deployment.items.ToolMethodBuildItem;
import io.quarkiverse.langchain4j.deployment.items.ToolQualifierProvider;
import io.quarkiverse.langchain4j.guardrails.InputGuardrailsLiteral;
import io.quarkiverse.langchain4j.guardrails.OutputGuardrailAccumulator;
import io.quarkiverse.langchain4j.guardrails.OutputGuardrailsLiteral;
import io.quarkiverse.langchain4j.runtime.AiServicesRecorder;
import io.quarkiverse.langchain4j.runtime.NamedConfigUtil;
import io.quarkiverse.langchain4j.runtime.QuarkusServiceOutputParser;
import io.quarkiverse.langchain4j.runtime.RequestScopeStateDefaultMemoryIdProvider;
import io.quarkiverse.langchain4j.runtime.ResponseSchemaUtil;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceClassCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceMethodCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceMethodCreateInfo.ResponseSchemaInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceMethodImplementationSupport;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatMemoryRemovable;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatMemorySeeder;
import io.quarkiverse.langchain4j.runtime.aiservice.DeclarativeAiServiceCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.MetricsCountedWrapper;
import io.quarkiverse.langchain4j.runtime.aiservice.MetricsTimedWrapper;
import io.quarkiverse.langchain4j.runtime.aiservice.QuarkusAiServiceContext;
import io.quarkiverse.langchain4j.runtime.aiservice.SpanWrapper;
import io.quarkiverse.langchain4j.runtime.aiservice.ThinkingEmitted;
import io.quarkiverse.langchain4j.runtime.aiservice.ThinkingHandler;
import io.quarkiverse.langchain4j.runtime.config.GuardrailsConfig;
import io.quarkiverse.langchain4j.runtime.types.TypeSignatureParser;
import io.quarkiverse.langchain4j.runtime.types.TypeUtil;
import io.quarkiverse.langchain4j.spi.DefaultMemoryIdProvider;
import io.quarkiverse.langchain4j.spi.PromptTemplateFactoryContentFilterProvider;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ArcContainer;
import io.quarkus.arc.DefaultBean;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.AnnotationsTransformerBuildItem;
import io.quarkus.arc.deployment.BeanContainerBuildItem;
import io.quarkus.arc.deployment.CustomScopeAnnotationsBuildItem;
import io.quarkus.arc.deployment.GeneratedBeanBuildItem;
import io.quarkus.arc.deployment.GeneratedBeanGizmoAdaptor;
import io.quarkus.arc.deployment.SynthesisFinishedBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.deployment.SyntheticBeansRuntimeInitBuildItem;
import io.quarkus.arc.deployment.UnremovableBeanBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem;
import io.quarkus.arc.processor.BuiltinScope;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.GeneratedClassGizmoAdaptor;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.Consume;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.BytecodeTransformerBuildItem;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.GeneratedClassBuildItem;
import io.quarkus.deployment.builditem.HotDeploymentWatchedFileBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveHierarchyBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ServiceProviderBuildItem;
import io.quarkus.deployment.metrics.MetricsCapabilityBuildItem;
import io.quarkus.deployment.pkg.builditem.CurateOutcomeBuildItem;
import io.quarkus.deployment.recording.RecorderContext;
import io.quarkus.gizmo.BytecodeCreator;
import io.quarkus.gizmo.ClassCreator;
import io.quarkus.gizmo.ClassOutput;
import io.quarkus.gizmo.FieldDescriptor;
import io.quarkus.gizmo.Gizmo;
import io.quarkus.gizmo.MethodCreator;
import io.quarkus.gizmo.MethodDescriptor;
import io.quarkus.gizmo.ResultHandle;
import io.quarkus.qute.Expression;
import io.quarkus.runtime.metrics.MetricsFactory;
import io.smallrye.mutiny.Multi;
import tools.jackson.databind.PropertyNamingStrategies;

@SuppressWarnings("OptionalUsedAsFieldOrParameterType")
public class AiServicesProcessor {

    private static final Logger log = Logger.getLogger(AiServicesProcessor.class);

    public static final DotName TOOLBOX = DotName.createSimple(ToolBox.class);
    public static final DotName MICROMETER_TIMED = DotName.createSimple("io.micrometer.core.annotation.Timed");
    public static final DotName MICROMETER_COUNTED = DotName.createSimple("io.micrometer.core.annotation.Counted");
    private static final DotName INVOCATION_PARAMETERS = DotName.createSimple(InvocationParameters.class);
    private static final DotName AI_SERVICE_INVOCATION_SUMMARY_EVENT = DotName
            .createSimple(AiServiceInvocationSummaryEvent.class);
    private static final DotName CHAT_REQUEST_PARAMETERS = DotName.createSimple(ChatRequestParameters.class);
    private static final DotName TOOL_APPROVAL_RESPONSE = LangChain4jDotNames.TOOL_APPROVAL_RESPONSE;
    public static final String DEFAULT_DELIMITER = "\n";
    public static final Predicate<AnnotationInstance> IS_METHOD_PARAMETER_ANNOTATION = ai -> ai.target()
            .kind() == AnnotationTarget.Kind.METHOD_PARAMETER;
    private static final Function<AnnotationInstance, Integer> METHOD_PARAMETER_POSITION_FUNCTION = ai -> Integer
            .valueOf(ai.target()
                    .asMethodParameter().position());

    public static final MethodDescriptor OBJECT_CONSTRUCTOR = MethodDescriptor.ofConstructor(Object.class);
    private static final MethodDescriptor RECORDER_METHOD_CREATE_INFO = MethodDescriptor.ofMethod(AiServicesRecorder.class,
            "getAiServiceMethodCreateInfo", AiServiceMethodCreateInfo.class, String.class, String.class);
    private static final MethodDescriptor SUPPORT_IMPLEMENT = MethodDescriptor.ofMethod(
            AiServiceMethodImplementationSupport.class,
            "implement", Object.class, AiServiceMethodImplementationSupport.Input.class);
    private static final MethodDescriptor SUPPORT_INPUT_CONSTRUCTOR = MethodDescriptor.ofConstructor(
            AiServiceMethodImplementationSupport.Input.class, QuarkusAiServiceContext.class,
            AiServiceMethodCreateInfo.class, Object[].class, Object.class);

    // Kotlin coroutines support: referenced by name only, so that no Kotlin dependency is required to build the extension
    static final DotName KOTLIN_CONTINUATION = DotName.createSimple("kotlin.coroutines.Continuation");
    static final DotName KOTLIN_FLOW = DotName.createSimple("kotlinx.coroutines.flow.Flow");
    private static final String KOTLIN_FLOW_ADAPTER_CLASS = "kotlinx.coroutines.jdk9.ReactiveFlowKt";
    private static final String KOTLIN_FLOW_ADAPTER_ARTIFACT = "org.jetbrains.kotlinx:kotlinx-coroutines-jdk9";

    private static final MethodDescriptor QUARKUS_AI_SERVICES_CONTEXT_CLOSE = MethodDescriptor.ofMethod(
            QuarkusAiServiceContext.class, "close", void.class);

    private static final MethodDescriptor QUARKUS_AI_SERVICES_CONTEXT_REMOVE_CHAT_MEMORY_IDS = MethodDescriptor.ofMethod(
            QuarkusAiServiceContext.class, "removeChatMemoryIds", void.class, Object[].class);
    private static final MethodDescriptor QUARKUS_AI_SERVICES_CONTEXT_MANAGE_CHAT_MEMORY_IDS = MethodDescriptor.ofMethod(
            QuarkusAiServiceContext.class, "manageChatMemoryIds", void.class, Object[].class);
    private static final MethodDescriptor QUARKUS_AI_SERVICES_CONTEXT_EVICT_CHAT_MEMORY = MethodDescriptor.ofMethod(
            QuarkusAiServiceContext.class, "evictChatMemory", boolean.class, Object.class);
    private static final MethodDescriptor QUARKUS_AI_SERVICES_CONTEXT_GET_CHAT_MEMORY = MethodDescriptor.ofMethod(
            QuarkusAiServiceContext.class, "getChatMemory", ChatMemory.class, Object.class);
    private static final MethodDescriptor QUARKUS_AI_SERVICES_CONTEXT_CLEAR_CHAT_MEMORY = MethodDescriptor
            .ofMethod(
                    QuarkusAiServiceContext.class, "clearChatMemory", void.class);
    private static final MethodDescriptor QUARKUS_AI_SERVICES_CONTEXT_GET_ALL_CHAT_MEMORY_IDS = MethodDescriptor
            .ofMethod(
                    QuarkusAiServiceContext.class, "getAllChatMemoryIds", Collection.class);

    public static final MethodDescriptor CHAT_MEMORY_SEEDER_CONTEXT_METHOD_NAME = MethodDescriptor
            .ofMethod(ChatMemorySeeder.Context.class, "methodName", String.class);

    private static final DotName CHAT_MEMORY_ACCESS = DotName.createSimple(
            ChatMemoryAccess.class);

    private static final String METRICS_DEFAULT_NAME = "langchain4j.aiservices";

    private static final Class[] EMPTY_CLASS_ARRAY = new Class[0];
    private static final String[] EMPTY_STRING_ARRAY = new String[0];
    private static final ResultHandle[] EMPTY_RESULT_HANDLES_ARRAY = new ResultHandle[0];

    private static final ServiceOutputParser SERVICE_OUTPUT_PARSER = new QuarkusServiceOutputParser(); // TODO: this might need to be improved

    public static final String AGENTIC_PACKAGE_PREFIX = "dev.langchain4j.agentic.";

    /**
     * SmallRye Fault Tolerance annotations that are not interceptor bindings. The interceptor reads them from the
     * intercepted method, so they have to be copied onto the generated implementation.
     */
    private static final String SMALLRYE_FAULT_TOLERANCE_API = "io.smallrye.faulttolerance.api.";

    private static final Set<DotName> GUARDRAIL_ANNOTATIONS = Set.of(
            TOOL_INPUT_GUARDRAIL, TOOL_INPUT_GUARDRAILS, TOOL_OUTPUT_GUARDRAIL, TOOL_OUTPUT_GUARDRAILS);

    private static final Set<DotName> STRUCTURED_OUTPUT_WRAPPERS = Set.of(DotNames.MULTI, DotNames.UNI,
            DotNames.COMPLETION_STAGE, LangChain4jDotNames.RESULT);

    @BuildStep
    public void nativeSupport(CombinedIndexBuildItem indexBuildItem,
            List<AiServicesMethodBuildItem> aiServicesMethodBuildItems,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<ReflectiveHierarchyBuildItem> reflectiveHierarchyProducer,
            BuildProducer<ServiceProviderBuildItem> serviceProviderProducer) {
        IndexView index = indexBuildItem.getIndex();
        Collection<AnnotationInstance> instances = index.getAnnotations(LangChain4jDotNames.DESCRIPTION);
        Set<ClassInfo> classesUsingDescription = new HashSet<>();
        for (AnnotationInstance instance : instances) {
            if (instance.target().kind() != AnnotationTarget.Kind.FIELD) {
                continue;
            }
            classesUsingDescription.add(instance.target().asField().declaringClass());
        }
        if (!classesUsingDescription.isEmpty()) {
            reflectiveClassProducer.produce(ReflectiveClassBuildItem
                    .builder(classesUsingDescription.stream().map(i -> i.name().toString()).toArray(String[]::new)).fields(true)
                    .build());
        }
        Set<DotName> returnTypesToRegister = new HashSet<>();
        boolean hasKotlinFlow = false;
        for (AiServicesMethodBuildItem aiServicesMethodBuildItem : aiServicesMethodBuildItems) {
            MethodInfo methodInfo = aiServicesMethodBuildItem.getMethodInfo();
            registerStructuredOutputHierarchy(methodInfo, reflectiveHierarchyProducer);
            Type type = kotlinEffectiveReturnType(methodInfo);
            if (type.kind() == Type.Kind.PRIMITIVE) {
                continue;
            }
            DotName returnTypeName = type.name();
            if (isKotlinFlow(type)) {
                hasKotlinFlow = true;
                continue;
            }
            if (returnTypeName.toString().startsWith("java.") || returnTypeName.toString().startsWith("kotlin.")) {
                continue;
            }
            returnTypesToRegister.add(returnTypeName);
        }
        if (!returnTypesToRegister.isEmpty()) {
            reflectiveClassProducer.produce(ReflectiveClassBuildItem
                    .builder(returnTypesToRegister.stream().map(DotName::toString).toArray(String[]::new))
                    .constructors().fields().methods()
                    .build());
        }
        if (hasKotlinFlow) {
            if (!isClassPresent(KOTLIN_FLOW_ADAPTER_CLASS)) {
                throw new DeploymentException("AI service methods returning '" + KOTLIN_FLOW
                        + "' require the '" + KOTLIN_FLOW_ADAPTER_ARTIFACT
                        + "' dependency on the classpath, please add it to your project");
            }
        }

        serviceProviderProducer.produce(new ServiceProviderBuildItem(DefaultMemoryIdProvider.class.getName(),
                RequestScopeStateDefaultMemoryIdProvider.class.getName()));
        serviceProviderProducer.produce(ServiceProviderBuildItem.allProvidersFromClassPath(
                PromptTemplateFactoryContentFilterProvider.class.getName()));
        serviceProviderProducer.produce(ServiceProviderBuildItem.allProvidersFromClassPath(
                ClassMetadataProviderFactory.class.getName()));
        serviceProviderProducer.produce(ServiceProviderBuildItem.allProvidersFromClassPath(
                ClassInstanceFactory.class.getName()));
        serviceProviderProducer.produce(ServiceProviderBuildItem.allProvidersFromClassPath(
                OutputGuardrailsConfigBuilderFactory.class.getName()));

        // needed because various LLMs use these, so let's be proactive
        // there isn't one great place to put this, so this is probably as good as any
        reflectiveClassProducer.produce(
                ReflectiveClassBuildItem.builder(PropertyNamingStrategies.SnakeCaseStrategy.class).constructors().build());
        reflectiveClassProducer.produce(
                ReflectiveClassBuildItem.builder(PropertyNamingStrategies.LowerCamelCaseStrategy.class).constructors().build());
    }

    @BuildStep
    public void validateToolsPerAiService(BuildProducer<ValidationPhaseBuildItem.ValidationErrorBuildItem> validation,
            CombinedIndexBuildItem indexBuildItem, List<ClassBasedAiServiceBuildItem> classBasedAiServiceItems) {
        // Validate that from a given @RegisterAiServices class, the tool names are unique across all tools and tool boxes.
        IndexView index = indexBuildItem.getIndex();
        Set<DotName> agentClassBasedAiServices = classBasedNames(classBasedAiServiceItems);
        Collection<AnnotationInstance> instances = index.getAnnotations(LangChain4jDotNames.REGISTER_AI_SERVICES);
        for (AnnotationInstance instance : instances) {
            if (instance.target().kind() != AnnotationTarget.Kind.CLASS) {
                continue; // should never happen
            }
            ClassInfo declarativeAiServiceClassInfo = instance.target().asClass();
            List<ClassInfo> tools = new ArrayList<>();
            Set<String> visited = new HashSet<>();
            Set<String> toolNames = new HashSet<>();
            // Check @RegisterAiServices.tools + the tools declared on an AI service class
            List<ClassInfo> serviceTools = new ArrayList<>(tools(instance, index));
            if (isClassFormAiService(declarativeAiServiceClassInfo, agentClassBasedAiServices)
                    && declaresTools(declarativeAiServiceClassInfo, index)) {
                serviceTools.add(declarativeAiServiceClassInfo);
            }
            for (ClassInfo toolClass : serviceTools) {
                if (visited.contains(toolClass.name().toString())) {
                    continue;
                }
                tools.add(toolClass);
                visited.add(toolClass.name().toString());
                Set<String> currentToolNames = gatherToolNames(toolClass, index);
                for (String toolName : currentToolNames) {
                    if (toolNames.contains(toolName)) {
                        validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                                "Duplicate tool name '" + toolName + "' found in tools for ai services class '"
                                        + declarativeAiServiceClassInfo.name() + "'.")));
                    }
                    toolNames.add(toolName);
                }
            }
            // Check @RegisterAiServices.tools + service method @ToolBox
            for (MethodInfo serviceMethodInfo : declarativeAiServiceClassInfo.methods()) {
                if (serviceMethodInfo.hasAnnotation(TOOLBOX)) {
                    AnnotationInstance toolBoxInstance = serviceMethodInfo.declaredAnnotation(TOOLBOX);
                    if (toolBoxInstance == null) {
                        continue;
                    }
                    for (String methodToolClassName : gatherMethodToolClassNames(serviceMethodInfo)) {
                        if (visited.contains(methodToolClassName)) {
                            continue;
                        }
                        visited.add(methodToolClassName);
                        Set<String> currentToolNames = gatherToolNames(index.getClassByName(methodToolClassName), index);
                        for (String toolName : currentToolNames) {
                            if (toolNames.contains(toolName)) {
                                validation.produce(
                                        new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                                                "Duplicate tool name '" + toolName + "' found in tools for ai services method '"
                                                        + serviceMethodInfo.name() + "' of class '"
                                                        + declarativeAiServiceClassInfo.name() + "'.")));
                            }
                            toolNames.add(toolName);
                        }
                    }
                }

                checkGuardrailOnAiServiceMethod(serviceMethodInfo);
            }
        }
    }

    /**
     * The model's answer is parsed into the method's return type, and that reaches every type the result is made of:
     * those behind its fields and those behind its type arguments, as in a {@code List<Forecast>} or a record nested
     * in another. Registering the return type alone leaves them out, and a native image then fails to construct them
     * when the answer is parsed.
     */
    private static void registerStructuredOutputHierarchy(MethodInfo method,
            BuildProducer<ReflectiveHierarchyBuildItem> reflectiveHierarchyProducer) {
        Type type = method.returnType();
        // the answer may come wrapped in a type that hands it back later or adds metadata to it
        while (type.kind() == Type.Kind.PARAMETERIZED_TYPE && STRUCTURED_OUTPUT_WRAPPERS.contains(type.name())
                && type.asParameterizedType().arguments().size() == 1) {
            type = type.asParameterizedType().arguments().get(0);
        }
        if (type.kind() != Type.Kind.CLASS && type.kind() != Type.Kind.PARAMETERIZED_TYPE
                && type.kind() != Type.Kind.ARRAY) {
            return;
        }
        if (DotNames.STRING.equals(type.name()) || LangChain4jDotNames.TOKEN_STREAM.equals(type.name())) {
            return;
        }
        reflectiveHierarchyProducer.produce(ReflectiveHierarchyBuildItem.builder(type)
                .source(AiServicesProcessor.class.getSimpleName() + ": structured output of " + method.declaringClass().name()
                        + "#" + method.name())
                .build());
    }

    /**
     * Check that the given method does not have any tool guardrail annotations, and logs a warning if it does.
     */
    private static void checkGuardrailOnAiServiceMethod(MethodInfo agentAiMethod) {
        if (agentAiMethod.hasAnnotation(DotNames.TOOL)) {
            return;
        }

        List<DotName> dotNames = GUARDRAIL_ANNOTATIONS.stream()
                .filter(agentAiMethod::hasAnnotation)
                .toList();

        if (!dotNames.isEmpty()) {
            log.warnf(
                    "AI service method '%s#%s' is annotated with %s, but tool guardrail annotations apply only to @Tool methods. "
                            +
                            "Please remove the guardrail annotations or annotate the method with @Tool if it's meant to be a tool method.",
                    agentAiMethod.declaringClass().name(),
                    agentAiMethod.name(),
                    dotNames);
        }
    }

    private static Set<String> gatherToolNames(ClassInfo toolClass, IndexView index) {
        Set<String> toolNames = new HashSet<>();
        Set<String> seenMethodSignatures = new HashSet<>();
        ClassInfo current = toolClass;
        while (current != null && !DotNames.OBJECT.equals(current.name())) {
            collectToolNames(current, seenMethodSignatures, toolNames);
            for (DotName ifaceName : current.interfaceNames()) {
                ClassInfo iface = index.getClassByName(ifaceName);
                if (iface != null) {
                    collectToolNames(iface, seenMethodSignatures, toolNames);
                }
            }
            DotName superName = current.superName();
            current = superName != null ? index.getClassByName(superName) : null;
        }
        return toolNames;
    }

    private static void collectToolNames(ClassInfo classInfo, Set<String> seenMethodSignatures, Set<String> toolNames) {
        for (MethodInfo method : classInfo.methods()) {
            String sig = method.name() + method.parameterTypes();
            if (!seenMethodSignatures.add(sig)) {
                continue;
            }
            String toolName = ToolProcessor.resolveToolName(method);
            if (toolName == null) {
                continue;
            }
            toolNames.add(toolName);
        }
    }

    @BuildStep
    public void findDeclarativeServices(CombinedIndexBuildItem indexBuildItem,
            CustomScopeAnnotationsBuildItem customScopes,
            List<AnnotationsImpliesAiServiceBuildItem> annotationsImpliesAiServiceItems,
            List<ExcludeFromImpliedAiServiceBuildItem> excludedFromImpliedItems,
            List<ClassBasedAiServiceBuildItem> classBasedAiServiceItems,
            BuildProducer<RequestChatModelBeanBuildItem> requestChatModelBeanProducer,
            BuildProducer<RequestModerationModelBeanBuildItem> requestModerationModelBeanProducer,
            BuildProducer<RequestImageModelBeanBuildItem> requestImageModelBeanProducer,
            BuildProducer<DeclarativeAiServiceBuildItem> declarativeAiServiceProducer,
            BuildProducer<ToolProviderMetaBuildItem> toolProviderProducer,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<UnremovableBeanBuildItem> unremovableBeanProducer,
            BuildProducer<GeneratedBeanBuildItem> generatedBeanProducer,
            BuildProducer<GeneratedClassBuildItem> generatedClassProducer,
            BuildProducer<AnnotationsTransformerBuildItem> annotationsTransformerProducer,
            BuildProducer<BytecodeTransformerBuildItem> bytecodeTransformerProducer) {
        IndexView index = indexBuildItem.getIndex();
        Set<DotName> agentClassBasedAiServices = classBasedNames(classBasedAiServiceItems);
        Set<DotName> classFormAiServices = new HashSet<>();
        Set<DotName> transformedClasses = new HashSet<>();

        Set<String> chatModelNames = new HashSet<>();
        Set<String> moderationModelNames = new HashSet<>();
        Set<String> imageModelNames = new HashSet<>();
        List<ToolProviderInfo> toolProviderInfos = new ArrayList<>();
        ClassOutput generatedClassOutput = new GeneratedClassGizmoAdaptor(generatedClassProducer, true);

        Set<DotName> annotationsThatImplyAiService = annotationsImpliesAiServiceItems.stream().flatMap(
                bi -> bi.getAnnotationNames().stream())
                .collect(Collectors.toSet());

        Collection<AnnotationInstance> registerAiServicesInstances = new ArrayList<>(
                index.getAnnotations(REGISTER_AI_SERVICES));

        Set<DotName> excludedFromImplied = excludedFromImpliedItems.stream()
                .map(ExcludeFromImpliedAiServiceBuildItem::getClassName)
                .collect(Collectors.toSet());

        Set<AnnotationInstance> impliedRegisterAiServiceInstance = determinedImpliedRegisterAiService(
                annotationsThatImplyAiService, index, excludedFromImplied, agentClassBasedAiServices);
        Set<DotName> impliedRegisterAiServiceTarget = impliedRegisterAiServiceInstance.stream()
                .map(ai -> ai.target().asClass().name()).collect(Collectors.toSet());
        registerAiServicesInstances.addAll(impliedRegisterAiServiceInstance);
        Set<DotName> alreadyHandled = new HashSet<>();
        for (AnnotationInstance instance : registerAiServicesInstances) {
            if (instance.target().kind() != AnnotationTarget.Kind.CLASS) {
                continue; // should never happen
            }
            ClassInfo declarativeAiServiceClassInfo = instance.target().asClass();
            if (alreadyHandled.contains(declarativeAiServiceClassInfo.name())) {
                continue;
            }
            alreadyHandled.add(declarativeAiServiceClassInfo.name());

            if (isClassFormAiService(declarativeAiServiceClassInfo, agentClassBasedAiServices)) {
                // the class form of a plain AI service: the bean is the generated subclass implementing the native
                // methods, the class itself is vetoed from bean discovery and its native methods get a body
                validateClassFormAiService(declarativeAiServiceClassInfo, index);
                classFormAiServices.add(declarativeAiServiceClassInfo.name());
                for (ClassInfo type : classHierarchy(declarativeAiServiceClassInfo, index)) {
                    List<MethodInfo> nativeMethods = instanceNativeMethods(type);
                    if (!nativeMethods.isEmpty() && transformedClasses.add(type.name())) {
                        bytecodeTransformerProducer.produce(new BytecodeTransformerBuildItem(type.name().toString(),
                                new NativeAiServiceMethodEnhancer(declarativeAiServiceClassInfo.name().toString(),
                                        nativeMethods)));
                    }
                }
            }

            DotName chatLanguageModelSupplierClassDotName = getSupplierDotName(instance.value("chatLanguageModelSupplier"),
                    LangChain4jDotNames.BEAN_CHAT_MODEL_SUPPLIER,
                    supplierDotName -> validateSupplierAndRegister(
                            supplierDotName,
                            index,
                            reflectiveClassProducer,
                            unremovableBeanProducer));

            DotName streamingChatLanguageModelSupplierClassDotName = getSupplierDotName(
                    instance.value("streamingChatLanguageModelSupplier"),
                    LangChain4jDotNames.BEAN_STREAMING_CHAT_MODEL_SUPPLIER,
                    supplierDotName -> validateSupplierAndRegister(
                            supplierDotName,
                            index,
                            reflectiveClassProducer, unremovableBeanProducer));

            String chatModelName = chatModelName(instance, chatLanguageModelSupplierClassDotName,
                    streamingChatLanguageModelSupplierClassDotName, chatModelNames);

            boolean customRetrievalAugmentorSupplierClassIsABean = false;
            DotName retrievalAugmentorSupplierClassName = BEAN_IF_EXISTS_RETRIEVAL_AUGMENTOR_SUPPLIER;
            AnnotationValue retrievalAugmentorSupplierValue = instance.value("retrievalAugmentor");
            if (retrievalAugmentorSupplierValue != null && !BEAN_IF_EXISTS_RETRIEVAL_AUGMENTOR_SUPPLIER
                    .equals(retrievalAugmentorSupplierValue.asClass().name())) {
                if (NO_RETRIEVAL_AUGMENTOR_SUPPLIER.equals(retrievalAugmentorSupplierValue.asClass().name())) {
                    retrievalAugmentorSupplierClassName = null;
                } else {
                    retrievalAugmentorSupplierClassName = retrievalAugmentorSupplierValue.asClass().name();
                    if (customScopes.isScopeDeclaredOn(index.getClassByName(retrievalAugmentorSupplierClassName))) {
                        customRetrievalAugmentorSupplierClassIsABean = true;
                    } else {
                        // if the supplier is not a CDI bean, make sure can build an instance
                        validateSupplierAndRegister(retrievalAugmentorSupplierClassName, index,
                                reflectiveClassProducer, unremovableBeanProducer);
                    }
                }
            }

            DotName moderationModelSupplierClassName = LangChain4jDotNames.BEAN_IF_EXISTS_MODERATION_MODEL_SUPPLIER;
            AnnotationValue moderationModelSupplierValue = instance.value("moderationModelSupplier");
            if (moderationModelSupplierValue != null) {
                moderationModelSupplierClassName = moderationModelSupplierValue.asClass().name();
                validateSupplierAndRegister(moderationModelSupplierClassName, index, reflectiveClassProducer,
                        unremovableBeanProducer);
            }

            DotName toolProviderClassName = LangChain4jDotNames.BEAN_IF_EXISTS_TOOL_PROVIDER_SUPPLIER;
            AnnotationValue toolProviderValue = instance.value("toolProviderSupplier");
            if (toolProviderValue != null) {
                if (LangChain4jDotNames.NO_TOOL_PROVIDER_SUPPLIER.equals(toolProviderValue.asClass().name())) {
                    toolProviderClassName = null;
                } else {
                    toolProviderClassName = toolProviderValue.asClass().name();
                    validateSupplierAndRegister(toolProviderClassName, index, reflectiveClassProducer,
                            unremovableBeanProducer);
                    toolProviderInfos.add(new ToolProviderInfo(toolProviderClassName.toString(),
                            declarativeAiServiceClassInfo.simpleName()));
                }
            }

            DotName toolCallPolicyClassName = LangChain4jDotNames.BEAN_IF_EXISTS_TOOL_CALL_POLICY_SUPPLIER;
            AnnotationValue toolCallPolicyValue = instance.value("toolCallPolicySupplier");
            if (toolCallPolicyValue != null) {
                if (LangChain4jDotNames.NO_TOOL_CALL_POLICY_SUPPLIER.equals(toolCallPolicyValue.asClass().name())) {
                    toolCallPolicyClassName = null;
                } else {
                    toolCallPolicyClassName = toolCallPolicyValue.asClass().name();
                    validateSupplierAndRegister(toolCallPolicyClassName, index, reflectiveClassProducer,
                            unremovableBeanProducer);
                }
            }

            DotName toolCallApproverClassName = LangChain4jDotNames.BEAN_IF_EXISTS_TOOL_CALL_APPROVER_SUPPLIER;
            AnnotationValue toolCallApproverValue = instance.value("toolCallApproverSupplier");
            if (toolCallApproverValue != null) {
                if (LangChain4jDotNames.NO_TOOL_CALL_APPROVER_SUPPLIER.equals(toolCallApproverValue.asClass().name())) {
                    toolCallApproverClassName = null;
                } else {
                    toolCallApproverClassName = toolCallApproverValue.asClass().name();
                    validateSupplierAndRegister(toolCallApproverClassName, index, reflectiveClassProducer,
                            unremovableBeanProducer);
                }
            }

            DotName toolSearchStrategyClassName = LangChain4jDotNames.BEAN_IF_EXISTS_TOOL_SEARCH_STRATEGY_SUPPLIER;
            AnnotationValue toolSearchStrategyValue = instance.value("toolSearchStrategySupplier");
            if (toolSearchStrategyValue != null) {
                if (LangChain4jDotNames.NO_TOOL_SEARCH_STRATEGY_SUPPLIER.equals(toolSearchStrategyValue.asClass().name())) {
                    toolSearchStrategyClassName = null;
                } else {
                    toolSearchStrategyClassName = toolSearchStrategyValue.asClass().name();
                    validateSupplierAndRegister(toolSearchStrategyClassName, index, reflectiveClassProducer,
                            unremovableBeanProducer);
                }
            }

            // determine if the AiService returns an image
            for (MethodInfo method : declarativeAiServiceClassInfo.methods()) {
                Type returnType = method.returnType();
                if (isImageOrImageResultResult(returnType)) {
                    imageModelNames.add(chatModelName);
                }
            }

            // determine whether the method is annotated with @Moderate
            String moderationModelName = NamedConfigUtil.DEFAULT_NAME;
            for (MethodInfo method : declarativeAiServiceClassInfo.methods()) {
                if (method.hasAnnotation(LangChain4jDotNames.MODERATE)) {
                    if (moderationModelSupplierClassName.equals(LangChain4jDotNames.BEAN_IF_EXISTS_MODERATION_MODEL_SUPPLIER)) {
                        AnnotationValue modelNameValue = instance.value("modelName");
                        if (modelNameValue != null) {
                            String modelNameValueStr = modelNameValue.asString();
                            if ((modelNameValueStr != null) && !modelNameValueStr.isEmpty()) {
                                moderationModelName = modelNameValueStr;
                            }
                        }
                        moderationModelNames.add(moderationModelName);
                    }
                    break;
                }
            }

            String imageModelName = chatModelName; // TODO: should we have a separate setting for this?

            List<ClassInfo> tools = tools(instance, index);
            DotName chatMemoryProviderSupplierClassDotName = chatMemoryProviderSupplierClassDotName(reflectiveClassProducer,
                    unremovableBeanProducer, instance, index);
            if (!tools.isEmpty() && chatMemoryProviderSupplierClassDotName == null) {
                throw new IllegalArgumentException("Tool usage requires chat memory. Offending AiService is '"
                        + declarativeAiServiceClassInfo.name() + "'");
            }
            Integer maxToolCallingRoundTrips = 0;
            AnnotationValue newAnnoValue = instance.value("maxToolCallingRoundTrips");
            AnnotationValue legacyAnnoValue = instance.value("maxSequentialToolInvocations");

            if (newAnnoValue != null) {
                maxToolCallingRoundTrips = newAnnoValue.asInt();
            } else if (legacyAnnoValue != null) {
                // Fallback to deprecated property
                maxToolCallingRoundTrips = legacyAnnoValue.asInt();
            }

            Integer maxToolCallsPerResponse = instance.value("maxToolCallsPerResponse") != null
                    ? instance.value("maxToolCallsPerResponse").asInt()
                    : 0;
            if (maxToolCallsPerResponse < 0) {
                throw new IllegalArgumentException(
                        "maxToolCallsPerResponse must be 0 or greater, but was: " + maxToolCallsPerResponse);
            }

            boolean allowContinuousForcedToolCalling = instance.value("allowContinuousForcedToolCalling") != null
                    ? instance.value("allowContinuousForcedToolCalling").asBoolean()
                    : false;

            // null when not set, in which case the global property applies
            Boolean executeToolsConcurrently = instance.value("executeToolsConcurrently") != null
                    ? instance.value("executeToolsConcurrently").asBoolean()
                    : null;

            boolean shouldThrowExceptionOnEventError = instance.value("shouldThrowExceptionOnEventError") != null
                    ? instance.value("shouldThrowExceptionOnEventError").asBoolean()
                    : false;

            boolean storeRetrievedContentInChatMemory = instance.value("storeRetrievedContentInChatMemory") != null
                    ? instance.value("storeRetrievedContentInChatMemory").asBoolean()
                    : true;

            DotName systemMessageProviderClassDotName = null;
            AnnotationValue systemMessageProviderSupplierValue = instance.value("systemMessageProviderSupplier");
            if (systemMessageProviderSupplierValue != null) {
                DotName supplierDotName = systemMessageProviderSupplierValue.asClass().name();
                if (!LangChain4jDotNames.NO_SYSTEM_MESSAGE_PROVIDER_SUPPLIER.equals(supplierDotName)) {
                    systemMessageProviderClassDotName = supplierDotName;
                    validateSupplierAndRegister(systemMessageProviderClassDotName, index, reflectiveClassProducer,
                            unremovableBeanProducer);
                }
            }

            DotName chatMemoryFlushStrategySupplierClassDotName = null;
            AnnotationValue chatMemoryFlushStrategySupplierValue = instance.value("chatMemoryFlushStrategySupplier");
            if (chatMemoryFlushStrategySupplierValue != null) {
                DotName supplierDotName = chatMemoryFlushStrategySupplierValue.asClass().name();
                if (!LangChain4jDotNames.DEFAULT_CHAT_MEMORY_FLUSH_STRATEGY_SUPPLIER.equals(supplierDotName)) {
                    chatMemoryFlushStrategySupplierClassDotName = supplierDotName;
                    validateSupplierAndRegister(chatMemoryFlushStrategySupplierClassDotName, index,
                            reflectiveClassProducer, unremovableBeanProducer);
                }
            }

            // @Skills annotation support
            List<String> skillNames = null;
            AnnotationInstance skillsAnnotation = declarativeAiServiceClassInfo
                    .declaredAnnotation(LangChain4jDotNames.SKILLS);
            if (skillsAnnotation != null) {
                AnnotationValue skillsValue = skillsAnnotation.value();
                if (skillsValue != null && skillsValue.asStringArray().length > 0) {
                    skillNames = List.of(skillsValue.asStringArray());
                } else {
                    skillNames = List.of();
                }
            }
            boolean hasMethodLevelSkills = declarativeAiServiceClassInfo.methods().stream()
                    .anyMatch(m -> m.hasAnnotation(LangChain4jDotNames.SKILLS));

            declarativeAiServiceProducer.produce(new DeclarativeAiServiceBuildItem(
                    declarativeAiServiceClassInfo,
                    chatLanguageModelSupplierClassDotName,
                    streamingChatLanguageModelSupplierClassDotName,
                    tools,
                    chatMemoryProviderSupplierClassDotName,
                    retrievalAugmentorSupplierClassName,
                    customRetrievalAugmentorSupplierClassIsABean,
                    moderationModelSupplierClassName,
                    imageModelSupplierClassName(reflectiveClassProducer, unremovableBeanProducer, instance, index),
                    determineChatMemorySeeder(declarativeAiServiceClassInfo, generatedClassOutput),
                    determineThinkingHandler(declarativeAiServiceClassInfo, generatedClassOutput),
                    systemMessageProviderClassDotName,
                    cdiScope(customScopes, declarativeAiServiceClassInfo, BuiltinScope.REQUEST.getName()),
                    chatModelName,
                    moderationModelName,
                    imageModelName,
                    toolProviderClassName,
                    toolSearchStrategyClassName,
                    beanName(declarativeAiServiceClassInfo),
                    toolHallucinationStrategy(instance),
                    classInputGuardrails(declarativeAiServiceClassInfo, index),
                    classOutputGuardrails(declarativeAiServiceClassInfo, index),
                    toolArgumentsErrorHandlerDotName(declarativeAiServiceClassInfo, generatedBeanProducer),
                    toolExecutionErrorHandlerDotName(declarativeAiServiceClassInfo, generatedBeanProducer),
                    maxToolCallingRoundTrips,
                    maxToolCallsPerResponse,
                    allowContinuousForcedToolCalling,
                    executeToolsConcurrently,
                    // we need to make these @DefaultBean because there could be other CDI beans of the same type that need to take precedence
                    impliedRegisterAiServiceTarget.contains(declarativeAiServiceClassInfo.name()),
                    shouldThrowExceptionOnEventError,
                    storeRetrievedContentInChatMemory,
                    chatMemoryFlushStrategySupplierClassDotName,
                    skillNames,
                    hasMethodLevelSkills,
                    toolCallPolicyClassName,
                    toolCallApproverClassName));

        }
        toolProviderProducer.produce(new ToolProviderMetaBuildItem(toolProviderInfos));

        if (!classFormAiServices.isEmpty()) {
            annotationsTransformerProducer.produce(new AnnotationsTransformerBuildItem(AnnotationTransformation
                    .forClasses()
                    .whenClass(new Predicate<ClassInfo>() {
                        @Override
                        public boolean test(ClassInfo classInfo) {
                            return classFormAiServices.contains(classInfo.name());
                        }
                    })
                    .transform(new Consumer<AnnotationTransformation.TransformationContext>() {
                        @Override
                        public void accept(AnnotationTransformation.TransformationContext context) {
                            context.add(Vetoed.class);
                        }
                    })));
        }

        for (String chatModelName : chatModelNames) {
            requestChatModelBeanProducer.produce(new RequestChatModelBeanBuildItem(chatModelName));
        }

        for (String moderationModelName : moderationModelNames) {
            requestModerationModelBeanProducer.produce(new RequestModerationModelBeanBuildItem(moderationModelName));
        }

        for (String imageModelName : imageModelNames) {
            requestImageModelBeanProducer.produce(new RequestImageModelBeanBuildItem(imageModelName));
        }
    }

    private static Set<DotName> classBasedNames(List<ClassBasedAiServiceBuildItem> classBasedAiServiceItems) {
        return classBasedAiServiceItems.stream().map(ClassBasedAiServiceBuildItem::getClassName).collect(Collectors.toSet());
    }

    /**
     * Whether the given AI service type is a class in its class form: a class annotated with {@code @RegisterAiService}
     * that the agentic extension does not declare as a class-based agent. The agentic extension owns the bean of its
     * agents, while the bean of a class-form service is the generated subclass of the class.
     */
    private static boolean isClassFormAiService(ClassInfo serviceType, Set<DotName> agentClassBasedAiServices) {
        return !serviceType.isInterface() && !agentClassBasedAiServices.contains(serviceType.name());
    }

    /**
     * Validates the class form of an AI service: a concrete, non-final class with a non-private no-arg constructor,
     * which the generated subclass calls, declaring at least one {@code native} instance method, neither private,
     * static nor final, which the subclass implements. Producers, disposers and injected constructors are rejected: the
     * bean is the generated subclass, which does not inherit the former and calls the no-arg constructor only. Tools
     * declared on the class are allowed: the class is then a tool box of its own AI service methods, see
     * {@link #declaresTools(ClassInfo, IndexView)}.
     */
    private static void validateClassFormAiService(ClassInfo serviceClass, IndexView index) {
        String name = serviceClass.name().toString();
        List<AnnotationInstance> producers = serviceClass.annotations(PRODUCES);
        if (!producers.isEmpty()) {
            throw new IllegalConfigurationException(("Class '%s' annotated with @RegisterAiService declares the producer "
                    + "'%s', but the bean of an AI service class is its generated subclass, which does not inherit "
                    + "producers: declare the producer on another bean").formatted(name,
                            memberName(producers.get(0).target())));
        }
        List<AnnotationInstance> disposers = serviceClass.annotations(DISPOSES);
        if (!disposers.isEmpty()) {
            throw new IllegalConfigurationException(("Class '%s' annotated with @RegisterAiService declares the disposer "
                    + "'%s', but the bean of an AI service class is its generated subclass, which does not inherit "
                    + "disposers: declare the disposer on another bean").formatted(name,
                            memberName(disposers.get(0).target())));
        }
        if (Modifier.isAbstract(serviceClass.flags())) {
            throw new IllegalConfigurationException(("Class '%s' annotated with @RegisterAiService is abstract, so it "
                    + "cannot be a CDI bean: make it concrete and declare its AI service methods 'native', the extension "
                    + "implements them").formatted(name));
        }
        if (Modifier.isFinal(serviceClass.flags())) {
            throw new IllegalConfigurationException(("Class '%s' annotated with @RegisterAiService must not be final: "
                    + "the extension implements it with a generated subclass, which is the bean").formatted(name));
        }
        MethodInfo noArgConstructor = serviceClass.method("<init>");
        if (noArgConstructor == null || Modifier.isPrivate(noArgConstructor.flags())) {
            throw new IllegalConfigurationException(("Class '%s' annotated with @RegisterAiService must declare a "
                    + "non-private no-arg constructor: the generated subclass implementing it calls it").formatted(name));
        }
        for (MethodInfo constructor : serviceClass.constructors()) {
            if (constructor.hasDeclaredAnnotation(INJECT)) {
                throw new IllegalConfigurationException(("Class '%s' annotated with @RegisterAiService declares a "
                        + "constructor annotated with @Inject, but the generated subclass implementing it calls the "
                        + "no-arg constructor only: inject fields instead").formatted(name));
            }
        }
        List<MethodInfo> nativeMethods = new ArrayList<>();
        for (ClassInfo type : classHierarchy(serviceClass, index)) {
            for (MethodInfo method : type.methods()) {
                if (Modifier.isNative(method.flags())) {
                    nativeMethods.add(method);
                }
            }
        }
        if (nativeMethods.isEmpty()) {
            throw new IllegalConfigurationException(("Class '%s' annotated with @RegisterAiService declares no 'native' "
                    + "method: declare its AI service methods 'native', the extension implements them").formatted(name));
        }
        for (MethodInfo method : nativeMethods) {
            short flags = method.flags();
            if (Modifier.isPrivate(flags) || Modifier.isStatic(flags) || Modifier.isFinal(flags)) {
                throw new IllegalConfigurationException(("The native method '%s' of class '%s' annotated with "
                        + "@RegisterAiService must be neither private, static nor final: it is implemented by the "
                        + "generated subclass of the class").formatted(method.name(), name));
            }
        }
    }

    private static String memberName(AnnotationTarget target) {
        return switch (target.kind()) {
            case FIELD -> target.asField().name();
            case METHOD -> target.asMethod().name();
            case METHOD_PARAMETER -> target.asMethodParameter().method().name();
            default -> target.toString();
        };
    }

    /**
     * The given class and its superclasses, as far as they are in the index, the class first.
     */
    private static List<ClassInfo> classHierarchy(ClassInfo classInfo, IndexView index) {
        List<ClassInfo> hierarchy = new ArrayList<>();
        ClassInfo current = classInfo;
        while (current != null) {
            hierarchy.add(current);
            DotName superName = current.superName();
            current = superName == null || DotNames.OBJECT.equals(superName) ? null : index.getClassByName(superName);
        }
        return hierarchy;
    }

    /**
     * Whether the class or one of its superclasses declares a method annotated with {@code @Tool}. The tools of an AI
     * service class are added to the tools of each of its AI service methods, and run on the bean of the service, the
     * generated subclass of the class.
     */
    private static boolean declaresTools(ClassInfo classInfo, IndexView index) {
        for (ClassInfo type : classHierarchy(classInfo, index)) {
            for (AnnotationInstance tool : type.annotations(DotNames.TOOL)) {
                if (tool.target().kind() == AnnotationTarget.Kind.METHOD) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<MethodInfo> instanceNativeMethods(ClassInfo type) {
        List<MethodInfo> methods = new ArrayList<>();
        for (MethodInfo method : type.methods()) {
            if (Modifier.isNative(method.flags()) && !Modifier.isStatic(method.flags())) {
                methods.add(method);
            }
        }
        return methods;
    }

    private static Set<AnnotationInstance> determinedImpliedRegisterAiService(Set<DotName> annotationsThatImplyAiService,
            IndexView index, Set<DotName> excludedClasses, Set<DotName> classBasedAiServices) {
        Set<AnnotationInstance> impliedDefaultRegisterAiService = new HashSet<>();
        for (DotName ann : annotationsThatImplyAiService) {
            index.getAnnotations(ann).forEach(instance -> {
                ClassInfo ci;
                switch (instance.target().kind()) {
                    case METHOD -> {
                        ci = instance.target().asMethod().declaringClass();
                    }
                    case CLASS -> {
                        ci = instance.target().asClass();
                    }
                    case FIELD -> {
                        ci = instance.target().asField().declaringClass();
                    }
                    case METHOD_PARAMETER -> {
                        ci = instance.target().asMethodParameter().method().declaringClass();
                    }
                    default -> {
                        ci = null;
                    }
                }
                if (ci == null) {
                    return;
                }
                if (!ci.isInterface() && !classBasedAiServices.contains(ci.name())) {
                    return;
                }
                if (excludedClasses.contains(ci.name())) {
                    return;
                }
                if (ci.name().toString().startsWith(AGENTIC_PACKAGE_PREFIX)) {
                    // Agentic interfaces and annotations are checked in the agentic module
                    return;
                }
                impliedDefaultRegisterAiService.add(AnnotationInstance.builder(REGISTER_AI_SERVICES).buildWithTarget(ci));
            });
        }
        return impliedDefaultRegisterAiService;
    }

    private static String chatModelName(AnnotationInstance instance, DotName chatLanguageModelSupplierClassDotName,
            DotName streamingChatLanguageModelSupplierClassDotName, Set<String> chatModelNames) {
        String chatModelName = NamedConfigUtil.DEFAULT_NAME;
        if (chatLanguageModelSupplierClassDotName == null && streamingChatLanguageModelSupplierClassDotName == null) {
            AnnotationValue modelNameValue = instance.value("modelName");
            if (modelNameValue != null) {
                String modelNameValueStr = modelNameValue.asString();
                if ((modelNameValueStr != null) && !modelNameValueStr.isEmpty()) {
                    chatModelName = modelNameValueStr;
                }
            }
            chatModelNames.add(chatModelName);
        }
        return chatModelName;
    }

    private static Optional<String> beanName(ClassInfo declarativeAiServiceClassInfo) {
        AnnotationInstance namedAnno = declarativeAiServiceClassInfo.annotation(NAMED);
        Optional<String> beanName = Optional.empty();
        if (namedAnno != null) {
            beanName = Optional.ofNullable(namedAnno.value().asString());
        }
        return beanName;
    }

    /**
     * The CDI scope declared on the given class, a built-in or a custom one, or the given default.
     */
    public static DotName cdiScope(CustomScopeAnnotationsBuildItem customScopes, ClassInfo declarativeAiServiceClassInfo,
            DotName defaultScope) {
        BuiltinScope builtinScope = BuiltinScope.from(declarativeAiServiceClassInfo);
        if (builtinScope != null) {
            return builtinScope.getName();
        }
        DotName cdiScope = defaultScope;
        Optional<AnnotationInstance> scopeAnnotation = customScopes.getScope(declarativeAiServiceClassInfo.annotations());
        if (scopeAnnotation.isPresent()) {
            cdiScope = scopeAnnotation.get().name();
        }
        return cdiScope;
    }

    private DotName imageModelSupplierClassName(BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<UnremovableBeanBuildItem> unremovableBeanProducer,
            AnnotationInstance instance, IndexView index) {
        DotName imageModelSupplierClassName = LangChain4jDotNames.BEAN_IF_EXISTS_IMAGE_MODEL_SUPPLIER;
        AnnotationValue imageModelSupplierValue = instance.value("imageModelSupplier");
        if (imageModelSupplierValue != null) {
            imageModelSupplierClassName = imageModelSupplierValue.asClass().name();
            validateSupplierAndRegister(imageModelSupplierClassName, index, reflectiveClassProducer,
                    unremovableBeanProducer);
        }
        return imageModelSupplierClassName;
    }

    private DotName chatMemoryProviderSupplierClassDotName(BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<UnremovableBeanBuildItem> unremovableBeanProducer,
            AnnotationInstance instance, IndexView index) {
        // the default value depends on whether tools exists or not - if they do, then we require a ChatMemoryProvider bean
        DotName chatMemoryProviderSupplierClassDotName = LangChain4jDotNames.BEAN_CHAT_MEMORY_PROVIDER_SUPPLIER;
        AnnotationValue chatMemoryProviderSupplierValue = instance.value("chatMemoryProviderSupplier");
        if (chatMemoryProviderSupplierValue != null) {
            chatMemoryProviderSupplierClassDotName = chatMemoryProviderSupplierValue.asClass().name();
            if (chatMemoryProviderSupplierClassDotName.equals(
                    LangChain4jDotNames.NO_CHAT_MEMORY_PROVIDER_SUPPLIER)) {
                chatMemoryProviderSupplierClassDotName = null;
            } else if (!chatMemoryProviderSupplierClassDotName
                    .equals(LangChain4jDotNames.BEAN_CHAT_MEMORY_PROVIDER_SUPPLIER)) {
                validateSupplierAndRegister(chatMemoryProviderSupplierClassDotName, index,
                        reflectiveClassProducer, unremovableBeanProducer);
            }
        }
        return chatMemoryProviderSupplierClassDotName;
    }

    private static DeclarativeAiServiceInputGuardrails classInputGuardrails(ClassInfo aiServiceClassInfo, IndexView index) {
        var inputGuardrailsAnnotation = Optional
                .ofNullable(aiServiceClassInfo.annotation(LangChain4jDotNames.INPUT_GUARDRAILS));
        return new DeclarativeAiServiceInputGuardrails(classGuardrails(inputGuardrailsAnnotation, index));
    }

    private static DeclarativeAiServiceOutputGuardrails classOutputGuardrails(ClassInfo aiServiceClassInfo, IndexView index) {
        var outputGuardrailsAnnotation = Optional
                .ofNullable(aiServiceClassInfo.annotation(LangChain4jDotNames.OUTPUT_GUARDRAILS));
        var maxRetries = outputGuardrailsAnnotation
                .map(a -> a.value("maxRetries"))
                .map(AnnotationValue::asInt)
                .orElse(GuardrailsConfig.MAX_RETRIES_DEFAULT);

        return new DeclarativeAiServiceOutputGuardrails(classGuardrails(outputGuardrailsAnnotation, index), maxRetries);
    }

    private static List<ClassInfo> classGuardrails(Optional<AnnotationInstance> annotation, IndexView index) {
        return gatherGuardrailsStream(annotation)
                .map(Type::name)
                .map(index::getClassByName)
                .toList();
    }

    private static InputGuardrailsLiteral classInputGuardrails(DeclarativeAiServiceBuildItem declarativeAiServiceBuildItem) {
        return new InputGuardrailsLiteral(declarativeAiServiceBuildItem.getInputGuardrails().asClassNames());
    }

    private static OutputGuardrailsLiteral classOutputGuardrails(DeclarativeAiServiceBuildItem declarativeAiServiceBuildItem) {
        return new OutputGuardrailsLiteral(
                declarativeAiServiceBuildItem.getOutputGuardrails().asClassNames(),
                declarativeAiServiceBuildItem.getOutputGuardrails().maxRetries());
    }

    private DotName toolArgumentsErrorHandlerDotName(ClassInfo aiServiceClassInfo,
            BuildProducer<GeneratedBeanBuildItem> generatedBean) {
        return toolErrorHandlerDotName(aiServiceClassInfo, LangChain4jDotNames.HANDLE_TOOL_ARGUMENT_ERROR, generatedBean,
                ToolArgumentsErrorHandler.class);
    }

    private DotName toolExecutionErrorHandlerDotName(ClassInfo aiServiceClassInfo,
            BuildProducer<GeneratedBeanBuildItem> generatedBean) {
        return toolErrorHandlerDotName(aiServiceClassInfo, LangChain4jDotNames.HANDLE_TOOL_EXECUTION_ERROR, generatedBean,
                ToolExecutionErrorHandler.class);
    }

    private DotName toolErrorHandlerDotName(ClassInfo aiServiceClassInfo, DotName annotationName,
            BuildProducer<GeneratedBeanBuildItem> generatedBean,
            Class<?> interfaceType) {
        List<AnnotationInstance> instances = aiServiceClassInfo.annotations(annotationName);
        if (instances.isEmpty()) {
            return null;
        }
        if (instances.size() > 1) {
            throw new IllegalConfigurationException(
                    "`@%s` can be used only once in an AI Service. Offending class is '%s'".formatted(annotationName,
                            aiServiceClassInfo.name()));
        }
        AnnotationTarget target = instances.get(0).target();
        if (target.kind() != AnnotationTarget.Kind.METHOD) {
            throw new IllegalConfigurationException(
                    "`@%s` can be used only methods. Offending class is '%s'".formatted(annotationName,
                            aiServiceClassInfo.name()));
        }
        MethodInfo targetMethod = target.asMethod();
        if (!Modifier.isStatic(targetMethod.flags())) {
            throw new IllegalConfigurationException(
                    "`@%s` can be used only on static methods. Offending class is '%s'".formatted(annotationName,
                            aiServiceClassInfo.name()));
        }
        DotName returnType = targetMethod.returnType().name();
        if ((!returnType.equals(DotNames.STRING)) && !returnType.equals(LangChain4jDotNames.TOOL_ERROR_HANDLER_RESULT)) {
            throw new IllegalConfigurationException(
                    "`@%s` can be used only on static methods that return '%s' or '%s'. Offending class is '%s'"
                            .formatted(annotationName,
                                    DotNames.STRING, LangChain4jDotNames.TOOL_ERROR_HANDLER_RESULT, aiServiceClassInfo.name()));
        }

        ClassOutput output = new GeneratedBeanGizmoAdaptor(generatedBean);
        String generatedClassName = aiServiceClassInfo.name().toString() + "$" + annotationName.withoutPackagePrefix();
        ClassCreator.Builder classCreatorBuilder = ClassCreator.builder()
                .classOutput(output)
                .interfaces(interfaceType)
                .className(generatedClassName);
        try (ClassCreator classCreator = classCreatorBuilder.build()) {
            classCreator.addAnnotation(Singleton.class);

            MethodCreator handleMethod = classCreator.getMethodCreator(MethodDescriptor.ofMethod(generatedClassName, "handle",
                    ToolErrorHandlerResult.class, Throwable.class, ToolErrorContext.class));

            List<ResultHandle> paramHandles = new ArrayList<>();
            for (MethodParameterInfo parameter : targetMethod.parameters()) {
                DotName paramTypeDotName = parameter.type().name();
                if (paramTypeDotName.equals(DotNames.THROWABLE) || paramTypeDotName.equals(DotNames.EXCEPTION)) {
                    paramHandles.add(handleMethod.getMethodParam(0));
                } else if (paramTypeDotName.equals(LangChain4jDotNames.TOOL_ERROR_CONTEXT)) {
                    paramHandles.add(handleMethod.getMethodParam(1));
                } else {
                    throw new IllegalConfigurationException(
                            "`@%s` can be used only on static methods that use the parameters of type '%s' or '%s'. Offending class is '%s'"
                                    .formatted(annotationName,
                                            DotNames.THROWABLE, LangChain4jDotNames.TOOL_ERROR_CONTEXT,
                                            aiServiceClassInfo.name()));
                }
            }

            ResultHandle result = invokeStatic(handleMethod, targetMethod, MethodDescriptor.of(targetMethod),
                    paramHandles.toArray(new ResultHandle[0]));
            if (returnType.equals(LangChain4jDotNames.TOOL_ERROR_HANDLER_RESULT)) {
                handleMethod.returnValue(result);
            } else if (returnType.equals(DotNames.STRING)) {
                ResultHandle toolErrorHandlerResultResult = handleMethod.invokeStaticMethod(
                        MethodDescriptor.ofMethod(ToolErrorHandlerResult.class, "text", ToolErrorHandlerResult.class,
                                String.class),
                        result);
                handleMethod.returnValue(toolErrorHandlerResultResult);
            } else {
                throw new IllegalStateException("Unhandled result type: " + returnType);
            }

        }

        return DotName.createSimple(generatedClassName);
    }

    private static List<ClassInfo> tools(AnnotationInstance instance, IndexView index) {
        AnnotationValue toolsInstance = instance.value("tools");
        if (toolsInstance != null) {
            return Arrays.stream(toolsInstance.asClassArray()).map(t -> {
                var ci = index.getClassByName(t.name());
                if (ci == null) {
                    throw new IllegalArgumentException("Cannot find class " + t.name()
                            + " in index. Please make sure it's a valid CDI bean known to Quarkus");
                }
                return ci;
            }).toList();
        }
        return Collections.emptyList();
    }

    private static DotName toolHallucinationStrategy(AnnotationInstance instance) {
        AnnotationValue toolHallucinationStrategyInstance = instance.value("toolHallucinationStrategy");
        if (toolHallucinationStrategyInstance != null) {
            return toolHallucinationStrategyInstance.asClass().name();
        }
        return null;
    }

    private DotName getSupplierDotName(
            AnnotationValue instanceAnnotation,
            DotName supplierDotName,
            Consumer<DotName> validator) {
        DotName dotName = null;
        if (instanceAnnotation != null) {
            dotName = instanceAnnotation.asClass().name();
            if (dotName.equals(supplierDotName)) {
                // this is the case where the default was set, so we just ignore it
                dotName = null;
            } else {
                validator.accept(dotName);
            }
        }
        return dotName;
    }

    private void validateSupplierAndRegister(DotName supplierDotName, IndexView index,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<UnremovableBeanBuildItem> unremovableBeanProducer) {
        ClassInfo classInfo = index.getClassByName(supplierDotName);
        if (classInfo == null) {
            log.warn("'" + supplierDotName.toString() + "' cannot be indexed"); // TODO: maybe this should be an error
            return;
        }

        reflectiveClassProducer
                .produce(ReflectiveClassBuildItem.builder(supplierDotName.toString()).constructors(true).build());
        unremovableBeanProducer.produce(UnremovableBeanBuildItem.beanTypes(supplierDotName));
    }

    private boolean isImageOrImageResultResult(Type returnType) {
        if (returnType.name().equals(LangChain4jDotNames.IMAGE)) {
            return true;
        } else if (returnType.kind() == Type.Kind.PARAMETERIZED_TYPE) {
            ParameterizedType parameterizedType = returnType.asParameterizedType();
            if (LangChain4jDotNames.RESULT.equals(parameterizedType.name())
                    && (parameterizedType.arguments().size() == 1)) {
                if (parameterizedType.arguments().get(0).name().equals(LangChain4jDotNames.IMAGE)) {
                    return true;
                }
            }
        }
        return false;
    }

    @BuildStep
    public void toolQualifiers(BuildProducer<ToolQualifierProvider.BuildItem> producer) {
        producer.produce(new ToolQualifierProvider.BuildItem(new ToolQualifierProvider() {
            @Override
            public boolean supports(ClassInfo classInfo) {
                return classInfo.hasAnnotation(DotNames.REGISTER_REST_CLIENT);
            }

            @Override
            public AnnotationLiteral<?> qualifier(ClassInfo classInfo) {
                return new RestClient.RestClientLiteral();
            }
        }));
    }

    /**
     * Determines whether the application contains an observer for {@link AiServiceInvocationSummaryEvent}.
     * <p>
     * {@code @Observes} and {@code @ObservesAsync} can only target a method parameter, so the observed type is the
     * type of the annotated parameter.
     */
    private static boolean hasInvocationSummaryObserver(IndexView index) {
        for (DotName observesAnnotation : List.of(OBSERVES, OBSERVES_ASYNC)) {
            for (AnnotationInstance instance : index.getAnnotations(observesAnnotation)) {
                if (instance.target().kind() != AnnotationTarget.Kind.METHOD_PARAMETER) {
                    continue;
                }
                MethodParameterInfo parameter = instance.target().asMethodParameter();
                Type observedType = parameter.method().parameterType(parameter.position());
                if (AI_SERVICE_INVOCATION_SUMMARY_EVENT.equals(observedType.name())) {
                    return true;
                }
            }
        }
        return false;
    }

    @BuildStep
    @Record(ExecutionTime.STATIC_INIT)
    public void handleDeclarativeServices(AiServicesRecorder recorder,
            List<DeclarativeAiServiceBuildItem> declarativeAiServiceItems,
            List<SelectedChatModelProviderBuildItem> selectedChatModelProvider,
            List<ToolQualifierProvider.BuildItem> toolQualifierProviderItems,
            CombinedIndexBuildItem combinedIndex,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeanProducer,
            BuildProducer<UnremovableBeanBuildItem> unremovableProducer) {

        // An AiServiceInvocationSummaryEvent listener makes the registrar retain every event of every invocation,
        // so it is only worth registering when the application actually observes the event.
        boolean registerInvocationSummaryListener = hasInvocationSummaryObserver(combinedIndex.getIndex());

        boolean needsChatModelBean = false;
        boolean needsStreamingChatModelBean = false;
        boolean needsChatMemoryProviderBean = false;
        boolean needsRetrieverBean = false;
        boolean needsRetrievalAugmentorBean = false;
        boolean needsModerationModelBean = false;
        boolean needsImageModelBean = false;
        boolean needsToolProviderBean = false;
        boolean needsToolSearchStrategyBean = false;
        boolean needsToolCallPolicyBean = false;
        Set<DotName> allToolCallPolicySuppliers = new HashSet<>();
        boolean needsToolCallApproverBean = false;
        Set<DotName> allToolCallApproverSuppliers = new HashSet<>();
        Set<DotName> allToolNames = new HashSet<>();
        Set<DotName> allToolProviders = new HashSet<>();
        Set<DotName> allToolSearchStrategies = new HashSet<>();
        Set<DotName> allToolHallucinationStrategies = new HashSet<>();

        for (DeclarativeAiServiceBuildItem bi : declarativeAiServiceItems) {
            ClassInfo declarativeAiServiceClassInfo = bi.getServiceClassInfo();
            String serviceClassName = declarativeAiServiceClassInfo.name().toString();
            Integer maxToolCallingRoundTrips = bi.getMaxToolCallingRoundTrips();
            boolean allowContinuousForcedToolCalling = bi.isAllowContinuousForcedToolCalling();

            String chatLanguageModelSupplierClassName = (bi.getChatLanguageModelSupplierClassDotName() != null
                    ? bi.getChatLanguageModelSupplierClassDotName().toString()
                    : null);

            String streamingChatLanguageModelSupplierClassName = (bi.getStreamingChatLanguageModelSupplierClassDotName() != null
                    ? bi.getStreamingChatLanguageModelSupplierClassDotName().toString()
                    : null);

            List<ToolQualifierProvider> toolQualifierProviders = toolQualifierProviderItems.stream().map(
                    ToolQualifierProvider.BuildItem::getProvider).toList();
            Map<String, AnnotationLiteral<?>> toolToQualifierMap = new HashMap<>();
            for (ClassInfo ci : bi.getToolClassInfos()) {
                AnnotationLiteral<?> qualifier = null;
                for (ToolQualifierProvider provider : toolQualifierProviders) {
                    if (provider.supports(ci)) {
                        qualifier = provider.qualifier(ci);
                        break;
                    }
                }
                toolToQualifierMap.put(ci.name().toString(), qualifier);
            }

            String toolProviderSupplierClassName = (bi.getToolProviderClassDotName() != null
                    ? bi.getToolProviderClassDotName().toString()
                    : null);

            String toolCallPolicySupplierClassName = (bi.getToolCallPolicyClassDotName() != null
                    ? bi.getToolCallPolicyClassDotName().toString()
                    : null);

            String toolCallApproverSupplierClassName = (bi.getToolCallApproverClassDotName() != null
                    ? bi.getToolCallApproverClassDotName().toString()
                    : null);

            String toolSearchStrategySupplierClassName = (bi.getToolSearchStrategyClassDotName() != null
                    ? bi.getToolSearchStrategyClassDotName().toString()
                    : null);

            String toolHallucinationStrategyClassName = null;
            if (bi.getToolHallucinationStrategyClassDotName() != null) {
                toolHallucinationStrategyClassName = bi.getToolHallucinationStrategyClassDotName().toString();
                allToolHallucinationStrategies.add(bi.getToolHallucinationStrategyClassDotName());
            }

            String toolArgumentsErrorHandlerDotName = (bi.getToolArgumentsErrorHandlerDotName() != null
                    ? bi.getToolArgumentsErrorHandlerDotName().toString()
                    : null);

            String toolExecutionErrorHandlerDotName = (bi.getToolExecutionErrorHandlerDotName() != null
                    ? bi.getToolExecutionErrorHandlerDotName().toString()
                    : null);

            String chatMemoryProviderSupplierClassName = bi.getChatMemoryProviderSupplierClassDotName() != null
                    ? bi.getChatMemoryProviderSupplierClassDotName().toString()
                    : null;

            String retrievalAugmentorSupplierClassName = bi.getRetrievalAugmentorSupplierClassDotName() != null
                    ? bi.getRetrievalAugmentorSupplierClassDotName().toString()
                    : null;

            String moderationModelSupplierClassName = (bi.getModerationModelSupplierDotName() != null
                    ? bi.getModerationModelSupplierDotName().toString()
                    : null);

            String imageModelSupplierClassName = (bi.getImageModelSupplierDotName() != null
                    ? bi.getImageModelSupplierDotName().toString()
                    : null);

            String chatMemorySeederClassName = (bi.getChatMemorySeederClassDotName() != null
                    ? bi.getChatMemorySeederClassDotName().toString()
                    : null);

            String thinkingHandlerClassName = (bi.getThinkingHandlerClassDotName() != null
                    ? bi.getThinkingHandlerClassDotName().toString()
                    : null);

            String systemMessageProviderClassName = (bi.getSystemMessageProviderClassDotName() != null
                    ? bi.getSystemMessageProviderClassDotName().toString()
                    : null);
            String defaultMemoryIdProviderClassName = (bi.getDefaultMemoryIdProviderClassDotName() != null
                    ? bi.getDefaultMemoryIdProviderClassDotName().toString()
                    : null);

            String chatMemoryFlushStrategySupplierClassName = (bi.getChatMemoryFlushStrategySupplierClassDotName() != null
                    ? bi.getChatMemoryFlushStrategySupplierClassDotName().toString()
                    : null);

            // determine whether the method returns Multi<String>
            boolean injectStreamingChatModelBean = false;
            // currently in one class either streaming or blocking model are supported, but not both
            // if we want to support it, the injectStreamingChatModelBean needs to be recorded per injection point
            for (MethodInfo method : declarativeAiServiceClassInfo.methods()) {
                Type effectiveReturnType = kotlinEffectiveReturnType(method);
                if (LangChain4jDotNames.TOKEN_STREAM.equals(effectiveReturnType.name())) {
                    injectStreamingChatModelBean = true;
                    continue;
                }

                boolean kotlinFlow = KOTLIN_FLOW.equals(effectiveReturnType.name());
                if (!DotNames.MULTI.equals(effectiveReturnType.name())
                        && !DotNames.FLOW_PUBLISHER.equals(effectiveReturnType.name()) && !kotlinFlow) {
                    continue;
                }
                boolean isSupportedResponseType = false;
                if (effectiveReturnType.kind() == Type.Kind.PARAMETERIZED_TYPE) {
                    Type multiType = effectiveReturnType.asParameterizedType().arguments().get(0);
                    if (DotNames.STRING.equals(multiType.name())
                            || LangChain4jDotNames.CHAT_EVENT.equals(multiType.name())) {
                        isSupportedResponseType = true;
                    }
                }
                if (!isSupportedResponseType) {
                    if (kotlinFlow) {
                        throw illegalConfiguration(
                                "Only Flow<String> and Flow<ChatEvent> are supported as a Flow return type. Offending method is '"
                                        + method.declaringClass().name().toString() + "#" + method.name() + "'");
                    }
                    throw illegalConfiguration("Only Multi<String>, Multi<ChatEvent>, Flow.Publisher<String> and "
                            + "Flow.Publisher<ChatEvent> are supported as streamed return types. Offending method is '"
                            + method.declaringClass().name().toString() + "#" + method.name() + "'");
                }
                injectStreamingChatModelBean = true;
            }

            boolean injectModerationModelBean = false;
            for (MethodInfo method : declarativeAiServiceClassInfo.methods()) {
                if (method.hasAnnotation(Moderate.class)) {
                    injectModerationModelBean = true;
                    break;
                }
            }

            // determine whether the method ImageModel
            boolean injectImageModel = false;
            // currently in one class either streaming or blocking model are supported, but not both
            // if we want to support it, the injectStreamingChatModelBean needs to be recorded per injection point
            for (MethodInfo method : declarativeAiServiceClassInfo.methods()) {
                if (!isImageOrImageResultResult(method.returnType())) {
                    continue;
                }
                injectImageModel = true;
            }

            String chatModelName = bi.getChatModelName();
            String moderationModelName = bi.getModerationModelName();
            SyntheticBeanBuildItem.ExtendedBeanConfigurator configurator = SyntheticBeanBuildItem
                    .configure(QuarkusAiServiceContext.class)
                    .unremovable()
                    .forceApplicationClass()
                    .createWith(recorder.createDeclarativeAiService(
                            new DeclarativeAiServiceCreateInfo(
                                    serviceClassName,
                                    chatLanguageModelSupplierClassName,
                                    streamingChatLanguageModelSupplierClassName,
                                    toolToQualifierMap,
                                    toolProviderSupplierClassName,
                                    toolSearchStrategySupplierClassName,
                                    chatMemoryProviderSupplierClassName,
                                    chatMemoryFlushStrategySupplierClassName,
                                    retrievalAugmentorSupplierClassName,
                                    moderationModelSupplierClassName,
                                    imageModelSupplierClassName,
                                    chatMemorySeederClassName,
                                    thinkingHandlerClassName,
                                    systemMessageProviderClassName,
                                    chatModelName,
                                    moderationModelName,
                                    bi.getImageModelName(),
                                    injectStreamingChatModelBean,
                                    injectModerationModelBean,
                                    injectImageModel,
                                    toolHallucinationStrategyClassName,
                                    toolArgumentsErrorHandlerDotName,
                                    toolExecutionErrorHandlerDotName,
                                    classInputGuardrails(bi),
                                    classOutputGuardrails(bi),
                                    maxToolCallingRoundTrips,
                                    bi.getMaxToolCallsPerResponse(),
                                    allowContinuousForcedToolCalling,
                                    bi.getExecuteToolsConcurrently(),
                                    bi.isShouldThrowExceptionOnEventError(),
                                    bi.isStoreRetrievedContentInChatMemory(),
                                    defaultMemoryIdProviderClassName,
                                    bi.getSkillNames(),
                                    registerInvocationSummaryListener,
                                    toolCallPolicySupplierClassName,
                                    toolCallApproverSupplierClassName,
                                    BuiltinScope.REQUEST.getName().equals(bi.getCdiScope()))))
                    .setRuntimeInit()
                    .addQualifier()
                    .annotation(LangChain4jDotNames.QUARKUS_AI_SERVICE_CONTEXT_QUALIFIER).addValue("value", serviceClassName)
                    .done()
                    .scope(Dependent.class);

            boolean hasChatModelSupplier = chatLanguageModelSupplierClassName == null
                    && streamingChatLanguageModelSupplierClassName == null;
            if (hasChatModelSupplier && !selectedChatModelProvider.isEmpty()) {
                if (NamedConfigUtil.isDefault(chatModelName)) {
                    configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.CHAT_MODEL));
                    if (injectStreamingChatModelBean) {
                        configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.STREAMING_CHAT_MODEL));
                        needsStreamingChatModelBean = true;
                    }
                } else {
                    configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.CHAT_MODEL),
                            AnnotationInstance.builder(ModelName.class).add("value", chatModelName).build());

                    if (injectStreamingChatModelBean) {
                        configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.STREAMING_CHAT_MODEL),
                                AnnotationInstance.builder(ModelName.class).add("value", chatModelName).build());
                        needsStreamingChatModelBean = true;
                    }
                }
                needsChatModelBean = true;
            }

            for (var entry : toolToQualifierMap.entrySet()) {
                DotName dotName = DotName.createSimple(entry.getKey());
                AnnotationLiteral<?> qualifier = entry.getValue();
                if (qualifier == null) {
                    configurator.addInjectionPoint(ClassType.create(dotName));
                } else {
                    configurator.addInjectionPoint(ClassType.create(dotName),
                            AnnotationInstance.builder(qualifier.annotationType()).build());
                }
                allToolNames.add(dotName);
            }

            if (bi.getToolHallucinationStrategyClassDotName() != null) {
                configurator.addInjectionPoint(ClassType.create(bi.getToolHallucinationStrategyClassDotName()));
            }
            if (bi.getToolArgumentsErrorHandlerDotName() != null) {
                configurator.addInjectionPoint(ClassType.create(bi.getToolArgumentsErrorHandlerDotName()));
            }
            if (bi.getToolExecutionErrorHandlerDotName() != null) {
                configurator.addInjectionPoint(ClassType.create(bi.getToolExecutionErrorHandlerDotName()));
            }

            if (LangChain4jDotNames.BEAN_CHAT_MEMORY_PROVIDER_SUPPLIER.toString().equals(chatMemoryProviderSupplierClassName)) {
                configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.CHAT_MEMORY_PROVIDER));
                needsChatMemoryProviderBean = true;
            }

            if (LangChain4jDotNames.BEAN_IF_EXISTS_RETRIEVAL_AUGMENTOR_SUPPLIER.toString()
                    .equals(retrievalAugmentorSupplierClassName)) {
                // Use a CDI bean of type `RetrievalAugmentor` if one exists, otherwise
                // don't use an augmentor.
                configurator.addInjectionPoint(ParameterizedType.create(DotNames.CDI_INSTANCE,
                        new Type[] { ClassType.create(LangChain4jDotNames.RETRIEVAL_AUGMENTOR) }, null));
                needsRetrievalAugmentorBean = true;
            } else {
                if (retrievalAugmentorSupplierClassName != null) {
                    // Use the provided `Supplier<RetrievalAugmentor>`. If
                    // the provided supplier, is a CDI bean, use it as such
                    // and declare an injection point for it here. If it's
                    // not a CDI bean, the recorder will call its no-arg
                    // constructor to obtain an instance.
                    if (bi.isCustomRetrievalAugmentorSupplierClassIsABean()) {
                        configurator.addInjectionPoint(ClassType.create(retrievalAugmentorSupplierClassName));
                        unremovableProducer
                                .produce(UnremovableBeanBuildItem.beanClassNames(retrievalAugmentorSupplierClassName));
                    }
                }
            }

            if (LangChain4jDotNames.BEAN_IF_EXISTS_MODERATION_MODEL_SUPPLIER.toString()
                    .equals(moderationModelSupplierClassName) && injectModerationModelBean) {

                if (NamedConfigUtil.isDefault(moderationModelName)) {
                    configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.MODERATION_MODEL));

                } else {
                    configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.MODERATION_MODEL),
                            AnnotationInstance.builder(ModelName.class).add("value", moderationModelName).build());
                }
                needsModerationModelBean = true;
            }

            if (LangChain4jDotNames.BEAN_IF_EXISTS_IMAGE_MODEL_SUPPLIER.toString()
                    .equals(imageModelSupplierClassName) && injectImageModel) {

                if (NamedConfigUtil.isDefault(chatModelName)) {
                    configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.IMAGE_MODEL));

                } else {
                    configurator.addInjectionPoint(ClassType.create(LangChain4jDotNames.IMAGE_MODEL),
                            AnnotationInstance.builder(ModelName.class).add("value", chatModelName).build());
                }
                needsImageModelBean = true;
            }

            if (RegisterAiService.BeanIfExistsToolProviderSupplier.class.getName()
                    .equals(toolProviderSupplierClassName)) {
                configurator.addInjectionPoint(ParameterizedType.create(DotNames.CDI_INSTANCE,
                        new Type[] { ClassType.create(LangChain4jDotNames.TOOL_PROVIDER) }, null));
                needsToolProviderBean = true;
            } else if (!RegisterAiService.NoToolProviderSupplier.class.getName()
                    .equals(toolProviderSupplierClassName) && toolProviderSupplierClassName != null) {
                DotName toolProvider = DotName.createSimple(toolProviderSupplierClassName);
                configurator.addInjectionPoint(ClassType.create(toolProvider));
                allToolProviders.add(toolProvider);
            }

            if (RegisterAiService.BeanIfExistsToolSearchStrategySupplier.class.getName()
                    .equals(toolSearchStrategySupplierClassName)) {
                configurator.addInjectionPoint(ParameterizedType.create(DotNames.CDI_INSTANCE,
                        new Type[] { ClassType.create(LangChain4jDotNames.TOOL_SEARCH_STRATEGY) }, null));
                needsToolSearchStrategyBean = true;
            } else if (!RegisterAiService.NoToolSearchStrategySupplier.class.getName()
                    .equals(toolSearchStrategySupplierClassName) && toolSearchStrategySupplierClassName != null) {
                DotName toolSearchStrategy = DotName.createSimple(toolSearchStrategySupplierClassName);
                configurator.addInjectionPoint(ClassType.create(toolSearchStrategy));
                allToolSearchStrategies.add(toolSearchStrategy);
            }

            if (RegisterAiService.BeanIfExistsToolCallPolicySupplier.class.getName()
                    .equals(toolCallPolicySupplierClassName)) {
                configurator.addInjectionPoint(ParameterizedType.create(DotNames.CDI_INSTANCE,
                        new Type[] { ClassType.create(LangChain4jDotNames.TOOL_CALL_POLICY) }, null));
                needsToolCallPolicyBean = true;
            } else if (toolCallPolicySupplierClassName != null) {
                DotName toolCallPolicySupplier = DotName.createSimple(toolCallPolicySupplierClassName);
                configurator.addInjectionPoint(ClassType.create(toolCallPolicySupplier));
                allToolCallPolicySuppliers.add(toolCallPolicySupplier);
            }

            if (RegisterAiService.BeanIfExistsToolCallApproverSupplier.class.getName()
                    .equals(toolCallApproverSupplierClassName)) {
                configurator.addInjectionPoint(ParameterizedType.create(DotNames.CDI_INSTANCE,
                        new Type[] { ClassType.create(LangChain4jDotNames.TOOL_CALL_APPROVER) }, null));
                needsToolCallApproverBean = true;
            } else if (toolCallApproverSupplierClassName != null) {
                DotName toolCallApproverSupplier = DotName.createSimple(toolCallApproverSupplierClassName);
                configurator.addInjectionPoint(ClassType.create(toolCallApproverSupplier));
                allToolCallApproverSuppliers.add(toolCallApproverSupplier);
            }

            configurator
                    .addInjectionPoint(ParameterizedType.create(DotNames.CDI_INSTANCE,
                            new Type[] { ClassType.create(OutputGuardrail.class) }, null))
                    .done();

            if (bi.getSkillNames() != null || bi.hasMethodLevelSkills()) {
                unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.SKILLS_CONFIGURATOR));
            }

            syntheticBeanProducer.produce(configurator.done());
        }

        if (needsChatModelBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.CHAT_MODEL));
        }
        if (needsStreamingChatModelBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.STREAMING_CHAT_MODEL));
        }
        if (needsChatMemoryProviderBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.CHAT_MEMORY_PROVIDER));
        }
        if (needsRetrieverBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.RETRIEVER));
        }
        if (needsRetrievalAugmentorBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.RETRIEVAL_AUGMENTOR));
        }
        if (needsModerationModelBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.MODERATION_MODEL));
        }
        if (needsImageModelBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.IMAGE_MODEL));
        }
        if (needsToolProviderBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.TOOL_PROVIDER));
        }
        if (!allToolProviders.isEmpty()) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(allToolProviders));
        }
        if (needsToolSearchStrategyBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.TOOL_SEARCH_STRATEGY));
        }
        if (!allToolSearchStrategies.isEmpty()) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(allToolSearchStrategies));
        }
        if (needsToolCallPolicyBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.TOOL_CALL_POLICY));
        }
        if (!allToolCallPolicySuppliers.isEmpty()) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(allToolCallPolicySuppliers));
        }
        if (needsToolCallApproverBean) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(LangChain4jDotNames.TOOL_CALL_APPROVER));
        }
        if (!allToolCallApproverSuppliers.isEmpty()) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(allToolCallApproverSuppliers));
        }
        if (!allToolNames.isEmpty()) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(allToolNames));
        }
        if (!allToolHallucinationStrategies.isEmpty()) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(allToolHallucinationStrategies));
        }
    }

    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    @Consume(SyntheticBeansRuntimeInitBuildItem.class)
    void validateSkillNames(List<DeclarativeAiServiceBuildItem> items, AiServicesRecorder recorder,
            BeanContainerBuildItem beanContainer) {
        Set<String> allSkillNames = new LinkedHashSet<>();
        for (DeclarativeAiServiceBuildItem bi : items) {
            List<String> names = bi.getSkillNames();
            if (names != null && !names.isEmpty()) {
                allSkillNames.addAll(names);
            }
            if (bi.hasMethodLevelSkills()) {
                for (MethodInfo method : bi.getServiceClassInfo().methods()) {
                    AnnotationInstance skillsAnnotation = method.declaredAnnotation(LangChain4jDotNames.SKILLS);
                    if (skillsAnnotation != null) {
                        AnnotationValue skillsValue = skillsAnnotation.value();
                        if (skillsValue != null) {
                            for (String name : skillsValue.asStringArray()) {
                                allSkillNames.add(name);
                            }
                        }
                    }
                }
            }
        }
        if (!allSkillNames.isEmpty()) {
            recorder.validateSkillNames(beanContainer.getValue(), List.copyOf(allSkillNames));
        }
    }

    @BuildStep
    public void markUsedGuardRailsUnremovable(List<AiServicesMethodBuildItem> methods,
            BuildProducer<UnremovableBeanBuildItem> unremovableProducer) {
        for (AiServicesMethodBuildItem method : methods) {
            List<String> list = new ArrayList<>();

            method.getInputGuardrails()
                    .map(InputGuardrailsLiteral::value)
                    .map(Arrays::stream)
                    .orElseGet(Stream::of)
                    .map(Class::getName)
                    .forEach(list::add);

            method.getOutputGuardrails()
                    .map(OutputGuardrailsLiteral::value)
                    .map(Arrays::stream)
                    .orElseGet(Stream::of)
                    .map(Class::getName)
                    .forEach(list::add);

            for (String cn : list) {
                unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(DotName.createSimple(cn)));
            }
            if (method.getMethodInfo().hasAnnotation(DotNames.OUTPUT_GUARDRAIL_ACCUMULATOR)) {
                DotName name = method.getMethodInfo().annotation(DotNames.OUTPUT_GUARDRAIL_ACCUMULATOR)
                        .value().asClass().name();
                unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(name));
            }
        }
    }

    @BuildStep
    public void markUsedResponseAugmenterUnremovable(List<AiServicesMethodBuildItem> methods,
            BuildProducer<UnremovableBeanBuildItem> unremovableProducer) {
        for (AiServicesMethodBuildItem method : methods) {
            var cn = method.getResponseAugmenter();
            if (cn != null) {
                unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(DotName.createSimple(cn)));
            }
        }
    }

    /**
     * Because the tools execution uses an imperative API (`String execute(...)`) and uses the caller thread, we need
     * to anticipate the need to dispatch the invocation on a worker thread.
     * This is the case for AI service methods that returns `Uni`, `CompletionStage` and `Multi` (stream) and that uses
     * tools returning `Uni`, `CompletionStage` or that are blocking.
     * Basically, for "reactive AI service method, the switch is necessary except if all the tools are imperative (return `T`)
     * and marked explicitly as blocking (using `@Blocking`).
     * `Flow.Publisher` methods are implemented like `Multi` ones. `TokenStream` methods are implemented by the upstream
     * LangChain4j `AiServiceTokenStream`, which executes the tools on the thread that delivers the model response rather
     * than on the caller thread, and that thread is an event loop for the Vert.x based model clients.
     *
     * @param method the AI method
     * @param tools the tools
     * @param toolProviderClassDotName the tool provider class name (if configured)
     */
    public boolean detectAiServiceMethodThanNeedToBeDispatchedOnWorkerThread(
            MethodInfo method,
            List<String> associatedTools,
            List<ToolMethodBuildItem> tools,
            DotName toolProviderClassDotName,
            List<String> mcpClientNames,
            IndexView index) {
        DotName effectiveReturnType = kotlinEffectiveReturnType(method).name();
        boolean reactive = effectiveReturnType.equals(DotNames.UNI)
                || effectiveReturnType.equals(DotNames.COMPLETION_STAGE)
                || effectiveReturnType.equals(DotNames.MULTI)
                || effectiveReturnType.equals(DotNames.FLOW_PUBLISHER)
                || effectiveReturnType.equals(KOTLIN_FLOW)
                || effectiveReturnType.equals(LangChain4jDotNames.TOKEN_STREAM);

        boolean requireSwitchToWorkerThread = false;

        if (!reactive) {
            // We are already on a thread we can block.
            return false;
        }

        if (mcpClientNames != null) {
            // MCP clients are blocking for now, so we need to switch to a worker thread
            // note: null means no MCP clients, empty list means that there is a McpToolBox annotation that takes all
            // MCP clients
            return true;
        }

        // If a ToolProvider is configured for a reactive method, assume it may provide blocking tools at runtime
        if (toolProviderClassDotName != null
                && !LangChain4jDotNames.NO_TOOL_PROVIDER_SUPPLIER.equals(toolProviderClassDotName)) {
            // Be conservative: assume ToolProvider may supply blocking tools at runtime
            return true;
        }

        if (associatedTools.isEmpty()) {
            // No tools, no need to dispatch
            return false;
        }

        // We need to find if any of the tools that could be used by the method is requiring a blocking execution
        for (String classname : associatedTools) {
            // Look for the tool in the list of tools (check class hierarchy for inherited tools)
            boolean found = false;
            for (ToolMethodBuildItem tool : tools) {
                if (ToolUtil.isToolDeclaredInHierarchy(tool.getDeclaringClassName(), classname, index)) {
                    found = true;
                    if (tool.requiresSwitchToWorkerThread()) {
                        requireSwitchToWorkerThread = true;
                        break;
                    }
                }
            }
            if (!found) {
                throw new RuntimeException("No tools detected in " + classname);
            }
        }
        return requireSwitchToWorkerThread;
    }

    private static boolean returnsMultiOrFlowPublisher(MethodInfo method) {
        DotName returnType = method.returnType().name();
        return DotNames.MULTI.equals(returnType) || DotNames.FLOW_PUBLISHER.equals(returnType);
    }

    @BuildStep
    public void validateGuardrails(SynthesisFinishedBuildItem synthesisFinished,
            List<AiServicesMethodBuildItem> methods,
            BuildProducer<ValidationPhaseBuildItem.ValidationErrorBuildItem> errors) {

        for (AiServicesMethodBuildItem method : methods) {
            List<String> list = new ArrayList<>();

            method.getInputGuardrails()
                    .map(InputGuardrailsLiteral::value)
                    .map(Arrays::stream)
                    .orElseGet(Stream::of)
                    .map(Class::getName)
                    .forEach(list::add);

            method.getOutputGuardrails()
                    .map(OutputGuardrailsLiteral::value)
                    .map(Arrays::stream)
                    .orElseGet(Stream::of)
                    .map(Class::getName)
                    .forEach(list::add);

            for (String cn : list) {
                if (synthesisFinished.beanStream().withBeanType(DotName.createSimple(cn)).isEmpty()) {
                    errors.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new DeploymentException("Missing guardrail bean: " + cn)));
                }
            }

            DotName dotName = DotName.createSimple(OutputGuardrailAccumulator.class);
            if (method.getMethodInfo().hasAnnotation(dotName)) {
                // We have an accumulator
                // Check that the accumulator exists
                var bean = method.getMethodInfo().annotation(dotName).value().asClass().name();
                if (synthesisFinished.beanStream().withBeanType(bean).isEmpty()) {
                    errors.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new DeploymentException("Missing accumulator bean: " + bean.toString())));
                }

                // Check that the accumulator is used on a method retuning a Multi
                if (!returnsMultiOrFlowPublisher(method.getMethodInfo())) {
                    errors.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new DeploymentException("OutputGuardrailAccumulator can only be used on method returning a " +
                                    "`Multi<X>` or a `Flow.Publisher<X>`: found `%s` for method `%s.%s`".formatted(
                                            method.getMethodInfo().returnType().name(),
                                            method.getMethodInfo().declaringClass().toString(),
                                            method.getMethodInfo().name()))));
                }

                // Check that the method has output guardrails
                if (!method.hasOutputGuardrails()) {
                    errors.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new DeploymentException(
                                    "OutputGuardrailAccumulator used without dev.langchain4j.service.guardrail.OutputGuardrails in method `%s.%s`"
                                            .formatted(method.getMethodInfo().declaringClass().toString(),
                                                    method.getMethodInfo().name()))));
                }
            }
        }
    }

    @BuildStep
    public void defaultToolExecutionErrorHandler(CombinedIndexBuildItem indexBuildItem,
            BuildProducer<AdditionalBeanBuildItem> additionalBeanProducer) {
        IndexView index = indexBuildItem.getIndex();
        List<AnnotationInstance> instances = new ArrayList<>();
        instances.addAll(index.getAnnotations(LangChain4jDotNames.DEFAULT_TOOL_EXECUTION_ERROR_HANDLER));
        if (instances.isEmpty()) {
            return;
        } else if (instances.size() > 1) {
            throw new IllegalStateException(
                    "Multiple @DefaultToolExecutionErrorHandler annotations found.  Only one is allowed.");
        }
        String className = instances.get(0).target().asClass().name().toString();
        additionalBeanProducer.produce(
                AdditionalBeanBuildItem.builder().addBeanClass(className).setDefaultScope(SINGLETON).setUnremovable().build());
    }

    @BuildStep
    public void watchResourceFiles(CombinedIndexBuildItem indexBuildItem,
            BuildProducer<HotDeploymentWatchedFileBuildItem> producer) {
        IndexView index = indexBuildItem.getIndex();
        List<AnnotationInstance> instances = new ArrayList<>();
        instances.addAll(index.getAnnotations(LangChain4jDotNames.SYSTEM_MESSAGE));
        instances.addAll(index.getAnnotations(LangChain4jDotNames.USER_MESSAGE));

        for (AnnotationInstance instance : instances) {
            AnnotationValue fromResource = instance.value("fromResource");
            if (fromResource != null) {
                producer.produce(new HotDeploymentWatchedFileBuildItem(fromResource.asString()));
            }
        }
    }

    @BuildStep
    public MethodParameterAllowedAnnotationsBuildItem markMemoryIdAsAllowedAnnotation() {
        return new MethodParameterAllowedAnnotationsBuildItem(anno -> MEMORY_ID.equals(anno.name()));
    }

    @BuildStep
    public void markIgnoredAnnotations(BuildProducer<MethodParameterIgnoredAnnotationsBuildItem> producer) {
        producer.produce(new MethodParameterIgnoredAnnotationsBuildItem(dotname -> {
            return dotname.name().toString().startsWith("kotlin");
        }));
        producer.produce(new MethodParameterIgnoredAnnotationsBuildItem(dotname -> {
            return dotname.name().toString().startsWith("jakarta.validation.constraints");
        }));
        producer.produce(new MethodParameterIgnoredAnnotationsBuildItem(dotname -> {
            return dotname.name().toString().endsWith("NotNull");
        }));
        producer.produce(new MethodParameterIgnoredAnnotationsBuildItem(dotname -> {
            return dotname.name().toString().startsWith("io.opentelemetry");
        }));
    }

    @BuildStep
    AnnotationsImpliesAiServiceBuildItem implyAiService() {
        return new AnnotationsImpliesAiServiceBuildItem(
                List.of(LangChain4jDotNames.SYSTEM_MESSAGE, LangChain4jDotNames.USER_MESSAGE,
                        LangChain4jDotNames.MODERATE));
    }

    @BuildStep
    public void annotationTransformations(BuildProducer<AnnotationsTransformerBuildItem> producer) {

    }

    @BuildStep
    @Record(ExecutionTime.STATIC_INIT)
    public void handleAiServices(
            LangChain4jBuildConfig config,
            AiServicesRecorder recorder,
            RecorderContext recorderContext,
            CombinedIndexBuildItem indexBuildItem,
            CurateOutcomeBuildItem curateOutcomeBuildItem,
            List<DeclarativeAiServiceBuildItem> declarativeAiServiceItems,
            List<MethodParameterAllowedAnnotationsBuildItem> methodParameterAllowedAnnotationsItems,
            List<MethodParameterIgnoredAnnotationsBuildItem> methodParameterIgnoredAnnotationsItems,
            BuildProducer<GeneratedClassBuildItem> generatedClassProducer,
            BuildProducer<GeneratedBeanBuildItem> generatedBeanProducer,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<AiServicesMethodBuildItem> aiServicesMethodProducer,
            BuildProducer<AdditionalBeanBuildItem> additionalBeanProducer,
            BuildProducer<UnremovableBeanBuildItem> unremovableBeanProducer,
            Optional<MetricsCapabilityBuildItem> metricsCapability,
            Capabilities capabilities,
            List<ToolMethodBuildItem> tools,
            List<ToolQualifierProvider.BuildItem> toolQualifierProviderItems,
            List<AnnotationsImpliesAiServiceBuildItem> annotationsImpliesAiServiceItems,
            List<SkipOutputFormatInstructionsBuildItem> skipOutputFormatInstructionsItems,
            List<FallbackToDummyUserMessageBuildItem> fallbackToDummyUserMessageItems,
            List<SkipToolBoxProcessingBuildItem> skipToolBoxProcessingItems,
            List<BlockingChatMemoryBuildItem> blockingChatMemoryItems,
            List<ClassBasedAiServiceBuildItem> classBasedAiServiceItems) {

        IndexView index = indexBuildItem.getIndex();
        boolean chatMemoryMayBlock = !blockingChatMemoryItems.isEmpty();
        Set<DotName> agentClassBasedAiServices = classBasedNames(classBasedAiServiceItems);

        List<AiServicesUseAnalyzer.Result.Entry> aiServicesAnalysisResults = new ArrayList<>();
        for (ClassInfo classInfo : index.getKnownUsers(LangChain4jDotNames.AI_SERVICES)) {
            String className = classInfo.name().toString();
            if (className.startsWith("io.quarkiverse.langchain4j") || className.startsWith("dev.langchain4j")) { // TODO: this can be made smarter if
                // needed
                continue;
            }
            try (InputStream is = Thread.currentThread().getContextClassLoader().getResourceAsStream(
                    className.replace('.', '/') + ".class")) {
                if (is == null) {
                    return;
                }
                var cn = new ClassNode(Gizmo.ASM_API_VERSION);
                var cr = new ClassReader(is);
                cr.accept(cn, 0);
                for (MethodNode method : cn.methods) {
                    aiServicesAnalysisResults.addAll(AiServicesUseAnalyzer.analyze(cn, method).entries);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Reading bytecode of class '" + className + "' failed", e);
            } catch (AnalyzerException e) {
                log.debug("Unable to analyze bytecode of class '" + className + "'", e);
            }
        }
        Map<String, Boolean> nameToUsed = aiServicesAnalysisResults.stream()
                .collect(Collectors.toMap(e -> e.createdClassName, e -> e.chatMemoryProviderUsed, (u1, u2) -> u1 || u2));
        for (var entry : nameToUsed.entrySet()) {
            String className = entry.getKey();
            ClassInfo classInfo = index.getClassByName(className);
            if (classInfo == null) {
                continue;
            }
            if (!classInfo.annotations(LangChain4jDotNames.MEMORY_ID).isEmpty() && !entry.getValue()) {
                log.warn("Class '" + className
                        + "' is used in AiServices and while it leverages @MemoryId, a ChatMemoryProvider has not been configured. This will likely result in an exception being thrown when the service is used.");
            }
        }

        Set<String> detectedForCreate = new HashSet<>(nameToUsed.keySet());
        addCreatedAware(index, detectedForCreate);
        addIfacesWithMessageAnns(index, annotationsImpliesAiServiceItems.stream()
                .flatMap(bi -> bi.getAnnotationNames().stream()).collect(Collectors.toList()), detectedForCreate);
        Set<String> registeredAiServiceClassNames = declarativeAiServiceItems.stream()
                .map(bi -> bi.getServiceClassInfo().name().toString()).collect(
                        Collectors.toUnmodifiableSet());
        detectedForCreate.addAll(registeredAiServiceClassNames);

        Set<ClassInfo> ifacesForCreate = new HashSet<>();
        for (String className : detectedForCreate) {
            ClassInfo classInfo = index.getClassByName(className);
            if (classInfo == null) {
                log.warn("'" + className
                        + "' used for creating an AiService was not found in the Quarkus index. Attempting to create "
                        + "an AiService using this class will fail");
                continue;
            }
            if (!classInfo.isInterface() && !agentClassBasedAiServices.contains(classInfo.name())
                    && !registeredAiServiceClassNames.contains(className)) {
                log.warn("'" + className
                        + "' used for creating an AiService is not an interface. Attempting to create an AiService "
                        + "using this class will fail");
            }

            ifacesForCreate.add(classInfo);
        }

        var addMicrometerMetrics = metricsCapability.isPresent()
                && metricsCapability.get().metricsSupported(MetricsFactory.MICROMETER);
        if (addMicrometerMetrics) {
            additionalBeanProducer.produce(AdditionalBeanBuildItem.builder().addBeanClass(MetricsTimedWrapper.class).build());
            additionalBeanProducer.produce(AdditionalBeanBuildItem.builder().addBeanClass(MetricsCountedWrapper.class).build());
        }

        var addOpenTelemetrySpan = capabilities.isPresent(Capability.OPENTELEMETRY_TRACER);
        if (addOpenTelemetrySpan) {
            additionalBeanProducer.produce(AdditionalBeanBuildItem.builder().addBeanClass(SpanWrapper.class).build());
        }

        Predicate<MethodInfo> skipToolBoxPredicate = skipToolBoxProcessingItems.stream()
                .map(SkipToolBoxProcessingBuildItem::getPredicate)
                .reduce(mi -> false, Predicate::or);

        Map<String, AiServiceClassCreateInfo> perClassMetadata = new HashMap<>();
        if (!ifacesForCreate.isEmpty()) {
            ClassOutput generatedClassOutput = new GeneratedClassGizmoAdaptor(generatedClassProducer, true);
            ClassOutput generatedBeanOutput = new GeneratedBeanGizmoAdaptor(generatedBeanProducer);
            for (ClassInfo iface : ifacesForCreate) {
                // a class-based AI service is implemented by a subclass of the class, which implements the native
                // and abstract methods of the class and of its superclasses, and nothing else: the class of an agent
                // declared by the agentic extension is the bean, while the generated subclass of a class annotated
                // with @RegisterAiService is the bean, registered like the implementation of an interface
                boolean agentOwned = agentClassBasedAiServices.contains(iface.name());
                boolean classBased = agentOwned
                        || (!iface.isInterface() && registeredAiServiceClassNames.contains(iface.name().toString()));
                List<MethodInfo> methodsToImplement = methodsToImplement(iface, classBased, index);
                Map<String, AiServiceMethodCreateInfo> perMethodMetadata = new HashMap<>();

                String ifaceName = iface.name().toString();
                String implClassName = ifaceName + "$$QuarkusImpl";
                // the class of a class-based agent is the bean, its generated subclass is not
                boolean isRegisteredService = !agentOwned && registeredAiServiceClassNames.contains(ifaceName);
                MethodDescriptor superConstructor = classBased ? MethodDescriptor.ofConstructor(ifaceName)
                        : OBJECT_CONSTRUCTOR;

                ClassCreator.Builder classCreatorBuilder = ClassCreator.builder()
                        .classOutput(isRegisteredService ? generatedBeanOutput : generatedClassOutput)
                        .className(implClassName);
                if (classBased) {
                    classCreatorBuilder.superClass(ifaceName)
                            .interfaces(ChatMemoryRemovable.class.getName(), ChatMemoryAccess.class.getName());
                } else {
                    classCreatorBuilder.interfaces(ifaceName, ChatMemoryRemovable.class.getName(),
                            ChatMemoryAccess.class.getName());
                }
                if (isRegisteredService) {
                    classCreatorBuilder.interfaces(AutoCloseable.class);
                }
                try (ClassCreator classCreator = classCreatorBuilder.build()) {
                    DeclarativeAiServiceBuildItem matchingBI = null;
                    if (isRegisteredService) {
                        // we need to make this a bean, so we need to add the proper scope annotation
                        matchingBI = declarativeAiServiceItems.stream()
                                .filter(bi -> bi.getServiceClassInfo().equals(iface))
                                .findFirst().orElseThrow(() -> new IllegalStateException(
                                        "Unable to determine the CDI scope of " + iface));
                        DotName scopeInfo = matchingBI.getCdiScope();
                        classCreator.addAnnotation(scopeInfo.toString());
                        // copy class level interceptor binding annotations
                        for (AnnotationInstance annotationInstance : iface.declaredAnnotations()) {
                            if (shouldCopyAnnotation(annotationInstance, index)) {
                                classCreator.addAnnotation(annotationInstance);
                            }
                        }
                        if (matchingBI.getBeanName().isPresent()) {
                            classCreator.addAnnotation(
                                    AnnotationInstance.builder(NAMED).add("value", matchingBI.getBeanName().get()).build());
                        }
                        if (matchingBI.isMakeDefaultBean()) {
                            classCreator.addAnnotation(DefaultBean.class);
                        }
                    }

                    // the tools declared on an AI service class make the class a tool box of its AI service methods
                    ClassInfo serviceClassToolBox = null;
                    List<ClassInfo> serviceTools = Collections.emptyList();
                    if (classBased && isRegisteredService && declaresTools(iface, index)) {
                        serviceClassToolBox = iface;
                        serviceTools = matchingBI.getToolClassInfos();
                    }

                    FieldDescriptor contextField = classCreator.getFieldCreator("context", QuarkusAiServiceContext.class)
                            .setModifiers(Modifier.PRIVATE | Modifier.FINAL)
                            .getFieldDescriptor();

                    {
                        MethodCreator ctor = classCreator.getMethodCreator(MethodDescriptor.INIT, "V",
                                QuarkusAiServiceContext.class);
                        ctor.setModifiers(Modifier.PUBLIC);
                        if (!agentOwned) {
                            ctor.addAnnotation(Inject.class);
                            ctor.getParameterAnnotations(0)
                                    .addAnnotation(LangChain4jDotNames.QUARKUS_AI_SERVICE_CONTEXT_QUALIFIER.toString())
                                    .add("value", ifaceName);
                        }
                        ctor.invokeSpecialMethod(superConstructor, ctor.getThis());
                        ctor.writeInstanceField(contextField, ctor.getThis(),
                                ctor.getMethodParam(0));
                        ctor.returnValue(null);
                    }

                    {
                        MethodCreator noArgsCtor = classCreator.getMethodCreator(MethodDescriptor.INIT, "V");
                        noArgsCtor.setModifiers(Modifier.PUBLIC);
                        noArgsCtor.invokeSpecialMethod(superConstructor, noArgsCtor.getThis());
                        noArgsCtor.writeInstanceField(contextField, noArgsCtor.getThis(), noArgsCtor.loadNull());
                        noArgsCtor.returnValue(null);
                    }

                    for (MethodInfo methodInfo : methodsToImplement) {
                        // The implementation essentially gets the context and delegates to
                        // MethodImplementationSupport#implement

                        String methodId = createMethodId(methodInfo);
                        Collection<Predicate<AnnotationInstance>> allowedPredicates = methodParameterAllowedAnnotationsItems
                                .stream()
                                .map(item -> item.getPredicate())
                                .collect(Collectors.toList());
                        Collection<Predicate<AnnotationInstance>> ignoredPredicates = methodParameterIgnoredAnnotationsItems
                                .stream()
                                .map(item -> item.getPredicate())
                                .collect(Collectors.toList());
                        AiServiceMethodCreateInfo methodCreateInfo = gatherMethodMetadata(methodInfo, index,
                                addMicrometerMetrics,
                                addOpenTelemetrySpan,
                                config.responseSchema(),
                                allowedPredicates,
                                ignoredPredicates,
                                tools, toolQualifierProviderItems,
                                skipOutputFormatInstructionsItems.stream().map(
                                        SkipOutputFormatInstructionsBuildItem::getPredicate)
                                        .reduce(mi -> false, Predicate::or),
                                fallbackToDummyUserMessageItems.stream().map(
                                        FallbackToDummyUserMessageBuildItem::getPredicate)
                                        .reduce(mi -> false, Predicate::or),
                                skipToolBoxPredicate, chatMemoryMayBlock, serviceClassToolBox, serviceTools);
                        if (!methodCreateInfo.getToolClassInfo().isEmpty()) {
                            if ((matchingBI != null)
                                    && matchingBI.getChatMemoryProviderSupplierClassDotName() == null) {
                                throw new IllegalArgumentException("Tool usage requires chat memory. Offending AiService is '"
                                        + matchingBI.getServiceClassInfo().name() + "'");
                            }

                            ToolProcessor.warnAboutMissingDeps(curateOutcomeBuildItem,
                                    methodCreateInfo.getToolClassInfo().keySet());

                            methodCreateInfo.getToolClassInfo().keySet().stream()
                                    .map(DotName::createSimple)
                                    .map(UnremovableBeanBuildItem::beanTypes)
                                    .forEach(unremovableBeanProducer::produce);
                        }
                        perMethodMetadata.put(methodId, methodCreateInfo);

                        { // actual method we need to implement
                            MethodCreator mc = classCreator.getMethodCreator(MethodDescriptor.of(methodInfo));

                            // copy annotations
                            if (!agentOwned) {
                                for (AnnotationInstance annotationInstance : methodInfo.declaredAnnotations()) {
                                    // TODO: we need to review this
                                    if (shouldCopyAnnotation(annotationInstance, index)) {
                                        mc.addAnnotation(annotationInstance);
                                    }
                                }
                            }

                            ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                            ResultHandle methodCreateInfoHandle = mc.invokeStaticMethod(RECORDER_METHOD_CREATE_INFO,
                                    mc.load(ifaceName),
                                    mc.load(methodId));
                            // the trailing Continuation parameter of a Kotlin suspend function is not an AI service
                            // method argument, it is passed separately to the support class
                            boolean kotlinSuspend = methodCreateInfo.isKotlinSuspend();
                            int argsCount = kotlinSuspend ? methodInfo.parametersCount() - 1
                                    : methodInfo.parametersCount();
                            ResultHandle paramsHandle = mc.newArray(Object.class, argsCount);
                            for (int i = 0; i < argsCount; i++) {
                                mc.writeArrayValue(paramsHandle, i, mc.getMethodParam(i));
                            }
                            ResultHandle continuationHandle = kotlinSuspend
                                    ? mc.getMethodParam(methodInfo.parametersCount() - 1)
                                    : mc.loadNull();

                            ResultHandle supportHandle = getFromCDI(mc, AiServiceMethodImplementationSupport.class.getName());
                            ResultHandle inputHandle = mc.newInstance(SUPPORT_INPUT_CONSTRUCTOR,
                                    contextHandle, methodCreateInfoHandle, paramsHandle, continuationHandle);

                            ResultHandle resultHandle = mc.invokeVirtualMethod(SUPPORT_IMPLEMENT, supportHandle, inputHandle);
                            mc.returnValue(resultHandle);

                            aiServicesMethodProducer.produce(new AiServicesMethodBuildItem(methodInfo,
                                    methodCreateInfo.getInputGuardrails(),
                                    methodCreateInfo.getOutputGuardrails(),
                                    methodCreateInfo.getResponseAugmenterClassName(),
                                    methodCreateInfo));
                        }
                    }

                    if (isRegisteredService) {
                        MethodCreator mc = classCreator.getMethodCreator(
                                MethodDescriptor.ofMethod(implClassName, "close", void.class));
                        mc.addAnnotation(PreDestroy.class);
                        ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                        mc.invokeVirtualMethod(QUARKUS_AI_SERVICES_CONTEXT_CLOSE, contextHandle);
                        mc.returnVoid();
                    }

                    // method from ChatMemoryRemovable
                    {
                        MethodCreator mc = classCreator.getMethodCreator(
                                MethodDescriptor.ofMethod(implClassName, "remove", void.class, Object[].class));
                        ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                        mc.invokeVirtualMethod(QUARKUS_AI_SERVICES_CONTEXT_REMOVE_CHAT_MEMORY_IDS, contextHandle,
                                mc.getMethodParam(0));
                        mc.returnVoid();
                    }
                    // method from ChatMemoryRemovable.removeAll()
                    {
                        MethodCreator mc = classCreator.getMethodCreator(
                                MethodDescriptor.ofMethod(implClassName, "removeAll", void.class));
                        ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                        mc.invokeVirtualMethod(QUARKUS_AI_SERVICES_CONTEXT_CLEAR_CHAT_MEMORY, contextHandle);
                        mc.returnVoid();
                    }
                    // method from ChatMemoryRemovable.getAllChatMemoryIds()
                    {
                        MethodCreator mc = classCreator.getMethodCreator(
                                MethodDescriptor.ofMethod(implClassName, "getAllChatMemoryIds", Collection.class));
                        ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                        ResultHandle result = mc.invokeVirtualMethod(
                                QUARKUS_AI_SERVICES_CONTEXT_GET_ALL_CHAT_MEMORY_IDS,
                                contextHandle);
                        mc.returnValue(result);
                    }
                    // method from ChatMemoryRemovable
                    {
                        MethodCreator mc = classCreator.getMethodCreator(
                                MethodDescriptor.ofMethod(implClassName, "manageChatMemory", void.class, Object[].class));
                        ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                        mc.invokeVirtualMethod(QUARKUS_AI_SERVICES_CONTEXT_MANAGE_CHAT_MEMORY_IDS, contextHandle,
                                mc.getMethodParam(0));
                        mc.returnVoid();
                    }

                    // methods from ChatMemoryAccess
                    {
                        MethodCreator mc = classCreator.getMethodCreator(
                                MethodDescriptor.ofMethod(implClassName, "evictChatMemory", boolean.class, Object.class));
                        ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                        ResultHandle result = mc.invokeVirtualMethod(QUARKUS_AI_SERVICES_CONTEXT_EVICT_CHAT_MEMORY,
                                contextHandle,
                                mc.getMethodParam(0));
                        mc.returnValue(result);
                    }
                    {
                        MethodCreator mc = classCreator.getMethodCreator(
                                MethodDescriptor.ofMethod(implClassName, "getChatMemory", ChatMemory.class, Object.class));
                        ResultHandle contextHandle = mc.readInstanceField(contextField, mc.getThis());
                        ResultHandle result = mc.invokeVirtualMethod(QUARKUS_AI_SERVICES_CONTEXT_GET_CHAT_MEMORY, contextHandle,
                                mc.getMethodParam(0));
                        mc.returnValue(result);
                    }

                }

                var aiServiceBuildItem = declarativeAiServiceItems.stream()
                        .filter(bi -> bi.getServiceClassInfo().equals(iface))
                        .findFirst();

                var inputGuardrails = aiServiceBuildItem
                        .map(AiServicesProcessor::classInputGuardrails)
                        .orElse(null);

                var outputGuardrails = aiServiceBuildItem
                        .map(AiServicesProcessor::classOutputGuardrails)
                        .orElse(null);

                perClassMetadata.put(ifaceName,
                        new AiServiceClassCreateInfo(perMethodMetadata, implClassName, inputGuardrails, outputGuardrails));
                // make the constructor accessible reflectively since that is how we create the instance
                reflectiveClassProducer.produce(ReflectiveClassBuildItem.builder(implClassName).build());
            }

        }

        registerJsonSchema(recorderContext);
        recorder.setMetadata(perClassMetadata);
    }

    private boolean shouldCopyAnnotation(AnnotationInstance annotationInstance, IndexView index) {
        return hasInterceptorBinding(annotationInstance, index)
                || annotationInstance.name().toString().startsWith(SMALLRYE_FAULT_TOLERANCE_API);
    }

    private boolean hasInterceptorBinding(AnnotationInstance annotationInstance, IndexView index) {
        DotName annotationDotName = annotationInstance.name();
        ClassInfo annotationClassInfo = index.getClassByName(annotationDotName);
        if (annotationClassInfo != null) {
            return annotationClassInfo.declaredAnnotation(InterceptorBinding.class) != null;
        } else {
            // fallback to loading the annotation
            try {
                Class<?> annotationClass = Class.forName(annotationDotName.toString(), false,
                        Thread.currentThread().getContextClassLoader());
                if (annotationClass.isAnnotationPresent(InterceptorBinding.class)) {
                    return true;
                }
            } catch (ClassNotFoundException ignored) {

            }
        }
        return false;
    }

    private ResultHandle getFromCDI(MethodCreator mc, String className) {
        ResultHandle containerHandle = mc
                .invokeStaticMethod(MethodDescriptor.ofMethod(Arc.class, "container", ArcContainer.class));
        ResultHandle instanceHandle = mc.invokeInterfaceMethod(
                MethodDescriptor.ofMethod(ArcContainer.class, "instance", InstanceHandle.class, Class.class,
                        Annotation[].class),
                containerHandle, mc.loadClass(className),
                mc.newArray(Annotation.class, 0));
        return mc.invokeInterfaceMethod(MethodDescriptor.ofMethod(InstanceHandle.class, "get", Object.class), instanceHandle);
    }

    private String createMethodId(MethodInfo methodInfo) {
        return methodInfo.name() + '('
                + Arrays.toString(methodInfo.parameters().stream().map(mp -> mp.type().name().toString()).toArray()) + ')';
    }

    private void addIfacesWithMessageAnns(IndexView index, List<DotName> annotations, Set<String> detectedForCreate) {
        for (DotName annotation : annotations) {
            Collection<AnnotationInstance> instances = index.getAnnotations(annotation);
            for (AnnotationInstance instance : instances) {
                AnnotationTarget target = instance.target();
                AnnotationTarget.Kind kind = target.kind();
                if (kind == AnnotationTarget.Kind.METHOD) {
                    ClassInfo declaringClass = target.asMethod().declaringClass();
                    if (declaringClass.isInterface()) {
                        detectedForCreate.add(declaringClass.name().toString());
                    }
                } else if (kind == AnnotationTarget.Kind.CLASS) {
                    ClassInfo declaringClass = target.asClass();
                    if (declaringClass.isInterface()) {
                        detectedForCreate.add(declaringClass.name().toString());
                    }
                } else if (kind == AnnotationTarget.Kind.METHOD_PARAMETER) {
                    ClassInfo declaringClass = target.asMethodParameter().method().declaringClass();
                    if (declaringClass.isInterface()) {
                        detectedForCreate.add(declaringClass.name().toString());
                    }
                }

            }
        }
    }

    /**
     * The methods declared by the superclasses of the given class, as far as they are in the index.
     */
    /**
     * The methods that the generated implementation of an AI service implements: the ones that the AI service declares
     * and the ones that it inherits, from its superinterfaces or, for a class-based AI service, from its superclasses.
     *
     * @param classBased whether the AI service is a class, whose native and abstract methods are implemented
     */
    static List<MethodInfo> methodsToImplement(ClassInfo iface, boolean classBased, IndexView index) {
        List<MethodInfo> allMethods = new ArrayList<>(iface.methods());
        if (classBased) {
            allMethods.addAll(superclassMethods(iface, index));
        } else {
            for (ClassInfo superinterface : JandexUtil.getAllSuperinterfaces(iface, index)) {
                if (!superinterface.name().equals(CHAT_MEMORY_ACCESS)) {
                    allMethods.addAll(superinterface.methods());
                }
            }
        }

        List<MethodInfo> methodsToImplement = new ArrayList<>();
        // every method seen so far, the most specific type first: a method of a supertype with the signature
        // of one already seen is overridden, by a method implemented here or by a concrete one of the user,
        // which the generated implementation must not replace
        List<MethodInfo> seenMethods = new ArrayList<>();
        for (MethodInfo method : allMethods) {
            short modifiers = method.flags();
            if (Modifier.isStatic(modifiers) || Modifier.isPrivate(modifiers)) {
                continue;
            }
            boolean overridden = false;
            for (MethodInfo seenMethod : seenMethods) {
                if (MethodUtil.methodSignaturesMatch(seenMethod, method)) {
                    overridden = true;
                    break;
                }
            }
            if (overridden) {
                continue;
            }
            seenMethods.add(method);
            if (classBased ? !Modifier.isNative(modifiers) && !Modifier.isAbstract(modifiers)
                    : JandexUtil.isDefault(modifiers)) {
                continue;
            }
            methodsToImplement.add(method);
        }
        return methodsToImplement;
    }

    private static List<MethodInfo> superclassMethods(ClassInfo classInfo, IndexView index) {
        List<MethodInfo> methods = new ArrayList<>();
        DotName superName = classInfo.superName();
        while (superName != null && !DotNames.OBJECT.equals(superName)) {
            ClassInfo superClass = index.getClassByName(superName);
            if (superClass == null) {
                break;
            }
            methods.addAll(superClass.methods());
            superName = superClass.superName();
        }
        return methods;
    }

    private static void addCreatedAware(IndexView index, Set<String> detectedForCreate) {
        Collection<AnnotationInstance> instances = index.getAnnotations(LangChain4jDotNames.CREATED_AWARE);
        for (var instance : instances) {
            if (instance.target().kind() != AnnotationTarget.Kind.CLASS) {
                continue;
            }
            detectedForCreate.add(instance.target().asClass().name().toString());
        }
    }

    private AiServiceMethodCreateInfo gatherMethodMetadata(
            MethodInfo method, IndexView index, boolean addMicrometerMetrics,
            boolean addOpenTelemetrySpans, boolean generateResponseSchema,
            Collection<Predicate<AnnotationInstance>> allowedPredicates,
            Collection<Predicate<AnnotationInstance>> ignoredPredicates,
            List<ToolMethodBuildItem> tools,
            List<ToolQualifierProvider.BuildItem> toolQualifierProviders,
            Predicate<MethodInfo> skipOutputFormatInstructionsPredicate,
            Predicate<MethodInfo> fallbackToDummyUserMessagePredicate,
            Predicate<MethodInfo> skipToolBoxPredicate,
            boolean chatMemoryMayBlock,
            ClassInfo serviceClassToolBox,
            List<ClassInfo> serviceTools) {
        validateReturnType(method);

        boolean kotlinSuspend = isKotlinSuspend(method);
        boolean kotlinFlow = isKotlinFlow(kotlinEffectiveReturnType(method));

        boolean requiresModeration = method.hasAnnotation(LangChain4jDotNames.MODERATE);
        java.lang.reflect.Type returnType = javaLangReturnType(method);

        List<MethodParameterInfo> params = method.parameters();

        // TODO give user ability to provide custom OutputParser
        // Prefer ServiceOutputParser.jsonSchema over JsonSchemas.jsonSchemaFrom so collection
        // return types (List/Set of POJO, String, enum, …) get a proper JSON schema (#943).
        // Flow return types are handled like Multi ones: the stream is produced by the token stream machinery
        Optional<JsonSchema> structuredOutputSchema = kotlinFlow ? Optional.empty() : jsonSchemaFrom(returnType);
        String outputFormatInstructions = "";
        if (!skipOutputFormatInstructionsPredicate.test(method) && !kotlinFlow && !returnType.equals(Multi.class)) {
            try {
                outputFormatInstructions = SERVICE_OUTPUT_PARSER.outputFormatInstructions(returnType);
            } catch (RuntimeException e) {
                // e.g. List/Set of POJO: formatInstructions() is unsupported upstream; JSON schema is.
                if (structuredOutputSchema.isEmpty()) {
                    throw illegalConfigurationForMethod(
                            "AI service method return type '" + returnType
                                    + "' cannot produce output format instructions or a JSON schema. "
                                    + "Wrap the collection in a record/POJO (e.g. record Items(List<Item> values) {}) "
                                    + "or use a supported return type",
                            method);
                }
                outputFormatInstructions = "";
            }
        }

        Optional<Integer> chatRequestParametersParamPosition = gatherChatRequestParametersParamPosition(method);

        List<TemplateParameterInfo> templateParams = gatherTemplateParamInfo(method, allowedPredicates, ignoredPredicates,
                chatRequestParametersParamPosition);
        Optional<AiServiceMethodCreateInfo.TemplateInfo> systemMessageInfo = gatherSystemMessageInfo(method, templateParams);
        AiServiceMethodCreateInfo.UserMessageInfo userMessageInfo = gatherUserMessageInfo(method, index, templateParams,
                systemMessageInfo, fallbackToDummyUserMessagePredicate, chatRequestParametersParamPosition);

        AiServiceMethodCreateInfo.ResponseSchemaInfo responseSchemaInfo = ResponseSchemaInfo.of(generateResponseSchema,
                systemMessageInfo,
                userMessageInfo.template(), outputFormatInstructions, structuredOutputSchema);

        if (!generateResponseSchema && responseSchemaInfo.isInSystemMessage())
            throw new RuntimeException(
                    "The %s placeholder cannot be used if the property quarkus.langchain4j.response-schema is set to false. Found in: %s"
                            .formatted(ResponseSchemaUtil.placeholder(), method.declaringClass()));

        if (!generateResponseSchema && responseSchemaInfo.isInUserMessage().isPresent()
                && responseSchemaInfo.isInUserMessage().get())
            throw new RuntimeException(
                    "The %s placeholder cannot be used if the property quarkus.langchain4j.response-schema is set to false. Found in: %s"
                            .formatted(ResponseSchemaUtil.placeholder(), method.declaringClass()));

        Optional<Integer> memoryIdParamPosition = gatherMemoryIdParamPosition(method);
        Optional<String> sharedMemoryName = gatherSharedMemoryName(method);
        Optional<Integer> overrideChatModelParamPosition = gatherOverrideChatModelParameterPosition(method);
        Optional<AiServiceMethodCreateInfo.MetricsTimedInfo> metricsTimedInfo = gatherMetricsTimedInfo(method,
                addMicrometerMetrics);
        Optional<AiServiceMethodCreateInfo.MetricsCountedInfo> metricsCountedInfo = gatherMetricsCountedInfo(method,
                addMicrometerMetrics);
        Optional<AiServiceMethodCreateInfo.SpanInfo> spanInfo = gatherSpanInfo(method, index, addOpenTelemetrySpans,
                chatRequestParametersParamPosition, overrideChatModelParamPosition);
        Map<String, AnnotationLiteral<?>> methodToolClassInfo = skipToolBoxPredicate.test(method)
                ? Collections.emptyMap()
                : gatherMethodToolInfo(method, index,
                        toolQualifierProviders.stream().map(
                                ToolQualifierProvider.BuildItem::getProvider).toList());
        if ((serviceClassToolBox != null) && !skipToolBoxPredicate.test(method)) {
            // method specific tools replace the tools of the service at runtime, so a method using the service class as
            // a tool box also gets the tools of the service, unless it declares a @ToolBox of its own
            if (methodToolClassInfo.isEmpty()) {
                for (ClassInfo serviceTool : serviceTools) {
                    methodToolClassInfo.put(serviceTool.name().toString(),
                            toolQualifier(serviceTool, toolQualifierProviders));
                }
            }
            methodToolClassInfo.put(serviceClassToolBox.name().toString(),
                    toolQualifier(serviceClassToolBox, toolQualifierProviders));
        }

        List<String> methodMcpClientNames = gatherMethodMcpClientNames(method);
        List<String> methodSkillNames = gatherMethodSkillNames(method, skipToolBoxPredicate);
        String accumulatorClassName = AiServicesMethodBuildItem.gatherAccumulator(method);
        String responseAugmenterClassName = AiServicesMethodBuildItem.gatherResponseAugmenter(method);

        //  Detect if tools execution may block the caller thread. After executing tools, the streaming handler writes
        //  the results to the chat memory and reads it to build the next request: a blocking chat memory requires a
        //  worker thread too.
        boolean switchToWorkerThreadForToolExecution = chatMemoryMayBlock
                || detectIfToolExecutionRequiresAWorkerThread(method, tools,
                        methodToolClassInfo.keySet(), methodMcpClientNames, index);

        TypeArgMapper typeArgMapper = new TypeArgMapper(method.declaringClass(), index);
        // Flow methods are mirrored as Multi<String>/Multi<ChatEvent> methods at runtime, the produced stream is
        // converted back to a Flow by the runtime
        var effectiveReturnType = kotlinFlow
                ? org.jboss.jandex.ParameterizedType.create(DotName.createSimple(Multi.class),
                        new Type[] { kotlinFlowElementType(method) }, null)
                : kotlinEffectiveReturnType(method);
        var methodReturnTypeSignature = typeSignature(effectiveReturnType, typeArgMapper);

        List<AiServiceMethodCreateInfo.ParameterInfo> parameterInfoList = new ArrayList<>();
        for (MethodParameterInfo p : method.parameters()) {
            if (kotlinSuspend && p.position() == method.parametersCount() - 1) {
                // the trailing Continuation parameter of a suspend function is not an AI service method argument
                continue;
            }
            parameterInfoList.add(new AiServiceMethodCreateInfo.ParameterInfo(p.name(),
                    typeSignature(p.type(), typeArgMapper),
                    p.declaredAnnotations().stream().map(an -> an.name().toString()).collect(
                            Collectors.toSet())));
        }

        return new AiServiceMethodCreateInfo(method.declaringClass().name().toString(), method.name(), parameterInfoList,
                systemMessageInfo,
                userMessageInfo, memoryIdParamPosition, sharedMemoryName, requiresModeration, methodReturnTypeSignature,
                overrideChatModelParamPosition, chatRequestParametersParamPosition,
                metricsTimedInfo, metricsCountedInfo, spanInfo, responseSchemaInfo,
                methodToolClassInfo, methodMcpClientNames, methodSkillNames, switchToWorkerThreadForToolExecution,
                chatMemoryMayBlock, accumulatorClassName, responseAugmenterClassName, gatherInputGuardrails(method),
                gatherOutputGuardrails(method, methodReturnTypeSignature), kotlinSuspend, kotlinFlow);
    }

    private static InputGuardrailsLiteral gatherInputGuardrails(MethodInfo method) {
        return new InputGuardrailsLiteral(
                gatherGuardrails(getGuardrailsAnnotation(method, LangChain4jDotNames.INPUT_GUARDRAILS)));
    }

    private static OutputGuardrailsLiteral gatherOutputGuardrails(MethodInfo method, String methodReturnTypeSignature) {
        var annotationInstance = getGuardrailsAnnotation(method, LangChain4jDotNames.OUTPUT_GUARDRAILS);
        var methodReturnsMulti = TypeUtil.isMultiOrFlowPublisher(TypeSignatureParser.parse(methodReturnTypeSignature));
        var maxRetriesAsSetByConfig = annotationInstance
                .map(v -> v.value("maxRetries"))
                .map(AnnotationValue::asInt)
                .or(() -> ConfigProvider.getConfig().getOptionalValue("quarkus.langchain4j.guardrails.max-retries",
                        Integer.class))
                .orElse(GuardrailsConfig.MAX_RETRIES_DEFAULT);

        // If the method returns a Multi, then we don't want the guardrail service to perform any retries on its own
        // Instead we'll store the value as a config value and we'll have the multi itself perform the retries
        // based on the number of retries configured, either on the annotation or set through config
        return new OutputGuardrailsLiteral(
                gatherGuardrails(annotationInstance),
                methodReturnsMulti ? 0 : maxRetriesAsSetByConfig,
                maxRetriesAsSetByConfig);
    }

    private static Optional<AnnotationInstance> getGuardrailsAnnotation(MethodInfo methodInfo, DotName annotation) {
        return Optional.ofNullable(methodInfo.annotation(annotation))
                .or(() -> getGuardrailsAnnotation(methodInfo.declaringClass(), annotation));
    }

    private static Optional<AnnotationInstance> getGuardrailsAnnotation(ClassInfo classInfo, DotName annotation) {
        return Optional.ofNullable(classInfo.declaredAnnotation(annotation));
    }

    private static Stream<Type> gatherGuardrailsStream(Optional<AnnotationInstance> annotation) {
        return annotation
                .map(AnnotationInstance::value)
                .map(AnnotationValue::asClassArray)
                .map(Arrays::stream)
                .orElseGet(Stream::of)
                .distinct();
    }

    private static List<String> gatherGuardrails(Optional<AnnotationInstance> annotation) {
        return gatherGuardrailsStream(annotation)
                .map(t -> t.name().toString())
                .toList();
    }

    private Optional<JsonSchema> jsonSchemaFrom(java.lang.reflect.Type returnType) {
        if (isMultiOrFlowPublisher(returnType)) {
            return Optional.empty();
        }
        // ServiceOutputParser supports collections; JsonSchemas.jsonSchemaFrom only handles POJOs.
        // Some AI-service return types (e.g. agentic AgenticScope) are not schema-mappable — treat
        // that as "no schema" rather than failing the whole build (#943 must not break agentic/mcp).
        try {
            return SERVICE_OUTPUT_PARSER.jsonSchema(returnType);
        } catch (UnsupportedFeatureException | IllegalArgumentException | IllegalStateException e) {
            return Optional.empty();
        }
    }

    private boolean detectIfToolExecutionRequiresAWorkerThread(MethodInfo method, List<ToolMethodBuildItem> tools,
            Collection<String> methodToolClassNames, List<String> mcpClientNames, IndexView index) {
        List<String> allTools = new ArrayList<>(methodToolClassNames);
        DotName toolProviderClassDotName = null;
        // We need to combine it with the tools that are registered globally - unfortunately, we don't have access to the AI service here, so, re-parsing.
        AnnotationInstance annotation = method.declaringClass().annotation(REGISTER_AI_SERVICES);
        if (annotation != null) {
            AnnotationValue value = annotation.value("tools");
            if (value != null) {
                allTools.addAll(Arrays.stream(value.asClassArray()).map(t -> t.name().toString()).toList());
            }
            // Extract toolProviderSupplier from annotation
            AnnotationValue toolProviderValue = annotation.value("toolProviderSupplier");
            if (toolProviderValue != null) {
                toolProviderClassDotName = toolProviderValue.asClass().name();
            }
        }
        return detectAiServiceMethodThanNeedToBeDispatchedOnWorkerThread(method, allTools, tools, toolProviderClassDotName,
                mcpClientNames, index);
    }

    private void validateReturnType(MethodInfo method) {
        Type returnType = method.returnType();
        Type.Kind returnTypeKind = returnType.kind();
        if (returnTypeKind == Type.Kind.VOID) {
            throw illegalConfiguration("Return type of method '%s' cannot be void", method);
        }
        if ((returnTypeKind != Type.Kind.CLASS) && (returnTypeKind != Type.Kind.PRIMITIVE)
                && (returnTypeKind != Type.Kind.PARAMETERIZED_TYPE)) {
            throw illegalConfiguration("Unsupported type of method '%s", method);
        }

    }

    private java.lang.reflect.Type javaLangReturnType(MethodInfo method) {
        try {
            Class<?> declaringClass = Class.forName(method.declaringClass().name().toString(), false,
                    Thread.currentThread().getContextClassLoader());
            List<Class<?>> methodParamTypes = new ArrayList<>(method.parametersCount());
            for (Type methodParamType : method.parameterTypes()) {
                methodParamTypes.add(JandexUtil.load(methodParamType, Thread.currentThread().getContextClassLoader()));
            }
            var declaredMethod = declaringClass.getDeclaredMethod(method.name(),
                    methodParamTypes.toArray(EMPTY_CLASS_ARRAY));
            if (isKotlinSuspend(method)) {
                // the real return type of a suspend function is the type argument of the trailing Continuation parameter
                return kotlinSuspendReturnType(declaredMethod);
            }
            return declaredMethod.getGenericReturnType();
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A Kotlin {@code suspend} function is compiled to a method taking a trailing
     * {@code kotlin.coroutines.Continuation} parameter and returning {@code java.lang.Object}.
     */
    static boolean isKotlinSuspend(MethodInfo method) {
        int parametersCount = method.parametersCount();
        return parametersCount > 0 && KOTLIN_CONTINUATION.equals(method.parameterType(parametersCount - 1).name())
                && method.parameterType(parametersCount - 1).kind() == Type.Kind.PARAMETERIZED_TYPE;
    }

    /**
     * Returns the type the method actually returns: for suspend functions this is the type argument of the trailing
     * {@code Continuation} parameter, for other methods the declared return type.
     */
    private static Type kotlinEffectiveReturnType(MethodInfo method) {
        return isKotlinSuspend(method) ? kotlinSuspendReturnType(method) : method.returnType();
    }

    private static Type kotlinSuspendReturnType(MethodInfo method) {
        return unwrapWildcard(method.parameterType(method.parametersCount() - 1)
                .asParameterizedType().arguments().get(0));
    }

    private static java.lang.reflect.Type kotlinSuspendReturnType(java.lang.reflect.Method method) {
        java.lang.reflect.Type[] genericParameterTypes = method.getGenericParameterTypes();
        java.lang.reflect.Type continuation = genericParameterTypes[genericParameterTypes.length - 1];
        if (continuation instanceof java.lang.reflect.ParameterizedType parameterized
                && parameterized.getActualTypeArguments().length == 1) {
            return unwrapWildcard(parameterized.getActualTypeArguments()[0]);
        }
        return Object.class;
    }

    private static Type unwrapWildcard(Type type) {
        if (type.kind() == Type.Kind.WILDCARD_TYPE) {
            Type superBound = type.asWildcardType().superBound();
            return superBound != null ? superBound : type.asWildcardType().extendsBound();
        }
        return type;
    }

    private static java.lang.reflect.Type unwrapWildcard(java.lang.reflect.Type type) {
        if (type instanceof java.lang.reflect.WildcardType wildcardType) {
            java.lang.reflect.Type[] lowerBounds = wildcardType.getLowerBounds();
            return lowerBounds.length > 0 ? lowerBounds[0] : wildcardType.getUpperBounds()[0];
        }
        return type;
    }

    /**
     * Kotlin {@code Flow} return types are handled like {@code Multi} ones, except that the value handed back to the
     * caller is a {@code Flow} converted from the {@code Multi} produced by the runtime.
     */
    static boolean isKotlinFlow(Type returnType) {
        return KOTLIN_FLOW.equals(returnType.name());
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, Thread.currentThread().getContextClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private static Type kotlinFlowElementType(MethodInfo method) {
        Type returnType = kotlinEffectiveReturnType(method);
        if (returnType.kind() != Type.Kind.PARAMETERIZED_TYPE
                || returnType.asParameterizedType().arguments().get(0).kind() != Type.Kind.CLASS) {
            throw illegalConfigurationForMethod(
                    "Only Flow<String> and Flow<ChatEvent> are supported as a Flow return type", method);
        }
        return returnType.asParameterizedType().arguments().get(0);
    }

    private String typeSignature(Type returnType, TypeArgMapper typeArgMapper) {
        return AsmUtil.getSignature(returnType, typeArgMapper);
    }

    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    private List<TemplateParameterInfo> gatherTemplateParamInfo(MethodInfo method,
            Collection<Predicate<AnnotationInstance>> allowedPredicates,
            Collection<Predicate<AnnotationInstance>> ignoredPredicates,
            Optional<Integer> chatRequestParametersParamPosition) {
        if (method.parameters().isEmpty()) {
            return Collections.emptyList();
        }

        List<TemplateParameterInfo> templateParams = new ArrayList<>();
        for (MethodParameterInfo param : method.parameters()) {
            if (isKotlinContinuationParameter(method, param)) {
                continue;
            }
            if (chatRequestParametersParamPosition.isPresent()
                    && param.position() == chatRequestParametersParamPosition.get()) {
                continue;
            }

            if (isParameterAllowedAsTemplateVariable(param, allowedPredicates, ignoredPredicates)) {
                templateParams.add(new TemplateParameterInfo(param.position(), param.name()));
            } else {
                AnnotationInstance vInstance = param.annotation(V);
                if (vInstance != null) {
                    AnnotationValue value = vInstance.value();
                    if (value != null) {
                        templateParams.add(new TemplateParameterInfo(param.position(), value.asString()));
                    }
                }
            }
        }

        if (!templateParams.isEmpty() && templateParams.stream().map(TemplateParameterInfo::name).allMatch(Objects::isNull)) {
            if (!method.declaringClass().name().toString().startsWith("dev.langchain4j")) { // ignore langchain4j support classes
                log.warn(
                        "The application has been compiled without the '-parameters' being set flag on javac. Make sure your build tool is configured to pass this flag to javac, otherwise Quarkus LangChain4j is unlikely to work properly without it.");
            }

        }

        if ((templateParams.size() == 1) && (effectiveParametersCount(method) == 1)) {
            // the special 'it' param is supported when the method only has one parameter
            templateParams.add(new TemplateParameterInfo(0, "it"));
        }

        return templateParams;
    }

    /**
     * The trailing {@code Continuation} parameter of a Kotlin suspend function is not an AI service method argument.
     */
    static boolean isKotlinContinuationParameter(MethodInfo method, MethodParameterInfo param) {
        return isKotlinSuspend(method) && param.position() == method.parametersCount() - 1;
    }

    static int effectiveParametersCount(MethodInfo method) {
        return isKotlinSuspend(method) ? method.parametersCount() - 1 : method.parametersCount();
    }

    private boolean isParameterAllowedAsTemplateVariable(
            MethodParameterInfo param, Collection<Predicate<AnnotationInstance>> allowedPredicates,
            Collection<Predicate<AnnotationInstance>> ignoredPredicates) {
        if (param.type().name().equals(INVOCATION_PARAMETERS) || param.type().name().equals(TOOL_APPROVAL_RESPONSE)) {
            return false;
        }

        Collection<MethodParameterAsTemplateVariableAllowance> allowances = param.annotations().stream().map(anno -> {

            String annotationName = anno.name().toString();

            if (allowedPredicates.stream().anyMatch(predicate -> predicate.test(anno))) {
                // Any annotation matching one of the allowed predicates forcedly enable param as template variable
                log.debugf("Annotation %s matches an allowed predicate, parameter could be used as template variable.",
                        annotationName);
                return FORCE_ALLOW;
            } else if (ignoredPredicates.stream().anyMatch(predicate -> predicate.test(anno))) {
                // Any annotation matching one of the ignored predicates is ignored
                log.debugf(
                        "Annotation %s matches an ignored predicate, remaining annotations decide parameter allowance as template variable.",
                        annotationName);
                return IGNORE;
            }

            // Remaining annotations are denied, unless co-located to an allowed annotation
            log.debugf(
                    "Annotation %s doesn't match any predicate, parameter could not be used as template variable unless force allowed by another annotation.",
                    annotationName);
            return OPTIONAL_DENY;
        }).collect(Collectors.toSet());

        return allowances.contains(FORCE_ALLOW) || !allowances.contains(OPTIONAL_DENY);
    }

    private Optional<AiServiceMethodCreateInfo.TemplateInfo> gatherSystemMessageInfo(MethodInfo method,
            List<TemplateParameterInfo> templateParams) {
        AnnotationInstance instance = method.annotation(LangChain4jDotNames.SYSTEM_MESSAGE);
        if (instance == null) { // try and see if the class is annotated with @SystemMessage
            instance = method.declaringClass().declaredAnnotation(LangChain4jDotNames.SYSTEM_MESSAGE);
        }
        if (instance != null) {
            String systemMessageTemplate = TemplateUtil.getTemplateFromAnnotationInstance(instance);
            if (systemMessageTemplate.isEmpty()) {
                throw illegalConfigurationForMethod("@SystemMessage's template parameter cannot be empty", method);
            }

            // TODO: we should probably add a lot more template validation here
            return Optional.of(
                    AiServiceMethodCreateInfo.TemplateInfo.fromText(
                            systemMessageTemplate,
                            TemplateParameterInfo.toNameToArgsPositionMap(templateParams)));
        }
        return Optional.empty();
    }

    private static Optional<String> gatherSharedMemoryName(MethodInfo method) {
        AnnotationInstance instance = method.declaredAnnotation(LangChain4jDotNames.SHARED_MEMORY);
        if (instance == null) {
            instance = method.declaringClass().declaredAnnotation(LangChain4jDotNames.SHARED_MEMORY);
        }
        if (instance == null) {
            return Optional.empty();
        }
        AnnotationValue value = instance.value();
        String name = value != null ? value.asString() : SharedMemory.DEFAULT;
        if (name.isBlank()) {
            throw new IllegalConfigurationException("The value of @SharedMemory cannot be blank. Offending method is '"
                    + method.declaringClass().name() + "#" + method.name() + "'");
        }
        return Optional.of(name);
    }

    private Optional<Integer> gatherMemoryIdParamPosition(MethodInfo method) {
        return method.annotations(LangChain4jDotNames.MEMORY_ID).stream().filter(IS_METHOD_PARAMETER_ANNOTATION)
                .map(METHOD_PARAMETER_POSITION_FUNCTION)
                .findFirst();
    }

    private Optional<Integer> gatherOverrideChatModelParameterPosition(MethodInfo method) {
        var result = method.annotations(LangChain4jDotNames.MODEL_NAME).stream().filter(IS_METHOD_PARAMETER_ANNOTATION)
                .map(METHOD_PARAMETER_POSITION_FUNCTION)
                .findFirst();
        if (result.isPresent()) {
            if (!DotNames.STRING.equals(method.parameterTypes().get(result.get()).name())) {
                throw illegalConfigurationForMethod("Method parameters annotated with @ModelName can only be of type 'String'",
                        method);
            }
        }
        return result;
    }

    private Optional<Integer> gatherChatRequestParametersParamPosition(MethodInfo method) {
        Optional<Integer> result = Optional.empty();
        for (int i = 0; i < method.parametersCount(); i++) {
            if (method.parameterType(i).name().equals(CHAT_REQUEST_PARAMETERS)) {
                if (result.isPresent()) {
                    throw illegalConfigurationForMethod(
                            "Only one parameter of type ChatRequestParameters is allowed", method);
                }
                result = Optional.of(i);
            }
        }
        return result;
    }

    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    private AiServiceMethodCreateInfo.UserMessageInfo gatherUserMessageInfo(MethodInfo method,
            IndexView index,
            List<TemplateParameterInfo> templateParams,
            Optional<AiServiceMethodCreateInfo.TemplateInfo> systemMessageInfo,
            Predicate<MethodInfo> fallbackToDummyUserMesage,
            Optional<Integer> chatRequestParametersParamPosition) {

        Optional<Integer> userNameParamPosition = method.annotations(LangChain4jDotNames.USER_NAME).stream().filter(
                IS_METHOD_PARAMETER_ANNOTATION).map(METHOD_PARAMETER_POSITION_FUNCTION).findFirst();
        Optional<Integer> imageParamPosition = determineImageParamPosition(method);
        if (imageParamPosition.isPresent()) {
            MethodParameterInfo imageUrlParam = method.parameters().get(imageParamPosition.get());
            validateImageUrlParam(imageUrlParam);
        }
        Optional<Integer> audioParamPosition = determineAudioParamPosition(method);
        if (audioParamPosition.isPresent()) {
            MethodParameterInfo audioUrlParam = method.parameters().get(audioParamPosition.get());
            validateAudioUrlParam(audioUrlParam);
        }
        Optional<Integer> pdfParamPosition = determinePdfParamPosition(method);
        if (pdfParamPosition.isPresent()) {
            MethodParameterInfo pdfUrlParam = method.parameters().get(pdfParamPosition.get());
            validatePdfUrlParam(pdfUrlParam);
        }
        Optional<Integer> videoParamPosition = determineVideoParamPosition(method);
        if (videoParamPosition.isPresent()) {
            MethodParameterInfo videoUrlParam = method.parameters().get(videoParamPosition.get());
            validateVideoUrlParam(videoUrlParam);
        }

        AnnotationInstance userMessageInstance = method.declaredAnnotation(LangChain4jDotNames.USER_MESSAGE);
        if (userMessageInstance != null) {
            String userMessageTemplate = TemplateUtil.getTemplateFromAnnotationInstance(userMessageInstance);

            if (userMessageTemplate.contains("{{it}}")) {
                if (effectiveParametersCount(method) != 1) {
                    throw illegalConfigurationForMethod(
                            "Error: The {{it}} placeholder is present but the method does not have exactly one parameter. " +
                                    "Please ensure that methods using the {{it}} placeholder have exactly one parameter",
                            method);
                }
            }

            // TODO: we should probably add a lot more template validation here
            return AiServiceMethodCreateInfo.UserMessageInfo.fromTemplate(
                    AiServiceMethodCreateInfo.TemplateInfo.fromText(userMessageTemplate,
                            TemplateParameterInfo.toNameToArgsPositionMap(templateParams)),
                    userNameParamPosition);
        } else {
            Optional<AnnotationInstance> userMessageOnMethodParam = method.annotations(LangChain4jDotNames.USER_MESSAGE)
                    .stream()
                    .filter(IS_METHOD_PARAMETER_ANNOTATION).findFirst();
            if (userMessageOnMethodParam.isPresent()) {
                if (DotNames.STRING.equals(userMessageOnMethodParam.get().target().asMethodParameter().type().name())
                        && !templateParams.isEmpty()) {
                    return AiServiceMethodCreateInfo.UserMessageInfo.fromTemplate(
                            AiServiceMethodCreateInfo.TemplateInfo.fromMethodParam(
                                    Short.valueOf(userMessageOnMethodParam.get().target().asMethodParameter().position())
                                            .intValue(),
                                    TemplateParameterInfo.toNameToArgsPositionMap(templateParams)),
                            userNameParamPosition);
                } else {
                    return AiServiceMethodCreateInfo.UserMessageInfo.fromMethodParam(
                            userMessageOnMethodParam.get().target().asMethodParameter().position(),
                            userNameParamPosition, TemplateParameterInfo.toNameToArgsPositionMap(templateParams));
                }
            } else {
                Set<String> templateParamNames = Collections.EMPTY_SET;
                if (systemMessageInfo.isPresent() && systemMessageInfo.get().text().isPresent()) {
                    templateParamNames = TemplateUtil.parts(systemMessageInfo.get().text().get()).stream()
                            .flatMap(l -> l.stream().map(
                                    Expression.Part::getName))
                            .collect(Collectors.toSet());
                }
                int userMessageParamPosition = -1;
                int undefinedParams = 0;
                for (int i = 0; i < method.parametersCount(); i++) {
                    MethodParameterInfo parameter = method.parameters().get(i);
                    if (isKotlinContinuationParameter(method, parameter)) {
                        continue;
                    }
                    if (templateParamNames.contains(parameter.name())) {
                        continue;
                    } else if (userNameParamPosition.isPresent() && i == userNameParamPosition.get()) {
                        continue;
                    } else if (imageParamPosition.isPresent() && i == imageParamPosition.get()) {
                        continue;
                    } else if (audioParamPosition.isPresent() && i == audioParamPosition.get()) {
                        continue;
                    } else if (pdfParamPosition.isPresent() && i == pdfParamPosition.get()) {
                        continue;
                    } else if (videoParamPosition.isPresent() && i == videoParamPosition.get()) {
                        continue;
                    } else if (parameter.type().name().equals(INVOCATION_PARAMETERS)) {
                        continue;
                    } else if (parameter.type().name().equals(TOOL_APPROVAL_RESPONSE)) {
                        // a resume method: it continues a suspended invocation, and has no user message
                        continue;
                    } else if (chatRequestParametersParamPosition.isPresent()
                            && i == chatRequestParametersParamPosition.get()) {
                        continue;
                    } else if (parameter.hasAnnotation(LangChain4jDotNames.MEMORY_ID)) {
                        continue;
                    } else if (isContentParam(parameter, index)) {
                        // Content arguments are appended to the user message as-is at runtime,
                        // so they must not be stringified into the user message text.
                        // This mirrors LangChain4j's findUserMessageTemplateFromTheOnlyArgument.
                        continue;
                    }
                    undefinedParams++;
                    if (undefinedParams > 1) {
                        if (fallbackToDummyUserMesage.test(method)) {
                            return AiServiceMethodCreateInfo.UserMessageInfo.fromTemplate(
                                    AiServiceMethodCreateInfo.TemplateInfo.fromText("", Map.of()), Optional.empty());
                        }

                        throw illegalConfigurationForMethod(
                                "For methods with multiple parameters, each parameter must be annotated with @V (or match an template parameter by name), @UserMessage, @UserName or @MemoryId",
                                method);
                    }
                    userMessageParamPosition = i;
                }
                if (userMessageParamPosition == -1) {
                    // There is no user message
                    return new AiServiceMethodCreateInfo.UserMessageInfo(Optional.empty(), Optional.empty(),
                            userNameParamPosition, TemplateParameterInfo.toNameToArgsPositionMap(templateParams));
                } else {
                    return AiServiceMethodCreateInfo.UserMessageInfo.fromMethodParam(userMessageParamPosition,
                            userNameParamPosition, TemplateParameterInfo.toNameToArgsPositionMap(templateParams));

                }
            }
        }
    }

    private static Optional<Integer> determineImageParamPosition(MethodInfo method) {
        Optional<Integer> result = method.annotations(LangChain4jDotNames.IMAGE_URL).stream().filter(
                IS_METHOD_PARAMETER_ANNOTATION).map(METHOD_PARAMETER_POSITION_FUNCTION).findFirst();
        if (result.isPresent()) {
            return result;
        }
        // we don't need @ImageUrl if the parameter is of type Image or List<Image>
        return method.parameters().stream()
                .filter(pi -> pi.type().name().equals(LangChain4jDotNames.IMAGE)
                        || isListOf(pi.type(), LangChain4jDotNames.IMAGE))
                .map(pi -> (int) pi.position()).findFirst();
    }

    private static Optional<Integer> determineAudioParamPosition(MethodInfo method) {
        Optional<Integer> result = method.annotations(LangChain4jDotNames.AUDIO_URL).stream().filter(
                IS_METHOD_PARAMETER_ANNOTATION).map(METHOD_PARAMETER_POSITION_FUNCTION).findFirst();
        if (result.isPresent()) {
            return result;
        }
        // we don't need @AudioUrl if the parameter is of type Audio or List<Audio>
        return method.parameters().stream()
                .filter(pi -> pi.type().name().equals(LangChain4jDotNames.AUDIO)
                        || isListOf(pi.type(), LangChain4jDotNames.AUDIO))
                .map(pi -> (int) pi.position()).findFirst();
    }

    private static Optional<Integer> determinePdfParamPosition(MethodInfo method) {
        Optional<Integer> result = method.annotations(LangChain4jDotNames.PDF_URL).stream().filter(
                IS_METHOD_PARAMETER_ANNOTATION).map(METHOD_PARAMETER_POSITION_FUNCTION).findFirst();
        if (result.isPresent()) {
            return result;
        }
        // we don't need @PdfUrl if the parameter is of type PdfFile or List<PdfFile>
        return method.parameters().stream()
                .filter(pi -> pi.type().name().equals(LangChain4jDotNames.PDF_FILE)
                        || isListOf(pi.type(), LangChain4jDotNames.PDF_FILE))
                .map(pi -> (int) pi.position()).findFirst();
    }

    private static Optional<Integer> determineVideoParamPosition(MethodInfo method) {
        Optional<Integer> result = method.annotations(LangChain4jDotNames.VIDEO_URL).stream().filter(
                IS_METHOD_PARAMETER_ANNOTATION).map(METHOD_PARAMETER_POSITION_FUNCTION).findFirst();
        if (result.isPresent()) {
            return result;
        }
        // we don't need @VideoUrl if the parameter is of type Video or List<Video>
        return method.parameters().stream()
                .filter(pi -> pi.type().name().equals(LangChain4jDotNames.VIDEO)
                        || isListOf(pi.type(), LangChain4jDotNames.VIDEO))
                .map(pi -> (int) pi.position()).findFirst();
    }

    /**
     * Is the given parameter a {@link dev.langchain4j.data.message.Content} (or a {@code List} of them)?
     * Such parameters are appended to the user message as content at runtime, so they must not be
     * selected as the parameter whose {@code toString()} forms the user message text.
     */
    private static boolean isContentParam(MethodParameterInfo parameter, IndexView index) {
        Type type = parameter.type();
        if (isContentType(type.name(), index)) {
            return true;
        }
        if (type.kind() == Type.Kind.PARAMETERIZED_TYPE) {
            ParameterizedType parameterizedType = type.asParameterizedType();
            if (DotNames.LIST.equals(parameterizedType.name()) && parameterizedType.arguments().size() == 1) {
                return isContentType(parameterizedType.arguments().get(0).name(), index);
            }
        }
        return false;
    }

    private static boolean isContentType(DotName typeName, IndexView index) {
        if (LangChain4jDotNames.CONTENT.equals(typeName)) {
            return true;
        }
        return index.getAllKnownImplementors(LangChain4jDotNames.CONTENT).stream()
                .anyMatch(classInfo -> classInfo.name().equals(typeName));
    }

    private static boolean isListOf(org.jboss.jandex.Type type, DotName elementType) {
        if (type.kind() == org.jboss.jandex.Type.Kind.PARAMETERIZED_TYPE) {
            ParameterizedType pt = type.asParameterizedType();
            return DotNames.LIST.equals(pt.name())
                    && pt.arguments().size() == 1
                    && pt.arguments().get(0).name().equals(elementType);
        }
        return false;
    }

    private void validateImageUrlParam(MethodParameterInfo param) {
        if (param == null) {
            throw new IllegalArgumentException("Unhandled @ImageUrl annotation");
        }
        Type type = param.type();
        DotName typeName = type.name();
        if (typeName.equals(DotNames.STRING) || typeName.equals(DotNames.URI) || typeName.equals(DotNames.URL)
                || typeName.equals(LangChain4jDotNames.IMAGE)
                || isListOf(type, LangChain4jDotNames.IMAGE)) {
            return;
        }
        throw new IllegalArgumentException("Unhandled @ImageUrl type '" + type.name() + "'");
    }

    private void validateAudioUrlParam(MethodParameterInfo param) {
        if (param == null) {
            throw new IllegalArgumentException("Unhandled @AudioUrl annotation");
        }
        Type type = param.type();
        DotName typeName = type.name();
        if (typeName.equals(DotNames.STRING) || typeName.equals(DotNames.URI) || typeName.equals(DotNames.URL)
                || typeName.equals(LangChain4jDotNames.AUDIO)
                || isListOf(type, LangChain4jDotNames.AUDIO)) {
            return;
        }
        throw new IllegalArgumentException("Unhandled @AudioUrl type '" + type.name() + "'");
    }

    private void validatePdfUrlParam(MethodParameterInfo param) {
        if (param == null) {
            throw new IllegalArgumentException("Unhandled @PdfUrl annotation");
        }
        Type type = param.type();
        DotName typeName = type.name();
        if (typeName.equals(DotNames.STRING) || typeName.equals(DotNames.URI) || typeName.equals(DotNames.URL)
                || typeName.equals(LangChain4jDotNames.PDF_FILE)
                || isListOf(type, LangChain4jDotNames.PDF_FILE)) {
            return;
        }
        throw new IllegalArgumentException("Unhandled @PdfUrl type '" + type.name() + "'");
    }

    private void validateVideoUrlParam(MethodParameterInfo param) {
        if (param == null) {
            throw new IllegalArgumentException("Unhandled @VideoUrl annotation");
        }
        Type type = param.type();
        DotName typeName = type.name();
        if (typeName.equals(DotNames.STRING) || typeName.equals(DotNames.URI) || typeName.equals(DotNames.URL)
                || typeName.equals(LangChain4jDotNames.VIDEO)
                || isListOf(type, LangChain4jDotNames.VIDEO)) {
            return;
        }
        throw new IllegalArgumentException("Unhandled @VideoUrl type '" + type.name() + "'");
    }

    private Optional<AiServiceMethodCreateInfo.MetricsTimedInfo> gatherMetricsTimedInfo(MethodInfo method,
            boolean addMicrometerMetrics) {
        if (!addMicrometerMetrics) {
            return Optional.empty();
        }

        String name = METRICS_DEFAULT_NAME + ".timed";
        List<String> tags = defaultMetricsTags(method);

        AnnotationInstance timedInstance = method.annotation(MICROMETER_TIMED);
        if (timedInstance == null) {
            timedInstance = method.declaringClass().declaredAnnotation(MICROMETER_TIMED);
        }

        if (timedInstance == null) {
            // we default to having all AiServices being timed
            return Optional.of(new AiServiceMethodCreateInfo.MetricsTimedInfo.Builder(name)
                    .setExtraTags(tags.toArray(EMPTY_STRING_ARRAY)).build());
        }

        AnnotationValue nameValue = timedInstance.value();
        if (nameValue != null) {
            String nameStr = nameValue.asString();
            if (nameStr != null && !nameStr.isEmpty()) {
                name = nameStr;
            }
        }

        var builder = new AiServiceMethodCreateInfo.MetricsTimedInfo.Builder(name);

        AnnotationValue extraTagsValue = timedInstance.value("extraTags");
        if (extraTagsValue != null) {
            tags.addAll(Arrays.asList(extraTagsValue.asStringArray()));
        }
        builder.setExtraTags(tags.toArray(EMPTY_STRING_ARRAY));

        AnnotationValue longTaskValue = timedInstance.value("longTask");
        if (longTaskValue != null) {
            builder.setLongTask(longTaskValue.asBoolean());
        }

        AnnotationValue percentilesValue = timedInstance.value("percentiles");
        if (percentilesValue != null) {
            builder.setPercentiles(percentilesValue.asDoubleArray());
        }

        AnnotationValue histogramValue = timedInstance.value("histogram");
        if (histogramValue != null) {
            builder.setHistogram(histogramValue.asBoolean());
        }

        AnnotationValue descriptionValue = timedInstance.value("description");
        if (descriptionValue != null) {
            builder.setDescription(descriptionValue.asString());
        }

        return Optional.of(builder.build());
    }

    private Optional<AiServiceMethodCreateInfo.MetricsCountedInfo> gatherMetricsCountedInfo(MethodInfo method,
            boolean addMicrometerMetrics) {
        if (!addMicrometerMetrics) {
            return Optional.empty();
        }

        String name = METRICS_DEFAULT_NAME + ".counted";
        List<String> tags = defaultMetricsTags(method);

        AnnotationInstance timedInstance = method.annotation(MICROMETER_COUNTED);
        if (timedInstance == null) {
            timedInstance = method.declaringClass().declaredAnnotation(MICROMETER_COUNTED);
        }

        if (timedInstance == null) {
            // we default to having all AiServices being timed
            return Optional.of(new AiServiceMethodCreateInfo.MetricsCountedInfo.Builder(name)
                    .setExtraTags(tags.toArray(EMPTY_STRING_ARRAY)).build());
        }

        AnnotationValue nameValue = timedInstance.value();
        if (nameValue != null) {
            String nameStr = nameValue.asString();
            if (nameStr != null && !nameStr.isEmpty()) {
                name = nameStr;
            }
        }

        var builder = new AiServiceMethodCreateInfo.MetricsCountedInfo.Builder(name);

        AnnotationValue extraTagsValue = timedInstance.value("extraTags");
        if (extraTagsValue != null) {
            tags.addAll(Arrays.asList(extraTagsValue.asStringArray()));
        }
        builder.setExtraTags(tags.toArray(EMPTY_STRING_ARRAY));

        AnnotationValue recordFailuresOnlyValue = timedInstance.value("recordFailuresOnly");
        if (recordFailuresOnlyValue != null) {
            builder.setRecordFailuresOnly(recordFailuresOnlyValue.asBoolean());
        }

        AnnotationValue descriptionValue = timedInstance.value("description");
        if (descriptionValue != null) {
            builder.setDescription(descriptionValue.asString());
        }

        return Optional.of(builder.build());
    }

    private List<String> defaultMetricsTags(MethodInfo method) {
        List<String> tags = new ArrayList<>(4);
        tags.add("aiservice");
        tags.add(method.declaringClass().name().withoutPackagePrefix());
        tags.add("method");
        tags.add(method.name());
        return tags;
    }

    private Optional<AiServiceMethodCreateInfo.SpanInfo> gatherSpanInfo(MethodInfo method, IndexView index,
            boolean addOpenTelemetrySpans, Optional<Integer> chatRequestParametersParamPosition,
            Optional<Integer> overrideChatModelParamPosition) {
        if (addOpenTelemetrySpans) {
            return Optional.of(new AiServiceMethodCreateInfo.SpanInfo(defaultAiServiceSpanName(method),
                    gatherRecordedParameters(method, index, chatRequestParametersParamPosition,
                            overrideChatModelParamPosition),
                    spanResultKind(method.returnType())));
        }
        return Optional.empty();
    }

    /**
     * The parameters whose arguments are call data: all of them except the ones the framework consumes itself (the
     * memory id, the user name, the media and {@code Content} parameters, {@code InvocationParameters} and
     * {@code ChatRequestParameters}) and the {@code @ModelName} override.
     */
    private static List<AiServiceMethodCreateInfo.RecordedParameter> gatherRecordedParameters(MethodInfo method,
            IndexView index, Optional<Integer> chatRequestParametersParamPosition,
            Optional<Integer> overrideChatModelParamPosition) {
        List<Optional<Integer>> candidatePositions = List.of(
                determineImageParamPosition(method),
                determineAudioParamPosition(method),
                determinePdfParamPosition(method),
                determineVideoParamPosition(method),
                chatRequestParametersParamPosition,
                overrideChatModelParamPosition);
        Set<Integer> skippedPositions = new HashSet<>();
        for (Optional<Integer> candidatePosition : candidatePositions) {
            if (candidatePosition.isPresent()) {
                skippedPositions.add(candidatePosition.get());
            }
        }
        List<AiServiceMethodCreateInfo.RecordedParameter> recordedParameters = new ArrayList<>();
        for (MethodParameterInfo parameter : method.parameters()) {
            int position = parameter.position();
            if (!skippedPositions.contains(position) && !isFrameworkParameter(parameter, index)) {
                recordedParameters.add(new AiServiceMethodCreateInfo.RecordedParameter(position,
                        recordedParameterName(parameter)));
            }
        }
        return recordedParameters;
    }

    private static boolean isFrameworkParameter(MethodParameterInfo parameter, IndexView index) {
        return parameter.hasAnnotation(LangChain4jDotNames.USER_NAME)
                || parameter.hasAnnotation(LangChain4jDotNames.MEMORY_ID)
                || parameter.type().name().equals(INVOCATION_PARAMETERS)
                || parameter.type().name().equals(TOOL_APPROVAL_RESPONSE)
                || isContentParam(parameter, index);
    }

    private static String recordedParameterName(MethodParameterInfo parameter) {
        AnnotationInstance v = parameter.annotation(LangChain4jDotNames.V);
        return ((v != null) && (v.value() != null)) ? v.value().asString() : parameter.name();
    }

    private static AiServiceMethodCreateInfo.SpanResultKind spanResultKind(Type returnType) {
        DotName name = returnType.name();
        AiServiceMethodCreateInfo.SpanResultKind kind;
        if (LangChain4jDotNames.IMAGE.equals(name)) {
            kind = AiServiceMethodCreateInfo.SpanResultKind.NONE;
        } else if (LangChain4jDotNames.TOKEN_STREAM.equals(name)) {
            kind = AiServiceMethodCreateInfo.SpanResultKind.TOKEN_STREAM;
        } else if (LangChain4jDotNames.RESULT.equals(name)) {
            kind = LangChain4jDotNames.IMAGE.equals(firstTypeArgument(returnType))
                    ? AiServiceMethodCreateInfo.SpanResultKind.NONE
                    : AiServiceMethodCreateInfo.SpanResultKind.RESULT;
        } else if (DotNames.MULTI.equals(name) || DotNames.FLOW_PUBLISHER.equals(name)) {
            DotName itemType = firstTypeArgument(returnType);
            if (DotNames.STRING.equals(itemType)) {
                kind = AiServiceMethodCreateInfo.SpanResultKind.TEXT_STREAM;
            } else if (LangChain4jDotNames.CHAT_EVENT.equals(itemType)) {
                kind = AiServiceMethodCreateInfo.SpanResultKind.EVENT_STREAM;
            } else {
                kind = AiServiceMethodCreateInfo.SpanResultKind.NONE;
            }
        } else {
            kind = AiServiceMethodCreateInfo.SpanResultKind.VALUE;
        }
        return kind;
    }

    /**
     * The name of the first type argument, or {@code null} when the type is not parameterized.
     */
    private static DotName firstTypeArgument(Type type) {
        DotName argument = null;
        if ((type.kind() == Type.Kind.PARAMETERIZED_TYPE) && !type.asParameterizedType().arguments().isEmpty()) {
            argument = type.asParameterizedType().arguments().get(0).name();
        }
        return argument;
    }

    private Map<String, AnnotationLiteral<?>> gatherMethodToolInfo(MethodInfo method, IndexView index,
            List<ToolQualifierProvider> toolQualifierProviders) {
        Map<String, AnnotationLiteral<?>> result = new HashMap<>();
        for (String methodToolClassName : gatherMethodToolClassNames(method)) {
            ClassInfo classInfo = index.getClassByName(methodToolClassName);
            if (classInfo == null) {
                result.put(methodToolClassName, null);
            } else {
                AnnotationLiteral<?> qualifier = null;
                for (ToolQualifierProvider toolQualifierProvider : toolQualifierProviders) {
                    if (toolQualifierProvider.supports(classInfo)) {
                        qualifier = toolQualifierProvider.qualifier(classInfo);
                    }
                }
                result.put(methodToolClassName, qualifier);
            }
        }
        return result;
    }

    private static AnnotationLiteral<?> toolQualifier(ClassInfo toolClass,
            List<ToolQualifierProvider.BuildItem> toolQualifierProviders) {
        for (ToolQualifierProvider.BuildItem toolQualifierProvider : toolQualifierProviders) {
            if (toolQualifierProvider.getProvider().supports(toolClass)) {
                return toolQualifierProvider.getProvider().qualifier(toolClass);
            }
        }
        return null;
    }

    private List<String> gatherMethodToolClassNames(MethodInfo method) {
        AnnotationInstance toolBoxInstance = method.declaredAnnotation(ToolBox.class);
        if (toolBoxInstance == null) {
            return Collections.emptyList();
        }

        AnnotationValue toolBoxValue = toolBoxInstance.value();
        if (toolBoxValue == null) {
            return Collections.emptyList();
        }

        Type[] toolClasses = toolBoxValue.asClassArray();
        if (toolClasses.length == 0) {
            return Collections.emptyList();
        }

        return Arrays.stream(toolClasses).map(t -> t.name().toString()).collect(Collectors.toList());
    }

    private List<String> gatherMethodMcpClientNames(MethodInfo method) {
        AnnotationInstance mcpToolBoxInstance = method.declaredAnnotation(LangChain4jDotNames.MCP_TOOLBOX);
        if (mcpToolBoxInstance == null) {
            return null;
        }

        AnnotationValue mcpToolBoxValue = mcpToolBoxInstance.value();
        if (mcpToolBoxValue == null) {
            return Collections.emptyList();
        }

        String[] mcpClientNames = mcpToolBoxValue.asStringArray();
        if (mcpClientNames.length == 0) {
            return Collections.emptyList();
        }

        return Arrays.asList(mcpClientNames);
    }

    private List<String> gatherMethodSkillNames(MethodInfo method, Predicate<MethodInfo> skipPredicate) {
        if (skipPredicate.test(method)) {
            return null;
        }
        AnnotationInstance skillsInstance = method.declaredAnnotation(LangChain4jDotNames.SKILLS);
        if (skillsInstance == null) {
            return null;
        }

        AnnotationValue skillsValue = skillsInstance.value();
        if (skillsValue != null && skillsValue.asStringArray().length > 0) {
            return List.of(skillsValue.asStringArray());
        }

        return List.of();
    }

    private DotName determineThinkingHandler(ClassInfo iface, ClassOutput classOutput) {
        List<AnnotationInstance> annotations = iface.annotations(LangChain4jDotNames.ON_THINKING);
        if (annotations.isEmpty()) {
            return null;
        }
        if (annotations.size() > 1) {
            throw new IllegalConfigurationException(
                    "Only a single @OnThinking annotation is allowed per AiService. Offending class is '" + iface.name() + "'");
        }
        AnnotationTarget target = annotations.get(0).target();
        if (target.kind() != AnnotationTarget.Kind.METHOD) {
            throw new IllegalConfigurationException(
                    "The @OnThinking annotation can only be placed on methods. Offending target is '" + target + "'");
        }
        MethodInfo method = target.asMethod();
        String location = method.declaringClass().name() + "#" + method.name();
        if (!Modifier.isStatic(method.flags())) {
            throw new IllegalConfigurationException(
                    "The @OnThinking annotation can only be placed on static methods. Offending method is '" + location + "'");
        }
        if (method.returnType().kind() != Type.Kind.VOID) {
            throw new IllegalConfigurationException(
                    "The @OnThinking annotation can only be placed on methods that return void. Offending method is '"
                            + location + "'");
        }
        if (method.parameterTypes().size() != 1
                || !LangChain4jDotNames.THINKING_EMITTED.equals(method.parameterTypes().get(0).name())) {
            throw new IllegalConfigurationException(
                    "The @OnThinking annotation can only be placed on methods that take a single "
                            + LangChain4jDotNames.THINKING_EMITTED + " parameter. Offending method is '" + location + "'");
        }
        return DotName.createSimple(generateAiServiceThinkingHandler(iface, method, classOutput));
    }

    /**
     * Generates a class that looks like the following:
     *
     * <pre>
     * {@code
     * public class SomeAiService$$QuarkusThinkingHandler implements ThinkingHandler {
     *
     *     &#64;Override
     *     public void emit(ThinkingEmitted event) {
     *         SomeAiService.onThinking(event);
     *     }
     * }
     * }
     * </pre>
     */
    private String generateAiServiceThinkingHandler(ClassInfo iface, MethodInfo thinkingTargetMethod,
            ClassOutput classOutput) {
        String implClassName = iface.name() + "$$QuarkusThinkingHandler";

        ClassCreator.Builder classCreatorBuilder = ClassCreator.builder()
                .classOutput(classOutput)
                .className(implClassName)
                .interfaces(ThinkingHandler.class.getName());
        try (ClassCreator classCreator = classCreatorBuilder.build()) {
            MethodCreator methodCreator = classCreator.getMethodCreator("emit", void.class, ThinkingEmitted.class);
            invokeStatic(methodCreator, thinkingTargetMethod,
                    MethodDescriptor.ofMethod(
                            thinkingTargetMethod.declaringClass().name().toString(),
                            thinkingTargetMethod.name(),
                            void.class,
                            ThinkingEmitted.class),
                    methodCreator.getMethodParam(0));
            methodCreator.returnVoid();
        }

        return implClassName;
    }

    private DotName determineChatMemorySeeder(ClassInfo iface, ClassOutput classOutput) {
        List<AnnotationInstance> annotations = iface.annotations(SEED_MEMORY);
        if (annotations.isEmpty()) {
            return null;
        }
        if (annotations.size() > 1) {
            throw new IllegalConfigurationException(
                    "Only a single @SeedMemory annotation is allowed per AiService. Offending class is '" + iface.name() + "'");
        }
        AnnotationInstance seedMemoryInstance = annotations.get(0);
        AnnotationTarget seedMemoryTarget = seedMemoryInstance.target();
        if (seedMemoryTarget.kind() != AnnotationTarget.Kind.METHOD) {
            throw new IllegalConfigurationException(
                    "The @SeedMemory annotation can only be placed on methods. Offending target is '" + seedMemoryTarget + "'");
        }
        return DotName.createSimple(generateAiServiceChatMemorySeeder(iface, seedMemoryTarget.asMethod(), classOutput));
    }

    /**
     * Generates a class that looks like the following:
     *
     * <pre>
     * {@code
     * public class SomeAiService$$QuarkusChatMemorySeeder implements ChatMemorySeeder {
     *
     *     @Override
     *     public List<ChatMessage> seed(Context context) {
     *         return SomeAiService.someMethod(context.methodName());
     *     }
     * }
     * }
     * </pre>
     */
    private String generateAiServiceChatMemorySeeder(ClassInfo iface, MethodInfo seedMemoryTargetMethod,
            ClassOutput classOutput) {
        if (!Modifier.isStatic(seedMemoryTargetMethod.flags())) {
            throw new IllegalConfigurationException(
                    "The @SeedMemory annotation can only be placed on static methods. Offending method is '"
                            + seedMemoryTargetMethod.declaringClass().name() + "#" + seedMemoryTargetMethod.name() + "'");
        }

        boolean hasListChatMessageReturnType = false;
        if (seedMemoryTargetMethod.returnType().kind() == Type.Kind.PARAMETERIZED_TYPE) {
            ParameterizedType parameterizedType = seedMemoryTargetMethod.returnType().asParameterizedType();
            if (DotNames.LIST.equals(parameterizedType.name()) && (parameterizedType.arguments().size() == 1)) {
                hasListChatMessageReturnType = LangChain4jDotNames.CHAT_MESSAGE
                        .equals(parameterizedType.arguments().get(0).name());
            }
        }
        if (!hasListChatMessageReturnType) {
            throw new IllegalConfigurationException(
                    "The @SeedMemory annotation can only be placed on methods that return List<ChatMessage>. Offending method is '"
                            + seedMemoryTargetMethod.declaringClass().name() + "#" + seedMemoryTargetMethod.name() + "'");
        }

        String implClassName = iface.name() + "$$QuarkusChatMemorySeeder";

        ClassCreator.Builder classCreatorBuilder = ClassCreator.builder()
                .classOutput(classOutput)
                .className(implClassName)
                .interfaces(ChatMemorySeeder.class.getName());
        try (ClassCreator classCreator = classCreatorBuilder.build()) {
            MethodCreator methodCreator = classCreator.getMethodCreator("seed", List.class, ChatMemorySeeder.Context.class);

            LinkedHashMap<String, ResultHandle> seedMemoryTargetMethodParams = new LinkedHashMap<>();
            for (Type paramType : seedMemoryTargetMethod.parameterTypes()) {
                ResultHandle targetMethodParamHandle;
                if (paramType.name().equals(DotNames.STRING)) {
                    targetMethodParamHandle = methodCreator.invokeVirtualMethod(CHAT_MEMORY_SEEDER_CONTEXT_METHOD_NAME,
                            methodCreator.getMethodParam(0));
                } else {
                    throw new IllegalConfigurationException(
                            "The @SeedMemory annotation can only be placed on methods can only take parameters of type 'String' (or no parameters at all). Offending method is '"
                                    + seedMemoryTargetMethod.declaringClass().name() + "#" + seedMemoryTargetMethod.name()
                                    + "'");
                }
                seedMemoryTargetMethodParams.put(paramType.name().toString(), targetMethodParamHandle);
            }

            if (seedMemoryTargetMethodParams.isEmpty()) {
                ResultHandle resultHandle = invokeStatic(methodCreator, seedMemoryTargetMethod,
                        MethodDescriptor.ofMethod(
                                seedMemoryTargetMethod.declaringClass().name().toString(),
                                seedMemoryTargetMethod.name(),
                                seedMemoryTargetMethod.returnType().name().toString()));
                methodCreator.returnValue(resultHandle);
            } else {
                ResultHandle resultHandle = invokeStatic(methodCreator, seedMemoryTargetMethod,
                        MethodDescriptor.ofMethod(
                                seedMemoryTargetMethod.declaringClass().name().toString(),
                                seedMemoryTargetMethod.name(),
                                seedMemoryTargetMethod.returnType().name().toString(),
                                seedMemoryTargetMethodParams.keySet().toArray(EMPTY_STRING_ARRAY)),
                        seedMemoryTargetMethodParams.values().toArray(EMPTY_RESULT_HANDLES_ARRAY));
                methodCreator.returnValue(resultHandle);
            }

        }

        return implClassName;
    }

    /**
     * Invokes the given static method of an AI service type, declared by an interface or by a class in its class form.
     */
    private static ResultHandle invokeStatic(BytecodeCreator bytecodeCreator, MethodInfo target, MethodDescriptor descriptor,
            ResultHandle... args) {
        if (target.declaringClass().isInterface()) {
            return bytecodeCreator.invokeStaticInterfaceMethod(descriptor, args);
        }
        return bytecodeCreator.invokeStaticMethod(descriptor, args);
    }

    private String defaultAiServiceSpanName(MethodInfo method) {
        return "langchain4j.aiservices." + method.declaringClass().name().withoutPackagePrefix() + "." + method.name();
    }

    private record TemplateParameterInfo(int position, String name) {

        static Map<String, Integer> toNameToArgsPositionMap(List<TemplateParameterInfo> list) {
            return list.stream()
                    .collect(Collectors.toMap(TemplateParameterInfo::name, TemplateParameterInfo::position,
                            (first, second) -> first));
        }
    }

}
