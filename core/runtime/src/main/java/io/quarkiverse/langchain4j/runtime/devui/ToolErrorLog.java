package io.quarkiverse.langchain4j.runtime.devui;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.SubmissionPublisher;

import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;

import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.observability.api.event.ToolExecutedEvent;
import dev.langchain4j.observability.api.listener.AiServiceListener;
import io.quarkus.logging.Log;
import io.smallrye.mutiny.Multi;

/**
 * Dev UI footer log of the tool executions that failed.
 * <p>
 * It is registered as an {@link AiServiceListener} of {@link ToolExecutedEvent} on every AI service built by the
 * Quarkus factory, so it sees the tools of declarative, programmatic and agentic AI services alike. It keeps the last
 * {@value #MAX_ENTRIES} failures and replays them to every new subscriber, so the failures that happened while the Dev
 * UI was closed are still visible when it is opened. The listener never throws, a problem in this log must not break
 * the AI service call that triggered it.
 */
@Singleton
public class ToolErrorLog extends SubmissionPublisher<String> implements AiServiceListener<ToolExecutedEvent> {

    static final int MAX_ENTRIES = 100;
    static final String NO_AI_SERVICE = "no AI service";

    private final Deque<String> entries = new ArrayDeque<>();

    @Override
    public Class<ToolExecutedEvent> getEventClass() {
        return ToolExecutedEvent.class;
    }

    @Override
    public void onEvent(ToolExecutedEvent event) {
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
        return Instant.now() + " ERROR [" + origin(event.invocationContext()) + "] Tool '" + event.request().name()
                + "' failed, arguments: " + event.request().arguments() + ", result: " + result;
    }

    private static String origin(InvocationContext invocationContext) {
        if (invocationContext == null || invocationContext.interfaceName() == null) {
            return NO_AI_SERVICE;
        }
        return invocationContext.interfaceName() + "#" + invocationContext.methodName();
    }
}
