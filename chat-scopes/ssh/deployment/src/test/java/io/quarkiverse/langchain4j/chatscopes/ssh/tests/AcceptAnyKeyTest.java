package io.quarkiverse.langchain4j.chatscopes.ssh.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.security.KeyPair;
import java.time.Duration;
import java.util.function.Supplier;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.KeyIdentityProvider;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ssh.SshSession;
import io.quarkiverse.langchain4j.chatscopes.ssh.internal.SshChatRouteServer;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.test.QuarkusExtensionTest;

/**
 * With accept-any-key, a client is let in with a key the server has never seen, and no other login method is needed.
 */
public class AcceptAnyKeyTest {

    @RegisterExtension
    static final QuarkusExtensionTest unitTest = new QuarkusExtensionTest()
            .setArchiveProducer(new Supplier<JavaArchive>() {
                @Override
                public JavaArchive get() {
                    return ShrinkWrap.create(JavaArchive.class).addClasses(Bot.class);
                }
            })
            .overrideConfigKey("quarkus.chatroutes.ssh.port", "0")
            .overrideConfigKey("quarkus.chatroutes.ssh.host", "127.0.0.1")
            .overrideConfigKey("quarkus.chatroutes.ssh.accept-any-key", "true");

    @ApplicationScoped
    public static class Bot {

        @Inject
        SecurityIdentity identity;

        @ChatRoute("bot")
        public String chat(@UserMessage String userMessage, SshSession ssh) {
            return identity.getPrincipal().getName() + "@" + ssh.username() + " said: " + userMessage;
        }
    }

    @Inject
    SshChatRouteServer server;

    @Test
    public void anyKeyIsAccepted() throws Exception {
        SshClient client = SshClient.setUpDefaultClient();
        // only the key generated here, never the keys of the user running the test
        client.setKeyIdentityProvider(KeyIdentityProvider.EMPTY_KEYS_PROVIDER);
        client.start();
        try {
            for (String user : new String[] { "carol", "dave" }) {
                KeyPair keyPair = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256);
                try (ClientSession session = client.connect(user, "127.0.0.1", server.port())
                        .verify(Duration.ofSeconds(10)).getSession()) {
                    session.addPublicKeyIdentity(keyPair);
                    session.auth().verify(Duration.ofSeconds(10));
                    assertEquals(user + "@" + user + " said: Hello\r\n", session.executeRemoteCommand("Hello"));
                }
            }
        } finally {
            client.stop();
        }
    }
}
