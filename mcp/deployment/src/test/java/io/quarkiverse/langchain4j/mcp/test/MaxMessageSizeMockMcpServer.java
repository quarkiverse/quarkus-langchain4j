package io.quarkiverse.langchain4j.mcp.test;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A mock MCP server using the streamable HTTP transport. The arguments of a tool call choose what it answers with:
 * {@code format} is {@code json} for a JSON response, {@code sse} for an event stream or {@code sse-after-ping}
 * for an event stream that starts with an event with empty data, and {@code size} is the length of the text that the
 * response carries.
 */
@Path("/max-message-size-mcp")
public class MaxMessageSizeMockMcpServer {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Path("/mcp")
    @Consumes(MediaType.APPLICATION_JSON)
    @POST
    public Response post(JsonNode message) {
        JsonNode method = message.get("method");
        if (method == null || message.get("id") == null) {
            // a notification, or a response to a request of the server
            return Response.accepted().build();
        }
        ObjectNode response = objectMapper.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", message.get("id"));
        switch (method.asText()) {
            case "initialize":
                response.putObject("result").put("protocolVersion", "2024-11-05");
                return json(response);
            case "ping":
                response.putObject("result");
                return json(response);
            case "tools/call":
                JsonNode arguments = message.get("params").get("arguments");
                String text = "x".repeat(arguments.get("size").asInt());
                response.putObject("result").putArray("content").addObject().put("type", "text").put("text", text);
                String format = arguments.get("format").asText();
                if (format.equals("sse") || format.equals("sse-after-ping")) {
                    // some servers send events with empty data as pings
                    String ping = format.equals("sse") ? "" : "event: message\ndata: \n\n";
                    return Response.ok(ping + "event: message\ndata: " + response + "\n\n")
                            .type(MediaType.SERVER_SENT_EVENTS)
                            .build();
                }
                return json(response);
            default:
                return Response.status(400).build();
        }
    }

    private static Response json(ObjectNode body) {
        return Response.ok(body.toString()).type(MediaType.APPLICATION_JSON).build();
    }
}
