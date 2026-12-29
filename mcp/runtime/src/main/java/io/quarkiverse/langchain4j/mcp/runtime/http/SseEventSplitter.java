package io.quarkiverse.langchain4j.mcp.runtime.http;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import io.vertx.core.Handler;
import io.vertx.core.buffer.Buffer;

/**
 * Splits the body of a {@code text/event-stream} response into events, which are separated by an empty line, and
 * passes each of them on as raw text without the separator.
 * <p>
 * An event is buffered until its end arrives, so the size of a single event is limited: when an event grows beyond
 * {@code maxEventSize} bytes, {@link #onEventTooLarge()} is called once and the rest of the stream is ignored. This
 * keeps a server from making the client buffer an endless or huge event until it runs out of memory.
 * <p>
 * The events are decoded only when they are complete, so a multi-byte character that is split across two chunks
 * stays intact.
 */
abstract class SseEventSplitter implements Handler<Buffer> {

    // "\r\n" and the "\r" of the empty line that follows
    private static final int LINE_TERMINATOR_ALLOWANCE = 3;

    private final int maxEventSize;
    private ByteArrayOutputStream pending = new ByteArrayOutputStream();
    // the number of line feeds at the end of the pending bytes, not counting carriage returns between them
    private int trailingLineFeeds;
    private boolean stopped;

    SseEventSplitter(int maxEventSize) {
        this.maxEventSize = maxEventSize;
    }

    /**
     * Called for each complete event that is not empty.
     */
    protected abstract void onEvent(String event);

    /**
     * Called once, when an event exceeds the maximum size. No more events are passed on after that.
     */
    protected abstract void onEventTooLarge();

    @Override
    public void handle(Buffer chunk) {
        if (stopped) {
            return;
        }
        int length = chunk.length();
        for (int i = 0; i < length; i++) {
            byte next = chunk.getByte(i);
            if (next == '\n') {
                trailingLineFeeds++;
                if (trailingLineFeeds == 2) {
                    // an empty line: the end of the event
                    String event = withoutTrailingLineTerminators(pending.toString(StandardCharsets.UTF_8));
                    pending.reset();
                    trailingLineFeeds = 0;
                    if (!event.isEmpty()) {
                        onEvent(event);
                        if (stopped) {
                            return;
                        }
                    }
                    continue;
                }
            } else if (next != '\r') {
                trailingLineFeeds = 0;
            }
            // the line terminator that ends the last line of an event is not part of the event, so it gets some room
            boolean lineTerminator = next == '\n' || next == '\r';
            if (pending.size() >= (lineTerminator ? (long) maxEventSize + LINE_TERMINATOR_ALLOWANCE : maxEventSize)) {
                stop();
                onEventTooLarge();
                return;
            }
            pending.write(next);
        }
    }

    // only the line terminators go: a trailing space can be the whole value of the last field, as in "data: "
    private static String withoutTrailingLineTerminators(String event) {
        int end = event.length();
        while (end > 0 && (event.charAt(end - 1) == '\n' || event.charAt(end - 1) == '\r')) {
            end--;
        }
        return event.substring(0, end);
    }

    /**
     * Drops what is buffered and ignores the rest of the stream.
     */
    void stop() {
        stopped = true;
        pending = new ByteArrayOutputStream(0);
    }
}
