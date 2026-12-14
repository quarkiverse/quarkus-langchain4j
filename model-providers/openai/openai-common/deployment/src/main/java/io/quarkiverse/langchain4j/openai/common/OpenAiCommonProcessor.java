package io.quarkiverse.langchain4j.openai.common;

import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.RuntimeInitializedClassBuildItem;
import io.quarkus.resteasy.reactive.spi.MessageBodyReaderOverrideBuildItem;
import io.quarkus.resteasy.reactive.spi.MessageBodyWriterOverrideBuildItem;
import io.smallrye.config.Priorities;

public class OpenAiCommonProcessor {

    @BuildStep
    void nativeImageSupport(BuildProducer<ReflectiveClassBuildItem> reflectiveClassProducer,
            BuildProducer<RuntimeInitializedClassBuildItem> runtimeInitializedProducer) {
        // Workaround for https://github.com/langchain4j/langchain4j/pull/5409
        // ImageUsage and its inner classes are missing from langchain4j-open-ai's reflect-config.json
        reflectiveClassProducer.produce(ReflectiveClassBuildItem.builder(
                "dev.langchain4j.model.openai.internal.image.ImageUsage",
                "dev.langchain4j.model.openai.internal.image.ImageUsage$Builder",
                "dev.langchain4j.model.openai.internal.image.ImageUsage$TokensDetails",
                "dev.langchain4j.model.openai.internal.image.ImageUsage$TokensDetails$TokensDetailsBuilder")
                .methods().fields().constructors().build());

        runtimeInitializedProducer.produce(new RuntimeInitializedClassBuildItem(
                OpenAiRestApi.ObjectMapperHolder.class.getName()));
    }

    /**
     * When both {@code rest-client-jackson} and {@code rest-client-jsonb} are present on the classpath we need to make sure
     * that Jackson is used.
     * This is not a proper solution as it affects all clients, but it's better than the having the reader/writers be selected
     * at random.
     */
    @BuildStep
    public void deprioritizeJsonb(Capabilities capabilities,
            BuildProducer<MessageBodyReaderOverrideBuildItem> readerOverrideProducer,
            BuildProducer<MessageBodyWriterOverrideBuildItem> writerOverrideProducer) {
        if (capabilities.isPresent(Capability.REST_CLIENT_REACTIVE_JSONB)) {
            readerOverrideProducer.produce(
                    new MessageBodyReaderOverrideBuildItem("org.jboss.resteasy.reactive.server.jsonb.JsonbMessageBodyReader",
                            Priorities.APPLICATION + 1, true));
            writerOverrideProducer.produce(new MessageBodyWriterOverrideBuildItem(
                    "org.jboss.resteasy.reactive.server.jsonb.JsonbMessageBodyWriter", Priorities.APPLICATION + 1, true));
        }
    }
}
