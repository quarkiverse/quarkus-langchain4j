package io.quarkiverse.langchain4j.mcp.test;

import java.util.concurrent.atomic.AtomicInteger;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A mock MCP server using the streamable HTTP transport. The arguments of a tool call choose what it answers with:
 * {@code format} is {@code json} for a JSON response, {@code sse} for an event stream, {@code sse-after-ping} for
 * an event stream that starts with an event with empty data, or {@code error} for a JSON response with status 500,
 * and {@code size} is the length of the text that the response carries.
 * <p>
 * The first subsidiary SSE channel that a client opens carries an event of {@link #OVERSIZED_EVENT_SIZE} bytes of
 * data, followed by a log message saying {@link #AFTER_OVERSIZED_EVENT}. Every later one carries only a log message
 * saying {@link #AFTER_RECONNECT}.
 */
@Path("/max-message-size-mcp")
public class MaxMessageSizeMockMcpServer {

    public static final int OVERSIZED_EVENT_SIZE = 64 * 1024;
    public static final String AFTER_OVERSIZED_EVENT = "after the oversized event";
    public static final String AFTER_RECONNECT = "after the reconnect";

    private static final AtomicInteger SUBSIDIARY_CHANNELS = new AtomicInteger();

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Path("/mcp")
    @GET
    public Response subsidiaryChannel() {
        String body;
        if (SUBSIDIARY_CHANNELS.incrementAndGet() == 1) {
            body = "retry: 100\n\n"
                    + "event: message\ndata: " + "x".repeat(OVERSIZED_EVENT_SIZE) + "\n\n"
                    + logMessageEvent(AFTER_OVERSIZED_EVENT);
        } else {
            // do not let the client reconnect over and over once it has got the message
            body = "retry: 600000\n\n" + logMessageEvent(AFTER_RECONNECT);
        }
        return Response.ok(body).type(MediaType.SERVER_SENT_EVENTS).build();
    }

    public static int subsidiaryChannelsOpened() {
        return SUBSIDIARY_CHANNELS.get();
    }

    private String logMessageEvent(String text) {
        ObjectNode notification = objectMapper.createObjectNode();
        notification.put("jsonrpc", "2.0");
        notification.put("method", "notifications/message");
        notification.putObject("params").put("level", "info").put("logger", "mock").put("data", text);
        return "event: message\ndata: " + notification + "\n\n";
    }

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
                response.putObject("result").put("protocolVersion", "2025-11-25");
                return json(200, response);
            case "ping":
                response.putObject("result");
                return json(200, response);
            case "tools/call":
                JsonNode arguments = message.get("params").get("arguments");
                String text = "x".repeat(arguments.get("size").asInt());
                String format = arguments.get("format").asText();
                if (format.equals("error")) {
                    response.putObject("error").put("code", -32000).put("message", text);
                    return json(500, response);
                }
                response.putObject("result").putArray("content").addObject().put("type", "text").put("text", text);
                if (format.equals("sse") || format.equals("sse-after-ping")) {
                    // some servers send events with empty data as pings
                    String ping = format.equals("sse") ? "" : "event: message\ndata: \n\n";
                    return Response.ok(ping + "event: message\ndata: " + response + "\n\n")
                            .type(MediaType.SERVER_SENT_EVENTS)
                            .build();
                }
                return json(200, response);
            default:
                return Response.status(400).build();
        }
    }

    private static Response json(int status, ObjectNode body) {
        return Response.status(status).entity(body.toString()).type(MediaType.APPLICATION_JSON).build();
    }
}
