package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Any;
import jakarta.inject.Inject;

import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.netty.NettyIoServiceFactoryFactory;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.pubkey.AcceptAllPublickeyAuthenticator;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.command.CommandFactory;
import org.apache.sshd.server.config.keys.AuthorizedKeysAuthenticator;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.server.session.ServerSession;
import org.apache.sshd.server.shell.ShellFactory;
import org.jboss.logging.Logger;

import io.netty.channel.EventLoop;
import io.netty.util.concurrent.EventExecutor;
import io.quarkiverse.langchain4j.chatscopes.ssh.SshChatRoutesConfig;
import io.quarkiverse.langchain4j.chatscopes.ssh.SshSession;
import io.quarkus.arc.All;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.runtime.configuration.ConfigurationException;
import io.quarkus.security.identity.IdentityProvider;
import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.request.UsernamePasswordAuthenticationRequest;
import io.termd.core.readline.Keymap;
import io.termd.core.tty.TtyConnection;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;
import io.vertx.core.internal.ContextInternal;
import io.vertx.core.internal.VertxInternal;
import io.vertx.ext.shell.term.impl.Helper;
import io.vertx.ext.shell.term.impl.TermImpl;

/**
 * The SSH server chat routes are served on.
 * <p>
 * The SSH protocol is handled by Apache MINA SSHD running on the Netty event loops of the Quarkus Vert.x instance, the
 * terminal by the Vert.x shell, as the Vert.x shell SSH term server does. The server is set up here rather than with
 * that term server, because it neither supports public key authentication nor tells who logged in.
 */
@ApplicationScoped
public class SshChatRouteServer {

    private static final Logger log = Logger.getLogger(SshChatRouteServer.class);

    @Inject
    SshChatRoutesConfig config;

    @Inject
    SshChatRouteHandler handler;

    @Inject
    Vertx vertx;

    @Inject
    IdentityProviderManager identityProviderManager;

    @Inject
    @All
    @Any
    List<IdentityProvider<?>> identityProviders;

    private SshServer server;
    private Keymap keymap;
    private ShellText shellText;

    void start(@Observes StartupEvent event) throws IOException {
        if (!config.enabled()) {
            return;
        }
        boolean passwords = config.passwordAuthentication() && hasPasswordIdentityProvider();
        if (config.authorizedKeys().isEmpty() && !config.acceptAnyKey() && !passwords) {
            throw new ConfigurationException("Set quarkus.chatroutes.ssh.authorized-keys, or add a Quarkus Security "
                    + "identity provider for user names and passwords, to let users log in to the chat routes SSH "
                    + "server. Or set quarkus.chatroutes.ssh.enabled to false.");
        }
        if (config.acceptAnyKey()) {
            log.warn("quarkus.chatroutes.ssh.accept-any-key is enabled: the chat routes SSH server lets in any client "
                    + "with a public key, under whatever user name it gives. Do not use it in production.");
            if (config.authorizedKeys().isPresent()) {
                log.warnf("quarkus.chatroutes.ssh.authorized-keys (%s) is ignored because "
                        + "quarkus.chatroutes.ssh.accept-any-key is enabled", config.authorizedKeys().get());
            }
        }
        keymap = Helper.defaultKeymap();
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        shellText = ShellText.load(config, classLoader != null ? classLoader : SshChatRouteServer.class.getClassLoader());

        SshServer sshd = SshServer.setUpDefaultServer();
        sshd.setHost(config.host());
        sshd.setPort(config.port());
        sshd.setIoServiceFactoryFactory(
                new NettyIoServiceFactoryFactory(((VertxInternal) vertx).nettyEventLoopGroup()));
        if (config.hostKey().isPresent()) {
            sshd.setKeyPairProvider(new SimpleGeneratorHostKeyProvider(config.hostKey().get()));
        } else {
            log.info("quarkus.chatroutes.ssh.host-key is not set, the SSH host key changes at each start");
            sshd.setKeyPairProvider(new SimpleGeneratorHostKeyProvider());
        }
        if (config.idleTimeout().isPresent()) {
            CoreModuleProperties.IDLE_TIMEOUT.set(sshd, config.idleTimeout().get());
        }

        sshd.setPasswordAuthenticator(passwords ? SshAuthentication.password(identityProviderManager) : null);
        if (config.acceptAnyKey()) {
            sshd.setPublickeyAuthenticator(SshAuthentication.publicKey(AcceptAllPublickeyAuthenticator.INSTANCE));
        } else if (config.authorizedKeys().isPresent()) {
            sshd.setPublickeyAuthenticator(
                    SshAuthentication.publicKey(new AuthorizedKeysAuthenticator(config.authorizedKeys().get())));
        } else {
            sshd.setPublickeyAuthenticator(null);
        }
        sshd.setKeyboardInteractiveAuthenticator(null);
        sshd.setGSSAuthenticator(null);
        sshd.setHostBasedAuthenticator(null);

        sshd.setShellFactory(new ShellFactory() {
            @Override
            public Command createShell(ChannelSession channel) {
                AtomicReference<SshShell> shell = new AtomicReference<>();
                return new ChatTtyCommand(new Consumer<TtyConnection>() {
                    @Override
                    public void accept(TtyConnection conn) {
                        openShell(channel, conn, shell);
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        SshShell current = shell.get();
                        if (current != null) {
                            current.inputEnded();
                        }
                    }
                });
            }
        });
        sshd.setCommandFactory(new CommandFactory() {
            @Override
            public Command createCommand(ChannelSession channel, String command) {
                return new ChatTtyCommand(new Consumer<TtyConnection>() {
                    @Override
                    public void accept(TtyConnection conn) {
                        runCommand(channel, conn, command);
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        // the command is the whole input, the session ends when the route completes
                    }
                });
            }
        });

        sshd.start();
        server = sshd;
        log.infof("Chat routes are served over SSH on %s:%d", config.host(), sshd.getPort());
    }

