package io.quarkiverse.langchain4j.weaviate.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import jakarta.inject.Inject;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.weaviate.WeaviateEmbeddingStore;
import io.quarkiverse.langchain4j.EmbeddingStoreName;
import io.quarkus.test.QuarkusExtensionTest;
import io.weaviate.client.WeaviateClient;

/**
 * Checks that the beans of each store use the configuration of that store.
 */
public class WeaviateStoreConfigurationTest {

    private static final String REPLY = """
            {"version": "1.25.5", "data": {"Get": {"DefaultClass": [], "ProductClass": []}}}
            """;

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(RecordingServer.class))
            .overrideConfigKey("quarkus.langchain4j.weaviate.devservices.enabled", "false")
            .overrideConfigKey("quarkus.langchain4j.weaviate.products.object-class", "ProductClass")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.object-class", "DefaultClass")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.port", freePort())
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.products.port", freePort());

    @ConfigProperty(name = "quarkus.langchain4j.weaviate.port")
    int defaultPort;

    @ConfigProperty(name = "quarkus.langchain4j.weaviate.products.port")
    int productsPort;

    @Inject
    WeaviateEmbeddingStore defaultStore;

    @Inject
    WeaviateClient defaultClient;

    @Inject
    @EmbeddingStoreName("products")
    WeaviateEmbeddingStore productsStore;

    @Inject
    @EmbeddingStoreName("products")
    WeaviateClient productsClient;

    RecordingServer defaultServer;
    RecordingServer productsServer;

    @BeforeEach
    void startServers() throws IOException {
        defaultServer = new RecordingServer(defaultPort);
        productsServer = new RecordingServer(productsPort);
    }

    @AfterEach
    void stopServers() {
        defaultServer.stop();
        productsServer.stop();
    }

    @Test
    void defaultStoreUsesTheDefaultConfiguration() {
        defaultStore.search(searchRequest());

        assertThat(String.join("\n", defaultServer.requests)).contains("DefaultClass");
        assertThat(productsServer.requests).isEmpty();
    }

    @Test
    void namedStoreUsesItsOwnConfiguration() {
        productsStore.search(searchRequest());

        assertThat(String.join("\n", productsServer.requests)).contains("ProductClass");
        assertThat(defaultServer.requests).isEmpty();
    }

    @Test
    void clientsUseTheConfigurationOfTheirStore() {
        defaultClient.schema().getter().run();
        assertThat(defaultServer.requests).isNotEmpty();
        assertThat(productsServer.requests).isEmpty();

        defaultServer.requests.clear();
        productsClient.schema().getter().run();
        assertThat(productsServer.requests).isNotEmpty();
        assertThat(defaultServer.requests).isEmpty();
    }

    private static EmbeddingSearchRequest searchRequest() {
        return EmbeddingSearchRequest.builder()
                .queryEmbedding(Embedding.from(new float[] { 0.1f, 0.2f }))
                .maxResults(1)
                .build();
    }

    private static String freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return String.valueOf(socket.getLocalPort());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static class RecordingServer implements HttpHandler {

        final List<String> requests = new CopyOnWriteArrayList<>();
        private final HttpServer server;

        RecordingServer(int port) throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
            server.createContext("/", this);
            server.start();
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(exchange.getRequestURI() + " " + body);
            byte[] reply = REPLY.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply);
            }
        }

        void stop() {
            server.stop(0);
        }
    }
}
