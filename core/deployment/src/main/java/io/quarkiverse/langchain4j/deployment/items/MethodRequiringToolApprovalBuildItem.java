package io.quarkiverse.langchain4j.deployment.items;

import org.jboss.jandex.MethodInfo;

import io.quarkus.builder.item.MultiBuildItem;

/**
 * Says that the invocations of an AI service method can suspend for the approval of tool calls, because of tools
 * that the method gets from somewhere else than {@code @Tool} methods, for example from an MCP server whose tools
 * are configured to require approval.
 * <p>
 * The build then validates the method and its AI service like the ones that can call a {@code @Tool} method that
 * requires approval: the method must return a type that can carry the suspension, and the AI service needs a chat
 * memory and a method to resume.
 */
public final class MethodRequiringToolApprovalBuildItem extends MultiBuildItem {

    private final MethodInfo method;
    private final String tools;

    /**
     * @param method the AI service method
     * @param tools what requires approval, as it reads in an error message after "can call", for example
     *        "the tools of the MCP client 'github'"
     */
    public MethodRequiringToolApprovalBuildItem(MethodInfo method, String tools) {
        this.method = method;
        this.tools = tools;
    }

    public MethodInfo getMethod() {
        return method;
    }

    public String getTools() {
        return tools;
    }
}
