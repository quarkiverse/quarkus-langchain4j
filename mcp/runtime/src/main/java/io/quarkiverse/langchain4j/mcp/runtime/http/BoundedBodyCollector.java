package io.quarkiverse.langchain4j.mcp.runtime.http;

import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpClientResponse;

/**
 * Collects the body of a response that is not an event stream, like {@link HttpClientResponse#bodyHandler} does,
 * but only up to {@code maxBodySize} bytes: when the body grows beyond that, {@link #onBodyTooLarge()} is called
 * once and the rest of the body is ignored. This keeps a server from making the client buffer an endless or huge
 * response until it runs out of memory.
 */
abstract class BoundedBodyCollector {

    private final int maxBodySize;
    private Buffer body = Buffer.buffer();
    private boolean stopped;

    BoundedBodyCollector(int maxBodySize) {
        this.maxBodySize = maxBodySize;
    }

    /**
     * Called with the complete body when it is within the limit.
     */
    protected abstract void onBody(String body);

    /**
     * Called once, when the body exceeds the maximum size. {@link #onBody(String)} is not called in that case.
     */
    protected abstract void onBodyTooLarge();

    /**
     * Starts collecting the body of the given response.
     */
    void collect(HttpClientResponse response) {
        response.handler(new Handler<Buffer>() {
            @Override
            public void handle(Buffer chunk) {
                if (stopped) {
                    return;
                }
                if ((long) body.length() + chunk.length() > maxBodySize) {
                    stopped = true;
                    body = null;
                    onBodyTooLarge();
                    return;
                }
                body.appendBuffer(chunk);
            }
        });
        response.endHandler(new Handler<Void>() {
            @Override
            public void handle(Void ignored) {
                if (stopped) {
                    return;
                }
                stopped = true;
                String complete = body.toString();
                body = null;
                onBody(complete);
            }
        });
    }
}
