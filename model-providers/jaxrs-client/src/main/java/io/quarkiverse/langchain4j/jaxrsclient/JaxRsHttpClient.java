package io.quarkiverse.langchain4j.jaxrsclient;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.ByteBuffer;
import java.security.KeyStore;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;

import javax.net.ssl.SSLContext;

import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;

import org.jboss.resteasy.reactive.client.BasicRestResponse;
import org.jboss.resteasy.reactive.client.RestMultiResponse;
import org.jboss.resteasy.reactive.client.SseEvent;
import org.jboss.resteasy.reactive.client.TlsConfig;
import org.jboss.resteasy.reactive.client.impl.ClientBuilderImpl;
import org.jboss.resteasy.reactive.client.impl.MultiInvoker;

import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.HttpErrorResponseReceived;
import dev.langchain4j.http.client.sse.HttpResponseReceived;
import dev.langchain4j.http.client.sse.HttpStreamingEvent;
import dev.langchain4j.http.client.sse.ServerSentEvent;
import dev.langchain4j.http.client.sse.ServerSentEventContext;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import dev.langchain4j.http.client.sse.ServerSentEventParsingHandle;
import io.quarkiverse.langchain4j.QuarkusHttpException;
import io.quarkus.tls.TlsConfiguration;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.subscription.Cancellable;
import io.smallrye.mutiny.subscription.MultiEmitter;
import io.smallrye.mutiny.subscription.MultiSubscriber;
import io.smallrye.mutiny.subscription.UniSubscriber;
import io.smallrye.mutiny.subscription.UniSubscription;
import io.vertx.core.net.KeyCertOptions;
import io.vertx.core.net.ProxyType;
import io.vertx.core.net.SSLOptions;
import io.vertx.core.net.TrustOptions;

public class JaxRsHttpClient implements HttpClient, AutoCloseable {

    private static final GenericType<SseEvent<String>> SSE_EVENT_TYPE = new GenericType<>() {
    };

    private static final GenericType<byte[]> BYTES_TYPE = new GenericType<>() {
    };

    private final Client delegate;

    public JaxRsHttpClient(JaxRsHttpClientBuilder builder) {
        ClientBuilderImpl clientBuilder = new ClientBuilderImpl();
        if (builder.connectTimeout() != null) {
            clientBuilder.connectTimeout(builder.connectTimeout().toMillis(), TimeUnit.MILLISECONDS);
        }
        if (builder.readTimeout() != null) {
            clientBuilder.readTimeout(builder.readTimeout().toMillis(), TimeUnit.MILLISECONDS);
        }
        clientBuilder.register(new RawBodyResponseFilter());
        for (Object provider : builder.clientProviders()) {
            clientBuilder.register(provider);
        }
        Proxy proxy = builder.proxy();
        if (proxy != null && proxy.type() != Proxy.Type.DIRECT) {
            InetSocketAddress address = (InetSocketAddress) proxy.address();
            clientBuilder.proxy(address.getHostString(), address.getPort());
            clientBuilder.proxyType(proxy.type() == Proxy.Type.SOCKS ? ProxyType.SOCKS5 : ProxyType.HTTP);
        }
        if (builder.tlsConfiguration() != null) {
            TlsConfiguration tlsConfiguration = builder.tlsConfiguration();
            clientBuilder.tlsConfig(new TlsConfig() {
                @Override
                public KeyStore getKeyStore() {
                    return tlsConfiguration.getKeyStore();
                }

                @Override
                public KeyCertOptions getKeyStoreOptions() {
                    return tlsConfiguration.getKeyStoreOptions();
                }

                @Override
                public KeyStore getTrustStore() {
                    return tlsConfiguration.getTrustStore();
                }

                @Override
                public TrustOptions getTrustStoreOptions() {
                    return tlsConfiguration.getTrustStoreOptions();
                }

                @Override
                public SSLOptions getSSLOptions() {
                    // Quarkus main split the options into client and server variants; this is a client
                    return tlsConfiguration.getClientSSLOptions();
                }

                @Override
                public SSLContext createSSLContext() throws Exception {
                    return tlsConfiguration.createSSLContext();
                }

                @Override
                public Optional<String> getHostnameVerificationAlgorithm() {
                    return tlsConfiguration.getHostnameVerificationAlgorithm();
                }

                @Override
                public boolean usesSni() {
                    return tlsConfiguration.usesSni();
                }

                @Override
                public boolean isTrustAll() {
                    return tlsConfiguration.isTrustAll();
                }

                @Override
                public Optional<String> getName() {
                    return Optional.ofNullable(tlsConfiguration.getName());
                }
            });
        }
        delegate = clientBuilder.build();
    }

