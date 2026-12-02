package io.quarkiverse.langchain4j.chatscopes.email.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Carries the chat scope of a conversation in the {@code Message-ID} of the replies, so that the reply to a reply
 * finds its conversation again from its {@code In-Reply-To} and {@code References} headers, without any lookup
 * table.
 * <p>
 * A {@code Message-ID} reads {@code <cs.<scopeId>.<signature>.<nonce>@<domain>>}. The signature binds the scope
 * to the address the conversation is held with, so that someone who only sees the headers, a recipient in copy
 * for instance, cannot take the conversation over.
 */
final class ThreadTokens {

    private static final String PREFIX = "cs";
    private static final String ALGORITHM = "HmacSHA256";
    private static final int SIGNATURE_BYTES = 18;
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    ThreadTokens(byte[] secret) {
        this.key = new SecretKeySpec(secret, ALGORITHM);
    }

    String messageId(String scopeId, String participant, String domain) {
        byte[] nonce = new byte[9];
        random.nextBytes(nonce);
        return "<" + PREFIX + "." + scopeId + "." + sign(scopeId, participant) + "." + BASE64.encodeToString(nonce)
                + "@" + domain + ">";
    }

    /**
     * @param messageIds the ids an email refers to, oldest first, as in the {@code References} header
     * @param participant the sender of the email
     * @return the scope of the most recent reply of this application the email refers to, or null
     */
    String scopeId(List<String> messageIds, String participant) {
        for (int i = messageIds.size() - 1; i >= 0; i--) {
            String scopeId = verify(messageIds.get(i), participant);
            if (scopeId != null) {
                return scopeId;
            }
        }
        return null;
    }

    /**
     * @return whether the message id is one this application generates, whoever signed it
     */
    static boolean isOwn(String messageId) {
        return messageId != null && parse(messageId) != null;
    }

    private String verify(String messageId, String participant) {
        String[] parts = parse(messageId);
        if (parts == null) {
            return null;
        }
        byte[] expected = sign(parts[1], participant).getBytes(StandardCharsets.US_ASCII);
        byte[] actual = parts[2].getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, actual) ? parts[1] : null;
    }

    private static String[] parse(String messageId) {
        String id = messageId.trim();
        if (id.startsWith("<") && id.endsWith(">")) {
            id = id.substring(1, id.length() - 1);
        }
        int at = id.indexOf('@');
        if (at < 0) {
            return null;
        }
        String[] parts = id.substring(0, at).split("\\.");
        if (parts.length != 4 || !PREFIX.equals(parts[0]) || parts[1].isEmpty() || parts[2].isEmpty()) {
            return null;
        }
        return parts;
    }

    private String sign(String scopeId, String participant) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            String data = scopeId + "\n" + participant.toLowerCase(Locale.ROOT);
            byte[] signature = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return BASE64.encodeToString(Arrays.copyOf(signature, SIGNATURE_BYTES));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
