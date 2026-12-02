package io.quarkiverse.langchain4j.chatscopes.email.internal;

import java.io.IOException;
import java.util.regex.Pattern;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;

/**
 * Turns the body of an email into the text a chat route receives.
 */
final class MailText {

    private static final Pattern BLOCK_END = Pattern.compile("(?i)<br\\s*/?>|</(p|div|li|tr|h[1-6])>");
    private static final Pattern INVISIBLE = Pattern.compile("(?is)<(style|script|head)[^>]*>.*?</\\1>");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern REPLY_HEADER = Pattern.compile("(?i)^on\\s.+wrote:\\s*$");
    private static final Pattern REPLY_HEADER_START = Pattern.compile("(?i)^on\\s.+");
    private static final Pattern REPLY_HEADER_END = Pattern.compile("(?i)^.*wrote:\\s*$");
    private static final Pattern ORIGINAL_MESSAGE = Pattern.compile("(?i)^-{2,}\\s*original message\\s*-{2,}\\s*$");
    private static final Pattern OUTLOOK_SEPARATOR = Pattern.compile("^_{10,}\\s*$");

    private MailText() {
    }

    /**
     * @return the plain text body of the part, the text of its HTML body when it has no plain text one, or an
     *         empty string
     */
    static String text(Part part) throws MessagingException, IOException {
        String text = find(part, "text/plain");
        if (text != null) {
            return text;
        }
        String html = find(part, "text/html");
        return html != null ? htmlToText(html) : "";
    }

    private static String find(Part part, String mimeType) throws MessagingException, IOException {
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) {
            return null;
        }
        if (part.isMimeType(mimeType)) {
            Object content = part.getContent();
            return content instanceof String ? (String) content : null;
        }
        if (part.isMimeType("multipart/*")) {
            Multipart multipart = (Multipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart child = multipart.getBodyPart(i);
                String text = find(child, mimeType);
                if (text != null) {
                    return text;
                }
            }
        }
        return null;
    }

    static String htmlToText(String html) {
        String text = INVISIBLE.matcher(html).replaceAll("");
        text = BLOCK_END.matcher(text).replaceAll("\n");
        text = TAG.matcher(text).replaceAll("");
        return text.replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&amp;", "&");
    }

    /**
     * Drops the part of a reply that quotes the previous emails, so that the chat route only receives what the
     * user just wrote. The chat route keeps the conversation in its chat memory, the quote would only repeat it.
     *
     * @return the text the user wrote, or the whole text when nothing remains once the quote is dropped
     */
    static String stripQuotedReply(String text) {
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        StringBuilder kept = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (REPLY_HEADER.matcher(trimmed).matches()
                    || ORIGINAL_MESSAGE.matcher(trimmed).matches()
                    || OUTLOOK_SEPARATOR.matcher(trimmed).matches()) {
                break;
            }
            // mail clients wrap a long "On <date>, <name> wrote:" over two lines
            if (i + 1 < lines.length && REPLY_HEADER_START.matcher(trimmed).matches()
                    && REPLY_HEADER_END.matcher(lines[i + 1].trim()).matches()
                    && i + 2 < lines.length && lines[i + 2].trim().startsWith(">")) {
                break;
            }
            if (trimmed.startsWith(">")) {
                continue;
            }
            kept.append(line).append('\n');
        }
        String result = kept.toString().strip();
        return result.isEmpty() ? text.strip() : result;
    }
}
