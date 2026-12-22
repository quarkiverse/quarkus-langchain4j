package io.quarkiverse.langchain4j.weaviate.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import io.quarkiverse.langchain4j.EmbeddingStoreName;
import io.quarkus.test.QuarkusExtensionTest;
import io.weaviate.client.WeaviateClient;

/**
 * The WeaviateClient bean must authenticate with the configured API key, for the default store and for named stores.
 * Without a configured key it must stay unauthenticated.
 */
public class WeaviateClientApiKeyTest {

    static final String PORT_PROPERTY = WeaviateClientApiKeyTest.class.getName() + ".port";
    static final String AUTHORIZATION_PROPERTY = WeaviateClientApiKeyTest.class.getName() + ".authorization";

    /**
     * This class is loaded twice, by JUnit and by the Quarkus class loader the test runs in, so the server is
     * only started by the first one.
     */
    static HttpServer server;

    static {
        if (System.getProperty(PORT_PROPERTY) == null) {
            server = startServer();
            System.setProperty(PORT_PROPERTY, Integer.toString(server.getAddress().getPort()));
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest test = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class);
                }
            })
            .overrideConfigKey("quarkus.langchain4j.weaviate.devservices.enabled", "false")
            .overrideConfigKey("quarkus.langchain4j.weaviate.products.object-class", "ProductClass")
            .overrideConfigKey("quarkus.langchain4j.weaviate.anonymous.object-class", "AnonymousClass")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.scheme", "http")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.host", "127.0.0.1")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.port", System.getProperty(PORT_PROPERTY))
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.api-key", "default-key")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.products.scheme", "http")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.products.host", "127.0.0.1")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.products.port", System.getProperty(PORT_PROPERTY))
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.products.api-key", "products-key")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.anonymous.scheme", "http")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.anonymous.host", "127.0.0.1")
            .overrideRuntimeConfigKey("quarkus.langchain4j.weaviate.anonymous.port", System.getProperty(PORT_PROPERTY));

    @Inject
    WeaviateClient defaultClient;

    @Inject
    @EmbeddingStoreName("products")
    WeaviateClient productsClient;

    @Inject
    @EmbeddingStoreName("anonymous")
    WeaviateClient anonymousClient;

    @BeforeEach
    void clearAuthorization() {
        System.clearProperty(AUTHORIZATION_PROPERTY);
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
            System.clearProperty(PORT_PROPERTY);
            System.clearProperty(AUTHORIZATION_PROPERTY);
        }
    }

    @Test
    void defaultClientSendsConfiguredApiKey() {
        assertThat(defaultClient.misc().readyChecker().run().getResult()).isTrue();
        assertThat(System.getProperty(AUTHORIZATION_PROPERTY)).isEqualTo("Bearer default-key");
    }

    @Test
    void namedStoreClientSendsItsOwnApiKey() {
        assertThat(productsClient.misc().readyChecker().run().getResult()).isTrue();
        assertThat(System.getProperty(AUTHORIZATION_PROPERTY)).isEqualTo("Bearer products-key");
    }

    @Test
    void clientWithoutApiKeySendsNoAuthorizationHeader() {
        assertThat(anonymousClient.misc().readyChecker().run().getResult()).isTrue();
        assertThat(System.getProperty(AUTHORIZATION_PROPERTY)).isEqualTo("null");
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", new HttpHandler() {
                @Override
                public void handle(HttpExchange exchange) throws IOException {
                    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                    System.setProperty(AUTHORIZATION_PROPERTY, String.valueOf(authorization));
                    if (exchange.getRequestURI().getPath().endsWith("/meta")) {
                        byte[] body = "{\"version\":\"1.30.0\"}".getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().add("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, body.length);
                        try (OutputStream output = exchange.getResponseBody()) {
                            output.write(body);
                        }
                    } else {
                        exchange.sendResponseHeaders(200, -1);
                        exchange.close();
                    }
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start the Weaviate test server", e);
        }
    }
}
