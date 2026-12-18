package io.quarkiverse.langchain4j.chatscopes.ssh;

import static io.quarkus.runtime.annotations.ConfigPhase.RUN_TIME;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

import io.quarkus.runtime.annotations.ConfigDocDefault;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * Serves chat routes over SSH. Each SSH shell session is one conversation: every line the user types is sent to the
 * current chat route of the conversation, and what the route sends back is written to the terminal.
 */
@ConfigRoot(phase = RUN_TIME)
@ConfigMapping(prefix = "quarkus.chatroutes.ssh")
public interface SshChatRoutesConfig {

    String DEFAULT_PROMPT_RESOURCE = "META-INF/ssh-prompt.txt";
    String DEFAULT_GREETING_RESOURCE = "META-INF/ssh-greeting.txt";

    /**
     * Whether the SSH server is started.
     */
    @WithDefault("true")
    boolean enabled();

    /**
     * The interface the SSH server listens on.
     */
    @WithDefault("0.0.0.0")
    String host();

    /**
     * The port the SSH server listens on. Use {@code 0} for a random port.
     */
    @WithDefault("2222")
    int port();

    /**
     * The file holding the host key of the server. The key is generated and written to this file when it does not
     * exist yet.
     * <p>
     * When it is not set, a new host key is generated at each start, and SSH clients warn that the host
     * identification has changed.
     */
    @ConfigDocDefault("a key generated at startup")
    Optional<Path> hostKey();

    /**
     * An OpenSSH {@code authorized_keys} file. A client whose public key is in this file is let in, whatever user
     * name it gives. The file is read again when it changes.
     */
    Optional<Path> authorizedKeys();

    /**
     * Whether a client is let in with any public key, whatever user name it gives. The user name is the only identity
     * the chat routes get, with no role, so anyone who can reach the port can log in as any user.
     * <p>
     * Only meant for development and demos. When it is enabled, {@code quarkus.chatroutes.ssh.authorized-keys} is
     * ignored.
     */
    @WithDefault("false")
    boolean acceptAnyKey();

    /**
     * Whether users can log in with a user name and a password. The credentials are checked by the Quarkus Security
     * identity providers of the application, such as the one of {@code quarkus-elytron-security-properties-file}
     * or {@code quarkus-security-jpa}, and the resulting identity is the one chat routes run with.
     * <p>
     * Password authentication is only offered when the application has an identity provider for user names and
     * passwords.
     */
    @WithDefault("true")
    boolean passwordAuthentication();

    /**
     * The chat route a new SSH session starts on.
     */
    @ConfigDocDefault("the default chat route of the application")
    Optional<String> route();

    /**
     * The resource of the application holding the prompt written before each line the user types, for instance
     * {@code src/main/resources/META-INF/ssh-prompt.txt}. A space is added after the prompt.
     * <p>
     * When the default resource does not exist, the prompt is {@code >}. A chat route can change the prompt of a
     * session with a {@code PromptChange} event.
     */
    @WithDefault(DEFAULT_PROMPT_RESOURCE)
    String promptResource();

    /**
     * The resource of the application holding the message written to the terminal when a shell session starts, for
     * instance {@code src/main/resources/META-INF/ssh-greeting.txt}.
     * <p>
     * When the default resource does not exist, no greeting is written.
     */
    @WithDefault(DEFAULT_GREETING_RESOURCE)
    String greetingResource();

    /**
     * How long a session can stay without any traffic before the server closes it.
     */
    @ConfigDocDefault("10M")
    Optional<Duration> idleTimeout();
}
