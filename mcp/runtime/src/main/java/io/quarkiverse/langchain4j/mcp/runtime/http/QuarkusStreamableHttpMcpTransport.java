package io.quarkiverse.langchain4j.mcp.runtime.http;

import static dev.langchain4j.internal.Utils.getOrDefault;
import static dev.langchain4j.internal.ValidationUtils.ensureGreaterThanZero;
import static dev.langchain4j.internal.ValidationUtils.ensureNotNull;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import jakarta.ws.rs.core.MultivaluedMap;

import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.client.SseEvent;
import org.jboss.resteasy.reactive.common.util.MultivaluedTreeMap;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.langchain4j.mcp.client.McpCallContext;
import dev.langchain4j.mcp.client.transport.McpOperationHandler;
import dev.langchain4j.mcp.client.transport.McpTransport;
import dev.langchain4j.mcp.protocol.McpClientMessage;
import dev.langchain4j.mcp.protocol.McpInitializationNotification;
import dev.langchain4j.mcp.protocol.McpInitializeRequest;
import io.quarkiverse.langchain4j.mcp.auth.McpClientAuthProvider;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.core.MultiMap;
import io.vertx.core.http.HttpClient;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.RequestOptions;

public class QuarkusStreamableHttpMcpTransport implements McpTransport {

    private static final Logger log = Logger.getLogger(QuarkusStreamableHttpMcpTransport.class);
    private static final int DEFAULT_MAX_MESSAGE_SIZE = 20 * 1024 * 1024;
    private final int maxMessageSize;
    private final String url;
    private final Duration timeout;
    private final boolean logResponses;
    private final boolean logRequests;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicReference<String> mcpSessionId = new AtomicReference<>();
    private volatile McpOperationHandler operationHandler;
    private final McpClientAuthProvider mcpClientAuthProvider;
    private final HttpClient httpClient;
    private McpInitializeRequest initializeRequest;
    private volatile SseSubscriber sseSubscriber;

    private volatile Runnable onFailure;
    private volatile boolean closed;

    public QuarkusStreamableHttpMcpTransport(QuarkusStreamableHttpMcpTransport.Builder builder) {
        this.url = ensureNotNull(builder.url, "Missing MCP endpoint URL");
        this.timeout = getOrDefault(builder.timeout, Duration.ofSeconds(60));
        this.httpClient = builder.httpClient;
        this.logRequests = builder.logRequests;
        this.logResponses = builder.logResponses;
        this.maxMessageSize = ensureGreaterThanZero(getOrDefault(builder.maxMessageSize, DEFAULT_MAX_MESSAGE_SIZE),
                "maxMessageSize");
        if (builder.mcpClientAuthProvider != null) {
            this.mcpClientAuthProvider = builder.mcpClientAuthProvider;
        } else {
            this.mcpClientAuthProvider = McpClientAuthProvider.resolve(builder.mcpClientName).orElse(null);
        }
    }

    @Override
    public void start(McpOperationHandler messageHandler) {
        this.operationHandler = messageHandler;
        this.sseSubscriber = new SseSubscriber(operationHandler, logResponses, null);
    }

    @Override
    public CompletableFuture<JsonNode> initialize(McpInitializeRequest request) {
        this.initializeRequest = request;
        McpCallContext ctx = new McpCallContext(null, request);
        return execute(ctx)
                .emitOn(Infrastructure.getDefaultWorkerPool())
                .onItem()
                .transformToUni(
                        response -> execute(new McpInitializationNotification()).onItem().transform(ignored -> response))
                .subscribeAsCompletionStage();
    }

    @Override
    public void checkHealth() {
        // no transport-specific checks right now
    }

    @Override
    public void onFailure(Runnable actionOnFailure) {
        this.onFailure = actionOnFailure;
    }

    @Override
    public CompletableFuture<JsonNode> executeOperationWithResponse(McpClientMessage operation) {
        McpCallContext context = new McpCallContext(null, operation);
        return execute(context).subscribeAsCompletionStage();
    }

    @Override
    public CompletableFuture<JsonNode> executeOperationWithResponse(McpCallContext context) {
        return execute(context).subscribeAsCompletionStage();
    }

    @Override
    public void executeOperationWithoutResponse(McpClientMessage operation) {
        execute(operation).subscribe().with(ignored -> {
        });
    }

    @Override
    public void executeOperationWithoutResponse(McpCallContext context) {
        execute(context).subscribe().with(ignored -> {
        });
    }

    private Uni<JsonNode> execute(McpClientMessage request) {
        return execute(new McpCallContext(null, request), false);
    }

