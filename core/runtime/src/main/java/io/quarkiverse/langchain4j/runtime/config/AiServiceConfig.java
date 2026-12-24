package io.quarkiverse.langchain4j.runtime.config;

import io.smallrye.config.WithDefault;

public interface AiServiceConfig {

    int DEFAULT_MAX_TOOL_CALLING_ROUND_TRIPS = 10;
    int DEFAULT_MAX_TOOL_CALLS_PER_RESPONSE = 0;

    /**
     * Maximum number of tool calls allowed per single LLM response.
     * When an LLM response contains more tool calls than this limit,
     * a ToolCallsLimitExceededException is thrown.
     * The default value is 0, which means unlimited.
     */
    @WithDefault("" + DEFAULT_MAX_TOOL_CALLS_PER_RESPONSE)
    int maxToolCallsPerResponse();

    /**
     * Maximum number of tool executions while handling a single chat request.
     * If this number is exceeded, the chat request will fail.
     *
     * @deprecated Use {@link #maxToolCallingRoundTrips()} instead.
     */
    @Deprecated(forRemoval = true, since = "1.11.0")
    @WithDefault("10")
    int maxToolExecutions();

    /**
     * Maximum number of LLM request/response round trips while handling a single chat request.
     * If this number is exceeded, the chat request will fail.
     */
    @WithDefault("" + DEFAULT_MAX_TOOL_CALLING_ROUND_TRIPS)
    int maxToolCallingRoundTrips();

    /**
     * Whether the tool calls requested in a single LLM response should be executed concurrently.
     * When enabled, the tools are executed on virtual threads (or on dedicated platform threads when
     * virtual threads are disabled) and the CDI request context is propagated to the tool invocations.
     * A specific AI service can override this using {@code @RegisterAiService(executeToolsConcurrently = ...)}.
     */
    @WithDefault("false")
    boolean executeToolsConcurrently();

    /**
     * Whether to interrupt the threads of the running tools when the subscription to the {@code Multi} returned by a
     * streaming AI service method is cancelled.
     * An interrupted tool can stop halfway, so enable this only if the tools can be interrupted safely.
     * The {@code Uni} returned by a tool is always cancelled, whatever the value of this property.
     */
    @WithDefault("false")
    boolean interruptToolsOnCancellation();
}
