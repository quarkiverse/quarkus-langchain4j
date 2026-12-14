package io.quarkiverse.langchain4j.jaxrsclient;

import static dev.langchain4j.http.client.HttpMethod.GET;
import static dev.langchain4j.http.client.HttpMethod.POST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.HttpErrorResponseReceived;
import dev.langchain4j.http.client.sse.HttpResponseReceived;
import dev.langchain4j.http.client.sse.HttpStreamingEvent;
import dev.langchain4j.http.client.sse.ServerSentEvent;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import io.quarkiverse.langchain4j.QuarkusHttpException;
import io.quarkus.runtime.BlockingOperationControl;
import io.quarkus.runtime.IOThreadDetector;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;

/**
 * {@link JaxRsHttpClient#stream(HttpRequest, ServerSentEventParser)} must hand the body to the caller's parser
 * untouched whatever its content type, because a caller such as the MCP Streamable HTTP transport only learns from the
 * response headers whether the server answered with a single JSON document or an event stream.
 */
class JaxRsHttpClientStreamTest {

    private final Map<String, Handler<HttpServerRequest>> routes = new ConcurrentHashMap<>();
    private Vertx vertx;
    private String baseUrl;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        BlockingOperationControl.setIoThreadDetector(new IOThreadDetector[0]);
        vertx = Vertx.vertx();
        HttpServer server = vertx.createHttpServer()
                .requestHandler(request -> routes.get(request.path()).handle(request))
                .listen(0)
                .toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        baseUrl = "http://localhost:" + server.actualPort();
        client = new JaxRsHttpClientBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .readTimeout(Duration.ofSeconds(10))
                .build();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (vertx != null) {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void jsonBodyIsPassedToTheParserUnchanged() throws InterruptedException {
        String json = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}";
        respondWith("/json", 200, "application/json", json);

        Recorder recorder = stream(POST, "/json", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}");

        assertEquals(null, recorder.error.get());
        HttpResponseReceived response = assertInstanceOf(HttpResponseReceived.class, recorder.events.get(0));
        assertEquals(200, response.response().statusCode());
        assertEquals("application/json", response.response().contentType());
        assertEquals(json, recorder.body());
    }

    @Test
    void eventStreamIsPassedToTheParserUnchangedAndKeepsItsContentType() throws InterruptedException {
        // RESTEasy would otherwise parse the events itself and drop the fields it does not expose, such as retry
        String events = "id: 7\nretry: 1000\nevent: message\ndata: {\"a\":1}\n\n: comment\ndata: line1\ndata: line2\n\n";
        respondWith("/sse", 200, "text/event-stream", events);

        Recorder recorder = stream(GET, "/sse", null);

        assertEquals(null, recorder.error.get());
        HttpResponseReceived response = assertInstanceOf(HttpResponseReceived.class, recorder.events.get(0));
        assertEquals("text/event-stream", response.response().contentType());
        assertEquals(events, recorder.body());
    }

    @Test
    void newlineDelimitedJsonIsPassedToTheParserUnchanged() throws InterruptedException {
        String body = "{\"a\":1}\n{\"b\":2}\n";
        respondWith("/ndjson", 200, "application/x-ndjson", body);

        Recorder recorder = stream(GET, "/ndjson", null);

        assertEquals(null, recorder.error.get());
        assertEquals(body, recorder.body());
    }

    @Test
    void acceptedWithoutBodyCompletesAfterTheResponse() throws InterruptedException {
        routes.put("/accepted", request -> request.response().setStatusCode(202).end());

        Recorder recorder = stream(POST, "/accepted", "{}");

        assertEquals(null, recorder.error.get());
        assertEquals(1, recorder.events.size());
        assertEquals(202, ((HttpResponseReceived) recorder.events.get(0)).response().statusCode());
    }

    @Test
    void errorStatusIsReportedAndFailsWithTheBody() throws InterruptedException {
        routes.put("/error", request -> request.response()
                .setStatusCode(400)
                .putHeader("Retry-After", "7")
                .end("bad-request"));

        Recorder recorder = stream(GET, "/error", null);

        HttpErrorResponseReceived errorResponse = assertInstanceOf(HttpErrorResponseReceived.class,
                recorder.events.get(0));
        assertEquals(400, errorResponse.statusCode());
        QuarkusHttpException exception = assertInstanceOf(QuarkusHttpException.class, recorder.error.get());
        assertEquals(400, exception.statusCode());
        assertEquals("bad-request", exception.getMessage());
        assertEquals(Optional.of("7"), exception.header("retry-after"));
    }

