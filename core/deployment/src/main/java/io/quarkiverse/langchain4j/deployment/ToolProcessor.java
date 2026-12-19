package io.quarkiverse.langchain4j.deployment;

import static dev.langchain4j.agent.tool.P.NO_DEFAULT;
import static dev.langchain4j.internal.Utils.generateUUIDFrom;
import static io.quarkiverse.langchain4j.deployment.DotNames.BLOCKING;
import static io.quarkiverse.langchain4j.deployment.DotNames.COMPLETION_STAGE;
import static io.quarkiverse.langchain4j.deployment.DotNames.MULTI;
import static io.quarkiverse.langchain4j.deployment.DotNames.NON_BLOCKING;
import static io.quarkiverse.langchain4j.deployment.DotNames.RUN_ON_VIRTUAL_THREAD;
import static io.quarkiverse.langchain4j.deployment.DotNames.UNI;
import static io.quarkiverse.langchain4j.deployment.ObjectSubstitutionUtil.registerJsonSchema;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import jakarta.validation.ValidationException;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.ClassType;
import org.jboss.jandex.DotName;
import org.jboss.jandex.FieldInfo;
import org.jboss.jandex.GenericSignature;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.MethodParameterInfo;
import org.jboss.jandex.ParameterizedType;
import org.jboss.jandex.Type;
import org.jboss.logging.Logger;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import dev.langchain4j.agent.tool.CompensateFor;
import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.SearchBehavior;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolMemoryId;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema.Builder;
import dev.langchain4j.model.chat.request.json.JsonReferenceSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.model.output.structured.Description;
import dev.langchain4j.service.tool.ToolExecution;
import io.quarkiverse.langchain4j.deployment.items.ToolMethodBuildItem;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrail;
import io.quarkiverse.langchain4j.guardrails.ToolOutputGuardrail;
import io.quarkiverse.langchain4j.runtime.ToolsRecorder;
import io.quarkiverse.langchain4j.runtime.prompt.Mappable;
import io.quarkiverse.langchain4j.runtime.tool.QuarkusToolExecutor;
import io.quarkiverse.langchain4j.runtime.tool.ToolInvoker;
import io.quarkiverse.langchain4j.runtime.tool.ToolMethodCreateInfo;
import io.quarkiverse.langchain4j.runtime.tool.ToolSpanWrapper;
import io.quarkiverse.langchain4j.runtime.tool.ToolSpecificationObjectSubstitution;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.ToolGuardrailAnnotationLiteral;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.ToolGuardrailService;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.ToolInputGuardrailsLiteral;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.ToolOutputGuardrailsLiteral;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.BeanArchiveIndexBuildItem;
import io.quarkus.arc.deployment.UnremovableBeanBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem;
import io.quarkus.arc.processor.BeanDeploymentValidator.ValidationContext;
import io.quarkus.arc.processor.BeanInfo;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.GeneratedClassGizmoAdaptor;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.BytecodeTransformerBuildItem;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.GeneratedClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.execannotations.ExecutionModelAnnotationsAllowedBuildItem;
import io.quarkus.deployment.pkg.builditem.CurateOutcomeBuildItem;
import io.quarkus.deployment.recording.RecorderContext;
import io.quarkus.gizmo.ClassCreator;
import io.quarkus.gizmo.ClassOutput;
import io.quarkus.gizmo.ClassTransformer;
import io.quarkus.gizmo.FieldCreator;
import io.quarkus.gizmo.FieldDescriptor;
import io.quarkus.gizmo.MethodCreator;
import io.quarkus.gizmo.MethodDescriptor;
import io.quarkus.gizmo.ResultHandle;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

public class ToolProcessor {

    private static final DotName TOOL = DotName.createSimple(Tool.class);
    private static final DotName COMPENSATE_FOR = DotName.createSimple(CompensateFor.class);
    private static final DotName TOOL_EXECUTION = DotName.createSimple(ToolExecution.class);

    private static final DotName TOOL_MEMORY_ID = DotName.createSimple(ToolMemoryId.class);
    // Jackson 3 moved databind and core to tools.jackson.* but kept the annotations in
    // com.fasterxml.jackson.annotation, so these DotNames cover both Jackson 2 and Jackson 3 users.
    private static final DotName JSON_IGNORE = DotName.createSimple(JsonIgnore.class);
    private static final DotName JSON_PROPERTY = DotName.createSimple(JsonProperty.class);
    private static final DotName INVOCATION_PARAMETERS = DotName.createSimple(InvocationParameters.class);
    private static final DotName INVOCATION_CONTEXT = DotName.createSimple(InvocationContext.class);

    private static final DotName P = DotName.createSimple(dev.langchain4j.agent.tool.P.class);
    private static final DotName OPTIONAL = DotName.createSimple(Optional.class);
    private static final DotName DESCRIPTION = DotName.createSimple(Description.class);
    private static final MethodDescriptor METHOD_METADATA_CTOR = MethodDescriptor
            .ofConstructor(ToolInvoker.MethodMetadata.class, boolean.class, Map.class, Integer.class, Integer.class,
                    Integer.class, Map.class);
    private static final MethodDescriptor HASHMAP_CTOR = MethodDescriptor.ofConstructor(HashMap.class);
    public static final MethodDescriptor MAP_PUT = MethodDescriptor.ofMethod(Map.class, "put", Object.class, Object.class,
            Object.class);
    private static final ResultHandle[] EMPTY_RESULT_HANDLE_ARRAY = new ResultHandle[0];

    private static final Logger log = Logger.getLogger(ToolProcessor.class);

    /**
     * Same default description upstream {@code JsonSchemaElementUtils} gives a {@link java.util.UUID} parameter, so the
     * model knows what shape of string to produce.
     */
    private static final String DEFAULT_UUID_DESCRIPTION = "String in a UUID format";

    private static final List<DotName> JAVA_TIME_NAMES = List.of(
            DotNames.INSTANT, DotNames.LOCAL_DATE, DotNames.LOCAL_DATE_TIME, DotNames.LOCAL_TIME,
            DotNames.OFFSET_DATE_TIME, DotNames.OFFSET_TIME, DotNames.YEAR, DotNames.YEAR_MONTH);

    @BuildStep
    public void additionalBeans(Capabilities capabilities, BuildProducer<AdditionalBeanBuildItem> additionalBeanProducer) {
        // Register OpenTelemetry span wrapper if available
        var addOpenTelemetrySpan = capabilities.isPresent(Capability.OPENTELEMETRY_TRACER);
        if (addOpenTelemetrySpan) {
            additionalBeanProducer.produce(AdditionalBeanBuildItem.builder().addBeanClass(ToolSpanWrapper.class).build());
        }

        // Register tool guardrail service
        additionalBeanProducer.produce(AdditionalBeanBuildItem.builder()
                .addBeanClass(ToolGuardrailService.class)
                .setUnremovable()
                .build());
    }

    /**
     * Registers core tool guardrail classes for reflection.
     * <p>
     * This includes interfaces, annotations, records, and exception classes that are part
     * of the tool guardrails framework and may be needed at runtime or in native images.
     * </p>
     */
    @BuildStep
    public void registerToolGuardrailClassesForReflection(
            BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer) {

        // Register annotation classes
        reflectiveClassProducer.produce(ReflectiveClassBuildItem
                .builder(LangChain4jDotNames.TOOL_INPUT_GUARDRAILS.toString(),
                        LangChain4jDotNames.TOOL_OUTPUT_GUARDRAILS.toString())
                .build());
    }

    /**
     * Marks tool guardrail beans as unremovable.
     * <p>
     * Tool guardrails are discovered via {@code @ToolInputGuardrails} and {@code @ToolOutputGuardrails}
     * annotations.
     * </p>
     */
    @BuildStep
    public void markGuardrailsAsUnremovable(
            List<ToolMethodBuildItem> toolMethods,
            BuildProducer<UnremovableBeanBuildItem> unremovableProducer,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer) {

        Set<String> guardrailClasses = new HashSet<>();
        boolean hasGuardrails = false;

        for (ToolMethodBuildItem toolMethod : toolMethods) {
            ToolMethodCreateInfo createInfo = toolMethod.getToolMethodCreateInfo();

            // Gather input guardrail classes
            if (createInfo.inputGuardrails() != null) {
                ToolInputGuardrailsLiteral inputGuardrails = createInfo.inputGuardrails();
                guardrailClasses.addAll(inputGuardrails.getClassNames());
                hasGuardrails = true;
            }

            // Gather output guardrail classes
            if (createInfo.outputGuardrails() != null) {
                ToolOutputGuardrailsLiteral outputGuardrails = createInfo.outputGuardrails();
                guardrailClasses.addAll(outputGuardrails.getClassNames());
                hasGuardrails = true;
            }
        }

        if (!guardrailClasses.isEmpty()) {
            unremovableProducer.produce(UnremovableBeanBuildItem.beanClassNames(guardrailClasses.toArray(String[]::new)));
            log.debugf("Marked %d tool guardrail beans as unremovable: %s", guardrailClasses.size(), guardrailClasses);

            // Register guardrail beans for reflection (needed for native image)
            reflectiveClassProducer.produce(ReflectiveClassBuildItem
                    .builder(guardrailClasses.toArray(String[]::new))
                    .methods()
                    .build());
        }

        // Register annotation literal classes for reflection if any guardrails are used
        // TODO Clement - Wondering if we need this.
        if (hasGuardrails) {
            reflectiveClassProducer.produce(ReflectiveClassBuildItem
                    .builder(
                            ToolInputGuardrailsLiteral.class.getName(),
                            ToolOutputGuardrailsLiteral.class.getName(),
                            ToolGuardrailAnnotationLiteral.class.getName())
                    .fields()
                    .methods()
                    .constructors()
                    .build());
            log.debug("Registered tool guardrail annotation literal classes for reflection");
        }
    }

