package io.quarkiverse.langchain4j.mcp.runtime;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.net.ssl.SSLContext;

import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpCallContext;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.McpClientListener;
import dev.langchain4j.mcp.client.McpHeadersSupplier;
import dev.langchain4j.mcp.client.McpMetaSupplier;
import dev.langchain4j.mcp.client.McpRoot;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.client.transport.http.StreamableHttpMcpTransport;
import dev.langchain4j.mcp.client.transport.stdio.StdioMcpTransport;
import dev.langchain4j.mcp.client.transport.websocket.WebSocketMcpTransport;
import dev.langchain4j.mcp.registryclient.DefaultMcpRegistryClient;
import dev.langchain4j.mcp.registryclient.McpRegistryClient;
import dev.langchain4j.service.tool.ToolProvider;
import io.quarkiverse.langchain4j.jaxrsclient.JaxRsHttpClientBuilder;
import io.quarkiverse.langchain4j.mcp.runtime.config.*;
import io.quarkiverse.langchain4j.mcp.runtime.http.McpHttpClients;
import io.quarkus.arc.Arc;
import io.quarkus.arc.SyntheticCreationalContext;
import io.quarkus.runtime.RuntimeValue;
import io.quarkus.runtime.ShutdownContext;
import io.quarkus.runtime.annotations.Recorder;
import io.quarkus.runtime.configuration.ConfigurationException;
import io.quarkus.runtime.configuration.MemorySize;
import io.quarkus.tls.TlsConfiguration;
import io.quarkus.tls.TlsConfigurationRegistry;

@Recorder
public class McpRecorder {

    public static Map<String, LocalLaunchParams> claudeConfigContents = Collections.emptyMap();

    private final RuntimeValue<McpRuntimeConfiguration> mcpRuntimeConfiguration;

    public McpRecorder(RuntimeValue<McpRuntimeConfiguration> mcpRuntimeConfiguration) {
        this.mcpRuntimeConfiguration = mcpRuntimeConfiguration;
    }

    public void claudeConfigContents(Map<String, LocalLaunchParams> contents) {
        McpRecorder.claudeConfigContents = contents;
    }

