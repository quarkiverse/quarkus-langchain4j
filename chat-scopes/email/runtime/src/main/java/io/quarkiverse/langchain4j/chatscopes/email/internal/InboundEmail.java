package io.quarkiverse.langchain4j.chatscopes.email.internal;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

/**
 * What the connector needs from an email read from the mailbox.
 *
 * @param from the bare address of the sender, null when the email has none
 * @param replyTo the bare address to answer to, the sender unless the email has a {@code Reply-To} header
 * @param subject the subject, empty when the email has none
 * @param messageId the {@code Message-ID}, null when the email has none
 * @param references the ids the email answers to, oldest first: the {@code References} header, then the
 *        {@code In-Reply-To} one
 * @param text the plain text body
 * @param automatic whether the email declares itself as sent by a machine, an out of office reply for instance
 */
public record InboundEmail(String from, String replyTo, String subject, String messageId, List<String> references,
        String text, boolean automatic) {

    private static final Pattern MESSAGE_ID = Pattern.compile("<[^<>\\s]+>");

    public static InboundEmail of(MimeMessage message) throws MessagingException, IOException {
        String from = firstAddress(message.getFrom());
        String replyTo = firstAddress(message.getReplyTo());
        List<String> references = new ArrayList<>();
        addMessageIds(references, message.getHeader("References", " "));
        addMessageIds(references, message.getHeader("In-Reply-To", " "));
        String subject = message.getSubject();
        return new InboundEmail(from, replyTo != null ? replyTo : from, subject != null ? subject : "",
                message.getMessageID(), references, MailText.text(message), isAutomatic(message));
    }

    private static String firstAddress(Address[] addresses) {
        if (addresses == null) {
            return null;
        }
        for (Address address : addresses) {
            if (address instanceof InternetAddress) {
                return ((InternetAddress) address).getAddress();
            }
        }
        return null;
    }

    private static void addMessageIds(List<String> ids, String header) {
        if (header == null) {
            return;
        }
        Matcher matcher = MESSAGE_ID.matcher(header);
        while (matcher.find()) {
            String id = matcher.group();
            ids.remove(id);
            ids.add(id);
        }
    }

    /**
     * RFC 3834 {@code Auto-Submitted}, and the {@code Precedence} header that older auto responders and mailing
     * lists still use. Answering these is how mail loops start.
     */
    private static boolean isAutomatic(MimeMessage message) throws MessagingException {
        String autoSubmitted = message.getHeader("Auto-Submitted", null);
        if (autoSubmitted != null && !autoSubmitted.trim().equalsIgnoreCase("no")) {
            return true;
        }
        String precedence = message.getHeader("Precedence", null);
        if (precedence != null) {
            String value = precedence.trim().toLowerCase(Locale.ROOT);
            if (value.equals("bulk") || value.equals("junk") || value.equals("list")
                    || value.equals("auto_reply")) {
                return true;
            }
        }
        return message.getHeader("X-Autoreply") != null || message.getHeader("X-Autorespond") != null;
    }
}