    private Uni<JsonNode> execute(McpClientMessage request, boolean retry) {
        return execute(new McpCallContext(null, request), retry);
    }

    private Uni<JsonNode> execute(McpCallContext context) {
        return execute(context, false);
    }

    private Uni<JsonNode> execute(McpCallContext context, boolean isRetry) {
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        Uni<JsonNode> uni = Uni.createFrom().completionStage(future);
        Long id = context.message().getId();
        McpClientMessage request = context.message();
        if (id != null) {
            operationHandler.startOperation(id, future);
        }
        String body;
        try {
            body = objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException e) {
            future.completeExceptionally(e);
            return uni;
        }
        if (logRequests) {
            log.info("Request: " + body);
        }
        RequestOptions options = new RequestOptions()
                .setAbsoluteURI(url)
                .addHeader("Accept", "application/json,text/event-stream")
                .addHeader("Content-Type", "application/json")
                .setMethod(HttpMethod.POST);
        if (mcpSessionId.get() != null && !(request instanceof McpInitializeRequest)) {
            options.addHeader("Mcp-Session-Id", mcpSessionId.get());
        }
        if (mcpClientAuthProvider != null) {
            String authValue = mcpClientAuthProvider.getAuthorization(new McpClientAuthFilter.AuthInputImpl("POST",
                    URI.create(url), toMultivaluedMap(options.getHeaders())));
            if (authValue != null) {
                options.addHeader("Authorization", authValue);
            }
        }
        String finalBody = body;
        httpClient.request(options)
                .onComplete(result -> {
                    if (result.failed()) {
                        future.completeExceptionally(result.cause());
                    } else {
                        result.result().send(finalBody).onComplete(response -> {
                            if (response.failed()) {
                                future.completeExceptionally(response.cause());
                            } else {
                                if (isExpectedStatusCode(response.result().statusCode())) {
                                    // did the server assign a session ID?
                                    String mcpSessionId = response.result().getHeader("Mcp-Session-Id");
                                    if (mcpSessionId != null && !mcpSessionId.isEmpty()) {
                                        log.debug("Assigned MCP session ID: " + mcpSessionId);
                                        this.mcpSessionId.set(mcpSessionId);
                                    }
                                    var httpResponse = response.result();
                                    String contentType = response.result().getHeader("Content-Type");
                                    if (id != null && contentType != null && contentType.contains("text/event-stream")) {
                                        // the server has started an SSE channel
                                        httpResponse.handler(new SseEventSplitter(maxMessageSize) {
                                            @Override
                                            protected void onEvent(String eventStr) {
                                                SseEvent<String> sseEvent = parseSseEvent(eventStr);
                                                sseSubscriber.accept(sseEvent);
                                            }

                                            @Override
                                            protected void onEventTooLarge() {
                                                future.completeExceptionally(messageTooLarge());
                                                httpResponse.request().reset();
                                            }
                                        });
                                    } else {
                                        // the server has sent a single regular response
                                        if (id == null) {
                                            // For operations with null ID, we don't expect
                                            // a response, just mark the operation done when
                                            // the server accepted it
                                            future.complete(null);
                                        }
                                        new BoundedBodyCollector(maxMessageSize) {
                                            @Override
                                            protected void onBody(String responseString) {
                                                try {
                                                    JsonNode node = objectMapper.readTree(responseString);
                                                    if (logResponses) {
                                                        log.info("Response: " + responseString);
                                                    }
                                                    operationHandler.handle(node);
                                                } catch (JsonProcessingException e) {
                                                    future.completeExceptionally(e);
                                                }
                                            }

                                            @Override
                                            protected void onBodyTooLarge() {
                                                future.completeExceptionally(messageTooLarge());
                                                httpResponse.request().reset();
                                            }
                                        }.collect(httpResponse);
                                    }
                                } else if (!(request instanceof McpInitializeRequest) && response.result().statusCode() == 404
                                        && !isRetry) {
                                    log.debug("Received 404 for operation, retrying after re-initialize");
                                    McpInitializeRequest initReq = QuarkusStreamableHttpMcpTransport.this.initializeRequest;
                                    if (initReq == null) {
                                        future.completeExceptionally(
                                                new IllegalStateException("Cannot retry 404: initializeRequest is null"));
                                        return;
                                    }
                                    initialize(initReq).thenAccept(node -> {
                                        execute(request, true)
                                                .subscribeAsCompletionStage()
                                                .thenAccept(future::complete)
                                                .exceptionally(t -> {
                                                    future.completeExceptionally(t);
                                                    return null;
                                                });
                                    })
                                            .exceptionally(t -> {
                                                future.completeExceptionally(t);
                                                return null;
                                            });
                                } else {
                                    future.completeExceptionally(
                                            new RuntimeException("Unexpected status code: " + response.result().statusCode()));
                                }
                            }
                        });
                    }
                });
        return uni;
    }