    public Function<SyntheticCreationalContext<McpClient>, McpClient> mcpClientSupplier(String key,
            McpTransportType mcpTransportType,
            ShutdownContext shutdown,
            boolean addMetrics,
            boolean hasResourceUpdatedObserver,
            boolean openTelemetryPresent) {
        return new Function<>() {
            @Override
            public McpClient apply(SyntheticCreationalContext<McpClient> context) {
                McpTransport transport;
                McpClientRuntimeConfig runtimeConfig = mcpRuntimeConfiguration.getValue().clients().get(key);
                if (runtimeConfig == null) {
                    throw new ConfigurationException(
                            "MCP client configuration named " + key + " has no runtime configuration");
                }
                List<McpRoot> initialRoots = new ArrayList<>();
                if (runtimeConfig.roots().isPresent()) {
                    for (String kvPair : runtimeConfig.roots().get()) {
                        String[] split = kvPair.split("=");
                        initialRoots.add(new McpRoot(split[0], split[1]));
                    }
                }
                Optional<TlsConfiguration> tlsConfiguration = resolveTlsConfiguration(runtimeConfig.tlsConfigurationName());
                Optional<McpHeadersSupplier> mcpHeadersSupplier = resolveMcpHeadersSupplier();
                // null leaves the default to LangChain4j
                Integer maxMessageSize = resolveMaxMessageSize(key, runtimeConfig.maxMessageSize());
                transport = switch (mcpTransportType) {
                    case STDIO -> {
                        List<String> command = runtimeConfig.command().orElseThrow(() -> new ConfigurationException(
                                "MCP client configuration named " + key + " is missing the 'command' property"));
                        yield new StdioMcpTransport.Builder()
                                .command(command)
                                .logEvents(runtimeConfig.logResponses().orElse(false))
                                .environment(runtimeConfig.environment())
                                .executorService(context.getInjectedReference(ExecutorService.class))
                                .build();
                    }
                    case STREAMABLE_HTTP -> {
                        JaxRsHttpClientBuilder httpClientBuilder = McpHttpClients.builder(key);
                        if (tlsConfiguration.isPresent()) {
                            httpClientBuilder.tlsConfiguration(tlsConfiguration.get());
                        }
                        StreamableHttpMcpTransport.Builder streamableBuilder = StreamableHttpMcpTransport.builder()
                                .url(runtimeConfig.url().orElseThrow(() -> new ConfigurationException(
                                        "MCP client configuration named " + key + " is missing the 'url' property")))
                                .logRequests(runtimeConfig.logRequests().orElse(false))
                                .logResponses(runtimeConfig.logResponses().orElse(false))
                                .httpClientBuilder(httpClientBuilder)
                                .maxMessageSize(maxMessageSize)
                                .timeout(runtimeConfig.toolExecutionTimeout());
                        Optional<McpHeadersSupplier> combinedHeaders = combineHeaders(runtimeConfig.header(),
                                mcpHeadersSupplier);
                        if (combinedHeaders.isPresent()) {
                            streamableBuilder.customHeaders(combinedHeaders.get());
                        }
                        streamableBuilder.subsidiaryChannel(runtimeConfig.subsidiaryChannel());
                        yield streamableBuilder.build();
                    }
                    case WEBSOCKET -> {
                        SSLContext sslContext = null;
                        if (tlsConfiguration.isPresent()) {
                            try {
                                sslContext = tlsConfiguration.get().createSSLContext();
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        }
                        yield WebSocketMcpTransport.builder()
                                .url(runtimeConfig.url().orElseThrow(() -> new ConfigurationException(
                                        "MCP client configuration named " + key + " is missing the 'url' property")))
                                .logRequests(runtimeConfig.logRequests().orElse(false))
                                .logResponses(runtimeConfig.logResponses().orElse(false))
                                .sslContext(sslContext)
                                .maxMessageSize(maxMessageSize)
                                .timeout(runtimeConfig.toolExecutionTimeout())
                                .build();
                    }
                };
                DefaultMcpClient.Builder builder = new DefaultMcpClient.Builder();
                if (hasResourceUpdatedObserver) {
                    builder.onResourceUpdated(new McpResourceUpdatedHandler());
                }
                addObservability(builder, key, addMetrics,
                        openTelemetryPresent && mcpRuntimeConfiguration.getValue().tracingEnabled());
                runtimeConfig.protocolVersion().ifPresent(builder::protocolVersion);
                builder.subscribeToToolListChanges(runtimeConfig.subscribeToToolListChanges());
                builder.subscribeToPromptListChanges(runtimeConfig.subscribeToPromptListChanges());
                builder.subscribeToResourceListChanges(runtimeConfig.subscribeToResourceListChanges());
                DefaultMcpClient client = builder
                        .key(key)
                        .transport(transport)
                        .toolExecutionTimeout(runtimeConfig.toolExecutionTimeout())
                        .resourcesTimeout(runtimeConfig.resourcesTimeout())
                        .pingTimeout(runtimeConfig.pingTimeout())
                        .initializationTimeout(runtimeConfig.initializationTimeout())
                        // TODO: it should be possible to choose a log handler class via configuration
                        .logHandler(new QuarkusDefaultMcpLogHandler(key))
                        .roots(initialRoots)
                        .trustToolHints(runtimeConfig.trustToolHints().orElse(false))
                        .cacheToolList(runtimeConfig.cacheToolList().orElse(true))
                        .cacheResourceList(runtimeConfig.cacheResourceList().orElse(true))
                        .cachePromptList(runtimeConfig.cachePromptList().orElse(true))
                        .autoHealthCheck(runtimeConfig.autoHealthCheck())
                        .autoHealthCheckInterval(runtimeConfig.autoHealthCheckInterval())
                        .build();
                shutdown.addShutdownTask(client::close);
                return client;
            }
        };
    }

    private void addObservability(DefaultMcpClient.Builder builder, String key, boolean addMetrics, boolean addTracing) {
        if (addMetrics) {
            builder.addListener(createMetricsListener(key));
        }
        if (addTracing) {
            builder.addListener(createTracingListener());
            builder.metaSupplier(createTracingMetaSupplier());
        }
    }

    private McpClientListener createMetricsListener(String key) {
        try {
            // avoid direct dependency on the MetricsMcpListener class, it would break native
            // compilation if the optional Micrometer dependency isn't present
            return (McpClientListener) Thread.currentThread()
                    .getContextClassLoader().loadClass("io.quarkiverse.langchain4j.mcp.runtime.MetricsMcpListener")
                    .getConstructor(String.class).newInstance(key);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private McpClientListener createTracingListener() {
        try {
            // avoid direct dependency on the TracingMcpClientListener class, it would break native
            // compilation if the optional OpenTelemetry dependency isn't present
            Object tracer = Arc.container().select(
                    Thread.currentThread().getContextClassLoader()
                            .loadClass("io.opentelemetry.api.trace.Tracer"))
                    .get();
            return (McpClientListener) Thread.currentThread()
                    .getContextClassLoader()
                    .loadClass("io.quarkiverse.langchain4j.mcp.runtime.TracingMcpClientListener")
                    .getConstructor(Thread.currentThread().getContextClassLoader()
                            .loadClass("io.opentelemetry.api.trace.Tracer"))
                    .newInstance(tracer);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private McpMetaSupplier createTracingMetaSupplier() {
        try {
            // avoid direct dependency on the TracingMcpMetaSupplier class, it would break native
            // compilation if the optional OpenTelemetry dependency isn't present
            return (McpMetaSupplier) Thread.currentThread()
                    .getContextClassLoader()
                    .loadClass("io.quarkiverse.langchain4j.mcp.runtime.TracingMcpMetaSupplier")
                    .getConstructor().newInstance();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public Function<SyntheticCreationalContext<ToolProvider>, ToolProvider> toolProviderFunction(
            Set<String> mcpClientNames, Map<String, McpToolApproval> toolApproval) {
        return new Function<>() {
            @Override
            public ToolProvider apply(SyntheticCreationalContext<ToolProvider> context) {
                Map<String, McpClient> clients = new HashMap<>();
                for (String mcpClientName : mcpClientNames) {
                    McpClientName.Literal qualifier = McpClientName.Literal.of(mcpClientName);
                    clients.put(mcpClientName, context.getInjectedReference(McpClient.class, qualifier));
                }
                boolean exposeResourcesAsTools = mcpRuntimeConfiguration.getValue().exposeResourcesAsTools().orElse(false);
                return new QuarkusMcpToolProvider(clients, exposeResourcesAsTools, toolApproval);
            }
        };
    }

    /**
     * Combines the statically configured headers with the headers provided by a {@link McpHeadersSupplier} bean.
     * Both are optional, and when both are present, a header supplied for a particular call wins over a
     * statically configured header of the same name.
     *
     * @return the combined supplier, or an empty optional when there are no headers to add at all
     */
    private static Optional<McpHeadersSupplier> combineHeaders(Map<String, String> staticHeaders,
            Optional<McpHeadersSupplier> dynamicHeaders) {
        if (staticHeaders.isEmpty()) {
            return dynamicHeaders;
        }
        if (dynamicHeaders.isEmpty()) {
            return Optional.of(new McpHeadersSupplier() {
                @Override
                public Map<String, String> apply(McpCallContext context) {
                    return staticHeaders;
                }
            });
        }
        McpHeadersSupplier dynamicHeadersSupplier = dynamicHeaders.get();
        return Optional.of(new McpHeadersSupplier() {
            @Override
            public Map<String, String> apply(McpCallContext context) {
                Map<String, String> headers = new HashMap<>(staticHeaders);
                Map<String, String> suppliedHeaders = dynamicHeadersSupplier.apply(context);
                if (suppliedHeaders != null) {
                    headers.putAll(suppliedHeaders);
                }
                return headers;
            }
        });
    }

    private static Integer resolveMaxMessageSize(String key, Optional<MemorySize> maxMessageSize) {
        if (maxMessageSize.isEmpty()) {
            return null;
        }
        long bytes = maxMessageSize.get().asLongValue();
        if (bytes <= 0 || bytes > Integer.MAX_VALUE) {
            throw new ConfigurationException("The 'max-message-size' of the MCP client configuration named " + key
                    + " must be greater than zero and at most " + Integer.MAX_VALUE + " bytes, but it is " + bytes
                    + " bytes");
        }
        return (int) bytes;
    }

    private Optional<McpHeadersSupplier> resolveMcpHeadersSupplier() {
        if (Arc.container() != null) {
            McpHeadersSupplier supplier = Arc.container().select(McpHeadersSupplier.class).orNull();
            return Optional.ofNullable(supplier);
        }
        return Optional.empty();
    }

    private Optional<TlsConfiguration> resolveTlsConfiguration(Optional<String> tlsConfigurationName) {
        if (Arc.container() != null) {
            TlsConfigurationRegistry tlsConfigurationRegistry = Arc.container().select(TlsConfigurationRegistry.class).orNull();
            if (tlsConfigurationRegistry != null) {
                if (tlsConfigurationName.isPresent()) {
                    // explicit TLS config
                    Optional<TlsConfiguration> namedConfig = TlsConfiguration.from(tlsConfigurationRegistry,
                            tlsConfigurationName);
                    if (namedConfig.isEmpty()) {
                        throw new ConfigurationException("TLS configuration '" + tlsConfigurationName.get()
                                + "' was specified, but it does not exist.");
                    }
                    return namedConfig;
                } else {
                    // no explicit TLS config
                    return tlsConfigurationRegistry.getDefault();
                }
            } else {
                if (tlsConfigurationName.isPresent()) {
                    throw new ConfigurationException("TLS configuration '" + tlsConfigurationName.get()
                            + "' was specified, but no TLS configuration registry could be found.");
                }
            }
        }
        return Optional.empty();
    }

    public Supplier<McpRegistryClient> mcpRegistryClientSupplier(String key) {
        return new Supplier<McpRegistryClient>() {
            @Override
            public McpRegistryClient get() {
                McpRegistryClientRuntimeConfig clientRuntimeConfig = mcpRuntimeConfiguration.getValue().registryClients()
                        .get(key);
                JaxRsHttpClientBuilder httpClientBuilder = new JaxRsHttpClientBuilder();
                Optional<TlsConfiguration> tlsConfiguration = resolveTlsConfiguration(
                        clientRuntimeConfig.tlsConfigurationName());
                if (tlsConfiguration.isPresent()) {
                    httpClientBuilder.tlsConfiguration(tlsConfiguration.get());
                }
                httpClientBuilder.connectTimeout(clientRuntimeConfig.connectTimeout().orElse(Duration.ofSeconds(10)));
                httpClientBuilder.readTimeout(clientRuntimeConfig.readTimeout().orElse(Duration.ofSeconds(10)));
                return DefaultMcpRegistryClient.builder()
                        .logResponses(clientRuntimeConfig.logResponses().orElse(false))
                        .logRequests(clientRuntimeConfig.logRequests().orElse(false))
                        .baseUrl(clientRuntimeConfig.baseUrl())
                        .httpClient(httpClientBuilder.build())
                        .build();
            }
        };
    }

}
