package io.quarkiverse.langchain4j.chatscopes.deployment;

import io.quarkus.builder.item.MultiBuildItem;

/**
 * A class declaring event transformers, either annotated with
 * {@link io.quarkiverse.langchain4j.chatscopes.EventTransformer} or with methods annotated with it.
 */
public final class EventTransformerBuildItem extends MultiBuildItem {
    private final String className;

    public EventTransformerBuildItem(String className) {
        this.className = className;
    }

    public String getClassName() {
        return className;
    }
}
