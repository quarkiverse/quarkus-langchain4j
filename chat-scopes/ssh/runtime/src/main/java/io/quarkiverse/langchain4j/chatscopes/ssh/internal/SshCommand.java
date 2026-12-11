package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.ssh.SshSession;
import io.quarkus.security.identity.SecurityIdentity;
import io.termd.core.tty.TtyConnection;
import io.termd.core.tty.TtyEvent;
import io.vertx.core.AsyncResult;
import io.vertx.core.Context;
import io.vertx.core.Handler;

/**
 * A one shot command, as in {@code ssh host "what is the weather today?"}: the command is the user message of a new
 * conversation, which ends as soon as the route completes. The exit status is 0, 1 when the route fails, or 130
 * when the user presses Ctrl-C.
 */
class SshCommand {

    private static final Logger log = Logger.getLogger(SshCommand.class);

    /**
     * The exit status of a command interrupted by Ctrl-C, as shells report it: 128 + SIGINT.
     */
    static final int INTERRUPTED = 130;

    private final TtyConnection conn;
    private final Context context;
    private final SshChatRouteHandler handler;
    private final SshSession session;
    private final SecurityIdentity identity;
    private final String command;
    private final TerminalWriter out;
    private final AtomicBoolean ended = new AtomicBoolean();

    SshCommand(TtyConnection conn, Context context, SshChatRouteHandler handler, SshSession session,
            SecurityIdentity identity, String command) {
        this.conn = conn;
        this.context = context;
        this.handler = handler;
        this.session = session;
        this.identity = identity;
        this.command = command;
        this.out = new TerminalWriter(conn.terminalType() != null) {
            @Override
            protected void write(String data) {
                conn.write(data);
            }
        };
    }

    void start() {
        String message = command.strip();
        if (message.isEmpty()) {
            end(1);
            return;
        }
        // Ctrl-C, when the client allocated a terminal with ssh -t, ends the command
        conn.setEventHandler(new BiConsumer<TtyEvent, Integer>() {
            @Override
            public void accept(TtyEvent event, Integer key) {
                if (event == TtyEvent.INTR) {
                    end(INTERRUPTED);
                }
            }
        });
        context.executeBlocking(new Callable<Integer>() {
            @Override
            public Integer call() {
                Conversation conversation = new Conversation();
                try {
                    SshConnectorContext ctx = handler.chat(null, session, identity, message, out);
                    conversation.update(ctx);
                    if (ctx.failure() != null) {
                        out.line("The chat route failed: " + ctx.failure(), TerminalWriter.RED);
                        return 1;
                    }
                    return 0;
                } finally {
                    handler.end(conversation.topScopeId);
                }
            }
        }, false).onComplete(new Handler<AsyncResult<Integer>>() {
            @Override
            public void handle(AsyncResult<Integer> result) {
                if (result.succeeded()) {
                    end(result.result());
                } else {
                    log.errorf(result.cause(), "Chat route failed for the SSH command of %s", session.username());
                    out.line("The chat route failed", TerminalWriter.RED);
                    end(1);
                }
            }
        });
    }

    /**
     * Ends the session once, the route completing after a Ctrl-C does not end it again.
     */
    private void end(int exitStatus) {
        if (ended.compareAndSet(false, true)) {
            conn.close(exitStatus);
        }
    }
}
