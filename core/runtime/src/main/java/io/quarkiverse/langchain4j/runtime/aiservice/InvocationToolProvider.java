package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;

/**
 * A {@linkplain ToolProvider#isDynamic() dynamic} tool provider of an AI service, for one invocation.
 * <p>
 * The tool loop of LangChain4j re-evaluates the dynamic providers before each LLM call, with a plain
 * {@link ToolProviderRequest}. This wrapper turns it into the {@link QuarkusToolProviderRequest} of the invocation,
 * which the tool providers of the extension need, for example to honour {@code @McpToolBox}.
 */
final class InvocationToolProvider implements ToolProvider {

    private final ToolProvider delegate;
    private final UserMessage userMessage;
    private final List<String> mcpClientNames;
    private final Map<String, ReturnBehavior> toolReturnBehaviors;
    private final AtomicBoolean cancelled;

    /**
     * @param toolReturnBehaviors the return behaviours of the tools of the invocation, to which the ones of the tools
     *        that the provider returns are added: the tool loop keeps them to itself
     * @param cancelled set when the invocation is cancelled, or {@code null} if it cannot be cancelled
     */
    InvocationToolProvider(ToolProvider delegate, UserMessage userMessage, List<String> mcpClientNames,
            Map<String, ReturnBehavior> toolReturnBehaviors, AtomicBoolean cancelled) {
        this.delegate = delegate;
        this.userMessage = userMessage;
        this.mcpClientNames = mcpClientNames;
        this.toolReturnBehaviors = toolReturnBehaviors;
        this.cancelled = cancelled;
    }

    @Override
    public ToolProviderResult provideTools(ToolProviderRequest request) {
        ToolProviderResult result = delegate.provideTools(new QuarkusToolProviderRequest(request.invocationContext(),
                userMessage, request.messages(), mcpClientNames));
        if (result == null) {
            return null;
        }
        ToolProviderResult.Builder cancellableTools = ToolProviderResult.builder();
        for (AiServiceTool tool : result.aiServiceTools()) {
            // as in the tool loop, the first tool with a name is the one that is used
            toolReturnBehaviors.putIfAbsent(tool.name(), tool.returnBehavior());
            if (cancelled != null) {
                cancellableTools.add(tool.toBuilder()
                        .toolExecutor(new CancellableToolExecutor(tool.toolExecutor(), cancelled))
                        .build());
            }
        }
        return cancelled != null ? cancellableTools.build() : result;
    }

    @Override
    public boolean isDynamic() {
        return true;
    }
}