    public static JaxRsHttpClientBuilder builder() {
        return new JaxRsHttpClientBuilder();
    }

    /**
     * Closes the underlying JAX-RS client, together with the connections it holds.
     */
    @Override
    public void close() {
        delegate.close();
    }

    private Invocation.Builder invocationBuilder(HttpRequest request) {
        Invocation.Builder invocationBuilder = delegate.target(request.url()).request();
        for (var headers : request.headers().entrySet()) {
            List<String> values = headers.getValue();
            if ((values != null) && (!values.isEmpty())) {
                for (String value : values) {
                    invocationBuilder.header(headers.getKey(), value);
                }
            }
        }
        return invocationBuilder;
    }

    @Override
    public SuccessfulHttpResponse execute(HttpRequest request) {
        Invocation.Builder invocationBuilder = invocationBuilder(request);

        Response response;
        try {
            response = switch (request.method()) {
                case GET -> invocationBuilder.get();
                case POST -> invocationBuilder.post(Entity.json(request.body()));
                case DELETE -> invocationBuilder.delete();
            };
        } catch (ProcessingException e) {
            Throwable mapped = toLangChain4jException(e);
            if (mapped != e) {
                throw (RuntimeException) mapped;
            }
            throw e;
        }

        return toSuccessfulHttpResponse(response);
    }

    @Override
    public CompletableFuture<SuccessfulHttpResponse> executeAsync(HttpRequest request) {
        Invocation.Builder invocationBuilder = invocationBuilder(request);

        String method = request.method().name();
        Entity<?> entity = (request.body() != null) ? Entity.json(request.body()) : null;

        return invocationBuilder.rx().method(method, entity)
                .handle(new BiFunction<Response, Throwable, SuccessfulHttpResponse>() {
                    @Override
                    public SuccessfulHttpResponse apply(Response response, Throwable failure) {
                        if (failure != null) {
                            Throwable cause = (failure instanceof CompletionException && failure.getCause() != null)
                                    ? failure.getCause()
                                    : failure;
                            throw new CompletionException(toLangChain4jException(cause));
                        }
                        return toSuccessfulHttpResponse(response);
                    }
                })
                .toCompletableFuture();
    }

    private static SuccessfulHttpResponse toSuccessfulHttpResponse(Response response) {
        if (response.getStatusInfo().getFamily() != Response.Status.Family.SUCCESSFUL) {
            throw toHttpException(response);
        }

        return SuccessfulHttpResponse.builder()
                .statusCode(response.getStatus())
                .headers(response.getStringHeaders())
                .body(response.readEntity(String.class))
                .build();
    }

    private static SuccessfulHttpResponse toSuccessfulHttpResponse(BasicRestResponse response) {
        return SuccessfulHttpResponse.builder()
                .statusCode(response.status())
                .headers(response.headers())
                .build();
    }

