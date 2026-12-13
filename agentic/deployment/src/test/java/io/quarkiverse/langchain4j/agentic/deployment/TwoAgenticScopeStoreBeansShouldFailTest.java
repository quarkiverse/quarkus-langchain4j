package io.quarkiverse.langchain4j.agentic.deployment;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.Optional;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;

import org.assertj.core.api.Assertions;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.agentic.scope.AgenticScopeKey;
import dev.langchain4j.agentic.scope.AgenticScopeStore;
import dev.langchain4j.agentic.scope.DefaultAgenticScope;
import io.quarkus.test.QuarkusExtensionTest;

public class TwoAgenticScopeStoreBeansShouldFailTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
                    .addClasses(FirstStore.class, SecondStore.class, NoOpStore.class))
            .assertException(throwable -> Assertions.assertThat(throwable)
                    .hasStackTraceContaining("Only one AgenticScopeStore bean"));

    public static class NoOpStore implements AgenticScopeStore {

        @Override
        public boolean save(AgenticScopeKey key, DefaultAgenticScope agenticScope) {
            return true;
        }

        @Override
        public Optional<DefaultAgenticScope> load(AgenticScopeKey key) {
            return Optional.empty();
        }

        @Override
        public boolean delete(AgenticScopeKey key) {
            return false;
        }

        @Override
        public Set<AgenticScopeKey> getAllKeys() {
            return Set.of();
        }
    }

    @ApplicationScoped
    public static class FirstStore extends NoOpStore {
    }

    @ApplicationScoped
    public static class SecondStore extends NoOpStore {
    }

    @Test
    public void test() {
        fail("should never be called");
    }
}