    @Test
    void cancellingOnTheErrorResponseEndsTheStreamWithoutAnotherSignal() throws InterruptedException {
        routes.put("/error", new Handler<HttpServerRequest>() {
            @Override
            public void handle(HttpServerRequest request) {
                request.response().setStatusCode(400).end("bad-request");
            }
        });
        // Mutiny hands a failure that it cannot deliver to this handler, which in Quarkus logs it at ERROR
        List<Throwable> dropped = new CopyOnWriteArrayList<>();
        Infrastructure.setDroppedExceptionHandler(new Consumer<Throwable>() {
            @Override
            public void accept(Throwable failure) {
                dropped.add(failure);
            }
        });
        try {
            CountDownLatch errorResponseHandled = new CountDownLatch(1);
            Recorder recorder = new Recorder() {
                private volatile Flow.Subscription subscription;

                @Override
                public void onSubscribe(Flow.Subscription subscription) {
                    this.subscription = subscription;
                    super.onSubscribe(subscription);
                }

                @Override
                public void onNext(HttpStreamingEvent event) {
                    super.onNext(event);
                    if (event instanceof HttpErrorResponseReceived) {
                        // what the MCP transport of LangChain4j does: the status code is all it needs
                        subscription.cancel();
                        // The client reports the response on its event loop, and a failure would follow this event
                        // at once: a task queued on the same event loop runs when the client has finished.
                        Vertx.currentContext().runOnContext(new Handler<Void>() {
                            @Override
                            public void handle(Void ignored) {
                                errorResponseHandled.countDown();
                            }
                        });
                    }
                }
            };
            client.stream(request(GET, "/error", null), new ChunkParser()).subscribe(recorder);

            assertTrue(errorResponseHandled.await(5, TimeUnit.SECONDS), "the error response should be reported");
            assertEquals(List.of(), dropped, "nothing should follow the cancellation");
            assertEquals(1, recorder.events.size());
            assertEquals(null, recorder.error.get());
        } finally {
            Infrastructure.resetDroppedExceptionHandler();
        }
    }

    @Test
    void connectionFailureFailsWithoutAResponse() throws IOException, InterruptedException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        Recorder recorder = new Recorder();
        client.stream(HttpRequest.builder().method(GET).url("http://localhost:" + closedPort + "/").build(),
                new ChunkParser()).subscribe(recorder);
        assertTrue(recorder.done.await(5, TimeUnit.SECONDS), "the stream should terminate");

