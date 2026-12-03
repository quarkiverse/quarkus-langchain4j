package io.quarkiverse.langchain4j.ollama.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.inject.Inject;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.UnsupportedFeatureException;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import io.quarkiverse.langchain4j.mockapi.ChatReply;
import io.quarkiverse.langchain4j.mockapi.MockModelServer;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * The Ollama API takes images as base64 data only. An image given by URL must be rejected, not fetched by the
 * application: downloading an {@code http(s)} URL or reading a {@code file:} URL on the caller's behalf turns a URL
 * that reaches the model (from a user, a retrieved document, a persisted chat memory) into a request made from
 * inside the application, or into the content of a local file. langchain4j's own Ollama models stopped doing
 * either in 1.24.1 (langchain4j #6149) and fail with an {@link UnsupportedFeatureException} instead.
 */
public class OllamaStreamingImageUrlTest {

    private static final byte[] IMAGE_BYTES = "not really a png".getBytes(StandardCharsets.UTF_8);
    private static final String IMAGE_BASE64 = Base64.getEncoder().encodeToString(IMAGE_BYTES);

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class))
            .overrideConfigKey("quarkus.langchain4j.mock-api.enabled", "true")
            .overrideConfigKey("quarkus.langchain4j.devservices.enabled", "false")
            .overrideConfigKey("quarkus.langchain4j.ollama.chat-model.model-id", "llama3.2");

    private static HttpServer imageServer;
    private static final AtomicInteger imageServerHits = new AtomicInteger();
    // not @TempDir: the test instance is not created through JUnit's parameter resolution under this harness
    private static Path imageFile;

    @Inject
    StreamingChatModel streamingChatModel;

    @Inject
    MockModelServer mock;

    @BeforeAll
    static void startImageServer() throws IOException {
        imageServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        imageServer.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                imageServerHits.incrementAndGet();
                exchange.getResponseHeaders().add("Content-Type", "image/png");
                exchange.sendResponseHeaders(200, IMAGE_BYTES.length);
                try (OutputStream body = exchange.getResponseBody()) {
                    body.write(IMAGE_BYTES);
                }
            }
        });
        imageServer.start();
        imageFile = Files.createTempFile("ollama-image-url-test", ".png");
        Files.write(imageFile, IMAGE_BYTES);
    }

    @AfterAll
    static void stopImageServer() throws IOException {
        imageServer.stop(0);
        Files.deleteIfExists(imageFile);
    }

    @BeforeEach
    void setUp() {
        mock.reset();
        imageServerHits.set(0);
    }

    @Test
    void imageGivenByHttpUrlIsRejectedAndNotDownloaded() throws Exception {
        String url = "http://127.0.0.1:" + imageServer.getAddress().getPort() + "/cat.png";

        Throwable error = streamExpectingError(ImageContent.from(url));

        assertThat(error)
                .isInstanceOf(UnsupportedFeatureException.class)
                .hasMessageContaining("Ollama does not support images given by URL");
        assertThat(imageServerHits).hasValue(0);
        assertThat(mock.requests()).isEmpty();
    }

    @Test
    void imageGivenByFileUrlIsRejectedAndNotRead() throws Exception {
        Throwable error = streamExpectingError(ImageContent.from(imageFile.toUri()));

        assertThat(error)
                .isInstanceOf(UnsupportedFeatureException.class)
                .hasMessageContaining("Ollama does not support images given by URL");
        assertThat(mock.requests()).isEmpty();
    }

    @Test
    void imageWithNeitherDataNorUrlIsRejected() throws Exception {
        Throwable error = streamExpectingError(ImageContent.from(Image.builder().build()));

        assertThat(error)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("neither base64 data nor a URL");
        assertThat(mock.requests()).isEmpty();
    }

    @Test
    void imageCreatedFromAFileIsSentAsBase64Data() throws Exception {
        mock.chat().reply(ChatReply.text("A cat").usage(1, 1));

        ChatResponse response = stream(ImageContent.from(imageFile, "image/png")).get(30, TimeUnit.SECONDS);

        assertThat(response.aiMessage().text()).isEqualTo("A cat");
        assertThat(mock.chat().singleRequest().body()).contains(IMAGE_BASE64);
    }

    private Throwable streamExpectingError(ImageContent image) throws Exception {
        CompletableFuture<ChatResponse> response = stream(image);
        try {
            response.get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            return e.getCause();
        }
        throw new AssertionError("Expected the streaming request to fail, but it completed with "
                + response.get() + " after " + mock.requests().size() + " request(s) to the server and "
                + imageServerHits.get() + " download(s) of the image; the image was "
                + (mock.requests().isEmpty() || !mock.requests().get(0).body().contains(IMAGE_BASE64) ? "not " : "")
                + "sent as base64 data");
    }

    private CompletableFuture<ChatResponse> stream(ImageContent image) {
        CompletableFuture<ChatResponse> response = new CompletableFuture<>();
        ChatRequest request = ChatRequest.builder()
                .messages(UserMessage.from(TextContent.from("What is in this picture?"), image))
                .build();
        streamingChatModel.chat(request, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                response.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                response.completeExceptionally(error);
            }
        });
        return response;
    }
}