    @BuildStep
    public PreventToolValidationErrorBuildItem defaultPreventToolValidationError() {
        return new PreventToolValidationErrorBuildItem(new Predicate<ClassInfo>() {
            @Override
            public boolean test(ClassInfo classInfo) {
                return classInfo.hasAnnotation(LangChain4jDotNames.REGISTER_AI_SERVICES)
                        || classInfo.hasAnnotation(DotNames.REGISTER_REST_CLIENT);
            }
        });
    }

    @BuildStep
    public void handleTools(
            BuildProducer<ToolMethodBuildItem> toolMethodBuildItemProducer,
            CombinedIndexBuildItem indexBuildItem,
            CurateOutcomeBuildItem curateOutcomeBuildItem,
            List<PreventToolValidationErrorBuildItem> preventToolValidationErrorItems,
            BuildProducer<AdditionalBeanBuildItem> additionalBeanProducer,
            BuildProducer<BytecodeTransformerBuildItem> transformerProducer,
            BuildProducer<GeneratedClassBuildItem> generatedClassProducer,
            BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<ValidationPhaseBuildItem.ValidationErrorBuildItem> validationErrors,
            BuildProducer<ToolsMetadataBeforeRemovalBuildItem> toolsMetadataProducer) {

        IndexView index = indexBuildItem.getIndex();

        Collection<AnnotationInstance> instances = index.getAnnotations(TOOL);
        Map<String, List<ToolMethodCreateInfo>> metadata = new HashMap<>();

        List<String> generatedInvokerClasses = new ArrayList<>();
        List<String> generatedArgumentMapperClasses = new ArrayList<>();
        Map<DotName, Map<String, MethodInfo>> compensatingMethodsPerClass = compensatingMethodsPerClass(index);

        if (!instances.isEmpty()) {
            Predicate<ClassInfo> preventToolValidationError = (ci) -> false;
            for (PreventToolValidationErrorBuildItem bi : preventToolValidationErrorItems) {
                preventToolValidationError = preventToolValidationError.or(bi.getPredicate());
            }
            ClassOutput classOutput = new GeneratedClassGizmoAdaptor(generatedClassProducer, true);

            Map<DotName, List<MethodInfo>> methodsPerClass = new HashMap<>();

            for (AnnotationInstance instance : instances) {
                if (instance.target().kind() != AnnotationTarget.Kind.METHOD) {
                    continue;
                }

                MethodInfo methodInfo = instance.target().asMethod();
                ClassInfo classInfo = methodInfo.declaringClass();
                boolean causeValidationError = false;
                if (classInfo.isInterface()) {
                    if (preventToolValidationError.test(classInfo)) {
                        // we allow tools on method of these interfaces because we know they will be beans
                    } else if (Modifier.isAbstract(methodInfo.flags()) && !hasConcreteImplementation(classInfo, index)) {
                        // an abstract interface method is only a tool when some concrete class implements the interface:
                        // the tool is then propagated to the implementations (see propagateInheritedTools)
                        causeValidationError = true;
                    }
                    // default and static interface methods are valid tools
                } else if (Modifier.isAbstract(classInfo.flags()) && !hasConcreteImplementation(classInfo, index)) {
                    // the same for the methods of an abstract class
                    causeValidationError = true;
                }
                if (causeValidationError) {
                    validationErrors.produce(
                            new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                                    "@Tool is only supported on non-abstract classes or on abstract classes and interfaces that have a concrete implementation, all other usages are ignored. Offending method is '"
                                            + methodInfo.declaringClass().name().toString() + "#" + methodInfo.name() + "'")));
                    continue;
                }

                DotName declaringClassName = classInfo.name();
                methodsPerClass.computeIfAbsent(declaringClassName, (n -> new ArrayList<>())).add(methodInfo);
            }

            boolean validationErrorFound = false;
            for (var entry : methodsPerClass.entrySet()) {
                DotName className = entry.getKey();

                List<MethodInfo> toolMethods = entry.getValue();
                List<MethodInfo> privateMethods = new ArrayList<>();
                Map<String, MethodInfo> compensatingMethods = compensatingMethodsPerClass.getOrDefault(className,
                        new HashMap<>());
                for (MethodInfo compensatingMethod : compensatingMethods.values()) {
                    if (Modifier.isPrivate(compensatingMethod.flags())) {
                        privateMethods.add(compensatingMethod);
                    }
                }
                Set<String> discoveredToolNames = new HashSet<>();
                for (MethodInfo toolMethod : toolMethods) {
                    String toolName = resolveToolName(toolMethod);
                    // Validation
                    // - Must not have another tool with the same name
                    if (discoveredToolNames.contains(toolName)) {
                        validationErrors.produce(
                                new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                                        "Duplicate tool name '" + toolName + "' found in class '"
                                                + className + "'. Tools name must be unique within a class.")));
                        validationErrorFound = true;
                        continue;
                    }
                    discoveredToolNames.add(toolName);

