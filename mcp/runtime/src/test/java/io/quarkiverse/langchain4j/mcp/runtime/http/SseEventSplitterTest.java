package io.quarkiverse.langchain4j.mcp.runtime.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.vertx.core.buffer.Buffer;

class SseEventSplitterTest {

    private static final class RecordingSplitter extends SseEventSplitter {

        final List<String> events = new ArrayList<>();
        int tooLarge;

        RecordingSplitter(int maxEventSize) {
            super(maxEventSize);
        }

        @Override
        protected void onEvent(String event) {
            events.add(event);
        }

        @Override
        protected void onEventTooLarge() {
            tooLarge++;
        }
    }

    @Test
    void splitsEventsSeparatedByLineFeeds() {
        RecordingSplitter splitter = new RecordingSplitter(100);

        splitter.handle(Buffer.buffer("event: message\ndata: {\"a\":1}\n\nevent: message\ndata: {\"b\":2}\n\n"));

        assertThat(splitter.events).containsExactly("event: message\ndata: {\"a\":1}", "event: message\ndata: {\"b\":2}");
        assertThat(splitter.tooLarge).isZero();
    }

    @Test
    void splitsEventsSeparatedByCarriageReturnsAndLineFeeds() {
        RecordingSplitter splitter = new RecordingSplitter(100);

        splitter.handle(Buffer.buffer("event: message\r\ndata: one\r\n\r\ndata: two\r\n\r\n"));

        assertThat(splitter.events).containsExactly("event: message\r\ndata: one", "data: two");
    }

    @Test
    void reassemblesAnEventDeliveredByteByByte() {
        RecordingSplitter splitter = new RecordingSplitter(100);
        // the multi-byte characters are split across chunks
        byte[] bytes = "data: žluťoučký kůň 🐎\r\n\r\ndata: two\n\n".getBytes(StandardCharsets.UTF_8);

        for (byte b : bytes) {
            splitter.handle(Buffer.buffer(new byte[] { b }));
        }

        assertThat(splitter.events).containsExactly("data: žluťoučký kůň 🐎", "data: two");
    }

    @Test
    void keepsTheSpaceOfAnEmptyLastField() {
        RecordingSplitter splitter = new RecordingSplitter(100);

        splitter.handle(Buffer.buffer("event: message\ndata: \n\nevent: message\r\ndata: \r\n\r\ndata: after\n\n"));

        assertThat(splitter.events).containsExactly("event: message\ndata: ", "event: message\r\ndata: ", "data: after");
    }

    @Test
    void doesNotPassOnAnIncompleteOrEmptyEvent() {
        RecordingSplitter splitter = new RecordingSplitter(100);

        splitter.handle(Buffer.buffer("\n\n\n\ndata: incomplete\n"));

        assertThat(splitter.events).isEmpty();
        assertThat(splitter.tooLarge).isZero();
    }

    @Test
    void acceptsAnEventOfExactlyTheMaximumSize() {
        String event = "data: " + "x".repeat(94);
        RecordingSplitter splitter = new RecordingSplitter(100);

        splitter.handle(Buffer.buffer(event + "\n\n" + event + "\r\n\r\n"));

        assertThat(splitter.events).containsExactly(event, event);
        assertThat(splitter.tooLarge).isZero();
    }

    @Test
    void rejectsAnEventLargerThanTheMaximumSize() {
        RecordingSplitter splitter = new RecordingSplitter(100);

        splitter.handle(Buffer.buffer("data: small\n\ndata: " + "x".repeat(95) + "\n\ndata: after\n\n"));

        assertThat(splitter.events).containsExactly("data: small");
        assertThat(splitter.tooLarge).isEqualTo(1);
    }

    @Test
    void rejectsAnEventThatNeverEndsAndIgnoresTheRestOfTheStream() {
        RecordingSplitter splitter = new RecordingSplitter(1000);
        byte[] chunk = new byte[300];
        Arrays.fill(chunk, (byte) 'x');

        for (int i = 0; i < 100; i++) {
            splitter.handle(Buffer.buffer(chunk));
        }
        splitter.handle(Buffer.buffer("\n\ndata: after\n\n"));

        assertThat(splitter.events).isEmpty();
        assertThat(splitter.tooLarge).isEqualTo(1);
    }

    @Test
    void rejectsAnEventOfManyShortLines() {
        RecordingSplitter splitter = new RecordingSplitter(100);

        for (int i = 0; i < 100; i++) {
            splitter.handle(Buffer.buffer("data: x\n"));
        }

        assertThat(splitter.events).isEmpty();
        assertThat(splitter.tooLarge).isEqualTo(1);
    }
}
