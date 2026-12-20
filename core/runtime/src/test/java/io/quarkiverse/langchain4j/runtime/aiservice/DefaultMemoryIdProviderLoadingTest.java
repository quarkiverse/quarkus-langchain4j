package io.quarkiverse.langchain4j.runtime.aiservice;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.quarkiverse.langchain4j.spi.DefaultMemoryIdProvider;

class DefaultMemoryIdProviderLoadingTest {

    @TempDir
    Path tempDir;

    @Test
    void allProvidersAreLoadedAndSortedByPriority() throws IOException {
        Path servicesDir = tempDir.resolve("META-INF/services");
        Files.createDirectories(servicesDir);
        Files.writeString(
                servicesDir.resolve("io.quarkiverse.langchain4j.spi.DefaultMemoryIdProvider"),
                LowPriorityProvider.class.getName() + "\n" + HighPriorityProvider.class.getName() + "\n");

        try (URLClassLoader classLoader = new URLClassLoader(
                new URL[] { tempDir.toUri().toURL() },
                DefaultMemoryIdProviderLoadingTest.class.getClassLoader())) {
            List<DefaultMemoryIdProvider> providers = AiServiceMethodImplementationSupport
                    .loadDefaultMemoryIdProviders(classLoader);

            // The parent class loader contributes the core runtime provider as
            // well, so only assert that both test providers are present and
            // that the higher priority one comes first.
            int highPriorityIndex = -1;
            int lowPriorityIndex = -1;
            for (int i = 0; i < providers.size(); i++) {
                if (providers.get(i).getClass() == HighPriorityProvider.class) {
                    highPriorityIndex = i;
                }
                if (providers.get(i).getClass() == LowPriorityProvider.class) {
                    lowPriorityIndex = i;
                }
            }
            assertTrue(highPriorityIndex >= 0);
            assertTrue(lowPriorityIndex > highPriorityIndex);
        }
    }

    public static class HighPriorityProvider implements DefaultMemoryIdProvider {

        @Override
        public int priority() {
            return -10;
        }

        @Override
        public Object getMemoryId() {
            return null;
        }
    }

    public static class LowPriorityProvider implements DefaultMemoryIdProvider {

        @Override
        public int priority() {
            return 10;
        }

        @Override
        public Object getMemoryId() {
            return null;
        }
    }
}