                    if (Modifier.isPrivate(toolMethod.flags())) {
                        privateMethods.add(toolMethod);
                    }
                }
                if (!privateMethods.isEmpty()) {
                    transformerProducer.produce(new BytecodeTransformerBuildItem(className.toString(),
                            new RemovePrivateFromMethodsVisitor(privateMethods)));
                }

                if (validationErrorFound) {
                    return;
                }

                for (MethodInfo toolMethod : toolMethods) {
                    AnnotationInstance instance = toolMethod.annotation(TOOL);
                    boolean ignoreToolMethod = ignoreToolMethod(toolMethod, index);
                    if (ignoreToolMethod) {
                        continue;
                    } else {
                        // The WebSearchTool class isn't a CDI bean, so if
                        // we consider it as a tool, we have to also turn it into one
                        if (LangChain4jDotNames.WEB_SEARCH_TOOL.equals(className)) {
                            additionalBeanProducer.produce(AdditionalBeanBuildItem.builder()
                                    .addBeanClass(className.toString())
                                    .setUnremovable().build());
                            ;
                        }
                    }

                    AnnotationValue nameValue = instance.value("name");
                    AnnotationValue descriptionValue = instance.value();

                    String toolName = getToolName(nameValue, toolMethod);
                    String toolDescription = getToolDescription(descriptionValue);
                    // mirrors upstream ToolSpecifications#getDescription: @Tool#description is an alias of @Tool#value
                    String descriptionAlias = stringValueOrNull(instance, "description");
                    if (descriptionAlias != null) {
                        if (!toolDescription.isBlank()) {
                            validationErrors.produce(
                                    new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                                            "Tool '" + toolName + "' has both 'value' and 'description' set in @Tool."
                                                    + " Use one or the other, but not both.")));
                        }
                        toolDescription = descriptionAlias;
                    }

                    AnnotationValue metadataValue = instance.value("metadata");
                    AnnotationValue returnBehavior = instance.value("returnBehavior");
                    ReturnBehavior returnBehaviorEnum = ReturnBehavior.TO_LLM;
                    if (returnBehavior != null) {
                        returnBehaviorEnum = ReturnBehavior.valueOf(returnBehavior.asEnum());
                    }
                    AnnotationValue searchBehavior = instance.value("searchBehavior");
                    // @Tool#searchBehavior defaults to SEARCHABLE, and Jandex does not materialize annotation defaults
                    SearchBehavior searchBehaviorEnum = searchBehavior == null
                            ? SearchBehavior.SEARCHABLE
                            : SearchBehavior.valueOf(searchBehavior.asEnum());

                    ToolSpecification.Builder builder = ToolSpecification.builder()
                            .name(toolName)
                            .description(toolDescription);

                    var properties = new LinkedHashMap<String, JsonSchemaElement>(toolMethod.parametersCount());
                    var schemaContext = new SchemaContext();
                    var required = new ArrayList<String>(toolMethod.parametersCount());
                    var defaultValues = new LinkedHashMap<String, String>();

                    MethodParameterInfo memoryIdParameter = null;
                    MethodParameterInfo invocationParamsParameter = null;
                    MethodParameterInfo invocationContextParameter = null;
                    for (MethodParameterInfo parameter : toolMethod.parameters()) {
                        if (parameter.hasAnnotation(TOOL_MEMORY_ID)) {
                            memoryIdParameter = parameter;
                            continue;
                        }
                        if (parameter.type().name().equals(INVOCATION_PARAMETERS)) {
                            invocationParamsParameter = parameter;
                            continue;
                        }
                        // supplied by the framework, so it must not be part of the schema shown to the LLM
                        if (parameter.type().name().equals(INVOCATION_CONTEXT)) {
                            invocationContextParameter = parameter;
                            continue;
                        }

                        var pInstance = parameter.annotation(P);
                        boolean isOptionalParameter = isOptional(parameter.type());
                        var jsonSchemaElement = toJsonSchemaElement(parameter, index, schemaContext);
                        String parameterName = parameterName(parameter);
                        properties.put(parameterName, jsonSchemaElement);

                        AnnotationValue defaultValue = pInstance != null ? pInstance.value("defaultValue") : null;
                        boolean hasDefaultValue = defaultValue != null && !NO_DEFAULT.equals(defaultValue.asString());

                        if (hasDefaultValue) {
                            String defaultValueStr = defaultValue.asString();
                            defaultValues.put(parameterName, defaultValueStr);
                            try {
                                Class<?> paramClass = JandexUtil.load(parameter.type(),
                                        Thread.currentThread().getContextClassLoader());
                                QuarkusToolExecutor.parseDefaultValue(defaultValueStr, parameterName, paramClass);
                            } catch (Exception e) {
                                validationErrors.produce(
                                        new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                                                new IllegalStateException(
                                                        "Invalid @P(defaultValue = \"" + defaultValueStr
                                                                + "\") for parameter '"
                                                                + parameter.name() + "' of tool '"
                                                                + className + "." + toolMethod.name()
                                                                + "': " + e.getMessage(),
                                                        e)));
                            }
                        }

                        AnnotationValue requiredValue = pInstance != null ? pInstance.value("required") : null;
                        // @P#required defaults to true, and Jandex does not materialize annotation defaults
                        boolean isRequired = requiredValue == null || requiredValue.asBoolean();
                        if (!isOptionalParameter && !hasDefaultValue && isRequired) {
                            required.add(parameterName);
                        }
                    }

                    JsonObjectSchema.Builder parametersBuilder = JsonObjectSchema.builder()
                            .addProperties(properties)
                            .required(required);
                    if (!schemaContext.definitions.isEmpty()) {
                        parametersBuilder.definitions(schemaContext.definitions);
                    }
                    builder.parameters(parametersBuilder.build());

                    // mirrors upstream ToolSpecifications#getMetadata: the JSON metadata first, then the
                    // searchBehavior attribute, which ToolSearchService reads from ToolSpecification#metadata
                    Map<String, Object> toolMetadata = new LinkedHashMap<>();
                    if (metadataValue != null) {
                        String metadataJson = metadataValue.asString();
                        if (!metadataJson.isEmpty()) {
                            try {
                                toolMetadata.putAll(ObjectMapperHolder.OBJECT_MAPPER.readValue(metadataJson,
                                        ObjectMapperHolder.MAP_TYPE_REF));
                            } catch (Exception e) {
                                throw new ValidationException("Invalid metadata JSON for tool " + toolName + " in " + className,
                                        e);
                            }
                        }
                    }
                    if (searchBehaviorEnum != SearchBehavior.SEARCHABLE) {
                        toolMetadata.put(ToolSpecification.METADATA_SEARCH_BEHAVIOR, searchBehaviorEnum);
                    }
                    if (!toolMetadata.isEmpty()) {
                        builder.metadata(toolMetadata);
                    }

                    Map<String, Integer> nameToParamPosition = toolMethod.parameters().stream().collect(
                            Collectors.toMap(ToolProcessor::parameterName, i -> Integer.valueOf(i.position())));

                    String methodSignature = createUniqueSignature(toolMethod);

                    String invokerClassName = generateInvoker(toolMethod, classOutput, nameToParamPosition,
                            memoryIdParameter != null ? memoryIdParameter.position() : null,
                            invocationParamsParameter != null ? invocationParamsParameter.position() : null,
                            invocationContextParameter != null ? invocationContextParameter.position() : null,
                            methodSignature, defaultValues);
                    generatedInvokerClasses.add(invokerClassName);
                    String argumentMapperClassName = generateArgumentMapper(toolMethod, classOutput,
                            methodSignature);
                    generatedArgumentMapperClasses.add(argumentMapperClassName);

                    ToolSpecification toolSpecification = builder.build();
                    ToolInputGuardrailsLiteral inputGuardrails = gatherInputGuardrails(toolMethod);
                    ToolOutputGuardrailsLiteral outputGuardrails = gatherOutputGuardrails(toolMethod);

                    ToolMethodCreateInfo.Compensation compensation = null;
                    MethodInfo compensatingMethod = compensatingMethods.remove(toolName);
                    if (compensatingMethod != null) {
                        compensation = generateCompensationInvoker(toolName, toolMethod, compensatingMethod, classOutput,
                                validationErrors);
                        if (compensation != null) {
                            generatedInvokerClasses.add(compensation.invokerClassName());
                        }
                    }

                    ToolMethodCreateInfo methodCreateInfo = new ToolMethodCreateInfo(
                            toolMethod.name(), invokerClassName,
                            toolSpecification, argumentMapperClassName, determineExecutionModel(toolMethod),
                            returnsAsyncResult(toolMethod), returnBehaviorEnum,
                            inputGuardrails,
                            outputGuardrails,
                            requiresApproval(instance),
                            toolMethod.declaringClass().name().toString(),
                            parameterTypeNames(toolMethod),
                            compensation);

                    validateExecutionModel(methodCreateInfo, toolMethod, validationErrors);
                    validateGuardrails(toolMethod, inputGuardrails, outputGuardrails, index, validationErrors);

                    toolMethodBuildItemProducer.produce(new ToolMethodBuildItem(toolMethod, methodCreateInfo));

                    metadata.computeIfAbsent(className.toString(), (c) -> new ArrayList<>()).add(methodCreateInfo);

                }
            }

            propagateInheritedTools(index, methodsPerClass, metadata, toolMethodBuildItemProducer);
        }

        for (Map<String, MethodInfo> compensatingMethods : compensatingMethodsPerClass.values()) {
            for (var entry : compensatingMethods.entrySet()) {
                MethodInfo compensatingMethod = entry.getValue();
                validationErrors.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                        ("@CompensateFor(\"%s\") on method '%s#%s' references tool '%s', which is not a @Tool method of "
                                + "that class: a compensating method is declared by the class that declares its tool")
                                .formatted(entry.getKey(), compensatingMethod.declaringClass().name(),
                                        compensatingMethod.name(), entry.getKey()))));
            }
        }

        if (!generatedInvokerClasses.isEmpty()) {
            reflectiveClassProducer.produce(ReflectiveClassBuildItem
                    .builder(generatedInvokerClasses.toArray(String[]::new))
                    .constructors(true)
                    .build());
        }
        if (!generatedArgumentMapperClasses.isEmpty()) {
            reflectiveClassProducer.produce(ReflectiveClassBuildItem
                    .builder(generatedArgumentMapperClasses.toArray(String[]::new))
                    .fields(true)
                    .constructors(true)
                    .build());
        }

        toolsMetadataProducer.produce(new ToolsMetadataBeforeRemovalBuildItem(metadata));
    }

    /**
     * The methods annotated with {@code @CompensateFor}, by their declaring class and by the name of the tool they
     * compensate. The maps are mutable: the method of a tool is removed when the tool is processed, so what is left
     * names no tool.
     */
    private static Map<DotName, Map<String, MethodInfo>> compensatingMethodsPerClass(IndexView index) {
        Map<DotName, Map<String, MethodInfo>> compensatingMethodsPerClass = new HashMap<>();
        for (AnnotationInstance instance : index.getAnnotations(COMPENSATE_FOR)) {
            if (instance.target().kind() != AnnotationTarget.Kind.METHOD) {
                continue;
            }
            MethodInfo method = instance.target().asMethod();
            Map<String, MethodInfo> compensatingMethods = compensatingMethodsPerClass.get(method.declaringClass().name());
            if (compensatingMethods == null) {
                compensatingMethods = new HashMap<>();
                compensatingMethodsPerClass.put(method.declaringClass().name(), compensatingMethods);
            }
            compensatingMethods.put(instance.value().asString(), method);
        }
        return compensatingMethodsPerClass;
    }

    /**
     * Generates the invoker of the compensating method of a tool, which takes the {@code ToolExecution} to compensate
     * or the parameters of the tool, as in LangChain4j. The method can return a {@code Uni} or a
     * {@code CompletionStage}, which LangChain4j waits for, but not a {@code Multi}.
     *
     * @return the compensation of the tool, or {@code null} when the method has other parameters or returns a
     *         {@code Multi}, which is reported as a validation error
     */
    private static ToolMethodCreateInfo.Compensation generateCompensationInvoker(String toolName, MethodInfo toolMethod,
            MethodInfo compensatingMethod, ClassOutput classOutput,
            BuildProducer<ValidationPhaseBuildItem.ValidationErrorBuildItem> validationErrors) {
        boolean takesToolExecution = compensatingMethod.parametersCount() == 1
                && TOOL_EXECUTION.equals(compensatingMethod.parameterType(0).name());
        if (!takesToolExecution && !haveSameParameterTypes(toolMethod, compensatingMethod)) {
            validationErrors.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                    ("@CompensateFor(\"%s\") on method '%s#%s' must have the same parameter types as tool '%s' or a "
                            + "single ToolExecution parameter").formatted(toolName,
                                    compensatingMethod.declaringClass().name(), compensatingMethod.name(), toolName))));
            return null;
        }
        if (MULTI.equals(compensatingMethod.returnType().name())) {
            validationErrors.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(new IllegalStateException(
                    ("@CompensateFor(\"%s\") on method '%s#%s' returns a Multi, which nothing subscribes to, so the tool "
                            + "would never be compensated: return void, or a Uni or a CompletionStage that completes when "
                            + "the tool is compensated").formatted(toolName, compensatingMethod.declaringClass().name(),
                                    compensatingMethod.name()))));
            return null;
        }
        // the invoker is only used to invoke the method: its metadata describe no parameter
        String invokerClassName = generateInvoker(compensatingMethod, classOutput, Map.of(), null, null, null,
                createUniqueSignature(compensatingMethod), Map.of());
        return new ToolMethodCreateInfo.Compensation(invokerClassName, takesToolExecution);
    }

    private static boolean haveSameParameterTypes(MethodInfo first, MethodInfo second) {
        if (first.parametersCount() != second.parametersCount()) {
            return false;
        }
        for (int i = 0; i < first.parametersCount(); i++) {
            if (!first.parameterType(i).name().equals(second.parameterType(i).name())) {
                return false;
            }
        }
        return true;
    }

    private static void propagateInheritedTools(IndexView index, Map<DotName, List<MethodInfo>> methodsPerClass,
            Map<String, List<ToolMethodCreateInfo>> metadata, BuildProducer<ToolMethodBuildItem> toolMethodBuildItemProducer) {
        for (var entry : methodsPerClass.entrySet()) {
            DotName parentName = entry.getKey();
            List<ToolMethodCreateInfo> parentToolInfos = metadata.get(parentName.toString());
            if (parentToolInfos == null || parentToolInfos.isEmpty()) {
                continue;
            }

            ClassInfo parentClassInfo = index.getClassByName(parentName);
            Collection<ClassInfo> children;
            if (parentClassInfo != null && parentClassInfo.isInterface()) {
                children = index.getAllKnownImplementors(parentName);
            } else {
                children = index.getAllKnownSubclasses(parentName);
            }

            for (ClassInfo child : children) {
                if (child.isInterface() || Modifier.isAbstract(child.flags())) {
                    continue;
                }

                String childKey = child.name().toString();

                for (MethodInfo parentMethod : entry.getValue()) {
                    // like LangChain4j (Utils#getAnnotatedMethod), an override that does not repeat @Tool keeps the parent's tool:
                    // the parent's invoker dispatches to the override. Only an override that is itself a tool replaces it,
                    // because that override is registered on its own class
                    if (!Modifier.isStatic(parentMethod.flags())
                            && isOverriddenByToolMethodInHierarchy(child, parentName, parentMethod, index)) {
                        continue;
                    }

                    ToolMethodCreateInfo parentInfo = findToolCreateInfoByMethodName(parentToolInfos, parentMethod.name());
                    if (parentInfo != null) {
                        metadata.computeIfAbsent(childKey, c -> new ArrayList<>()).add(parentInfo);
                        toolMethodBuildItemProducer.produce(new ToolMethodBuildItem(parentMethod, parentInfo));
                    }
                }
            }
        }
    }

    private static boolean isOverriddenByToolMethodInHierarchy(ClassInfo subclass, DotName parentClassName,
            MethodInfo parentMethod, IndexView index) {
        ClassInfo current = subclass;
        while (current != null && !current.name().equals(parentClassName)) {
            MethodInfo override = current.method(parentMethod.name(),
                    parentMethod.parameterTypes().toArray(new Type[0]));
            if (override != null && override.hasDeclaredAnnotation(TOOL)) {
                return true;
            }
            DotName superName = current.superName();
            current = superName != null ? index.getClassByName(superName) : null;
        }
        return false;
    }

    /**
     * Whether some non-abstract class of the index implements the given interface or extends the given abstract class.
     */
    private static boolean hasConcreteImplementation(ClassInfo classInfo, IndexView index) {
        Collection<ClassInfo> candidates = classInfo.isInterface() ? index.getAllKnownImplementors(classInfo.name())
                : index.getAllKnownSubclasses(classInfo.name());
        for (ClassInfo candidate : candidates) {
            if (!candidate.isInterface() && !Modifier.isAbstract(candidate.flags())) {
                return true;
            }
        }
        return false;
    }

    private static ToolMethodCreateInfo findToolCreateInfoByMethodName(List<ToolMethodCreateInfo> infos, String methodName) {
        for (ToolMethodCreateInfo info : infos) {
            if (info.methodName().equals(methodName)) {
                return info;
            }
        }
        return null;
    }

    @BuildStep
    public void validateGuardrailsBeans(List<ToolMethodBuildItem> toolsBuildItem,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            ValidationPhaseBuildItem validationPhase,
            BuildProducer<ValidationPhaseBuildItem.ValidationErrorBuildItem> validationErrors) {
        IndexView index = beanArchiveIndex.getIndex();
        for (ToolMethodBuildItem item : toolsBuildItem) {
            String methodName = item.getToolsMethodInfo().declaringClass().name() + "." + item.getToolsMethodInfo().name();
            var ig = item.getToolMethodCreateInfo().getInputGuardrails();
            var og = item.getToolMethodCreateInfo().getOutputGuardrails();
            ValidationContext validationContext = validationPhase.getContext();
            if (ig != null && ig.hasGuardrails()) {
                for (String inputGuardrailClassName : ig.getClassNames()) {
                    DotName classDotName = DotName.createSimple(inputGuardrailClassName);
                    List<BeanInfo> beans = validationContext.beans().withBeanType(classDotName).collect();
                    if (beans.size() > 1) {
                        String message = String.format(
                                "There must be exactly one bean that matches the input guardrail '%s' declared on '%s':\n\t- %s",
                                inputGuardrailClassName,
                                methodName,
                                beans.stream().map(Object::toString).collect(Collectors.joining("\n\t- ")));
                        validationErrors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
                    } else if (beans.isEmpty() && !hasNoArgsCtor(index, classDotName)) {
                        String msg = String.format(
                                "Input guardrail class '%s' for tool method '%s' is neither a CDI bean, nor declares a public no-args constructor. "
                                        + "Add a bean-defining annotation like @ApplicationScoped to enable dependency injection.",
                                inputGuardrailClassName, methodName);
                        validationErrors
                                .produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(new ValidationException(msg)));
                    }
                }
            }
            if (og != null && og.hasGuardrails()) {
                for (String outputGuardrailClassName : og.getClassNames()) {
                    DotName classDotName = DotName.createSimple(outputGuardrailClassName);
                    List<BeanInfo> beans = validationPhase.getContext().beans().withBeanType(classDotName).collect();
                    if (beans.size() > 1) {
                        String message = String.format(
                                "There must be exactly one bean that matches the output guardrail '%s' declared on '%s':\n\t- %s",
                                outputGuardrailClassName,
                                methodName,
                                beans.stream().map(Object::toString).collect(Collectors.joining("\n\t- ")));

                        validationErrors.produce(new ValidationErrorBuildItem(new IllegalStateException(message)));
                    } else if (beans.isEmpty() && !hasNoArgsCtor(index, classDotName)) {
                        String msg = String.format(
                                "Output guardrail class '%s' for tool method '%s' is neither a CDI bean, nor declares a public no-args constructor. "
                                        + "Add a bean-defining annotation like @ApplicationScoped to enable dependency injection.",
                                outputGuardrailClassName, methodName);
                        validationErrors
                                .produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(new ValidationException(msg)));
                    }
                }
            }
        }

    }

    private static boolean hasNoArgsCtor(IndexView index,
            DotName classDotName) {
        boolean hasNoArgsCtor = false;
        ClassInfo igClassInfo = index.getClassByName(classDotName);
        if (igClassInfo != null) {
            hasNoArgsCtor = igClassInfo.hasNoArgsConstructor();
        }
        return hasNoArgsCtor;
    }

    public static String resolveToolName(MethodInfo toolMethod) {
        AnnotationInstance instance = toolMethod.annotation(TOOL);
        if (instance == null) {
            return null;
        }
        AnnotationValue nameValue = instance.value("name");
        String toolName = getToolName(nameValue, toolMethod);
        return toolName;
    }

    // TODO: generalize this if necessary
    static void warnAboutMissingDeps(CurateOutcomeBuildItem curateOutcomeBuildItem, Set<String> toolClasses) {
        if (toolClasses.contains("dev.langchain4j.web.search.WebSearchTool")
                && curateOutcomeBuildItem.getApplicationModel().getDependencies().stream()
                        .noneMatch(d -> d.isRuntimeCp() && "quarkus-langchain4j-tavily".equals(d.getArtifactId()))) {
            log.warn(
                    "If you plan on using the 'WebSearchTool' you most likely need to add the 'io.quarkiverse.langchain4j:quarkus-langchain4j-tavily' extension.");
        }
    }

    @BuildStep
    ExecutionModelAnnotationsAllowedBuildItem toolsMethods() {
        return new ExecutionModelAnnotationsAllowedBuildItem(new Predicate<MethodInfo>() {
            @Override
            public boolean test(MethodInfo method) {
                return method.hasDeclaredAnnotation(DotNames.TOOL);
            }
        });
    }

    private void validateExecutionModel(ToolMethodCreateInfo methodCreateInfo, MethodInfo toolMethod,
            BuildProducer<ValidationPhaseBuildItem.ValidationErrorBuildItem> validation) {
        String methodName = toolMethod.declaringClass().name() + "." + toolMethod.name();

        if (MULTI.equals(toolMethod.returnType().name())) {
            validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                    new Exception("Method " + methodName + " returns Multi, which is not supported for tools")));
        }

        if (methodCreateInfo.executionModel() == ToolMethodCreateInfo.ExecutionModel.VIRTUAL_THREAD) {
            // We can't use Uni or CS with virtual thread
            if (UNI.equals(toolMethod.returnType().name())) {
                validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                        new Exception("Method " + methodName
                                + " returns Uni, which is not supported with @RunOnVirtualThread for tools")));
            }
            if (COMPLETION_STAGE.equals(toolMethod.returnType().name())) {
                validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                        new Exception("Method " + methodName
                                + " returns CompletionStage, which is not supported with @RunOnVirtualThread for tools")));
            }
        }

    }

    /**
     * Validates tool guardrail configurations at build time.
     * <p>
     * Performs the following validations:
     * </p>
     * <ul>
     * <li>Guardrail classes must exist in the index</li>
     * <li>Input guardrail classes must implement
     * {@link ToolInputGuardrail}</li>
     * <li>Output guardrail classes must implement
     * {@link ToolOutputGuardrail}</li>
     * <li>Guardrail classes should be CDI beans (warning if not)</li>
     * </ul>
     *
     * @param toolMethod the tool method being validated
     * @param inputGuardrails the input guardrails configuration
     * @param outputGuardrails the output guardrails configuration
     * @param index the Jandex index
     * @param validation the validation error producer
     */
    private void validateGuardrails(
            MethodInfo toolMethod,
            ToolInputGuardrailsLiteral inputGuardrails,
            ToolOutputGuardrailsLiteral outputGuardrails,
            IndexView index,
            BuildProducer<ValidationPhaseBuildItem.ValidationErrorBuildItem> validation) {

        String methodName = toolMethod.declaringClass().name() + "." + toolMethod.name();

        // Validate input guardrails
        if (inputGuardrails != null) {
            for (String guardrailClassName : inputGuardrails.getClassNames()) {
                DotName guardrailName = DotName.createSimple(guardrailClassName);
                ClassInfo guardrailClass = index.getClassByName(guardrailName);

                // Check if class exists
                if (guardrailClass == null) {
                    validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new IllegalStateException(
                                    "Input guardrail class '" + guardrailClassName + "' not found in index for tool method '"
                                            + methodName + "'. Ensure the class is on the classpath.")));
                    continue;
                }

                // Check if it implements ToolInputGuardrail
                if (!implementsInterface(guardrailClass, LangChain4jDotNames.TOOL_INPUT_GUARDRAIL, index)) {
                    validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new IllegalStateException(
                                    "Input guardrail class '" + guardrailClassName + "' must implement "
                                            + LangChain4jDotNames.TOOL_INPUT_GUARDRAIL + " for tool method '" + methodName
                                            + "'")));
                }

                // The validation to make sure the guardrail is a CDI beans is done afterwards.
            }
        }

        // Validate output guardrails
        if (outputGuardrails != null) {
            for (String guardrailClassName : outputGuardrails.getClassNames()) {
                DotName guardrailName = DotName.createSimple(guardrailClassName);
                ClassInfo guardrailClass = index.getClassByName(guardrailName);

                // Check if class exists
                if (guardrailClass == null) {
                    validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new IllegalStateException(
                                    "Output guardrail class '" + guardrailClassName
                                            + "' not found in index for tool method '"
                                            + methodName + "'. Ensure the class is on the classpath.")));
                    continue;
                }

                // Check if it implements ToolOutputGuardrail
                if (!implementsInterface(guardrailClass, LangChain4jDotNames.TOOL_OUTPUT_GUARDRAIL, index)) {
                    validation.produce(new ValidationPhaseBuildItem.ValidationErrorBuildItem(
                            new IllegalStateException(
                                    "Output guardrail class '" + guardrailClassName + "' must implement "
                                            + LangChain4jDotNames.TOOL_OUTPUT_GUARDRAIL + " for tool method '" + methodName
                                            + "'")));
                }

                // The validation to make sure the guardrail is a CDI beans is done afterwards.
            }
        }
    }

    /**
     * Checks if a class implements a specific interface, including through inheritance.
     *
     * @param classInfo the class to check
     * @param interfaceName the interface to look for
     * @param index the Jandex index
     * @return true if the class implements the interface
     */
    private boolean implementsInterface(ClassInfo classInfo, DotName interfaceName, IndexView index) {
        // Check direct interfaces
        if (classInfo.interfaceNames().contains(interfaceName)) {
            return true;
        }

        // Check parent class
        if (classInfo.superName() != null && !DotNames.OBJECT.equals(classInfo.superName())) {
            ClassInfo superClass = index.getClassByName(classInfo.superName());
            if (superClass != null && implementsInterface(superClass, interfaceName, index)) {
                return true;
            }
        }

        // Check implemented interfaces recursively
        for (DotName implementedInterface : classInfo.interfaceNames()) {
            ClassInfo interfaceClass = index.getClassByName(implementedInterface);
            if (interfaceClass != null && implementsInterface(interfaceClass, interfaceName, index)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Transforms ToolsMetadataBeforeRemovalBuildItem into ToolsMetadataBuildItem by filtering
     * out tools belonging to beans that have been removed by ArC.
     */
    @BuildStep
    @Record(ExecutionTime.STATIC_INIT)
    public ToolsMetadataBuildItem filterOutRemovedTools(
            ToolsMetadataBeforeRemovalBuildItem beforeRemoval,
            ValidationPhaseBuildItem validationPhase,
            BuildProducer<ValidationErrorBuildItem> validationErrors, // make sure the build step is executed at the right time
            RecorderContext recorderContext,
            ToolsRecorder recorder) {
        if (beforeRemoval != null) {
            recorderContext.registerSubstitution(ToolSpecification.class, ToolSpecificationObjectSubstitution.Serialized.class,
                    ToolSpecificationObjectSubstitution.class);
            registerJsonSchema(recorderContext);
            Map<String, List<ToolMethodCreateInfo>> metadataWithoutRemovedBeans = beforeRemoval.getMetadata().entrySet()
                    .stream()
                    .filter(entry -> validationPhase.getContext().removedBeans().stream()
                            .noneMatch(
                                    retainedBean -> DotName.createSimple(entry.getKey()).equals(retainedBean.getBeanClass())))
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
            ToolsMetadataBuildItem toolsMetadata = new ToolsMetadataBuildItem(metadataWithoutRemovedBeans);
            recorder.setMetadata(toolsMetadata.getMetadata());
            log.debug("Tool classes before filtering out removed beans: " + beforeRemoval.getMetadata().keySet());
            log.debug("Tool classes after filtering out removed beans: " + toolsMetadata.getMetadata().keySet());
            return toolsMetadata;
        } else {
            return null;
        }
    }

    private boolean ignoreToolMethod(MethodInfo toolMethod, IndexView indexView) {
        ClassInfo declaringClass = toolMethod.declaringClass();
        if (LangChain4jDotNames.WEB_SEARCH_TOOL.equals(declaringClass.name())) {
            // WebSearchTool is included in LangChain4j and is annotated with @Tool
            // However, we can't add this automatically since there is no bean that implements it
            // As a heuristic, we simply ignore it if there is no implementation of WebSearchEngine available
            if (indexView.getAllKnownImplementors(LangChain4jDotNames.WEB_SEARCH_ENGINE).isEmpty()) {
                log.debug("Ignoring tool " + LangChain4jDotNames.WEB_SEARCH_TOOL + "#" + toolMethod.name()
                        + " as there is no implementation of " + LangChain4jDotNames.WEB_SEARCH_ENGINE + " on the classpath");
                return true;
            }
        }
        return false;
    }

    private static String createUniqueSignature(MethodInfo toolMethod) {
        StringBuilder sigBuilder = new StringBuilder();
        sigBuilder.append(toolMethod.name())
                .append(toolMethod.returnType().name().toString());
        for (MethodParameterInfo t : toolMethod.parameters()) {
            sigBuilder.append(t.type().name().toString());
        }
        return sigBuilder.toString();
    }

    private static String getToolName(AnnotationValue nameValue, MethodInfo methodInfo) {
        if (nameValue == null) {
            return methodInfo.name();
        }

        String annotationValue = nameValue.asString();
        if (annotationValue.isEmpty()) {
            return methodInfo.name();
        }
        return annotationValue;
    }

    private static String getToolDescription(AnnotationValue descriptionValue) {
        if (descriptionValue == null) {
            return "";
        }
        return String.join("\n", descriptionValue.asStringArray());
    }

    private static String generateInvoker(MethodInfo methodInfo, ClassOutput classOutput,
            Map<String, Integer> nameToParamPosition, Short memoryIdParamPosition, Short invocationParamsParamPosition,
            Short invocationContextParamPosition, String methodSignature, Map<String, String> defaultValues) {
        String implClassName = methodInfo.declaringClass().name() + "$$QuarkusInvoker$" + methodInfo.name() + "_"
                + HashUtil.sha1(methodSignature);
        try (ClassCreator classCreator = ClassCreator.builder()
                .classOutput(classOutput)
                .className(implClassName)
                .interfaces(ToolInvoker.class)
                .build()) {

            MethodCreator invokeMc = classCreator.getMethodCreator(
                    MethodDescriptor.ofMethod(implClassName, "invoke", Object.class, Object.class, Object[].class));

            ResultHandle result;
            ResultHandle[] targetMethodHandles = EMPTY_RESULT_HANDLE_ARRAY;
            if (methodInfo.parametersCount() > 0) {
                List<ResultHandle> argumentHandles = new ArrayList<>(methodInfo.parametersCount());
                for (int i = 0; i < methodInfo.parametersCount(); i++) {
                    argumentHandles.add(invokeMc.readArrayValue(invokeMc.getMethodParam(1), i));
                }
                targetMethodHandles = argumentHandles.toArray(EMPTY_RESULT_HANDLE_ARRAY);
            }

            if (Modifier.isStatic(methodInfo.flags()) && methodInfo.declaringClass().isInterface()) {
                result = invokeMc.invokeStaticInterfaceMethod(MethodDescriptor.of(methodInfo), targetMethodHandles);
            } else if (Modifier.isStatic(methodInfo.flags())) {
                result = invokeMc.invokeStaticMethod(MethodDescriptor.of(methodInfo), targetMethodHandles);
            } else if (methodInfo.declaringClass().isInterface()) {
                result = invokeMc.invokeInterfaceMethod(MethodDescriptor.of(methodInfo), invokeMc.getMethodParam(0),
                        targetMethodHandles);
            } else {
                result = invokeMc.invokeVirtualMethod(MethodDescriptor.of(methodInfo), invokeMc.getMethodParam(0),
                        targetMethodHandles);
            }

            boolean toolReturnsVoid = methodInfo.returnType().kind() == Type.Kind.VOID;
            if (toolReturnsVoid) {
                invokeMc.returnValue(invokeMc.loadNull());
            } else {
                invokeMc.returnValue(result);
            }

            MethodCreator methodMetadataMc = classCreator
                    .getMethodCreator(MethodDescriptor.ofMethod(implClassName, "methodMetadata",
                            ToolInvoker.MethodMetadata.class));
            ResultHandle nameToParamPositionHandle = methodMetadataMc.newInstance(HASHMAP_CTOR);
            for (var entry : nameToParamPosition.entrySet()) {
                methodMetadataMc.invokeInterfaceMethod(MAP_PUT, nameToParamPositionHandle,
                        methodMetadataMc.load(entry.getKey()),
                        methodMetadataMc.load(entry.getValue()));
            }

            ResultHandle defaultValuesHandle = methodMetadataMc.newInstance(HASHMAP_CTOR);
            for (var entry : defaultValues.entrySet()) {
                methodMetadataMc.invokeInterfaceMethod(MAP_PUT, defaultValuesHandle,
                        methodMetadataMc.load(entry.getKey()),
                        methodMetadataMc.load(entry.getValue()));
            }

            ResultHandle resultHandle = methodMetadataMc.newInstance(METHOD_METADATA_CTOR,
                    methodMetadataMc.load(toolReturnsVoid),
                    nameToParamPositionHandle,
                    memoryIdParamPosition != null ? methodMetadataMc.load(Integer.valueOf(memoryIdParamPosition))
                            : methodMetadataMc.loadNull(),
                    invocationParamsParamPosition != null
                            ? methodMetadataMc.load(Integer.valueOf(invocationParamsParamPosition))
                            : methodMetadataMc.loadNull(),
                    invocationContextParamPosition != null
                            ? methodMetadataMc.load(Integer.valueOf(invocationContextParamPosition))
                            : methodMetadataMc.loadNull(),
                    defaultValuesHandle);
            methodMetadataMc.returnValue(resultHandle);
        }
        return implClassName;
    }

    private String generateArgumentMapper(MethodInfo methodInfo, ClassOutput classOutput,
            String methodSignature) {
        String implClassName = methodInfo.declaringClass().name() + "$$QuarkusToolArgumentMapper$" + methodInfo.name() + "_"
                + HashUtil.sha1(methodSignature);
        try (ClassCreator classCreator = ClassCreator.builder()
                .classOutput(classOutput)
                .className(implClassName)
                .interfaces(Mappable.class)
                .build()) {

            List<FieldDescriptor> fieldDescriptors = new ArrayList<>();
            for (MethodParameterInfo parameter : methodInfo.parameters()) {
                // the field is what Jackson binds the LLM's JSON argument to, so it has to carry the name the LLM
                // was shown in the schema, which is also the key of nameToParamPosition and of the default values
                FieldDescriptor fieldDescriptor = FieldDescriptor.of(implClassName, parameterName(parameter),
                        parameter.type().name().toString());
                fieldDescriptors.add(fieldDescriptor);

                FieldCreator field = classCreator.getFieldCreator(fieldDescriptor);
                field.setModifiers(Modifier.PUBLIC);

                String genericSignature = genericFieldSignature(parameter.type());
                if (genericSignature != null) {
                    field.setSignature(genericSignature);
                }
            }

            MethodCreator mc = classCreator
                    .getMethodCreator(MethodDescriptor.ofMethod(implClassName, "obtainFieldValuesMap", Map.class));
            ResultHandle mapHandle = mc.newInstance(MethodDescriptor.ofConstructor(HashMap.class));
            for (FieldDescriptor field : fieldDescriptors) {
                ResultHandle fieldValue = mc.readInstanceField(field, mc.getThis());
                mc.invokeInterfaceMethod(MAP_PUT, mapHandle, mc.load(field.getName()), fieldValue);
            }
            mc.returnValue(mapHandle);
        }
        return implClassName;
    }

    /**
     * Tracks the complex types of one tool's parameters while their schema is built, so that a type which refers to
     * itself, directly or through other types, gets a {@code $ref} instead of being expanded forever. Mirrors the
     * recursion handling of {@code dev.langchain4j.internal.JsonSchemaElementUtils}: the recursive type's schema goes
     * into the {@code $defs} of the tool's parameters, under the same reference name.
     */
    private static final class SchemaContext {
        private final Set<DotName> inProgress = new HashSet<>();
        private final Set<DotName> recursive = new HashSet<>();
        private final Map<String, JsonSchemaElement> definitions = new LinkedHashMap<>();

        static String reference(DotName typeName) {
            return generateUUIDFrom(typeName.toString());
        }
    }

    private JsonSchemaElement toJsonSchemaElement(MethodParameterInfo parameter, IndexView index, SchemaContext context) {
        // the LLM must be shown the schema of the wrapped type, not of Optional itself, mirroring
        // ToolSpecifications#jsonSchemaElementFrom(Parameter, Map) in langchain4j core
        Type type = unwrapOptional(parameter.type());
        String description = descriptionFrom(parameter);

        return toJsonSchemaElement(type, index, description, context);
    }

    private static boolean isOptional(Type type) {
        return OPTIONAL.equals(type.name());
    }

    /**
     * Returns the type argument of an {@code Optional<T>} type, or the type itself when it is not an
     * {@code Optional} (or is a raw one, which carries no type argument to unwrap to).
     */
    private static Type unwrapOptional(Type type) {
        if (isOptional(type) && type.kind() == Type.Kind.PARAMETERIZED_TYPE) {
            return type.asParameterizedType().arguments().get(0);
        }
        return type;
    }

    private JsonSchemaElement toJsonSchemaElement(Type type, IndexView index, String description, SchemaContext context) {
        DotName typeName = type.name();

        if (type.kind() == Type.Kind.WILDCARD_TYPE) {
            Type boundType = type.asWildcardType().extendsBound();
            if (boundType == null) {
                boundType = type.asWildcardType().superBound();
            }
            if (boundType != null) {
                return toJsonSchemaElement(boundType, index, description, context);
            } else {
                throw new IllegalArgumentException("Unsupported wildcard type with no bounds: " + type);
            }
        }
        if (DotNames.STRING.equals(typeName) || DotNames.CHARACTER.equals(typeName)
                || DotNames.PRIMITIVE_CHAR.equals(typeName)) {
            return JsonStringSchema.builder().description(description).build();
        }

        if (DotNames.UUID.equals(typeName)) {
            // a UUID is a string to the model, like upstream JsonSchemaElementUtils#isJsonString says
            return JsonStringSchema.builder()
                    .description(Optional.ofNullable(description).orElse(DEFAULT_UUID_DESCRIPTION))
                    .build();
        }

        if (DotNames.BOOLEAN.equals(typeName) || DotNames.PRIMITIVE_BOOLEAN.equals(typeName)) {
            return JsonBooleanSchema.builder().description(description).build();
        }

        if (DotNames.BYTE.equals(typeName) || DotNames.PRIMITIVE_BYTE.equals(typeName)
                || DotNames.SHORT.equals(typeName) || DotNames.PRIMITIVE_SHORT.equals(typeName)
                || DotNames.INTEGER.equals(typeName) || DotNames.PRIMITIVE_INT.equals(typeName)
                || DotNames.LONG.equals(typeName) || DotNames.PRIMITIVE_LONG.equals(typeName)
                || DotNames.BIG_INTEGER.equals(typeName)) {
            return JsonIntegerSchema.builder().description(description).build();
        }

        // TODO put constraints on min and max?
        if (DotNames.FLOAT.equals(typeName) || DotNames.PRIMITIVE_FLOAT.equals(typeName)
                || DotNames.DOUBLE.equals(typeName) || DotNames.PRIMITIVE_DOUBLE.equals(typeName)
                || DotNames.BIG_DECIMAL.equals(typeName)) {
            return JsonNumberSchema.builder().description(description).build();
        }

        if (JAVA_TIME_NAMES.stream().anyMatch(typeName::equals)) {
            // TODO In the future we can implement parsing validation with patterns
            return JsonStringSchema.builder().description(description).build();
        }

        // TODO something else?
        if (type.kind() == Type.Kind.ARRAY || isCollection(type, index)) {
            ParameterizedType parameterizedType = type.kind() == Type.Kind.PARAMETERIZED_TYPE ? type.asParameterizedType()
                    : null;

            Type elementType;
            if (type.kind() == Type.Kind.ARRAY) {
                elementType = type.asArrayType().component();
            } else if (parameterizedType != null && parameterizedType.arguments().size() == 1) {
                elementType = parameterizedType.arguments().get(0);
            } else {
                // a raw collection carries no element type, so the items can be anything - same as upstream
                elementType = ClassType.OBJECT_TYPE;
            }

            JsonSchemaElement element = toJsonSchemaElement(elementType, index, null, context);

            return JsonArraySchema.builder().description(description).items(element).build();
        }

        if (isEnum(type, index)) {
            var enums = Arrays.stream(enumConstants(type))
                    .filter(e -> e.getClass().isEnum())
                    .map(e -> ((Enum<?>) e).name())
                    .toList();

            return JsonEnumSchema.builder()
                    .enumValues(enums)
                    .description(Optional.ofNullable(description).orElseGet(() -> descriptionFrom(type, index)))
                    .build();
        }

        if (isComplexType(type)) {
            if (!context.inProgress.add(typeName)) {
                // the type refers to itself: point back to it instead of expanding it again
                context.recursive.add(typeName);
                return JsonReferenceSchema.builder().reference(SchemaContext.reference(typeName)).build();
            }
            try {
                var builder = JsonObjectSchema.builder()
                        .description(Optional.ofNullable(description).orElseGet(() -> descriptionFrom(type, index)));

                ClassInfo targetClass = index.getClassByName(type.name());

                if (targetClass != null) {
                    List<String> required = new ArrayList<>();
                    buildSchema(index, builder, targetClass, context, required);
                    builder.required(required);
                } else {
                    log.warnf("The type '%s' could not be accessed from the index", type.name());
                }

                JsonObjectSchema schema = builder.build();
                if (context.recursive.contains(typeName)) {
                    context.definitions.putIfAbsent(SchemaContext.reference(typeName), schema);
                }
                return schema;
            } finally {
                context.inProgress.remove(typeName);
            }
        }

        throw new IllegalArgumentException("Unsupported type: " + type);
    }

    /**
     * Adds the fields of a complex tool-parameter type to its object schema. Like upstream
     * {@code JsonSchemaElementUtils#jsonObjectOrReferenceSchemaFrom} does for tool parameters, every field is
     * {@code required} unless it carries a {@code @JsonProperty} that says otherwise (upstream's
     * {@code isRequired(Field, true)}): a field the LLM is free to omit arrives as {@code null} in the tool,
     * so the user's type has to opt into that explicitly.
     */
    private void buildSchema(IndexView index, Builder builder, ClassInfo targetClass, SchemaContext context,
            List<String> required) {
        if (targetClass.superName() != null) {
            ClassInfo superClass = index.getClassByName(targetClass.superName());
            if (superClass != null) {
                buildSchema(index, builder, superClass, context, required);
            }
        }
        Optional.of(targetClass)
                .map(ClassInfo::fields)
                .orElseGet(List::of)
                .forEach(field -> {
                    if (Modifier.isStatic(field.flags()) || field.hasAnnotation(JSON_IGNORE)) {
                        // skip static fields and fields annotated with @JsonIgnore
                        return;
                    }
                    var fieldName = field.name();
                    var fieldType = field.type();
                    var fieldDescription = descriptionFrom(field);
                    var fieldSchema = toJsonSchemaElement(fieldType, index, fieldDescription, context);

                    builder.addProperty(fieldName, fieldSchema);
                    if (isRequired(field)) {
                        required.add(fieldName);
                    }
                });
    }

    /**
     * Mirrors upstream {@code JsonSchemaElementUtils#isRequired(Field, boolean)} with the default of {@code true}
     * that {@code ToolSpecifications} uses for tool parameters: a {@code @JsonProperty} on the field decides, and
     * its {@code required} attribute defaults to {@code false} (Jandex does not materialize annotation defaults).
     */
    private static boolean isRequired(FieldInfo field) {
        AnnotationInstance jsonProperty = field.annotation(JSON_PROPERTY);
        if (jsonProperty == null) {
            return true;
        }
        AnnotationValue required = jsonProperty.value("required");
        return required != null && required.asBoolean();
    }

    private boolean isComplexType(Type type) {
        return type.kind() == Type.Kind.CLASS || type.kind() == Type.Kind.PARAMETERIZED_TYPE;
    }

    /**
     * Whether the type is a {@link Collection} of any kind ({@code Collection}, {@code List}, {@code Set},
     * {@code ArrayList}, {@code SortedSet}, a user class extending one of those, ...) and so has to be described to
     * the LLM as a JSON array, like upstream {@code JsonSchemaElementUtils} does with
     * {@code Collection.class.isAssignableFrom(clazz)}. Application classes are resolved through the index; types
     * that are not in it (the JDK collection types) are loaded instead.
     */
    private static boolean isCollection(Type type, IndexView index) {
        if (type.kind() != Type.Kind.CLASS && type.kind() != Type.Kind.PARAMETERIZED_TYPE) {
            return false;
        }
        DotName typeName = type.name();
        if (DotNames.COLLECTION.equals(typeName) || DotNames.LIST.equals(typeName) || DotNames.SET.equals(typeName)) {
            return true;
        }
        ClassInfo classInfo = index.getClassByName(typeName);
        if (classInfo != null) {
            for (DotName interfaceName : classInfo.interfaceNames()) {
                if (isCollection(ClassType.create(interfaceName), index)) {
                    return true;
                }
            }
            DotName superName = classInfo.superName();
            return superName != null && !DotNames.OBJECT.equals(superName)
                    && isCollection(ClassType.create(superName), index);
        }
        try {
            return Collection.class.isAssignableFrom(
                    JandexUtil.load(type, Thread.currentThread().getContextClassLoader()));
        } catch (RuntimeException e) {
            log.debugf(e, "Could not load type '%s' to check whether it is a collection", typeName);
            return false;
        }
    }

    /**
     * Whether the type is an enum. Application enums are found in the index; an enum that is not indexed (a JDK enum
     * such as {@code java.time.DayOfWeek}, or one from a dependency without a Jandex index) is loaded instead, so
     * that it is still described to the LLM as an enum schema the way upstream's {@code Class#isEnum()} check does,
     * rather than falling through to the complex-type branch as an empty object.
     */
    private boolean isEnum(Type returnType, IndexView index) {
        if (returnType.kind() != Type.Kind.CLASS) {
            return false;
        }
        ClassInfo maybeEnum = index.getClassByName(returnType.name());
        if (maybeEnum != null) {
            return maybeEnum.isEnum();
        }
        try {
            return JandexUtil.load(returnType, Thread.currentThread().getContextClassLoader()).isEnum();
        } catch (RuntimeException e) {
            log.debugf(e, "Could not load type '%s' to check whether it is an enum", returnType.name());
            return false;
        }
    }

    private static String descriptionFrom(String[] description) {
        return (description != null) ? String.join(" ", description) : null;
    }

    /**
     * Reads a class-level {@code @Description} from the <em>declaration</em> of the given type.
     * <p>
     * {@link Type#annotation(DotName)} only reports <em>type-use</em> annotations, written at the usage site.
     * {@code @Description} is declared {@code @Target({FIELD, TYPE})}, so it can never appear there and the
     * declaration has to be resolved through the index instead. Mirrors
     * {@code JsonSchemaElementUtils#descriptionFrom(Class)} in langchain4j core.
     */
    private static String descriptionFrom(Type type, IndexView index) {
        ClassInfo classInfo = index.getClassByName(type.name());
        if (classInfo == null) {
            return null;
        }
        return Optional.ofNullable(classInfo.declaredAnnotation(DESCRIPTION))
                .map(annotationInstance -> descriptionFrom(annotationInstance.value().asStringArray()))
                .orElse(null);
    }

    private static String descriptionFrom(FieldInfo field) {
        return Optional.ofNullable(field.annotation(DESCRIPTION))
                .map(annotationInstance -> descriptionFrom(annotationInstance.value().asStringArray()))
                .orElse(null);
    }

    private static String descriptionFrom(MethodParameterInfo parameter) {
        return Optional.ofNullable(parameter.annotation(P))
                .map(ToolProcessor::descriptionFrom)
                .orElse(null);
    }

    /**
     * The name the LLM sees for a tool parameter: {@code @P#name()} when set, otherwise the Java parameter name.
     * Mirrors {@code ToolSpecifications#toolSpecificationFrom} and {@code DefaultToolExecutor#getName} in
     * langchain4j. This is the single key under which a parameter is known everywhere outside the method
     * signature: the schema property, its {@code required} entry, its default value, the generated argument
     * mapper's field and the name-to-position map the executor uses to place the argument.
     */
    private static String parameterName(MethodParameterInfo parameter) {
        AnnotationInstance pAnnotation = parameter.annotation(P);
        if (pAnnotation != null) {
            String name = stringValueOrNull(pAnnotation, "name");
            if (name != null) {
                return name;
            }
        }
        return parameter.name();
    }

    /**
     * {@code @P#description()} and {@code @P#value()} are aliases; a blank one means "not set", so that it does not
     * shadow a description declared on the parameter's type.
     */
    private static String descriptionFrom(AnnotationInstance pAnnotation) {
        String description = stringValueOrNull(pAnnotation, "description");
        return description != null ? description : stringValueOrNull(pAnnotation, "value");
    }

    private static String stringValueOrNull(AnnotationInstance annotation, String member) {
        AnnotationValue value = annotation.value(member);
        if (value == null || value.asString().isBlank()) {
            return null;
        }
        return value.asString();
    }

    private static Object[] enumConstants(Type type) {
        return JandexUtil.load(type, Thread.currentThread().getContextClassLoader()).getEnumConstants();
    }

    /**
     * Simply removes the {@code private} modifier from tool methods
     */
    private static class RemovePrivateFromMethodsVisitor implements
            BiFunction<String, ClassVisitor, ClassVisitor> {

        private final List<MethodInfo> privateMethods;

        private RemovePrivateFromMethodsVisitor(List<MethodInfo> privateMethods) {
            this.privateMethods = privateMethods;
        }

        @Override
        public ClassVisitor apply(String className, ClassVisitor classVisitor) {
            ClassTransformer transformer = new ClassTransformer(className);
            for (MethodInfo method : privateMethods) {
                transformer.modifyMethod(MethodDescriptor.of(method)).removeModifiers(Opcodes.ACC_PRIVATE);
            }
            return transformer.applyTo(classVisitor);
        }
    }

    private ToolMethodCreateInfo.ExecutionModel determineExecutionModel(MethodInfo methodInfo) {
        if (methodInfo.hasAnnotation(BLOCKING)) {
            return ToolMethodCreateInfo.ExecutionModel.BLOCKING;
        }
        Type returnedType = methodInfo.returnType();
        if (methodInfo.hasAnnotation(NON_BLOCKING)
                || UNI.equals(returnedType.name()) || COMPLETION_STAGE.equals(returnedType.name())
                || MULTI.equals(returnedType.name())) {
            return ToolMethodCreateInfo.ExecutionModel.NON_BLOCKING;
        }
        if (methodInfo.hasAnnotation(RUN_ON_VIRTUAL_THREAD)) {
            return ToolMethodCreateInfo.ExecutionModel.VIRTUAL_THREAD;
        }
        return ToolMethodCreateInfo.ExecutionModel.BLOCKING;
    }

    /**
     * {@code @Tool#requiresApproval} defaults to {@code false}, and Jandex does not materialize annotation defaults.
     */
    private static boolean requiresApproval(AnnotationInstance toolAnnotation) {
        AnnotationValue requiresApproval = toolAnnotation.value("requiresApproval");
        return requiresApproval != null && requiresApproval.asBoolean();
    }

    /**
     * The parameter type names of the tool method, which identify the tool that a call suspended for approval runs with.
     */
    private static List<String> parameterTypeNames(MethodInfo toolMethod) {
        List<String> names = new ArrayList<>(toolMethod.parametersCount());
        for (Type parameterType : toolMethod.parameterTypes()) {
            names.add(parameterType.name().toString());
        }
        return names;
    }

    private static boolean returnsAsyncResult(MethodInfo methodInfo) {
        DotName returnedType = methodInfo.returnType().name();
        return UNI.equals(returnedType) || MULTI.equals(returnedType) || COMPLETION_STAGE.equals(returnedType);
    }

    /**
     * Gathers input guardrails from a tool method.
     * <p>
     * Looks for {@code @ToolInputGuardrails} annotation on the method and extracts
     * the guardrail class names to create a literal representation.
     * </p>
     *
     * @param methodInfo the tool method to inspect
     * @return input guardrails literal, or null if no guardrails are configured
     */
    private static ToolInputGuardrailsLiteral gatherInputGuardrails(MethodInfo methodInfo) {
        AnnotationInstance annotation = methodInfo.annotation(LangChain4jDotNames.TOOL_INPUT_GUARDRAILS);
        if (annotation == null) {
            return null;
        }

        List<String> guardrailClassNames = gatherGuardrailClassNames(annotation);
        return guardrailClassNames.isEmpty() ? null : new ToolInputGuardrailsLiteral(guardrailClassNames);
    }

    /**
     * Gathers output guardrails from a tool method.
     * <p>
     * Looks for {@code @ToolOutputGuardrails} annotation on the method and extracts
     * the guardrail class names to create a literal representation.
     * </p>
     *
     * @param methodInfo the tool method to inspect
     * @return output guardrails literal, or null if no guardrails are configured
     */
    private static ToolOutputGuardrailsLiteral gatherOutputGuardrails(MethodInfo methodInfo) {
        AnnotationInstance annotation = methodInfo.annotation(LangChain4jDotNames.TOOL_OUTPUT_GUARDRAILS);
        if (annotation == null) {
            return null;
        }

        List<String> guardrailClassNames = gatherGuardrailClassNames(annotation);
        return guardrailClassNames.isEmpty() ? null : new ToolOutputGuardrailsLiteral(guardrailClassNames);
    }

    /**
     * Extracts guardrail class names from a guardrails annotation.
     *
     * @param annotation the annotation instance (either ToolInputGuardrails or ToolOutputGuardrails)
     * @return list of fully qualified guardrail class names
     */
    private static List<String> gatherGuardrailClassNames(AnnotationInstance annotation) {
        AnnotationValue value = annotation.value();
        if (value == null) {
            return List.of();
        }

        return Arrays.stream(value.asClassArray())
                .map(type -> type.name().toString())
                .distinct()
                .toList();
    }

    private static class ObjectMapperHolder {
        private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
        private static final TypeReference<Map<String, Object>> MAP_TYPE_REF = new TypeReference<>() {
        };
    }

    private static String genericFieldSignature(Type type) {
        if (containsUnresolvedTypeVariable(type)) {
            throw new IllegalArgumentException("Tool parameter type must not contain unresolved type variables: " + type);
        }
        if (!containsParameterizedType(type)) {
            return null;
        }

        StringBuilder signature = new StringBuilder();
        GenericSignature.forType(type, GenericSignature.NO_SUBSTITUTION, signature);
        return signature.toString();
    }

    private static boolean containsParameterizedType(Type type) {
        return switch (type.kind()) {
            case PARAMETERIZED_TYPE -> true;
            case ARRAY -> containsParameterizedType(type.asArrayType().constituent());
            default -> false;
        };
    }

    private static boolean containsUnresolvedTypeVariable(Type type) {
        return switch (type.kind()) {
            case TYPE_VARIABLE, UNRESOLVED_TYPE_VARIABLE, TYPE_VARIABLE_REFERENCE -> true;
            case ARRAY -> containsUnresolvedTypeVariable(type.asArrayType().constituent());
            case PARAMETERIZED_TYPE -> {
                ParameterizedType parameterizedType = type.asParameterizedType();
                if (parameterizedType.owner() != null && containsUnresolvedTypeVariable(parameterizedType.owner())) {
                    yield true;
                }
                yield parameterizedType.arguments().stream().anyMatch(ToolProcessor::containsUnresolvedTypeVariable);
            }
            case WILDCARD_TYPE -> {
                Type extendsBound = type.asWildcardType().extendsBound();
                Type superBound = type.asWildcardType().superBound();
                yield (extendsBound != null && containsUnresolvedTypeVariable(extendsBound))
                        || (superBound != null && containsUnresolvedTypeVariable(superBound));
            }
            default -> false;
        };
    }
}
