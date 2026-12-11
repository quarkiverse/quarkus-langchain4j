package io.quarkiverse.langchain4j.chatscopes.email.internal;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Optional;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.RouteNotFound;
import io.quarkiverse.langchain4j.chatscopes.email.EmailChatRoutesConfig;
import io.quarkiverse.langchain4j.chatscopes.email.IncomingEmail;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatRouter;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.Mailer;

/**
 * Runs the chat route of an email and answers it in its thread.
 */
@ApplicationScoped
public class EmailChatRouteHandler {

    private static final Logger log = Logger.getLogger(EmailChatRouteHandler.class);

    @Inject
    EmailChatRoutesConfig config;

    @Inject
    Mailer mailer;

    @ConfigProperty(name = "quarkus.mailer.from")
    Optional<String> mailerFrom;

    final ChatRouter router = new ChatRouter();

    ThreadTokens tokens;
    String ownAddress;
    String domain;

    @PostConstruct
    void init() {
        byte[] secret;
        if (config.threadSecret().isPresent()) {
            secret = config.threadSecret().get().getBytes(StandardCharsets.UTF_8);
        } else {
            secret = new byte[32];
            new SecureRandom().nextBytes(secret);
        }
        tokens = new ThreadTokens(secret);
        String from = config.from().isPresent() ? config.from().get() : mailerFrom.orElse(null);
        ownAddress = bareAddress(from);
        int at = ownAddress != null ? ownAddress.indexOf('@') : -1;
        domain = at >= 0 ? ownAddress.substring(at + 1) : "localhost";
    }

    /**
     * Runs the chat route of the email. The reply is sent when the route completes.
     *
     * @return the top level chat scope of the conversation, null when the email was not answered
     */
    @ActivateRequestContext
    public String handle(InboundEmail email) {
        if (isIgnored(email)) {
            return null;
        }
        IncomingEmail incoming = new IncomingEmail(email.from(), email.subject(), email.messageId(),
                MailText.stripQuotedReply(email.text()));
        String scopeId = tokens.scopeId(email.references(), email.from());

        EmailConnectorContext ctx = new EmailConnectorContext(email, incoming, this);
        execute(scopeId, ctx);
        if (scopeId != null && ChatRouteConstants.SESSION_NOT_ACTIVE.equals(ctx.failure())) {
            // the conversation ended or expired, carry on in a new one rather than failing
            log.debugf("Chat scope %s of the email %s is gone, starting a new conversation", scopeId,
                    email.messageId());
            ctx = new EmailConnectorContext(email, incoming, this);
            execute(null, ctx);
        }
        if (ctx.failure() != null) {
            log.warnf("Chat route failed for the email %s, no reply is sent: %s", email.messageId(), ctx.failure());
        }
        return ctx.topScopeId();
    }

    private void execute(String scopeId, EmailConnectorContext ctx) {
        if (scopeId == null) {
            try {
                scopeId = router.connect(config.route().orElse(null));
            } catch (RouteNotFound e) {
                log.errorf("Chat route %s not found, set quarkus.chatroutes.email.route or declare a "
                        + "@DefaultChatRoute", config.route().orElse("<default>"));
                ctx.response().routeNotFound();
                return;
            }
        }
        router.execute(scopeId, ctx);
    }

    /**
     * Answers the email in its thread. Called by the chat route context when the route completes.
     *
     * @param scopeId the chat scope the next email of the thread continues
     */
    void reply(InboundEmail email, String body, String scopeId) {
        Mail mail = Mail.withText(email.replyTo(), replySubject(email.subject()), body);
        if (config.from().isPresent()) {
            mail.setFrom(config.from().get());
        }
        mail.addHeader("Message-ID", tokens.messageId(scopeId, email.from(), domain));
        if (email.messageId() != null) {
            mail.addHeader("In-Reply-To", email.messageId());
            StringBuilder references = new StringBuilder();
            for (String reference : email.references()) {
                references.append(reference).append(' ');
            }
            mail.addHeader("References", references.append(email.messageId()).toString());
        }
        // RFC 3834: lets auto responders know they must not answer
        mail.addHeader("Auto-Submitted", "auto-replied");
        mailer.send(mail);
    }

    private boolean isIgnored(InboundEmail email) {
        if (email.from() == null) {
            log.debugf("Ignoring the email %s, it has no sender", email.messageId());
            return true;
        }
        if (email.automatic()) {
            log.debugf("Ignoring the automatic email %s from %s", email.messageId(), email.from());
            return true;
        }
        if (email.from().equalsIgnoreCase(ownAddress) || ThreadTokens.isOwn(email.messageId())) {
            log.debugf("Ignoring the email %s, it was sent by this application", email.messageId());
            return true;
        }
        return false;
    }

    static String replySubject(String subject) {
        if (subject.isBlank()) {
            return "Re:";
        }
        return subject.toLowerCase(Locale.ROOT).startsWith("re:") ? subject : "Re: " + subject;
    }

    private static String bareAddress(String address) {
        if (address == null) {
            return null;
        }
        try {
            return new InternetAddress(address).getAddress();
        } catch (AddressException e) {
            throw new IllegalArgumentException("Invalid sender address " + address, e);
        }
    }
}
