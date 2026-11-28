///usr/bin/env jbang "$0" "$@" ; exit $?
//DEPS io.quarkus:quarkus-bom:${quarkus.version:3.33.3.1}@pom
//DEPS io.quarkiverse.mcp:quarkus-mcp-server-stdio:2.0.0
//DEPS io.quarkiverse.mcp:quarkus-mcp-server-http:2.0.0
//DEPS io.quarkiverse.mcp:quarkus-mcp-server-websocket:2.0.0

import java.util.List;

import io.quarkiverse.mcp.server.Cancellation;
import io.quarkiverse.mcp.server.FeatureManager;
import io.quarkiverse.mcp.server.Icon;
import io.quarkiverse.mcp.server.Icons;
import io.quarkiverse.mcp.server.IconsProvider;
import io.quarkiverse.mcp.server.ImageContent;
import io.quarkiverse.mcp.server.Prompt;
import io.quarkiverse.mcp.server.PromptArg;
import io.quarkiverse.mcp.server.PromptMessage;
import io.quarkiverse.mcp.server.PromptResponse;
import io.quarkiverse.mcp.server.Resource;
import io.quarkiverse.mcp.server.ResourceTemplate;
import io.quarkiverse.mcp.server.ResourceTemplateArg;
import io.quarkiverse.mcp.server.TextContent;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import io.quarkiverse.mcp.server.ToolResponse;

public class simple_mcp_server {

    public static class EchoIconsProvider implements IconsProvider {
        @Override
        public List<Icon> get(FeatureManager.FeatureInfo feature) {
            return List.of(new Icon("https://example.com/icons/echo.png", "image/png", List.of("48x48", "96x96"),
                    Icon.Theme.DARK));
        }
    }

    @Tool(description = "Echoes a string")
    @Icons(EchoIconsProvider.class)
    public String echoString(@ToolArg(description = "The string to be echoed") String input) {
        return input;
    }

    @Resource(uri = "greeting://static", name = "static-greeting", description = "A static greeting", mimeType = "text/plain")
    @Icons(EchoIconsProvider.class)
    public String staticGreeting() {
        return "Hello from a static resource";
    }

    @ResourceTemplate(uriTemplate = "greeting://{name}", name = "greeting-template", description = "A greeting for a name", mimeType = "text/plain")
    @Icons(EchoIconsProvider.class)
    public String greetingTemplate(@ResourceTemplateArg(name = "name") String name) {
        return "Hello " + name;
    }

    @Prompt(name = "greet", description = "Greets a person")
    @Icons(EchoIconsProvider.class)
    public PromptResponse greet(@PromptArg(name = "name", description = "The person to greet") String name) {
        return PromptResponse.withMessages(PromptMessage.withUserRole("Hello " + name));
    }

}