    void stop(@Observes ShutdownEvent event) throws IOException {
        SshServer sshd = server;
        server = null;
        if (sshd != null) {
            sshd.stop(true);
        }
    }

    /**
     * @return the port the server listens on, -1 when it is not started
     */
    public int port() {
        SshServer sshd = server;
        return sshd != null ? sshd.getPort() : -1;
    }

    private void openShell(ChannelSession channel, TtyConnection conn, AtomicReference<SshShell> holder) {
        ContextInternal context = connectionContext();
        ShellTtyConnection shellConn = new ShellTtyConnection(conn);
        TermImpl term = new TermImpl(vertx, keymap, shellConn, context);
        SshShell shell = new SshShell(term, shellConn, context, handler, shellText, session(channel, conn),
                SshAuthentication.identity(channel.getSession()));
        holder.set(shell);
        context.runOnContext(new Handler<Void>() {
            @Override
            public void handle(Void ignored) {
                shell.start();
            }
        });
    }

    private void runCommand(ChannelSession channel, TtyConnection conn, String command) {
        Context context = connectionContext();
        new SshCommand(conn, context, handler, session(channel, conn),
                SshAuthentication.identity(channel.getSession()), command).start();
    }

    /**
     * A context on the event loop that does the I/O of the SSH connection, which is the current thread: the terminal
     * waits for each write to complete, so it must not be driven from another event loop, or two event loops could
     * wait on each other.
     */
    private ContextInternal connectionContext() {
        VertxInternal internal = (VertxInternal) vertx;
        for (EventExecutor executor : internal.nettyEventLoopGroup()) {
            if (executor.inEventLoop()) {
                return internal.contextBuilder()
                        .withEventLoop((EventLoop) executor)
                        .withClassLoader(SshChatRouteServer.class.getClassLoader())
                        .build();
            }
        }
        log.debugf("SSH session not opened from a Vert.x event loop, its terminal runs on a new one");
        return internal.createEventLoopContext();
    }

    private static SshSession session(ChannelSession channel, TtyConnection conn) {
        ServerSession session = channel.getServerSession();
        SocketAddress address = session.getClientAddress();
        String remote = address instanceof InetSocketAddress
                ? ((InetSocketAddress) address).getAddress().getHostAddress()
                : String.valueOf(address);
        return new SshSession(session.getUsername(), remote, conn.terminalType());
    }

    private boolean hasPasswordIdentityProvider() {
        for (IdentityProvider<?> provider : identityProviders) {
            if (UsernamePasswordAuthenticationRequest.class.equals(provider.getRequestType())) {
                return true;
            }
        }
        return false;
    }
}
