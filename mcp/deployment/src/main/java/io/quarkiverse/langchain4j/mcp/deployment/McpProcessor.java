package io.quarkiverse.langchain4j.mcp.deployment;

import static io.quarkus.deployment.annotations.ExecutionTime.RUNTIME_INIT;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.ClassType;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.MethodParameterInfo;
import org.jboss.jandex.Type;
import org.jboss.logging.Logger;

import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.McpHeadersSupplier;
import dev.langchain4j.mcp.client.McpRoot;
import dev.langchain4j.mcp.registryclient.McpRegistryClient;
import dev.langchain4j.mcp.registryclient.model.McpRemote;
import dev.langchain4j.mcp.registryclient.model.McpRepository;
import dev.langchain4j.mcp.registryclient.model.McpServerList;
import dev.langchain4j.mcp.registryclient.model.McpTransport;
import io.quarkiverse.langchain4j.deployment.LangChain4jDotNames;
import io.quarkiverse.langchain4j.deployment.items.MethodRequiringToolApprovalBuildItem;
import io.quarkiverse.langchain4j.mcp.auth.McpClientAuthProvider;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientHealthCheck;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientName;
import io.quarkiverse.langchain4j.mcp.runtime.McpRecorder;
import io.quarkiverse.langchain4j.mcp.runtime.McpRegistryClientName;
import io.quarkiverse.langchain4j.mcp.runtime.McpResourceUpdatedEvent;
import io.quarkiverse.langchain4j.mcp.runtime.McpToolBox;
import io.quarkiverse.langchain4j.mcp.runtime.config.LocalLaunchParams;
import io.quarkiverse.langchain4j.mcp.runtime.config.McpBuildTimeConfiguration;
import io.quarkiverse.langchain4j.mcp.runtime.config.McpClientBuildTimeConfig;
import io.quarkiverse.langchain4j.mcp.runtime.config.McpToolApproval;
import io.quarkiverse.langchain4j.mcp.runtime.config.McpTransportType;
import io.quarkus.arc.deployment.OpenTelemetrySdkBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.deployment.UnremovableBeanBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.annotations.ExecutionTime;
import io.quarkus.deployment.annotations.Record;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.IndexDependencyBuildItem;
import io.quarkus.deployment.builditem.ShutdownContextBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.RuntimeInitializedClassBuildItem;
import io.quarkus.deployment.metrics.MetricsCapabilityBuildItem;
import io.quarkus.runtime.metrics.MetricsFactory;
import io.quarkus.smallrye.health.deployment.spi.HealthBuildItem;
import tools.jackson.core.type.TypeReference;

@SuppressWarnings("OptionalUsedAsFieldOrParameterType")
public class McpProcessor {

    private static final Logger log = Logger.getLogger(McpProcessor.class);