        assertEquals(List.of(), recorder.events);
        assertNotNull(recorder.error.get());
        assertFalse(recorder.error.get() instanceof QuarkusHttpException, "there is no status code to report");
    }

    @Test
    void eventsArriveBeforeTheResponseEnds() throws InterruptedException {
        CountDownLatch firstChunkReceived = new CountDownLatch(1);
        routes.put("/slow", request -> {
            HttpServerResponse response = request.response()
                    .putHeader("Content-Type", "text/event-stream")
                    .setChunked(true);
            response.write("data: first\n\n");
            // the server only finishes once the client has seen the first event
            vertx.executeBlocking(() -> firstChunkReceived.await(5, TimeUnit.SECONDS))
                    .onComplete(ignored -> response.end("data: second\n\n"));
        });

        Recorder recorder = new Recorder() {
            @Override
            public void onNext(HttpStreamingEvent event) {
                super.onNext(event);
                if (event instanceof ServerSentEvent) {
                    firstChunkReceived.countDown();
                }
            }
        };
        client.stream(request(GET, "/slow", null), new ChunkParser()).subscribe(recorder);

        assertTrue(firstChunkReceived.await(5, TimeUnit.SECONDS), "the first event should arrive while streaming");
        assertTrue(recorder.done.await(5, TimeUnit.SECONDS));
        assertEquals(null, recorder.error.get());
        assertEquals("data: first\n\ndata: second\n\n", recorder.body());
    }

    @Test
    void cancellingTheSubscriptionStopsTheStream() throws InterruptedException {
        CountDownLatch connectionClosed = new CountDownLatch(1);
        routes.put("/endless", request -> {
            HttpServerResponse response = request.response()
                    .putHeader("Content-Type", "text/event-stream")
                    .setChunked(true);
            long timer = vertx.setPeriodic(50, id -> response.write("data: tick\n\n"));
            response.closeHandler(ignored -> {
                vertx.cancelTimer(timer);
                connectionClosed.countDown();
            });
        });

        CountDownLatch firstEvent = new CountDownLatch(1);
        AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
        client.stream(request(GET, "/endless", null), new ChunkParser()).subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription s) {
                subscription.set(s);
                s.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(HttpStreamingEvent event) {
                if (event instanceof ServerSentEvent) {
                    firstEvent.countDown();
                }
            }

            @Override
            public void onError(Throwable throwable) {
            }

            @Override
            public void onComplete() {
            }
        });

        assertTrue(firstEvent.await(5, TimeUnit.SECONDS));
        subscription.get().cancel();
        assertTrue(connectionClosed.await(5, TimeUnit.SECONDS), "cancelling should close the connection");
    }

    /**
     * The connection of a completed stream must not be closed under a request that has meanwhile been sent on it, as
     * when the MCP client lists tools while its {@code subscriptions/listen} stream ends. The race is narrow, so it is
     * run many times: before the fix about one round in a hundred failed with "Connection was closed".
     */
    @Test
    void requestSentWhileAStreamCompletesIsNotFailed() throws Exception {
        respondWith("/sse", 200, "text/event-stream", "data: {}\n\n");
        respondWith("/json", 200, "application/json", "{}");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 1000; i++) {
                CountDownLatch start = new CountDownLatch(1);
                Recorder recorder = new Recorder();
                CompletableFuture<SuccessfulHttpResponse> response = new CompletableFuture<>();
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        if (!awaitStart(start)) {
                            recorder.onError(new IllegalStateException("the round did not start"));
                            return;
                        }
                        client.stream(request(POST, "/sse", "{}"), new ChunkParser()).subscribe(recorder);
                    }
                });
                executor.execute(new Runnable() {
                    @Override
                    public void run() {
                        if (!awaitStart(start)) {
                            response.completeExceptionally(new IllegalStateException("the round did not start"));
                            return;
                        }
                        // sent while the response to the stream is arriving
                        LockSupport.parkNanos(200_000);
                        client.executeAsync(request(POST, "/json", "{}"))
                                .whenComplete(new BiConsumer<SuccessfulHttpResponse, Throwable>() {
                                    @Override
                                    public void accept(SuccessfulHttpResponse result, Throwable failure) {
                                        if (failure != null) {
                                            response.completeExceptionally(failure);
                                        } else {
                                            response.complete(result);
                                        }
                                    }
                                });
                    }
                });
                start.countDown();

                assertTrue(recorder.done.await(5, TimeUnit.SECONDS), "the stream should terminate");
                assertEquals(null, recorder.error.get(), "round " + i);
                assertEquals(200, response.get(5, TimeUnit.SECONDS).statusCode(), "round " + i);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Waits for the start of a round, which the test thread gives at once. A round that does not start fails instead of
     * leaving a thread of the executor waiting.
     */
    private static boolean awaitStart(CountDownLatch start) {
        try {
            return start.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void respondWith(String path, int status, String contentType, String body) {
        routes.put(path, request -> request.response()
                .setStatusCode(status)
                .putHeader("Content-Type", contentType)
                .end(body));
    }

    private HttpRequest request(dev.langchain4j.http.client.HttpMethod method, String path, String body) {
        return HttpRequest.builder()
                .method(method)
                .url(baseUrl + path)
                .body(body)
                .build();
    }

    private Recorder stream(dev.langchain4j.http.client.HttpMethod method, String path, String body)
            throws InterruptedException {
        Recorder recorder = new Recorder();
        client.stream(request(method, path, body), new ChunkParser()).subscribe(recorder);
        assertTrue(recorder.done.await(5, TimeUnit.SECONDS), "the stream should terminate");
        return recorder;
    }

    /**
     * Turns every chunk of the body into an event, so that the test can reassemble the body exactly as it arrived.
     */
    private static class ChunkParser implements ServerSentEventParser {

        @Override
        public void parse(InputStream httpResponseBody, ServerSentEventListener listener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Incremental incremental() {
            return new Incremental() {
                @Override
                public List<ServerSentEvent> feed(ByteBuffer bytes) {
                    return List.of(new ServerSentEvent(null, StandardCharsets.UTF_8.decode(bytes).toString()));
                }

                @Override
                public List<ServerSentEvent> flush() {
                    return List.of();
                }
            };
        }
    }

    private static class Recorder implements Flow.Subscriber<HttpStreamingEvent> {

        final List<HttpStreamingEvent> events = new CopyOnWriteArrayList<>();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final CountDownLatch done = new CountDownLatch(1);

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(HttpStreamingEvent event) {
            events.add(event);
        }

        @Override
        public void onError(Throwable throwable) {
            error.set(throwable);
            done.countDown();
        }

        @Override
        public void onComplete() {
            done.countDown();
        }

        String body() {
            return events.stream()
                    .filter(ServerSentEvent.class::isInstance)
                    .map(event -> ((ServerSentEvent) event).data())
                    .collect(Collectors.joining());
        }
    }
}
