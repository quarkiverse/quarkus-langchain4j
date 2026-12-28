package io.quarkiverse.langchain4j.weaviate.runtime;

import dev.langchain4j.store.embedding.weaviate.WeaviateEmbeddingStore;
import io.quarkiverse.langchain4j.runtime.NamedConfigUtil;
import io.quarkus.arc.BeanCreator;
import io.quarkus.arc.SyntheticCreationalContext;
import io.weaviate.client.Config;
import io.weaviate.client.WeaviateClient;

/**
 * Creators of the Weaviate beans. Each bean gets its store name as a bean parameter and the
 * {@link WeaviateEmbeddingStoreConfig} as an injection point.
 */
public final class WeaviateBeanCreators {

    public static final String STORE_NAME_PARAM = "storeName";

    private WeaviateBeanCreators() {
    }

    private static WeaviateStoreRuntimeConfig storeConfig(SyntheticCreationalContext<?> context) {
        WeaviateEmbeddingStoreConfig config = context.getInjectedReference(WeaviateEmbeddingStoreConfig.class);
        String storeName = (String) context.getParams().get(STORE_NAME_PARAM);
        if (NamedConfigUtil.isDefault(storeName)) {
            return config.defaultConfig();
        }
        WeaviateStoreRuntimeConfig namedConfig = config.namedConfig().get(storeName);
        if (namedConfig != null) {
            return namedConfig;
        }
        return config.defaultConfig();
    }

    public static class WeaviateClientCreator implements BeanCreator<WeaviateClient> {
        @Override
        public WeaviateClient create(SyntheticCreationalContext<WeaviateClient> context) {
            WeaviateStoreRuntimeConfig storeConfig = storeConfig(context);
            return new WeaviateClient(new Config(storeConfig.scheme(), storeConfig.host() + ":" + storeConfig.port()));
        }
    }

    public static class WeaviateEmbeddingStoreCreator implements BeanCreator<WeaviateEmbeddingStore> {
        @Override
        public WeaviateEmbeddingStore create(SyntheticCreationalContext<WeaviateEmbeddingStore> context) {
            WeaviateStoreRuntimeConfig storeConfig = storeConfig(context);
            return WeaviateEmbeddingStore.builder()
                    .apiKey(storeConfig.apiKey().orElse(null))
                    .scheme(storeConfig.scheme())
                    .host(storeConfig.host())
                    .port(storeConfig.port())
                    .objectClass(storeConfig.objectClass())
                    .textFieldName(storeConfig.textFieldName())
                    .avoidDups(storeConfig.avoidDups())
                    .consistencyLevel(storeConfig.consistencyLevel().toString())
                    .metadataKeys(storeConfig.metadata().keys())
                    .metadataFieldName(storeConfig.metadata().fieldName())
                    .build();
        }
    }
}
