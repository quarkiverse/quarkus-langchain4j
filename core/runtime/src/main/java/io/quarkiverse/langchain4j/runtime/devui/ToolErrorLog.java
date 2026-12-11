package io.quarkiverse.langchain4j.runtime.devui;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;

import jakarta.annotation.PreDestroy;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;

import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import io.quarkus.logging.Log;
import io.smallrye.mutiny.Multi;

/**
 * Dev UI footer log of the tool executions that failed.
 * <p>
 * It observes {@link ToolExecutedEvent}, keeps the last {@value #MAX_ENTRIES} failures and replays them to every new
 * subscriber, so the failures that happened while the Dev UI was closed are still visible when it is opened.
 * The observer never throws, a problem in this log must not break the AI service call that triggered it.
 */
@Singleton
public class ToolErrorLog extends SubmissionPublisher<String> {

    static final int MAX_ENTRIES = 100;

    private final Deque<String> entries = new ArrayDeque<>();

    void onToolExecuted(@Observes ToolExecutedEvent event) {
        try {
            if (!failed(event)) {
                return;
            }
            record(format(event));
        } catch (RuntimeException e) {
            Log.debug("Could not record the tool execution in the Dev UI", e);
        }
    }

    @Override
    public void subscribe(Flow.Subscriber<? super String> subscriber) {
        List<String> replay;
        synchronized (entries) {
            replay = new ArrayList<>(entries);
        }
        Multi<String> live = Multi.createFrom().publisher(new Flow.Publisher<String>() {
            @Override
            public void subscribe(Flow.Subscriber<? super String> liveSubscriber) {
                ToolErrorLog.super.subscribe(liveSubscriber);
            }
        });
        Multi.createBy().concatenating().streams(Multi.createFrom().iterable(replay), live).subscribe(subscriber);
    }

    @PreDestroy
    void shutdown() {
        close();
    }

    private void record(String entry) {
        synchronized (entries) {
            if (entries.size() == MAX_ENTRIES) {
                entries.removeFirst();
            }
            entries.addLast(entry);
        }
        offer(entry, null);
    }

    private static boolean failed(ToolExecutedEvent event) {
        try {
            return event.isError();
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    private static String format(ToolExecutedEvent event) {
        String result = event.resultText() == null ? "" : event.resultText();
        return Instant.now() + " ERROR [" + event.invocationContext().interfaceName() + "#"
                + event.invocationContext().methodName() + "] Tool '" + event.request().name()
                + "' failed, arguments: " + event.request().arguments() + ", result: " + result;
    }
}
