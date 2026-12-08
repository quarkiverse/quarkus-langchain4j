package io.quarkiverse.langchain4j.chatscopes.ssh;

/**
 * The SSH session a chat route is invoked from.
 * <p>
 * A chat route receives it through a parameter named {@code ssh}, or with
 * {@code ChatRouteContext.request().data(SshSession.KEY, SshSession.class)}. The line the user typed is the user
 * message of the request.
 *
 * @param username the user name the client logged in with
 * @param remoteAddress the address of the client
 * @param terminalType the {@code TERM} of the client, null when no terminal was allocated
 */
public record SshSession(String username, String remoteAddress, String terminalType) {

    /**
     * The request data key the SSH session is stored under.
     */
    public static final String KEY = "ssh";
}
