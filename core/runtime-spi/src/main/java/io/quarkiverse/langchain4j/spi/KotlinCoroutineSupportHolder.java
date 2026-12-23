package io.quarkiverse.langchain4j.spi;

import java.util.Objects;

/**
 * Holds the {@link KotlinCoroutineSupport} implementation contributed by the companion Kotlin module.
 * <p>
 * The implementation is registered at static init by the Kotlin module's deployment processor, so that the core
 * extension keeps no Kotlin dependency while still being able to bridge Kotlin suspend and {@code Flow} methods.
 */
public final class KotlinCoroutineSupportHolder {

    private static volatile KotlinCoroutineSupport instance;

    private KotlinCoroutineSupportHolder() {
    }

    /**
     * Registers the implementation. Called once, at static init, by the Kotlin module.
     */
    public static void register(KotlinCoroutineSupport support) {
        instance = Objects.requireNonNull(support);
    }

    /**
     * Returns the registered implementation.
     *
     * @throws IllegalStateException if no implementation is registered (the application declares Kotlin AI service
     *         methods without the {@code quarkus-langchain4j-kotlin} extension on the classpath)
     */
    public static KotlinCoroutineSupport instance() {
        KotlinCoroutineSupport support = instance;
        if (support == null) {
            throw new IllegalStateException(
                    "Kotlin coroutines support is not available. Add the 'quarkus-langchain4j-kotlin' extension to the classpath.");
        }
        return support;
    }
}
