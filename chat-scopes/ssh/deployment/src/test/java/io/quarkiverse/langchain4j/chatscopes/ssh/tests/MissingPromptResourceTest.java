package io.quarkiverse.langchain4j.chatscopes.ssh.tests;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.function.Consumer;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkus.runtime.configuration.ConfigurationException;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * A missing default resource means the default prompt, but a missing resource the user set is an error.
 */
public class MissingPromptResourceTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClasses(Bot.class);
                }
            })
            .overrideConfigKey("quarkus.chatroutes.ssh.port", "0")
            .overrideConfigKey("quarkus.chatroutes.ssh.host", "127.0.0.1")
            .overrideConfigKey("quarkus.chatroutes.ssh.prompt-resource", "prompts/missing.txt")
            .overrideConfigKey("quarkus.security.users.embedded.enabled", "true")
            .overrideConfigKey("quarkus.security.users.embedded.plain-text", "true")
            .overrideConfigKey("quarkus.security.users.embedded.users.alice", "secret")
            .assertException(new Consumer<Throwable>() {
                @Override
                public void accept(Throwable t) {
                    Throwable cause = t;
                    while (cause != null && !(cause instanceof ConfigurationException)) {
                        cause = cause.getCause();
                    }
                    assertNotNull(cause, "a ConfigurationException, got " + t);
                    assertTrue(cause.getMessage().contains("prompts/missing.txt"), cause.getMessage());
                }
            });

    @ApplicationScoped
    public static class Bot {

        @ChatRoute("bot")
        public String chat(@UserMessage String userMessage) {
            return userMessage;
        }
    }

    @Test
    public void startupFails() {
        fail("the application must not start");
    }
}
