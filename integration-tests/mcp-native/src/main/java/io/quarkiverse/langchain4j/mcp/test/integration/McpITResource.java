package io.quarkiverse.langchain4j.mcp.test.integration;

import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.McpGetPromptResult;
import dev.langchain4j.mcp.client.McpIcon;
import dev.langchain4j.mcp.client.McpPrompt;
import dev.langchain4j.mcp.client.McpPromptContent;
import dev.langchain4j.mcp.client.McpPromptMessage;
import dev.langchain4j.mcp.client.McpReadResourceResult;
import dev.langchain4j.mcp.client.McpResource;
import dev.langchain4j.mcp.client.McpResourceContents;
import dev.langchain4j.mcp.client.McpResourceTemplate;
import dev.langchain4j.mcp.client.McpTextContent;
import dev.langchain4j.mcp.client.McpTextResourceContents;
import dev.langchain4j.mcp.client.McpToolMetadataKeys;
import dev.langchain4j.mcp.registryclient.McpRegistryClient;
import dev.langchain4j.mcp.registryclient.model.McpGetServerResponse;
import dev.langchain4j.mcp.registryclient.model.McpServerList;
import dev.langchain4j.mcp.registryclient.model.McpServerListRequest;
import io.quarkiverse.langchain4j.mcp.runtime.McpClientName;
import io.quarkiverse.langchain4j.mcp.runtime.McpRegistryClientName;

@Path("/")
public class McpITResource {

    @Inject
    @McpClientName("client-streamable-http")
    McpClient mcpClientStreamableHttp;

    @Inject
    @McpClientName("client-stdio")
    McpClient mcpClientStdio;

    @Inject
    @McpRegistryClientName("fake")
    McpRegistryClient mcpRegistryClient;

    @GET
    @Path("/streamable-http")
    public String callToolOverStreamableHttp() {
        callEchoTool(mcpClientStreamableHttp);
        return "OK";
    }

    @GET
    @Path("/stdio")
    public String callToolOverStdio() {
        callEchoTool(mcpClientStdio);
        return "OK";
    }

    @GET
    @Path("/tool-icons")
    public String toolIcons() {
        for (ToolSpecification tool : mcpClientStreamableHttp.listTools()) {
            if (tool.name().equals("echoString")) {
                return describe(toolIconsOf(tool).get(0));
            }
        }
        throw new IllegalStateException("The echoString tool was not listed");
    }

    @GET
    @Path("/resource-icons")
    public String resourceIcons() {
        for (McpResource resource : mcpClientStreamableHttp.listResources()) {
            if (resource.name().equals("static-greeting")) {
                return "name=" + resource.name() + ";" + describe(resource.icons().get(0));
            }
        }
        throw new IllegalStateException("The static-greeting resource was not listed");
    }

    @GET
    @Path("/resource-template-icons")
    public String resourceTemplateIcons() {
        for (McpResourceTemplate template : mcpClientStreamableHttp.listResourceTemplates()) {
            if (template.name().equals("greeting-template")) {
                return "uriTemplate=" + template.uriTemplate() + ";" + describe(template.icons().get(0));
            }
        }
        throw new IllegalStateException("The greeting-template resource template was not listed");
    }

    @GET
    @Path("/prompt-icons")
    public String promptIcons() {
        for (McpPrompt prompt : mcpClientStreamableHttp.listPrompts()) {
            if (prompt.name().equals("greet")) {
                return "name=" + prompt.name() + ";" + describe(prompt.icons().get(0));
            }
        }
        throw new IllegalStateException("The greet prompt was not listed");
    }

    @GET
    @Path("/read-resource")
    public String readResource() {
        McpReadResourceResult result = mcpClientStreamableHttp.readResource("greeting://static");
        McpResourceContents contents = result.contents().get(0);
        if (contents instanceof McpTextResourceContents text) {
            return text.text();
        }
        throw new IllegalStateException("Expected text contents but got " + contents);
    }

    @GET
    @Path("/get-prompt")
    public String getPrompt() {
        McpGetPromptResult result = mcpClientStreamableHttp.getPrompt("greet", Map.of("name", "Ana"));
        McpPromptMessage message = result.messages().get(0);
        McpPromptContent content = message.content();
        if (content instanceof McpTextContent text) {
            return "role=" + message.role() + ";text=" + text.text();
        }
        throw new IllegalStateException("Expected text content but got " + content);
    }

    @GET
    @Path("/registry-servers")
    public String registryServers() {
        McpServerList list = mcpRegistryClient.listServers(McpServerListRequest.builder().build());
        McpGetServerResponse first = list.getServers().get(0);
        return "name=" + first.getServer().getName()
                + ";version=" + first.getServer().getVersion()
                + ";repository=" + first.getServer().getRepository().getUrl()
                + ";latest=" + first.getMeta().getOfficial().isLatest();
    }

    @SuppressWarnings("unchecked")
    private static List<McpIcon> toolIconsOf(ToolSpecification tool) {
        return (List<McpIcon>) tool.metadata().get(McpToolMetadataKeys.ICONS);
    }

    /**
     * The theme is left out: the MCP server sends the enum constant name ({@code DARK}),
     * which the client does not map, so it is always {@code null} here.
     */
    private static String describe(McpIcon icon) {
        return "src=" + icon.src()
                + ";mimeType=" + icon.mimeType()
                + ";sizes=" + String.join(",", icon.sizes());
    }

    private void callEchoTool(McpClient client) {
        ToolExecutionRequest request = ToolExecutionRequest.builder()
                .name("echoString")
                .arguments("{\"input\": \"abc\"}")
                .build();
        String result = client.executeTool(request).resultText();
        if (!result.equals("abc")) {
            throw new IllegalStateException(result);
        }
    }
}
