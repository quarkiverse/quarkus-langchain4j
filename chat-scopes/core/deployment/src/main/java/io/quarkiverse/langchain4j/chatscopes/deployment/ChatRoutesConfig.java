package io.quarkiverse.langchain4j.chatscopes.deployment;

import static io.quarkus.runtime.annotations.ConfigPhase.BUILD_TIME;

import java.util.List;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * Chat routes.
 */
@ConfigRoot(phase = BUILD_TIME)
@ConfigMapping(prefix = "quarkus.chatroutes")
public interface ChatRoutesConfig {

    /**
     * The event transformer groups applied to the events of every chat route, as declared by
     * {@link EventTransformer#value()}. When more than one group transforms the same event, the group listed first
     * wins. A group that declares no transformer is ignored.
     */
    @WithDefault(EventTransformer.GLOBAL)
    List<String> eventTransformerGroups();
}
