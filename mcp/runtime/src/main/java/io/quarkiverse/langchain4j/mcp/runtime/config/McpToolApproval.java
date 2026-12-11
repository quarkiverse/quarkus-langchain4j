package io.quarkiverse.langchain4j.mcp.runtime.config;

/**
 * Which calls of the tools of an MCP client a person must approve before they run.
 */
public enum McpToolApproval {

    /**
     * No call needs approval.
     */
    NONE,

    /**
     * A call needs approval unless the MCP server marks the tool as read-only ({@code readOnlyHint} is {@code true}),
     * or as a tool that only adds data and does not interact with external entities ({@code destructiveHint} and
     * {@code openWorldHint} are both {@code false}). A tool without these hints needs approval.
     */
    SIDE_EFFECTS,

    /**
     * Every call needs approval.
     */
    ALWAYS
}
