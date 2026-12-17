package io.quarkiverse.langchain4j.testing.evaluation;

import jakarta.enterprise.context.RequestScoped;

@RequestScoped
public class RequestScopedCounter {

    private int calls;

    public int increment() {
        return ++calls;
    }
}