    private static SuccessfulHttpResponse toSuccessfulHttpResponse(BasicRestResponse response, String contentType) {
        if (contentType == null) {
            return toSuccessfulHttpResponse(response);
        }
        Map<String, List<String>> headers = new LinkedHashMap<>(response.headers());
        for (Iterator<String> names = headers.keySet().iterator(); names.hasNext();) {
            if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(names.next())) {
                names.remove();
            }
        }
        headers.put(HttpHeaders.CONTENT_TYPE, List.of(contentType));
        return SuccessfulHttpResponse.builder()
                .statusCode(response.status())
                .headers(headers)
                .build();
    }

    private static QuarkusHttpException toHttpException(Response response) {
        return new QuarkusHttpException(response.getStatus(), response.readEntity(String.class),
                response.getStringHeaders());
    }

    /**
     * Converts the failures of the REST client into the exceptions the other LangChain4j {@code HttpClient}
     * implementations report, so that LangChain4j's exception mapper and the retry policy of a model see the same
     * thing whatever the client:
     * <ul>
     * <li>a non-2xx status on the streaming path surfaces as a {@link WebApplicationException} carrying the response. It
     * is converted to the same {@link QuarkusHttpException} the blocking path throws, so that the exception mapper can
     * turn it into the matching {@code InvalidRequestException}, {@code AuthenticationException}, ...</li>
     * <li>an exceeded read timeout surfaces as a {@link java.util.concurrent.TimeoutException} (wrapped in a
     * {@link ProcessingException} on the blocking path). It becomes LangChain4j's {@link TimeoutException}, a
     * {@code RetriableException} that applications can catch regardless of the HTTP client.</li>
     * </ul>
     */
    private static Throwable toLangChain4jException(Throwable throwable) {
        if (throwable instanceof WebApplicationException wae && wae.getResponse() != null) {
            return toHttpException(wae.getResponse());
        }
        if (isTimeout(throwable)) {
            return new TimeoutException(throwable);
        }
        return throwable;
    }

    private static boolean isTimeout(Throwable throwable) {
        for (Throwable t = throwable; t != null; t = (t.getCause() == t) ? null : t.getCause()) {
            if (t instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
        Invocation.Builder invocationBuilder = invocationBuilder(request);

        String method = request.method().name();
        Entity<?> entity = (request.body() != null) ? Entity.json(request.body()) : null;

        MultiInvoker multiInvoker = invocationBuilder.rx(MultiInvoker.class);

        // wrapping as RestMultiResponse gives access to the status and headers as soon as they arrive,
        // which is what ServerSentEventListener.onOpen expects.
        // Subscribing to response() before the stream itself guarantees onOpen is delivered before the first event.
        // A non-2xx response fails the stream instead, which onFailure below turns into onError,
        // so a failed response() is deliberately ignored here.
        RestMultiResponse<SseEvent<String>> stream = (RestMultiResponse<SseEvent<String>>) multiInvoker.method(method,
                entity, SSE_EVENT_TYPE, true);
        stream.response().subscribe().withSubscriber(new UniSubscriber<BasicRestResponse>() {
            @Override
            public void onSubscribe(UniSubscription subscription) {
            }

            @Override
            public void onItem(BasicRestResponse response) {
                listener.onOpen(toSuccessfulHttpResponse(response));
            }

            @Override
            public void onFailure(Throwable failure) {
            }
        });

        stream
                .subscribe().withSubscriber(new MultiSubscriber<SseEvent<String>>() {

                    private volatile Flow.Subscription subscription;

                    private final ServerSentEventParsingHandle parsingHandle = new ServerSentEventParsingHandle() {
                        private volatile boolean cancelled = false;

                        @Override
                        public void cancel() {
                            cancelled = true;
                            if (subscription != null) {
                                subscription.cancel();
                            }
                        }

                        @Override
                        public boolean isCancelled() {
                            return cancelled;
                        }
                    };

                    private final ServerSentEventContext context = new ServerSentEventContext(parsingHandle);

                    @Override
                    public void onSubscribe(Flow.Subscription subscription) {
                        this.subscription = subscription;
                        subscription.request(Long.MAX_VALUE);
                    }

                    @Override
                    public void onItem(SseEvent<String> event) {
                        if (!parsingHandle.isCancelled()) {
                            listener.onEvent(new ServerSentEvent(event.name(), (String) event.data()), context);
                        }
                    }

                    @Override
                    public void onFailure(Throwable throwable) {
                        // onError and onClose are alternatives, as in every LangChain4j HttpClient: listeners such as
                        // the OpenAI streaming executor treat onClose as a successful end of the stream
                        listener.onError(toLangChain4jException(throwable));
                    }

                    @Override
                    public void onCompletion() {
                        listener.onClose();
                    }
                });
    }

    /**
     * Unlike {@link #execute(HttpRequest, ServerSentEventParser, ServerSentEventListener)}, which lets RESTEasy parse an
     * event stream, this passes the response body to the supplied parser as raw bytes, as they arrive and whatever the
     * content type. The caller can then decide from the {@link HttpResponseReceived} headers how to read the body, which
     * is needed when the server may answer with either a single JSON document or an event stream.
     */
    @Override
    public Flow.Publisher<HttpStreamingEvent> stream(HttpRequest request, ServerSentEventParser parser) {
        return Multi.createFrom().emitter(new Consumer<MultiEmitter<? super HttpStreamingEvent>>() {
            @Override
            public void accept(MultiEmitter<? super HttpStreamingEvent> emitter) {
                startStream(request, parser, emitter);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private void startStream(HttpRequest request, ServerSentEventParser parser,
            MultiEmitter<? super HttpStreamingEvent> emitter) {
        RawBodyResponseFilter.OriginalContentType originalContentType = new RawBodyResponseFilter.OriginalContentType();
        Invocation.Builder invocationBuilder = invocationBuilder(request)
                .property(RawBodyResponseFilter.PROPERTY, originalContentType)
                // WORKAROUND until https://github.com/quarkusio/quarkus/pull/59324 (Quarkus 4.1) is in the Quarkus
                // version used here; remove this header then.
                // MultiInvoker closes the connection when the body stream terminates, even when it completes normally,
                // and by then the connection may already be back in the pool and carry another request, which then
                // fails with "Connection was closed". Asking for the connection to be closed after the response keeps
                // it out of the pool. requestSentWhileAStreamCompletesIsNotFailed in JaxRsHttpClientStreamTest covers
                // the race, with or without this header.
                .header("Connection", "close");
        String method = request.method().name();
        Entity<?> entity = (request.body() != null) ? Entity.json(request.body()) : null;

        RestMultiResponse<byte[]> stream = (RestMultiResponse<byte[]>) invocationBuilder.rx(MultiInvoker.class)
                .method(method, entity, BYTES_TYPE, true);
        // as in execute(..., listener) above, subscribing to response() first delivers the headers before the body;
        // a non-2xx response fails the body stream instead, which is handled below
        stream.response().subscribe().withSubscriber(new UniSubscriber<BasicRestResponse>() {
            @Override
            public void onSubscribe(UniSubscription subscription) {
            }

            @Override
            public void onItem(BasicRestResponse response) {
                emitter.emit(new HttpResponseReceived(toSuccessfulHttpResponse(response, originalContentType.value)));
            }

            @Override
            public void onFailure(Throwable failure) {
            }
        });

        ServerSentEventParser.Incremental incremental = parser.incremental();
        // Unbounded demand, as in execute(..., listener) above: the events of a chunk are buffered by the emitter.
        Cancellable body = stream.subscribe().with(
                new Consumer<byte[]>() {
                    @Override
                    public void accept(byte[] chunk) {
                        for (ServerSentEvent event : incremental.feed(ByteBuffer.wrap(chunk))) {
                            emitter.emit(event);
                        }
                    }
                },
                new Consumer<Throwable>() {
                    @Override
                    public void accept(Throwable failure) {
                        if (failure instanceof WebApplicationException wae && wae.getResponse() != null) {
                            Response response = wae.getResponse();
                            emitter.emit(new HttpErrorResponseReceived(response.getStatus(), response.getStringHeaders()));
                        }
                        // Nothing follows a cancellation, and a subscriber that only needs the status code cancels when
                        // it receives the event above: Mutiny would drop the failure and log it as an error.
                        if (!emitter.isCancelled()) {
                            emitter.fail(toLangChain4jException(failure));
                        }
                    }
                },
                new Runnable() {
                    @Override
                    public void run() {
                        for (ServerSentEvent event : incremental.flush()) {
                            emitter.emit(event);
                        }
                        emitter.complete();
                    }
                });
        // Only on a cancellation from downstream: MultiInvoker cancels by closing the connection, which may already
        // carry the next request once the response has completed.
        emitter.onCancellation(new Runnable() {
            @Override
            public void run() {
                body.cancel();
            }
        });
    }
}
