package io.quarkiverse.langchain4j.chatscopes.email;

/**
 * The email a chat route is invoked for.
 * <p>
 * A chat route receives it through a parameter named {@code email}, or with
 * {@code ChatRouteContext.request().data(IncomingEmail.KEY, IncomingEmail.class)}. The body of the email, without
 * the quoted part of a reply, is the user message of the request.
 *
 * @param from the address of the sender
 * @param subject the subject, empty when the email has none
 * @param messageId the {@code Message-ID} header, null when the email has none
 * @param text the plain text body, without the quoted part of a reply
 */
public record IncomingEmail(String from, String subject, String messageId, String text) {

    /**
     * The request data key the incoming email is stored under.
     */
    public static final String KEY = "email";
}
