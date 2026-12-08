package io.quarkiverse.langchain4j.chatscopes.email.internal;

import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.FlagTerm;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.email.EmailChatRoutesConfig;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatScopeManagedContext;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.runtime.configuration.ConfigurationException;
import io.quarkus.scheduler.Scheduled;

/**
 * Reads the unread emails of the mailbox and hands each one to the {@link EmailChatRouteHandler}.
 */
@ApplicationScoped
public class MailboxPoller {

    private static final Logger log = Logger.getLogger(MailboxPoller.class);

    @Inject
    EmailChatRoutesConfig config;

    @Inject
    EmailChatRouteHandler handler;

    /**
     * The top level chat scope of each conversation, with the time it was last used.
     */
    final Map<String, Long> conversations = new ConcurrentHashMap<>();

    void validate(@Observes StartupEvent event) {
        if (config.enabled() && config.imap().host().isEmpty()) {
            throw new ConfigurationException(
                    "quarkus.chatroutes.email.imap.host must be set to serve chat routes by email, "
                            + "or set quarkus.chatroutes.email.enabled to false");
        }
    }

    @Scheduled(identity = "quarkus-langchain4j-chat-scopes-email", every = "${quarkus.chatroutes.email.poll-interval:30s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void scheduledPoll() {
        if (!config.enabled()) {
            return;
        }
        try {
            poll();
        } catch (MessagingException e) {
            log.errorf(e, "Unable to read the mailbox %s on %s", config.imap().folder(),
                    config.imap().host().orElse(""));
        }
    }

    /**
     * Processes the unread emails of the mailbox. Each email is marked as read before it is processed, so that an
     * email the chat route fails on is not answered again at each poll.
     *
     * @return the number of emails read
     */
    public synchronized int poll() throws MessagingException {
        expireConversations();
        EmailChatRoutesConfig.Imap imap = config.imap();
        Session session = Session.getInstance(sessionProperties(imap));
        Store store = session.getStore(imap.ssl() ? "imaps" : "imap");
        int port = imap.port().isPresent() ? imap.port().getAsInt() : (imap.ssl() ? 993 : 143);
        store.connect(imap.host().orElseThrow(), port, imap.username().orElse(null), imap.credentials().orElse(null));
        try {
            Folder folder = store.getFolder(imap.folder());
            folder.open(Folder.READ_WRITE);
            try {
                Message[] messages = folder.search(new FlagTerm(new Flags(Flags.Flag.SEEN), false));
                for (Message message : messages) {
                    message.setFlag(Flags.Flag.SEEN, true);
                    process((MimeMessage) message);
                }
                return messages.length;
            } finally {
                folder.close(false);
            }
        } finally {
            store.close();
        }
    }

    private void process(MimeMessage message) {
        try {
            String conversation = handler.handle(InboundEmail.of(message));
            if (conversation != null) {
                conversations.put(conversation, System.currentTimeMillis());
            }
        } catch (Exception e) {
            String id = null;
            try {
                id = message.getMessageID();
            } catch (MessagingException ignored) {
                // only used in the log
            }
            log.errorf(e, "Unable to process the email %s", id);
        }
    }

    /**
     * Email conversations have no end, the scopes of the ones that stayed idle are destroyed.
     */
    void expireConversations() {
        Duration timeout = config.conversationTimeout();
        long oldest = System.currentTimeMillis() - timeout.toMillis();
        Iterator<Map.Entry<String, Long>> it = conversations.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            if (entry.getValue() < oldest) {
                it.remove();
                log.debugf("Chat scope %s has been idle for more than %s, destroying it", entry.getKey(), timeout);
                ChatScopeManagedContext.INSTANCE.destroy(entry.getKey());
            }
        }
    }

    private static Properties sessionProperties(EmailChatRoutesConfig.Imap imap) {
        Properties properties = new Properties();
        String protocol = imap.ssl() ? "imaps" : "imap";
        properties.setProperty("mail.store.protocol", protocol);
        if (!imap.ssl() && imap.startTls()) {
            properties.setProperty("mail.imap.starttls.enable", "true");
            properties.setProperty("mail.imap.starttls.required", "true");
        }
        properties.setProperty("mail." + protocol + ".connectiontimeout", "30000");
        properties.setProperty("mail." + protocol + ".timeout", "60000");
        properties.putAll(imap.properties());
        return properties;
    }
}
