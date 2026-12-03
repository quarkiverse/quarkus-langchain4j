package io.quarkiverse.langchain4j.test.guardrails;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import dev.langchain4j.service.TokenStream;

public abstract class TokenStreamExecutor {
    protected String execute(Supplier<TokenStream> aiServiceInvocation) throws InterruptedException {
        var latch = new CountDownLatch(1);
        var values = new ArrayList<String>();
        var error = new AtomicReference<Throwable>();

        aiServiceInvocation
                .get()
                .onError(t -> {
                    error.set(t);
                    latch.countDown();
                })
                .onPartialResponse(values::add)
                .onCompleteResponse(response -> {
                    values.add(response.aiMessage().text());
                    latch.countDown();
                })
                .start();

        if (!latch.await(10, TimeUnit.SECONDS)) {
            throw new AssertionError("The TokenStream neither completed nor failed within 10 seconds");
        }

        Throwable t = error.get();
        if (t instanceof RuntimeException e) {
            throw e;
        }
        if (t != null) {
            throw new RuntimeException(t);
        }
        return String.join(" ", values).strip();
    }
}
