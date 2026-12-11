package io.quarkiverse.langchain4j.mcp.runtime.config;

import java.util.Optional;

import io.quarkus.runtime.annotations.ConfigGroup;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithName;

@ConfigGroup
public interface McpClientBuildTimeConfig {

    /**
     * Whether this MCP client is enabled.
     */
    @WithDefault("true")
    boolean enabled();

    /**
     * Transport type
     */
    @WithDefault("stdio")
    McpTransportType transportType();

    /**
     * Whether metrics are published in case a metrics extension is present.
     */
    @WithName("metrics.enabled")
    @WithDefault("false")
    boolean metricsEnabled();

    /**
     * The name of an OIDC client configured via {@code quarkus.oidc-client.<name>.*} used by the
     * {@code langchain4j-oidc-client-mcp-auth-provider} extension to acquire access tokens
     * (e.g. via the {@code client_credentials} grant) for this MCP client.
     * Has no effect when that extension is not on the classpath.
     */
    Optional<String> oidcClientName();

    /**
     * Which calls of the tools of this MCP client a person must approve before they run: {@code none},
     * {@code side-effects} (every call, unless the MCP server marks the tool as read-only, or as non-destructive and
     * closed to external entities) or {@code always}.
     * <p>
     * A call that needs approval suspends the invocation of the AI service. So an AI service method that uses this
     * client (see {@code @McpToolBox}) must return {@code Result<T>}, {@code TokenStream} or
     * {@code Multi<ChatEvent>}, and its AI service needs a chat memory and a method that takes a
     * {@code ToolApprovalResponse} to resume the invocation. This is validated when the application is built.
     * <p>
     * A call that a {@code ToolCallPolicy} of the AI service denies does not run, and a call that a
     * {@code ToolCallApprover} of the AI service approves runs without a person.
     * <p>
     * {@code side-effects} relies on what the MCP server says about its own tools: use it only with servers you trust.
     */
    @WithDefault("none")
    McpToolApproval requireApproval();
}
