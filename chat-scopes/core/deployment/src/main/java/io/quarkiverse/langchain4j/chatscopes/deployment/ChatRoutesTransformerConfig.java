package io.quarkiverse.langchain4j.chatscopes.deployment;

import static io.quarkus.runtime.annotations.ConfigPhase.BUILD_TIME;

import java.util.List;
import java.util.Map;

import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkus.runtime.annotations.ConfigDocMapKey;
import io.quarkus.runtime.annotations.ConfigDocSection;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import io.smallrye.config.WithDefaults;
import io.smallrye.config.WithParentName;

/**
 * Chat routes.
 */
@ConfigRoot(phase = BUILD_TIME)
@ConfigMapping(prefix = "quarkus.chatroutes.transformers")
public interface ChatRoutesTransformerConfig {

    /**
     * The event transformer groups applied to the events of every chat route, as declared by
     * {@link EventTransformer#value()}. When more than one group transforms the same event, the group listed first
     * wins. A group that declares no transformer is ignored.
     */
    @WithParentName
    @WithDefault(EventTransformer.GLOBAL)
    List<String> transformers();

    /**
     * The event transformer groups applied to the events of the chat routes served by a connector, by connector name,
     * such as {@code websocket} or {@code ssh}. They are applied in addition to the groups of
     * {@code quarkus.chatroutes.transformers}, and take precedence over them. When more than one group transforms the
     * same event, the group listed first wins.
     */
    @ConfigDocSection
    @ConfigDocMapKey("connector")
    @WithParentName
    @WithDefaults
    Map<String, List<String>> connectorTransformers();
}
