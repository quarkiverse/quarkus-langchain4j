package io.quarkiverse.langchain4j.jaxrsclient;

import static dev.langchain4j.http.client.HttpMethod.GET;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.ServerSentEvent;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import io.quarkiverse.langchain4j.QuarkusHttpException;
import io.quarkus.runtime.BlockingOperationControl;
import io.quarkus.runtime.IOThreadDetector;
import io.vertx.core.AsyncResult;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.core.http.HttpServerResponse;

/**
 * A failed server-sent event stream must terminate the {@link ServerSentEventListener} exactly once, with
 * {@link ServerSentEventListener#onError}. Every LangChain4j {@code HttpClient} implementation (JDK, Apache, OkHttp) treats
 * {@code onError} and {@code onClose} as alternatives, and listeners such as the OpenAI streaming executor rely on it:
 * {@code onClose} after {@code onError} makes them report a second, bogus error for an error response, or a
 * <em>successful completion</em> with a truncated response for a connection dropped mid-stream.
 */
class JaxRsHttpClientSseTerminationTest {

    private final Map<String, Handler<HttpServerRequest>> routes = new ConcurrentHashMap<>();
    private Vertx vertx;
    private String baseUrl;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        BlockingOperationControl.setIoThreadDetector(new IOThreadDetector[0]);
        vertx = Vertx.vertx();
        HttpServer server = Future.await(vertx.createHttpServer()
                .requestHandler(request -> routes.get(request.path()).handle(request))
                .listen(0));
        baseUrl = "http://localhost:" + server.actualPort();
        client = new JaxRsHttpClientBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .readTimeout(Duration.ofSeconds(10))
                .build();
    }

    @AfterEach
    void tearDown() {
        if (vertx != null) {
            Future.await(vertx.close());
        }
    }

    @Test
    void errorResponseIsReportedOnlyThroughOnError() throws InterruptedException {
        routes.put("/error", new Handler<HttpServerRequest>() {
            @Override
            public void handle(HttpServerRequest request) {
                request.response().setStatusCode(429).end("too-many-requests");
            }
        });

        RecordingListener listener = new RecordingListener();
        client.execute(request("/error"), listener);

        assertTrue(listener.settled.await(5, TimeUnit.SECONDS), "the failure should be reported");
        assertEquals(List.of("onError"), listener.callbacks);
        QuarkusHttpException exception = assertInstanceOf(QuarkusHttpException.class, listener.error.get());
        assertEquals(429, exception.statusCode());
    }

    @Test
    void connectionDroppedMidStreamIsReportedOnlyThroughOnError() throws InterruptedException {
        routes.put("/drop", new Handler<HttpServerRequest>() {
            @Override
            public void handle(HttpServerRequest request) {
                HttpServerResponse response = request.response();
                response.setChunked(true);
                response.putHeader("Content-Type", "text/event-stream");
                response.write("data: hello\n\n").onComplete(new Handler<AsyncResult<Void>>() {
                    @Override
                    public void handle(AsyncResult<Void> written) {
                        // no terminal chunk: the connection goes away under the client
                        request.connection().close();
                    }
                });
            }
        });

        RecordingListener listener = new RecordingListener();
        client.execute(request("/drop"), listener);

        assertTrue(listener.settled.await(5, TimeUnit.SECONDS), "the failure should be reported");
        assertEquals(List.of("onOpen", "onEvent", "onError"), listener.callbacks);
        assertEquals(List.of("hello"), listener.events);
        assertNotNull(listener.error.get());
        assertFalse(listener.error.get() instanceof QuarkusHttpException, "there is no error status to report");
    }

    private HttpRequest request(String path) {
        return HttpRequest.builder().method(GET).url(baseUrl + path).build();
    }

    /**
     * Records every callback in order. The client delivers its callbacks on a Vert.x event loop, and a stray
     * {@code onClose} would follow {@code onError} at once on that same thread, so a task queued on the loop from
     * {@code onError} runs only when the client has finished signalling: that is when the recording is complete.
     */
    private static class RecordingListener implements ServerSentEventListener {

        final List<String> callbacks = new CopyOnWriteArrayList<>();
        final List<String> events = new CopyOnWriteArrayList<>();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final CountDownLatch settled = new CountDownLatch(1);

        @Override
        public void onOpen(SuccessfulHttpResponse response) {
            callbacks.add("onOpen");
        }

        @Override
        public void onEvent(ServerSentEvent event) {
            callbacks.add("onEvent");
            events.add(event.data());
        }

        @Override
        public void onError(Throwable throwable) {
            callbacks.add("onError");
            error.set(throwable);
            settle();
        }

        @Override
        public void onClose() {
            callbacks.add("onClose");
            settle();
        }

        private void settle() {
            if (Vertx.currentContext() != null) {
                Vertx.currentContext().runOnContext(new Handler<Void>() {
                    @Override
                    public void handle(Void ignored) {
                        settled.countDown();
                    }
                });
            } else {
                settled.countDown();
            }
        }
    }
}
