package io.quarkiverse.langchain4j.jaxrsclient;

import static dev.langchain4j.http.client.HttpMethod.GET;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.DefaultServerSentEventParser;
import dev.langchain4j.http.client.sse.HttpStreamingEvent;
import dev.langchain4j.http.client.sse.ServerSentEvent;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import io.quarkus.runtime.BlockingOperationControl;
import io.quarkus.runtime.IOThreadDetector;
import io.vertx.core.Future;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerRequest;

/**
 * A request that exceeds the configured read timeout must fail with LangChain4j's
 * {@link dev.langchain4j.exception.TimeoutException}, as it does with every other LangChain4j {@code HttpClient}
 * implementation (JDK, Apache, OkHttp). It is what model code and applications catch, and the
 * {@link dev.langchain4j.exception.RetriableException} the retry policy of a model understands.
 */
class JaxRsHttpClientTimeoutTest {

    private static final Duration READ_TIMEOUT = Duration.ofMillis(500);

    private Vertx vertx;
    private String baseUrl;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        BlockingOperationControl.setIoThreadDetector(new IOThreadDetector[0]);
        vertx = Vertx.vertx();
        HttpServer server = Future.await(vertx.createHttpServer()
                .requestHandler(new Handler<HttpServerRequest>() {
                    @Override
                    public void handle(HttpServerRequest request) {
                        // never responds: the client has to give up on its own
                    }
                })
                .listen(0));
        baseUrl = "http://localhost:" + server.actualPort();
        client = new JaxRsHttpClientBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .readTimeout(READ_TIMEOUT)
                .build();
    }

    @AfterEach
    void tearDown() {
        if (vertx != null) {
            Future.await(vertx.close());
        }
    }

    @Test
    void blockingRequestFailsWithTimeoutException() {
        assertThrows(TimeoutException.class, () -> client.execute(request()));
    }

    @Test
    void asyncRequestFailsWithTimeoutException() throws Exception {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> client.executeAsync(request()).get(5, TimeUnit.SECONDS));
        assertInstanceOf(TimeoutException.class, failure.getCause());
    }

    @Test
    void serverSentEventRequestFailsWithTimeoutException() throws InterruptedException {
        CountDownLatch failed = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        client.execute(request(), new ServerSentEventListener() {
            @Override
            public void onOpen(SuccessfulHttpResponse response) {
            }

            @Override
            public void onEvent(ServerSentEvent event) {
            }

            @Override
            public void onError(Throwable throwable) {
                error.set(throwable);
                failed.countDown();
            }

            @Override
            public void onClose() {
            }
        });

        assertTrue(failed.await(5, TimeUnit.SECONDS), "the failure should be reported");
        assertInstanceOf(TimeoutException.class, error.get());
    }

    @Test
    void rawStreamFailsWithTimeoutException() throws InterruptedException {
        CountDownLatch failed = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        client.stream(request(), new DefaultServerSentEventParser()).subscribe(new Flow.Subscriber<HttpStreamingEvent>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(HttpStreamingEvent event) {
            }

            @Override
            public void onError(Throwable throwable) {
                error.set(throwable);
                failed.countDown();
            }

            @Override
            public void onComplete() {
            }
        });

        assertTrue(failed.await(5, TimeUnit.SECONDS), "the failure should be reported");
        assertInstanceOf(TimeoutException.class, error.get());
    }

    private HttpRequest request() {
        return HttpRequest.builder().method(GET).url(baseUrl + "/never").build();
    }

}
