package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.util.concurrent.Callable;

import org.jboss.logging.Logger;

import io.quarkiverse.langchain4j.chatscopes.ssh.SshSession;
import io.quarkus.security.identity.SecurityIdentity;
import io.vertx.core.AsyncResult;
import io.vertx.core.Context;
import io.vertx.core.Handler;
import io.vertx.ext.shell.term.SignalHandler;
import io.vertx.ext.shell.term.Term;

/**
 * An interactive SSH shell session: one conversation, where each line the user types invokes the current chat route.
 * <p>
 * The terminal is driven on its Vert.x event loop context, with line editing and history from the Vert.x shell
 * readline. Chat routes block, so they run on a worker thread, one line at a time. The session ends with
 * {@value #EXIT}, {@value #QUIT}, Ctrl-D on an empty line or Ctrl-C.
 */
class SshShell {

    private static final Logger log = Logger.getLogger(SshShell.class);

    static final String EXIT = "/exit";
    static final String QUIT = "/quit";

    private final Term term;
    private final ShellTtyConnection conn;
    private final Context context;
    private final SshChatRouteHandler handler;
    private final ShellText text;
    private final SshSession session;
    private final SecurityIdentity identity;
    private final TerminalWriter out;
    private final Conversation conversation = new Conversation();
    /**
     * The prompt set by the last {@code PromptChange}, null for the configured one.
     */
    private String customPrompt;
    private boolean running;
    private boolean inputEnded;
    private boolean closed;

    SshShell(Term term, ShellTtyConnection conn, Context context, SshChatRouteHandler handler, ShellText text,
            SshSession session,
            SecurityIdentity identity) {
        this.term = term;
        this.conn = conn;
        this.context = context;
        this.handler = handler;
        this.text = text;
        this.session = session;
        this.identity = identity;
        this.out = new TerminalWriter(term.type() != null) {
            @Override
            protected void write(String data) {
                term.write(data);
            }
        };
    }

    /**
     * Called on the context of the terminal.
     */
    void start() {
        term.closeHandler(new Handler<Void>() {
            @Override
            public void handle(Void ignored) {
                onClose();
            }
        });
        // Ctrl-C ends the session: an interrupt event while a route answers, a key typed at the prompt
        term.interruptHandler(new SignalHandler() {
            @Override
            public boolean deliver(int key) {
                interrupt();
                return true;
            }
        });
        conn.interruptHandler(new Runnable() {
            @Override
            public void run() {
                interrupt();
            }
        });
        if (text.greeting() != null) {
            // its ANSI escape sequences are only written to a terminal
            out.line(term.type() != null ? text.greeting() : Ansi.strip(text.greeting()));
        }
        prompt();
    }

    private void prompt() {
        if (closed) {
            return;
        }
        String current = customPrompt == null || customPrompt.isBlank() ? text.prompt()
                : customPrompt.stripTrailing();
        // the readline gets the prompt without its ANSI escape sequences, the connection writes them
        String plain = Ansi.strip(current) + " ";
        conn.styledPrompt(plain, term.type() != null ? current + " " : null);
        term.readline(plain, new Handler<String>() {
            @Override
            public void handle(String line) {
                onLine(ShellTtyConnection.restore(line));
            }
        });
    }

    private void onLine(String line) {
        // null on Ctrl-D with an empty line
        if (line == null) {
            term.close();
            return;
        }
        String trimmed = line.strip();
        if (trimmed.equals(EXIT) || trimmed.equals(QUIT)) {
            term.close();
            return;
        }
        if (trimmed.isEmpty()) {
            prompt();
            return;
        }
        running = true;
        context.executeBlocking(new Callable<SshConnectorContext>() {
            @Override
            public SshConnectorContext call() {
                return handler.chat(conversation.scopeId, session, identity, trimmed, out);
            }
        }, false).onComplete(new Handler<AsyncResult<SshConnectorContext>>() {
            @Override
            public void handle(AsyncResult<SshConnectorContext> result) {
                running = false;
                if (result.succeeded()) {
                    SshConnectorContext ctx = result.result();
                    conversation.update(ctx);
                    if (ctx.promptChanged()) {
                        customPrompt = ctx.prompt();
                    }
                    if (ctx.failure() != null) {
                        out.line("The chat route failed: " + ctx.failure(), TerminalWriter.RED);
                    }
                } else {
                    log.errorf(result.cause(), "Chat route failed for the SSH session of %s", session.username());
                    out.line("The chat route failed", TerminalWriter.RED);
                }
                if (closed) {
                    end();
                } else if (inputEnded) {
                    term.close();
                } else {
                    prompt();
                }
            }
        });
    }

    /**
     * Ctrl-C. Called on the event loop of the terminal.
     */
    private void interrupt() {
        // only written when no route writes from its worker
        if (!running) {
            term.write("^C\n");
        }
        term.close();
    }

    /**
     * The client sent the end of its input, as when lines are piped to {@code ssh}. The session is closed once the
     * route running, if any, completes. Called from an I/O thread.
     */
    void inputEnded() {
        context.runOnContext(new Handler<Void>() {
            @Override
            public void handle(Void ignored) {
                inputEnded = true;
                if (!running) {
                    term.close();
                }
            }
        });
    }

    private void onClose() {
        closed = true;
        // a route still running ends the conversation when it completes
        if (!running) {
            end();
        }
    }

    private void end() {
        String topScopeId = conversation.topScopeId;
        conversation.topScopeId = null;
        if (topScopeId == null) {
            return;
        }
        // destroying the scope runs the @PreDestroy callbacks of its beans, which may block
        context.executeBlocking(new Callable<Void>() {
            @Override
            public Void call() {
                handler.end(topScopeId);
                return null;
            }
        }, false);
    }
}
