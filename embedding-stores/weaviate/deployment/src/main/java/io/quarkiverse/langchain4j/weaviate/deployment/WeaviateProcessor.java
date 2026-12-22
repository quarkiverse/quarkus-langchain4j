package io.quarkiverse.langchain4j.weaviate.deployment;

import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.ClassType;
import org.jboss.jandex.DotName;
import org.jboss.jandex.ParameterizedType;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.weaviate.WeaviateEmbeddingStore;
import io.quarkiverse.langchain4j.EmbeddingStoreName;
import io.quarkiverse.langchain4j.deployment.EmbeddingStoreBuildItem;
import io.quarkiverse.langchain4j.runtime.NamedConfigUtil;
import io.quarkiverse.langchain4j.weaviate.runtime.WeaviateBeanCreators;
import io.quarkiverse.langchain4j.weaviate.runtime.WeaviateEmbeddingStoreConfig;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.weaviate.client.WeaviateClient;

class WeaviateProcessor {

    public static final DotName WEAVIATE_EMBEDDING_STORE = DotName.createSimple(WeaviateEmbeddingStore.class);
    public static final DotName WEAVIATE_CLIENT = DotName.createSimple(WeaviateClient.class);
    private static final ClassType WEAVIATE_CONFIG = ClassType.create(WeaviateEmbeddingStoreConfig.class);

    static final String FEATURE = "langchain4j-weaviate";

    @BuildStep
    FeatureBuildItem feature() {
        return new FeatureBuildItem(FEATURE);
    }

    @BuildStep
    public void createBeans(
            BuildProducer<SyntheticBeanBuildItem> beanProducer,
            BuildProducer<EmbeddingStoreBuildItem> embeddingStoreProducer,
            WeaviateEmbeddingStoreBuildTimeConfig buildTimeConfig) {

        if (buildTimeConfig.defaultConfig().defaultStoreEnabled()) {
            beanProducer.produce(SyntheticBeanBuildItem
                    .configure(WEAVIATE_EMBEDDING_STORE)
                    .types(ClassType.create(WeaviateEmbeddingStore.class),
                            ClassType.create(EmbeddingStore.class),
                            ParameterizedType.create(EmbeddingStore.class, ClassType.create(TextSegment.class)))
                    .defaultBean()
                    .setRuntimeInit()
                    .unremovable()
                    .scope(ApplicationScoped.class)
                    .addInjectionPoint(WEAVIATE_CONFIG)
                    .creator(WeaviateBeanCreators.WeaviateEmbeddingStoreCreator.class)
                    .param(WeaviateBeanCreators.STORE_NAME_PARAM, NamedConfigUtil.DEFAULT_NAME)
                    .done());

            beanProducer.produce(SyntheticBeanBuildItem
                    .configure(WEAVIATE_CLIENT)
                    .types(ClassType.create(WeaviateClient.class))
                    .defaultBean()
                    .setRuntimeInit()
                    .unremovable()
                    .scope(ApplicationScoped.class)
                    .addInjectionPoint(WEAVIATE_CONFIG)
                    .creator(WeaviateBeanCreators.WeaviateClientCreator.class)
                    .param(WeaviateBeanCreators.STORE_NAME_PARAM, NamedConfigUtil.DEFAULT_NAME)
                    .done());

            embeddingStoreProducer.produce(new EmbeddingStoreBuildItem());
        }

        Map<String, WeaviateNamedStoreBuildTimeConfig> namedStores = buildTimeConfig.namedConfig();
        for (Map.Entry<String, WeaviateNamedStoreBuildTimeConfig> entry : namedStores.entrySet()) {
            String storeName = entry.getKey();

            AnnotationInstance storeNameQualifier = AnnotationInstance.builder(EmbeddingStoreName.class)
                    .add("value", storeName)
                    .build();

            beanProducer.produce(SyntheticBeanBuildItem
                    .configure(WEAVIATE_EMBEDDING_STORE)
                    .types(ClassType.create(WeaviateEmbeddingStore.class),
                            ClassType.create(EmbeddingStore.class),
                            ParameterizedType.create(EmbeddingStore.class, ClassType.create(TextSegment.class)))
                    .setRuntimeInit()
                    .defaultBean()
                    .unremovable()
                    .scope(ApplicationScoped.class)
                    .addQualifier(storeNameQualifier)
                    .addInjectionPoint(WEAVIATE_CONFIG)
                    .creator(WeaviateBeanCreators.WeaviateEmbeddingStoreCreator.class)
                    .param(WeaviateBeanCreators.STORE_NAME_PARAM, storeName)
                    .done());

            beanProducer.produce(SyntheticBeanBuildItem
                    .configure(WEAVIATE_CLIENT)
                    .types(ClassType.create(WeaviateClient.class))
                    .setRuntimeInit()
                    .defaultBean()
                    .unremovable()
                    .scope(ApplicationScoped.class)
                    .addQualifier(storeNameQualifier)
                    .addInjectionPoint(WEAVIATE_CONFIG)
                    .creator(WeaviateBeanCreators.WeaviateClientCreator.class)
                    .param(WeaviateBeanCreators.STORE_NAME_PARAM, storeName)
                    .done());

            embeddingStoreProducer.produce(new EmbeddingStoreBuildItem());
        }
    }
}
