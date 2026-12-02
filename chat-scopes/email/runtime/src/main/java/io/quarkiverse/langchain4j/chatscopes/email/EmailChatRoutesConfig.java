package io.quarkiverse.langchain4j.chatscopes.email;

import static io.quarkus.runtime.annotations.ConfigPhase.RUN_TIME;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

import io.quarkus.runtime.annotations.ConfigDocDefault;
import io.quarkus.runtime.annotations.ConfigDocMapKey;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

/**
 * Serves chat routes over email. Incoming emails are read from an IMAP mailbox and answered through the
 * Quarkus mailer, so the outgoing SMTP server is configured with the {@code quarkus.mailer.*} properties.
 */
@ConfigRoot(phase = RUN_TIME)
@ConfigMapping(prefix = "quarkus.chatroutes.email")
public interface EmailChatRoutesConfig {

    /**
     * Whether the mailbox is polled. When disabled, no email is read and no reply is sent.
     */
    @WithDefault("true")
    boolean enabled();

    /**
     * How often the mailbox is polled, for example {@code 30s} or {@code 5m}. Use {@code off} to stop the
     * scheduled poll.
     * <p>
     * This value is read by the scheduler, so it cannot be changed at runtime once the application started.
     */
    @WithDefault("30s")
    String pollInterval();

    /**
     * The IMAP mailbox incoming emails are read from.
     */
    Imap imap();

    /**
     * The address replies are sent from. It is also used to recognize the application's own emails, so that
     * they are never answered, and as the domain of the {@code Message-ID} of the replies.
     */
    @ConfigDocDefault("the value of quarkus.mailer.from")
    Optional<String> from();

    /**
     * The chat route an email that does not belong to an ongoing conversation starts on.
     */
    @ConfigDocDefault("the default chat route of the application")
    Optional<String> route();

    /**
     * The key that signs the conversation token of each reply. A reply to a reply is only accepted as part of
     * the conversation when it comes from the address the conversation started with.
     * <p>
     * Set it when chat scopes outlive the application, for instance with a passivation store, otherwise the
     * replies to emails sent before a restart start new conversations.
     */
    @ConfigDocDefault("a random key generated at startup")
    Optional<String> threadSecret();

    /**
     * How long a conversation is kept after its last email. Its chat scope, with every chat scoped bean and chat
     * memory it holds, is then destroyed, and a later reply in the thread starts a new conversation.
     */
    @WithDefault("7d")
    Duration conversationTimeout();

    interface Imap {
        /**
         * The host of the IMAP server. Required when the connector is enabled.
         */
        Optional<String> host();

        /**
         * The port of the IMAP server.
         */
        @ConfigDocDefault("993 when ssl is enabled, 143 otherwise")
        OptionalInt port();

        /**
         * Whether the connection to the IMAP server uses SSL/TLS.
         */
        @WithDefault("true")
        boolean ssl();

        /**
         * Whether STARTTLS is required when {@code ssl} is disabled.
         */
        @WithDefault("false")
        boolean startTls();

        /**
         * The user name to log in to the IMAP server.
         */
        Optional<String> username();

        /**
         * The credentials to log in to the IMAP server: the password, or an OAuth2 access token when
         * {@code mail.imaps.auth.mechanisms} (or {@code mail.imap.auth.mechanisms}) is set to {@code XOAUTH2} in
         * {@code properties}.
         */
        Optional<String> credentials();

        /**
         * The folder incoming emails are read from. Only unread emails are processed, and each one is marked as
         * read before it is processed.
         */
        @WithDefault("INBOX")
        String folder();

        /**
         * Additional Jakarta Mail session properties, such as {@code mail.imap.connectiontimeout}.
         * They are passed as is and take precedence over the properties set from this configuration.
         */
        @ConfigDocMapKey("property-name")
        Map<String, String> properties();
    }
}
