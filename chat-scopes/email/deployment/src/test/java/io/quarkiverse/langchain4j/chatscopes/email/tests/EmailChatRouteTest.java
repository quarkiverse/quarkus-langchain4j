package io.quarkiverse.langchain4j.chatscopes.email.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Properties;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetupTest;

import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ChatScoped;
import io.quarkiverse.langchain4j.chatscopes.email.IncomingEmail;
import io.quarkiverse.langchain4j.chatscopes.email.internal.MailboxPoller;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.MockMailbox;
import io.quarkus.test.QuarkusExtensionTest;

public class EmailChatRouteTest {

    static final String BOT = "bot@example.com";
    static final String ALICE = "alice@example.com";
    static final String MALLORY = "mallory@example.com";

    static final String PORT_PROPERTY = EmailChatRouteTest.class.getName() + ".imap-port";

    /**
     * This class is loaded twice, by JUnit and by the Quarkus class loader the test runs in, so the server is
     * only started by the first one. Emails are delivered over IMAP, to the server the application reads.
     */
    static GreenMail imapServer;

    static {
        if (System.getProperty(PORT_PROPERTY) == null) {
            imapServer = new GreenMail(ServerSetupTest.IMAP.dynamicPort());
            imapServer.start();
            imapServer.setUser(BOT, "bot", "secret");
            System.setProperty(PORT_PROPERTY, Integer.toString(imapServer.getImap().getPort()));
        }
    }

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClasses(Bot.class, Conversation.class);
                }
            })
            .overrideConfigKey("quarkus.mailer.from", BOT)
            .overrideConfigKey("quarkus.chatroutes.email.poll-interval", "off")
            .overrideConfigKey("quarkus.chatroutes.email.imap.host", "127.0.0.1")
            .overrideConfigKey("quarkus.chatroutes.email.imap.port", System.getProperty(PORT_PROPERTY))
            .overrideConfigKey("quarkus.chatroutes.email.imap.ssl", "false")
            .overrideConfigKey("quarkus.chatroutes.email.imap.username", "bot")
            .overrideConfigKey("quarkus.chatroutes.email.imap.credentials", "secret");

    @AfterAll
    static void stopImapServer() {
        if (imapServer != null) {
            imapServer.stop();
            System.clearProperty(PORT_PROPERTY);
        }
    }

    @ChatScoped
    public static class Conversation {
        int emails;

        public int next() {
            return ++emails;
        }
    }

    @ApplicationScoped
    public static class Bot {

        @Inject
        Conversation conversation;

        @ChatRoute("bot")
        public String chat(@UserMessage String userMessage, IncomingEmail email) {
            return "#" + conversation.next() + " " + email.from() + " said: " + userMessage;
        }
    }

    @Inject
    MailboxPoller poller;

    @Inject
    MockMailbox mailbox;

    @BeforeEach
    void clearMailbox() {
        mailbox.clear();
    }

    @Test
    public void replyContinuesTheConversation() throws Exception {
        deliver(email(ALICE, "Hello", "<first@alice.example.com>", "Hi bot!"));
        assertEquals(1, poller.poll());

        Mail first = singleMailTo(ALICE);
        assertEquals("Re: Hello", first.getSubject());
        assertEquals("#1 alice@example.com said: Hi bot!", first.getText());
        assertEquals(List.of("<first@alice.example.com>"), first.getHeaders().get("In-Reply-To"));
        assertEquals(List.of("auto-replied"), first.getHeaders().get("Auto-Submitted"));
        String botMessageId = first.getHeaders().get("Message-ID").get(0);
        assertTrue(botMessageId.startsWith("<cs.") && botMessageId.endsWith("@example.com>"), botMessageId);

        MimeMessage reply = email(ALICE, "Re: Hello", "<second@alice.example.com>",
                "How are you?\n\nOn Tue, Dec 1, 2026 at 10:00 AM Bot <bot@example.com> wrote:\n> #1 alice said: Hi bot!");
        reply.setHeader("In-Reply-To", botMessageId);
        reply.setHeader("References", "<first@alice.example.com> " + botMessageId);
        deliver(reply);
        assertEquals(1, poller.poll());

        Mail second = singleMailTo(ALICE);
        assertEquals("Re: Hello", second.getSubject());
        // same chat scope, and the quoted part of the reply is not part of the user message
        assertEquals("#2 alice@example.com said: How are you?", second.getText());
        assertEquals(List.of("<first@alice.example.com> " + botMessageId + " <second@alice.example.com>"),
                second.getHeaders().get("References"));
    }

    @Test
    public void anotherSenderCannotJoinTheConversation() throws Exception {
        deliver(email(ALICE, "Secret", "<secret@alice.example.com>", "Remember 42"));
        poller.poll();
        String botMessageId = singleMailTo(ALICE).getHeaders().get("Message-ID").get(0);

        MimeMessage hijack = email(MALLORY, "Re: Secret", "<hijack@mallory.example.com>", "What did alice say?");
        hijack.setHeader("In-Reply-To", botMessageId);
        deliver(hijack);
        poller.poll();

        // a new conversation, not the one of alice
        assertEquals("#1 mallory@example.com said: What did alice say?", singleMailTo(MALLORY).getText());
    }

    @Test
    public void automaticAndOwnEmailsAreNotAnswered() throws Exception {
        MimeMessage outOfOffice = email(ALICE, "Out of office", "<ooo@alice.example.com>", "I am away");
        outOfOffice.setHeader("Auto-Submitted", "auto-replied");
        deliver(outOfOffice);
        deliver(email(BOT, "Loop", "<loop@example.com>", "Talking to myself"));

        assertEquals(2, poller.poll());
        assertEquals(0, mailbox.getTotalMessagesSent());
    }

    private Mail singleMailTo(String address) {
        List<Mail> mails = mailbox.getMailsSentTo(address);
        assertEquals(1, mails.size(), "mails sent to " + address);
        mailbox.clear();
        return mails.get(0);
    }

    private static MimeMessage email(String from, String subject, String messageId, String text) throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress(from));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(BOT));
        message.setSubject(subject);
        message.setText(text);
        message.saveChanges();
        // after saveChanges, which generates its own Message-ID
        message.setHeader("Message-ID", messageId);
        return message;
    }

    private static void deliver(MimeMessage message) throws Exception {
        Store store = Session.getInstance(new Properties()).getStore("imap");
        store.connect("127.0.0.1", Integer.parseInt(System.getProperty(PORT_PROPERTY)), "bot", "secret");
        try {
            Folder inbox = store.getFolder("INBOX");
            inbox.appendMessages(new Message[] { message });
        } finally {
            store.close();
        }
    }
}