    private static final DotName MCP_CLIENT = DotName.createSimple(McpClient.class);
    private static final DotName MCP_REGISTRY_CLIENT = DotName.createSimple(McpRegistryClient.class);
    private static final DotName MCP_CLIENT_NAME = DotName.createSimple(McpClientName.class);
    private static final DotName MCP_REGISTRY_CLIENT_NAME = DotName.createSimple(McpRegistryClientName.class);
    private static final DotName MCP_RESOURCE_UPDATED_EVENT = DotName.createSimple(McpResourceUpdatedEvent.class);
    private static final DotName MCP_TOOL_BOX = DotName.createSimple(McpToolBox.class);
    private static final DotName OBSERVES = DotName.createSimple("jakarta.enterprise.event.Observes");
    private static final Set<String> RESERVED_MCP_SECTION_NAMES = Set.of("health", "registry-client", "tracing",
            "apicurio-registry");
    private static final String PROTOCOL_PACKAGE_PREFIX = "dev.langchain4j.mcp.protocol.";
    private static final String MCP_PACKAGE_PREFIX = "dev.langchain4j.mcp.";
    private static final String JACKSON_ANNOTATION_PREFIX = "com.fasterxml.jackson.annotation.";

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @BuildStep
    public void generateMcpConfigFileContents(McpBuildTimeConfiguration mcpBuildTimeConfiguration,
            BuildProducer<McpConfigFileContentsBuildItem> producer) {
        if (!mcpBuildTimeConfiguration.enabled()) {
            return;
        }
        if (mcpBuildTimeConfiguration.configFile().isEmpty()) {
            return;
        }
        String configFileName = mcpBuildTimeConfiguration.configFile().get();
        try (InputStream is = Thread.currentThread().getContextClassLoader().getResourceAsStream(
                configFileName)) {
            Map<String, LocalLaunchParams> claudeConfigContents = new HashMap<>();
            Map<String, Map<String, Object>> configFileAsMap = tools.jackson.databind.json.JsonMapper.builder().build()
                    .readValue(is, new TypeReference<>() {
                    });
            configFileAsMap.getOrDefault("mcpServers", Collections.emptyMap()).forEach((serverName, serverConfig) -> {
                if (serverConfig instanceof Map serverConfigMap) {
                    String command = (String) serverConfigMap.get("command");
                    if (command == null) {
                        log.warnf(
                                "The configured MCP Config file '%s' contains an MCP server named %s that does not contain a command and will therefore be ignored.",
                                configFileName, serverConfig);
                    } else {
                        List<String> commandAsList = new ArrayList<>();
                        commandAsList.add(command);
                        Object args = serverConfigMap.get("args");
                        if (args instanceof List argsList) {
                            commandAsList.addAll(argsList);
                        }
                        Map<String, String> environment = new HashMap<>();
                        Object env = serverConfigMap.get("env");
                        if (env instanceof Map envMap) {
                            environment.putAll(envMap);
                        }
                        claudeConfigContents.put(serverName, new LocalLaunchParams(commandAsList, environment));
                    }
                } else {
                    log.warnf(
                            "The configured MCP Config file '%s' contains the 'mcpServers' key that is not a JSON object so it will be ignored.",
                            configFileName);
                }
            });
            producer.produce(new McpConfigFileContentsBuildItem(claudeConfigContents));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @BuildStep
    @Record(ExecutionTime.STATIC_INIT)
    public void recordConfigFile(Optional<McpConfigFileContentsBuildItem> maybeMcpConfigFileContents, McpRecorder recorder) {
        if (maybeMcpConfigFileContents.isEmpty()) {
            return;
        }
        recorder.claudeConfigContents(maybeMcpConfigFileContents.get().getContents());
    }

    @BuildStep
    @Record(ExecutionTime.RUNTIME_INIT)
    public void registerMcpClients(McpBuildTimeConfiguration mcpBuildTimeConfiguration,
            Optional<McpConfigFileContentsBuildItem> maybeMcpConfigFileContents,
            BuildProducer<SyntheticBeanBuildItem> beanProducer,
            BuildProducer<HealthBuildItem> healthBuildItems,
            ShutdownContextBuildItem shutdown,
            Capabilities capabilities,
            Optional<MetricsCapabilityBuildItem> metricsCapability,
            BuildProducer<RuntimeInitializedClassBuildItem> runtimeInitializedClasses,
            CombinedIndexBuildItem combinedIndex,
            McpRecorder recorder,
            Optional<OpenTelemetrySdkBuildItem> openTelemetrySdkBuildItem,
            Optional<AlwaysCreateMcpToolProviderBuildItem> alwaysCreateToolProvider) {
        if (!mcpBuildTimeConfiguration.enabled()) {
            return;
        }
        boolean micrometerPresent = metricsCapability.isPresent()
                && metricsCapability.get().metricsSupported(MetricsFactory.MICROMETER);
        if (!micrometerPresent) {
            // to avoid breaking native compilation if Micrometer isn't present
            runtimeInitializedClasses.produce(
                    new RuntimeInitializedClassBuildItem("io.quarkiverse.langchain4j.mcp.runtime.MetricsMcpListener"));
        }
        boolean openTelemetryPresent = openTelemetrySdkBuildItem.isPresent();
        if (!openTelemetryPresent) {
            // to avoid breaking native compilation if OpenTelemetry isn't present
            runtimeInitializedClasses.produce(
                    new RuntimeInitializedClassBuildItem(
                            "io.quarkiverse.langchain4j.mcp.runtime.TracingMcpClientListener"));
            runtimeInitializedClasses.produce(
                    new RuntimeInitializedClassBuildItem(
                            "io.quarkiverse.langchain4j.mcp.runtime.TracingMcpMetaSupplier"));
        }
        Map<String, McpClientBuildTimeConfig> rawConfiguredClients = mcpBuildTimeConfiguration.clients();
        final Map<String, McpClientBuildTimeConfig> configuredClients = rawConfiguredClients == null ? Collections.emptyMap()
                : rawConfiguredClients;
        Map<String, McpTransportType> clients = new HashMap<>();
        if (!configuredClients.isEmpty()) {
            configuredClients.forEach((name, config) -> {
                if (isConfigurableClient(name) && config.enabled()) {
                    clients.put(name, config.transportType());
                }
            });
        }
        maybeMcpConfigFileContents.ifPresent(
                mcpConfigFileContentsBuildItem -> mcpConfigFileContentsBuildItem.getContents().keySet().forEach(name -> {
                    McpClientBuildTimeConfig config = configuredClients.get(name);
                    if (config == null || config.enabled()) {
                        clients.put(name, McpTransportType.STDIO);
                    }
                }));
        if (!clients.isEmpty()) {
            boolean hasResourceUpdatedObserver = hasObserverForType(combinedIndex.getIndex(),
                    MCP_RESOURCE_UPDATED_EVENT);
            // generate MCP clients
            List<AnnotationInstance> qualifiers = new ArrayList<>();
            clients.forEach((client, transportType) -> {
                AnnotationInstance qualifier = AnnotationInstance.builder(MCP_CLIENT_NAME)
                        .add("value", client)
                        .build();
                qualifiers.add(qualifier);
                beanProducer.produce(SyntheticBeanBuildItem
                        .configure(MCP_CLIENT)
                        .addQualifier(qualifier)
                        .setRuntimeInit()
                        .defaultBean()
                        .unremovable()
                        // TODO: should we allow other scopes?
                        .scope(ApplicationScoped.class)
                        .addInjectionPoint(ClassType.create(DotName.createSimple(ExecutorService.class)))
                        .createWith(
                                recorder.mcpClientSupplier(client, transportType, shutdown,
                                        micrometerPresent && configuredClients.containsKey(client)
                                                && configuredClients.get(client).metricsEnabled(),
                                        hasResourceUpdatedObserver,
                                        openTelemetrySdkBuildItem.isPresent()
                                                ? openTelemetrySdkBuildItem.get().isRuntimeEnabled()
                                                : null))
                        .done());
            });
            // generate a tool provider if configured to do so
            if (mcpBuildTimeConfiguration.generateToolProvider().orElse(true)) {
                SyntheticBeanBuildItem.ExtendedBeanConfigurator configurator = SyntheticBeanBuildItem
                        .configure(LangChain4jDotNames.TOOL_PROVIDER)
                        .setRuntimeInit()
                        .defaultBean()
                        .unremovable()
                        .scope(ApplicationScoped.class)
                        .createWith(recorder.toolProviderFunction(clients.keySet(),
                                toolApproval(clients.keySet(), configuredClients)));
                for (AnnotationInstance qualifier : qualifiers) {
                    configurator.addInjectionPoint(ClassType.create(MCP_CLIENT), qualifier);
                }
                beanProducer.produce(configurator.done());
            }
            // generate a health check
            if (mcpBuildTimeConfiguration.mpHealthEnabled() && capabilities.isPresent(Capability.SMALLRYE_HEALTH)) {
                healthBuildItems.produce(new HealthBuildItem(McpClientHealthCheck.class.getName(),
                        true));
            }
        } else if (alwaysCreateToolProvider.isPresent()
                && mcpBuildTimeConfiguration.generateToolProvider().orElse(true)) {
            SyntheticBeanBuildItem.ExtendedBeanConfigurator configurator = SyntheticBeanBuildItem
                    .configure(LangChain4jDotNames.TOOL_PROVIDER)
                    .setRuntimeInit()
                    .defaultBean()
                    .unremovable()
                    .scope(ApplicationScoped.class)
                    .createWith(recorder.toolProviderFunction(Collections.emptySet(), Collections.emptyMap()));
            beanProducer.produce(configurator.done());
        }
    }

    @BuildStep
    @Record(RUNTIME_INIT)
    public void registerRegistryClients(
            McpBuildTimeConfiguration mcpBuildTimeConfiguration,
            BuildProducer<SyntheticBeanBuildItem> beanProducer,
            McpRecorder recorder) {
        if (!mcpBuildTimeConfiguration.enabled()) {
            return;
        }
        mcpBuildTimeConfiguration.registryClients().forEach((clientName, x) -> {
            AnnotationInstance qualifier = AnnotationInstance.builder(MCP_REGISTRY_CLIENT_NAME)
                    .add("value", clientName)
                    .build();
            beanProducer.produce(SyntheticBeanBuildItem
                    .configure(MCP_REGISTRY_CLIENT)
                    .addQualifier(qualifier)
                    .defaultBean()
                    .setRuntimeInit()
                    .unremovable()
                    .scope(ApplicationScoped.class)
                    .supplier(
                            recorder.mcpRegistryClientSupplier(clientName))
                    .done());
        });

    }

    @BuildStep
    public void indexMcpClientDependency(BuildProducer<IndexDependencyBuildItem> index) {
        // this is needed for the 'reflectionRegistrations' build step to work
        index.produce(new IndexDependencyBuildItem("dev.langchain4j", "langchain4j-mcp"));
    }

    /**
     * Fails the build when a {@link McpToolBox} names an MCP client that is not configured at all.
     * Without this check such a name silently resolves to no client: the generated {@code ToolProvider}
     * logs a {@code NullPointerException} wrapped in "Failed to retrieve tools from MCP server" and the AI
     * service runs without the tools the user asked for. The set of clients is fixed at build time
     * (the {@code quarkus.langchain4j.mcp.<name>} sections plus the Claude Desktop config file), so the
     * mistake can be reported precisely. Disabled clients still count as known, because disabling one per
     * profile is legitimate and must not break the build.
     */
    @BuildStep
    public void validateMcpToolBoxClientNames(McpBuildTimeConfiguration mcpBuildTimeConfiguration,
            Optional<McpConfigFileContentsBuildItem> maybeMcpConfigFileContents,
            CombinedIndexBuildItem combinedIndex,
            BuildProducer<ValidationErrorBuildItem> validationErrors) {
        if (!mcpBuildTimeConfiguration.enabled()
                || !mcpBuildTimeConfiguration.generateToolProvider().orElse(true)) {
            // a custom ToolProvider is free to interpret the names however it likes
            return;
        }
        Set<String> knownClients = new TreeSet<>();
        Map<String, McpClientBuildTimeConfig> configuredClients = mcpBuildTimeConfiguration.clients();
        if (configuredClients != null) {
            for (String name : configuredClients.keySet()) {
                if (isConfigurableClient(name)) {
                    knownClients.add(name);
                }
            }
        }
        if (maybeMcpConfigFileContents.isPresent()) {
            knownClients.addAll(maybeMcpConfigFileContents.get().getContents().keySet());
        }
        for (AnnotationInstance instance : combinedIndex.getIndex().getAnnotations(MCP_TOOL_BOX)) {
            AnnotationValue value = instance.value();
            if (value == null || instance.target().kind() != AnnotationTarget.Kind.METHOD) {
                continue;
            }
            MethodInfo method = instance.target().asMethod();
            for (String name : value.asStringArray()) {
                if (!knownClients.contains(name)) {
                    validationErrors.produce(new ValidationErrorBuildItem(new IllegalStateException(
                            "@McpToolBox on method '" + method.declaringClass().name() + "#" + method.name()
                                    + "' refers to the MCP client '" + name
                                    + "', but no such client is configured. Configured MCP clients: " + knownClients
                                    + ". Check the 'quarkus.langchain4j.mcp." + name + ".*' configuration.")));
                }
            }
        }
    }

    /**
     * Tells the validation of tool approval which AI service methods get tools that require approval from their MCP
     * clients (see {@code quarkus.langchain4j.mcp.<client>.require-approval}), so that a method that cannot return a
     * suspended invocation, or an AI service that cannot resume one, fails the build.
     */
    @BuildStep
    public void methodsRequiringToolApproval(McpBuildTimeConfiguration mcpBuildTimeConfiguration,
            Optional<McpConfigFileContentsBuildItem> maybeMcpConfigFileContents,
            CombinedIndexBuildItem combinedIndex,
            BuildProducer<MethodRequiringToolApprovalBuildItem> methodsRequiringToolApproval) {
        if (!mcpBuildTimeConfiguration.enabled()
                || !mcpBuildTimeConfiguration.generateToolProvider().orElse(true)) {
            return;
        }
        Map<String, McpClientBuildTimeConfig> configuredClients = mcpBuildTimeConfiguration.clients() == null
                ? Collections.emptyMap()
                : mcpBuildTimeConfiguration.clients();
        Set<String> enabledClients = new TreeSet<>();
        for (Map.Entry<String, McpClientBuildTimeConfig> client : configuredClients.entrySet()) {
            if (isConfigurableClient(client.getKey()) && client.getValue().enabled()) {
                enabledClients.add(client.getKey());
            }
        }
        if (maybeMcpConfigFileContents.isPresent()) {
            for (String name : maybeMcpConfigFileContents.get().getContents().keySet()) {
                McpClientBuildTimeConfig config = configuredClients.get(name);
                if (config == null || config.enabled()) {
                    enabledClients.add(name);
                }
            }
        }
        Map<String, McpToolApproval> toolApproval = toolApproval(enabledClients, configuredClients);
        if (toolApproval.isEmpty()) {
            return;
        }
        for (AnnotationInstance instance : combinedIndex.getIndex().getAnnotations(MCP_TOOL_BOX)) {
            if (instance.target().kind() != AnnotationTarget.Kind.METHOD) {
                continue;
            }
            // without a value, the method gets the tools of all the clients
            AnnotationValue value = instance.value();
            String[] names = value == null ? new String[0] : value.asStringArray();
            String clientRequiringApproval = null;
            for (String name : names.length == 0 ? toolApproval.keySet() : List.of(names)) {
                if (toolApproval.containsKey(name)) {
                    clientRequiringApproval = name;
                    break;
                }
            }
            if (clientRequiringApproval != null) {
                methodsRequiringToolApproval.produce(new MethodRequiringToolApprovalBuildItem(instance.target().asMethod(),
                        "the tools of the MCP client '" + clientRequiringApproval + "' (quarkus.langchain4j.mcp."
                                + clientRequiringApproval + ".require-approval="
                                + toolApproval.get(clientRequiringApproval).name().toLowerCase(Locale.ROOT).replace('_', '-')
                                + ")"));
            }
        }
    }

    /**
     * The clients whose tools can require approval, among the given ones.
     */
    private static Map<String, McpToolApproval> toolApproval(Set<String> clientNames,
            Map<String, McpClientBuildTimeConfig> configuredClients) {
        Map<String, McpToolApproval> toolApproval = new TreeMap<>();
        for (String clientName : clientNames) {
            McpClientBuildTimeConfig config = configuredClients.get(clientName);
            if (config != null && config.requireApproval() != McpToolApproval.NONE) {
                toolApproval.put(clientName, config.requireApproval());
            }
        }
        return toolApproval;
    }

    @BuildStep
    public void reflectionRegistrations(BuildProducer<ReflectiveClassBuildItem> reflectiveClass,
            CombinedIndexBuildItem indexBuildItem) {
        IndexView index = indexBuildItem.getIndex();
        for (ClassInfo clazz : index.getKnownClasses()) {
            String className = clazz.name().toString();
            if (className.startsWith(PROTOCOL_PACKAGE_PREFIX)
                    || (className.startsWith(MCP_PACKAGE_PREFIX) && hasJacksonAnnotation(clazz))) {
                reflectiveClass
                        .produce(ReflectiveClassBuildItem.builder(className).fields(true).methods(true).build());
            }
        }
        reflectiveClass.produce(ReflectiveClassBuildItem.builder(McpRoot.class).methods(true).build());
        reflectiveClass.produce(ReflectiveClassBuildItem
                .builder(McpServerList.class, McpRepository.class, McpRemote.class, McpTransport.class)
                .fields(true)
                .methods(true)
                .build());
    }

    private static boolean hasJacksonAnnotation(ClassInfo clazz) {
        for (AnnotationInstance annotation : clazz.annotations()) {
            if (annotation.name().toString().startsWith(JACKSON_ANNOTATION_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    @BuildStep
    public void addMcpAuthProvider(BuildProducer<UnremovableBeanBuildItem> unremovableProducer) {
        unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(McpClientAuthProvider.class));
        unremovableProducer.produce(UnremovableBeanBuildItem.beanTypes(McpHeadersSupplier.class));
    }

    private static boolean isConfigurableClient(String clientName) {
        return !RESERVED_MCP_SECTION_NAMES.contains(clientName);
    }

    /**
     * Returns true if the combined index contains at least one CDI observer method
     * whose observed event type matches the given DotName.
     */
    private static boolean hasObserverForType(IndexView index, DotName eventType) {
        for (AnnotationInstance annotation : index.getAnnotations(OBSERVES)) {
            if (annotation.target().kind() == org.jboss.jandex.AnnotationTarget.Kind.METHOD_PARAMETER) {
                MethodParameterInfo param = annotation.target().asMethodParameter();
                Type paramType = param.method().parameterType(param.position());
                if (paramType.name().equals(eventType)) {
                    return true;
                }
            }
        }
        return false;
    }

}