    /**
     * Logs that a message exceeded {@link #maxMessageSize} and creates the failure of the pending request.
     * The log message does not contain the server URL, because URLs can carry credentials.
     */
    private IllegalStateException messageTooLarge() {
        String message = "Message from the MCP server exceeds the maximum size of " + maxMessageSize
                + " bytes; use the 'max-message-size' property of the MCP client"
                + " (QuarkusStreamableHttpMcpTransport.Builder.maxMessageSize) to raise the limit";
        log.warn("Closing the stream: " + message);
        return new IllegalStateException(message);
    }

    private MultivaluedMap<String, Object> toMultivaluedMap(MultiMap multiMap) {
        MultivaluedTreeMap<String, Object> map = new MultivaluedTreeMap<>();
        multiMap.forEach((key, value) -> map.add(key, value));
        return map;
    }

    // FIXME: this may be brittle, is there a more standard way to parse SSE events?
    private SseEvent<String> parseSseEvent(String responseString) {
        // use \\R to match any line ending because some servers use \r\n and some use \n
        Map<String, String> entries = Arrays.stream(responseString.split("\\R"))
                .collect(Collectors.toMap(s -> s.substring(0, s.indexOf(":")),
                        s -> s.substring(s.indexOf(":") + 2)));
        return new SseEvent<String>() {
            @Override
            public String id() {
                return entries.get("id");
            }

            @Override
            public String name() {
                return entries.get("event");
            }

            @Override
            public String comment() {
                return null;
            }

            @Override
            public String data() {
                return entries.get("data");
            }
        };
    }

    private boolean isExpectedStatusCode(int statusCode) {
        return statusCode >= 200 && statusCode < 300;
    }

    @Override
    public void close() throws IOException {
        closed = true;
        try {
            httpClient.close().toCompletionStage().toCompletableFuture().get();
        } catch (InterruptedException | ExecutionException e) {
            throw new RuntimeException(e);
        }
    }

    public static class Builder {

        private String url;
        private String mcpClientName;
        private Duration timeout;
        private boolean logRequests = false;
        private boolean logResponses = false;
        private HttpClient httpClient;
        private McpClientAuthProvider mcpClientAuthProvider;
        private Integer maxMessageSize;

        /**
         * The initial URL where to connect to the server and request a SSE
         * channel.
         */
        public QuarkusStreamableHttpMcpTransport.Builder url(String url) {
            this.url = url;
            return this;
        }

        public QuarkusStreamableHttpMcpTransport.Builder mcpClientName(String mcpClientName) {
            this.mcpClientName = mcpClientName;
            return this;
        }

        public QuarkusStreamableHttpMcpTransport.Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        public QuarkusStreamableHttpMcpTransport.Builder logRequests(boolean logRequests) {
            this.logRequests = logRequests;
            return this;
        }

        public QuarkusStreamableHttpMcpTransport.Builder logResponses(boolean logResponses) {
            this.logResponses = logResponses;
            return this;
        }

        public Builder httpClient(HttpClient httpClient) {
            this.httpClient = httpClient;
            return this;
        }

        public Builder mcpClientAuthProvider(McpClientAuthProvider mcpClientAuthProvider) {
            this.mcpClientAuthProvider = mcpClientAuthProvider;
            return this;
        }

        /**
         * The maximum size, in bytes, of a single message received from the server: one event of an SSE stream,
         * or the whole body of any other response, such as a JSON response. When a server sends a larger message,
         * the transport closes the stream and the pending request fails. This protects the client against servers
         * that send an endless or huge message, which would otherwise be buffered in memory until it runs out.
         * The size is that of the JSON text, so binary content such as images, which is base64-encoded,
         * takes about a third more than its raw size.
         * Defaults to 20 MiB.
         *
         * @param maxMessageSize the maximum message size in bytes, must be greater than zero;
         *        {@code null} means the default
         */
        public Builder maxMessageSize(Integer maxMessageSize) {
            this.maxMessageSize = maxMessageSize;
            return this;
        }

        public QuarkusStreamableHttpMcpTransport build() {
            return new QuarkusStreamableHttpMcpTransport(this);
        }
    }

}
