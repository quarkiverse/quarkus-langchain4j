package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import io.quarkiverse.langchain4j.chatscopes.ssh.SshChatRoutesConfig;
import io.quarkus.runtime.configuration.ConfigurationException;

/**
 * The greeting and the prompt of the shell, read from the resources of the application.
 *
 * @param greeting written when a shell session starts, null for none
 * @param prompt written before each line the user types, a space is added after it
 */
record ShellText(String greeting, String prompt) {

    static final String DEFAULT_PROMPT = ">";

    /**
     * Reads the resources the configuration names. A missing default resource means no greeting, or the default
     * prompt, but a missing resource set by the user is an error.
     */
    static ShellText load(SshChatRoutesConfig config, ClassLoader classLoader) {
        String greeting = read(classLoader, config.greetingResource(), SshChatRoutesConfig.DEFAULT_GREETING_RESOURCE,
                "quarkus.chatroutes.ssh.greeting-resource");
        String prompt = read(classLoader, config.promptResource(), SshChatRoutesConfig.DEFAULT_PROMPT_RESOURCE,
                "quarkus.chatroutes.ssh.prompt-resource");
        // a text file usually ends with a line feed, which is not part of the text
        greeting = greeting != null && !greeting.isBlank() ? greeting.stripTrailing() : null;
        prompt = prompt != null && !prompt.isBlank() ? prompt.strip() : DEFAULT_PROMPT;
        return new ShellText(greeting, prompt);
    }

    private static String read(ClassLoader classLoader, String resource, String defaultResource, String property) {
        String name = resource.startsWith("/") ? resource.substring(1) : resource;
        try (InputStream in = classLoader.getResourceAsStream(name)) {
            if (in == null) {
                if (name.equals(defaultResource)) {
                    return null;
                }
                throw new ConfigurationException("The resource " + resource + " set by " + property
                        + " is not found");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the resource " + resource, e);
        }
    }
}
