package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.security.PublicKey;

import org.apache.sshd.common.AttributeRepository.AttributeKey;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.server.auth.AsyncAuthException;
import org.apache.sshd.server.auth.password.PasswordAuthenticator;
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator;
import org.apache.sshd.server.session.ServerSession;
import org.jboss.logging.Logger;

import io.quarkus.security.credential.PasswordCredential;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.smallrye.mutiny.subscription.UniSubscriber;
import io.smallrye.mutiny.subscription.UniSubscription;

/**
 * Authenticates SSH users, and keeps the {@link SecurityIdentity} they logged in with on their SSH session so that
 * chat routes run with it.
 */
final class SshAuthentication {

    private static final Logger log = Logger.getLogger(SshAuthentication.class);

    private static final AttributeKey<SecurityIdentity> IDENTITY = new AttributeKey<>();

    private SshAuthentication() {
    }

    /**
     * @return the identity the user of the session logged in with, null when the session is not authenticated
     */
    static SecurityIdentity identity(Session session) {
        return session.getAttribute(IDENTITY);
    }

    /**
     * Checks passwords with the Quarkus Security identity providers, without blocking the I/O thread.
     */
    static PasswordAuthenticator password(IdentityProviderManager identityProviderManager) {
        return new PasswordAuthenticator() {
            @Override
            public boolean authenticate(String username, String password, ServerSession session) {
                AsyncAuthException result = new AsyncAuthException();
                UsernamePasswordAuthenticationRequest request = new UsernamePasswordAuthenticationRequest(username,
                        new PasswordCredential(password.toCharArray()));
                identityProviderManager.authenticate(request).subscribe().withSubscriber(
                        new UniSubscriber<SecurityIdentity>() {
                            @Override
                            public void onSubscribe(UniSubscription subscription) {
                            }

                            @Override
                            public void onItem(SecurityIdentity identity) {
                                if (identity == null || identity.isAnonymous()) {
                                    result.setAuthed(false);
                                    return;
                                }
                                session.setAttribute(IDENTITY, identity);
                                result.setAuthed(true);
                            }

                            @Override
                            public void onFailure(Throwable failure) {
                                log.debugf(failure, "SSH password authentication failed for %s", username);
                                result.setAuthed(false);
                            }
                        });
                throw result;
            }
        };
    }

    /**
     * Lets in the clients whose key the delegate accepts. Their identity only carries the user name they gave, with
     * no role.
     */
    static PublickeyAuthenticator publicKey(PublickeyAuthenticator delegate) {
        return new PublickeyAuthenticator() {
            @Override
            public boolean authenticate(String username, PublicKey key, ServerSession session) {
                if (!delegate.authenticate(username, key, session)) {
                    return false;
                }
                session.setAttribute(IDENTITY, QuarkusSecurityIdentity.builder()
                        .setPrincipal(new QuarkusPrincipal(username))
                        .build());
                return true;
            }
        };
    }
}
