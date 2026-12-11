package io.quarkiverse.langchain4j.mcp.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;

import dev.langchain4j.agent.tool.ToolSource;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.mcp.McpToolCallPolicy;
import dev.langchain4j.mcp.McpToolProvider;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.resourcesastools.DefaultMcpResourcesAsToolsPresenter;
import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import io.quarkiverse.langchain4j.mcp.runtime.config.McpToolApproval;
import io.quarkiverse.langchain4j.runtime.aiservice.QuarkusToolProviderRequest;

public class QuarkusMcpToolProvider extends McpToolProvider {

    /**
     * We keep a separate mapping of client names despite the key being available through client.key()
     * because calling client.key() may unnecessarily trigger initialization of the client
     * in cases when it's needed.
     */
    private Map<String, McpClient> nameToClient = new HashMap<>();

    /**
     * By the name of the MCP client, which is also its key. Only the clients whose tools can require approval.
     */
    private final Map<String, McpToolApproval> toolApproval;

    QuarkusMcpToolProvider(Map<String, McpClient> nameToClient, boolean exposeResourcesAsTools,
            Map<String, McpToolApproval> toolApproval) {
        super(nameToClient.values().stream().toList(), false,
                AlwaysTrueMcpClientToolSpecificationBiPredicate.INSTANCE,
                Function.identity(),
                exposeResourcesAsTools ? DefaultMcpResourcesAsToolsPresenter.builder().build() : null,
                null, null);
        this.nameToClient = nameToClient;
        this.toolApproval = toolApproval;
    }

    @Override
    public ToolProviderResult provideTools(ToolProviderRequest request) {
        return markToolsRequiringApproval(provideToolsOfTheClients(request));
    }

    private ToolProviderResult provideToolsOfTheClients(ToolProviderRequest request) {
        if (request instanceof QuarkusToolProviderRequest quarkusRequest) {
            if (quarkusRequest.getMcpClientNames() == null) {
                // This means we have no @McpToolBox annotation -> no clients
                return ToolProviderResult.builder().build();
            } else if (quarkusRequest.getMcpClientNames().isEmpty()) {
                // This means we have a @McpToolBox annotation with no arguments -> all clients
                return provideTools(request, AlwaysTrueMcpClientToolSpecificationBiPredicate.INSTANCE);
            } else {
                // This means specific clients were given explicitly... so,
                // limit the request to only these clients
                // use the nameToClient map, avoid calling .key() on the client itself
                // because that may unnecessarily trigger an initialization of it
                List<McpClient> allowedClients = new ArrayList<>();
                for (String mcpClientName : quarkusRequest.getMcpClientNames()) {
                    McpClient client = nameToClient.get(mcpClientName);
                    // a configured-but-disabled client has no bean and must simply contribute no tools;
                    // names that are not configured at all are rejected at build time by McpProcessor
                    if (client != null) {
                        allowedClients.add(client);
                    }
                }
                return provideTools(request, AlwaysTrueMcpClientToolSpecificationBiPredicate.INSTANCE, allowedClients);
            }
        } else {
            return provideTools(request, AlwaysTrueMcpClientToolSpecificationBiPredicate.INSTANCE);
        }
    }

    /**
     * Marks the tools whose calls need approval according to {@code quarkus.langchain4j.mcp.<client>.require-approval}.
     */
    private ToolProviderResult markToolsRequiringApproval(ToolProviderResult result) {
        if (toolApproval.isEmpty()) {
            return result;
        }
        ToolProviderResult.Builder builder = ToolProviderResult.builder();
        for (AiServiceTool tool : result.aiServiceTools()) {
            if (!tool.requiresApproval() && requiresApproval(tool)) {
                builder.add(tool.toBuilder().requiresApproval(true).build());
            } else {
                builder.add(tool);
            }
        }
        return builder.build();
    }

    private boolean requiresApproval(AiServiceTool tool) {
        // the source of a tool names its client; the one of the tools that present resources names all the clients
        // they read from
        Collection<String> clientNames = tool.toolSource() instanceof ToolSource.Mcp mcp && !mcp.serverKeys().isEmpty()
                ? mcp.serverKeys()
                : toolApproval.keySet();
        for (String clientName : clientNames) {
            McpToolApproval approval = toolApproval.get(clientName);
            if (approval == McpToolApproval.ALWAYS
                    || (approval == McpToolApproval.SIDE_EFFECTS
                            // the rule of McpToolCallPolicy.requireApprovalForSideEffects()
                            && McpToolCallPolicy.hasSideEffectsToApprove(tool.toolSpecification()))) {
                return true;
            }
        }
        return false;
    }

    private static class AlwaysTrueMcpClientToolSpecificationBiPredicate
            implements BiPredicate<McpClient, ToolSpecification> {

        private static final AlwaysTrueMcpClientToolSpecificationBiPredicate INSTANCE = new AlwaysTrueMcpClientToolSpecificationBiPredicate();

        private AlwaysTrueMcpClientToolSpecificationBiPredicate() {
        }

        @Override
        public boolean test(McpClient mcpClient, ToolSpecification toolSpecification) {
            return true;
        }
    }
}
