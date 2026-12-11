package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.control.ActivateRequestContext;
import jakarta.inject.Inject;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.ChatRouteConstants;
import io.quarkiverse.langchain4j.chatscopes.RouteNotFound;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatRouter;
import io.quarkiverse.langchain4j.chatscopes.internal.ChatScopeManagedContext;
import io.quarkiverse.langchain4j.chatscopes.ssh.SshChatRoutesConfig;
import io.quarkiverse.langchain4j.chatscopes.ssh.SshSession;
import io.quarkus.security.identity.CurrentIdentityAssociation;
import io.quarkus.security.identity.SecurityIdentity;

/**
 * Runs the chat routes of SSH sessions. Its methods block, they must not be called from an I/O thread.
 */
@ApplicationScoped
public class SshChatRouteHandler {

    private static final Logger log = Logger.getLogger(SshChatRouteHandler.class);

    @Inject
    SshChatRoutesConfig config;

    @Inject
    CurrentIdentityAssociation identityAssociation;

    final ChatRouter router = new ChatRouter();

    /**
     * Starts a new conversation on the configured route.
     *
     * @return the top level chat scope of the conversation
     * @throws RouteNotFound when the route does not exist, or no route is configured and there is no default one
     */
    String connect() {
        try {
            return router.connect(config.route().orElse(null));
        } catch (RouteNotFound e) {
            log.errorf("Chat route %s not found, set quarkus.chatroutes.ssh.route or declare a @DefaultChatRoute",
                    config.route().orElse("<default>"));
            throw e;
        }
    }

    /**
     * Runs the current route of the conversation with the line the user typed. When the conversation is gone, the
     * route ended it for instance, the line starts a new conversation.
     *
     * @param scopeId the chat scope the line continues, null to start a new conversation
     * @param identity the identity the user logged in with
     */
    @ActivateRequestContext
    SshConnectorContext chat(String scopeId, SshSession session, SecurityIdentity identity, String line,
            TerminalWriter out) {
        if (identity != null) {
            identityAssociation.setIdentity(identity);
        }
        SshConnectorContext ctx = new SshConnectorContext(session, line, out);
        if (scopeId == null) {
            scopeId = connect();
            ctx.newConversation(scopeId);
        }
        router.execute(scopeId, ctx);
        if (ChatRouteConstants.SESSION_NOT_ACTIVE.equals(ctx.failure())) {
            log.debugf("Chat scope %s of the SSH session of %s is gone, starting a new conversation", scopeId,
                    session.username());
            ctx = new SshConnectorContext(session, line, out);
            String fresh = connect();
            ctx.newConversation(fresh);
            router.execute(fresh, ctx);
        }
        return ctx;
    }

    /**
     * Destroys a conversation, with every chat scoped bean and chat memory it holds.
     */
    void end(String topScopeId) {
        if (topScopeId != null) {
            ChatScopeManagedContext.INSTANCE.destroy(topScopeId);
        }
    }
}
