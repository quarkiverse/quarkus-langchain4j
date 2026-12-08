package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import io.termd.core.tty.TtyConnection;
import io.termd.core.tty.TtyEvent;
import io.termd.core.util.Helper;
import io.termd.core.util.Vector;

/**
 * The connection of a shell.
 * <ul>
 * <li>It always tells a usable terminal size. Some clients report a terminal 0 columns wide, as {@code ssh -tt} does
 * when its input is not a terminal, and the termd readline fails on it.</li>
 * <li>It writes prompts colored with ANSI escape sequences, which the termd readline cannot handle.</li>
 * <li>It reports Ctrl-C typed at the prompt. The termd readline turns the interrupt events off while it reads a
 * line, and handles Ctrl-C itself by clearing the line.</li>
 * </ul>
 */
class ShellTtyConnection implements TtyConnection {

    static final Vector DEFAULT_SIZE = new Vector(80, 24);

    private static final int CTRL_C = 3;

    private final TtyConnection delegate;
    private Runnable interruptHandler;
    private Consumer<int[]> stdinHandler;
    private volatile int[][] styledPrompt;

    ShellTtyConnection(TtyConnection delegate) {
        this.delegate = delegate;
    }

    @Override
    public Vector size() {
        Vector size = delegate.size();
        if (size == null || size.x() <= 0 || size.y() <= 0) {
            return DEFAULT_SIZE;
        }
        return size;
    }

    @Override
    public long lastAccessedTime() {
        return delegate.lastAccessedTime();
    }

    @Override
    public Charset inputCharset() {
        return delegate.inputCharset();
    }

    @Override
    public Charset outputCharset() {
        return delegate.outputCharset();
    }

    @Override
    public String terminalType() {
        return delegate.terminalType();
    }

    @Override
    public Consumer<String> getTerminalTypeHandler() {
        return delegate.getTerminalTypeHandler();
    }

    @Override
    public void setTerminalTypeHandler(Consumer<String> handler) {
        delegate.setTerminalTypeHandler(handler);
    }

    @Override
    public Consumer<Vector> getSizeHandler() {
        return delegate.getSizeHandler();
    }

    @Override
    public void setSizeHandler(Consumer<Vector> handler) {
        delegate.setSizeHandler(handler);
    }

    @Override
    public BiConsumer<TtyEvent, Integer> getEventHandler() {
        return delegate.getEventHandler();
    }

    @Override
    public void setEventHandler(BiConsumer<TtyEvent, Integer> handler) {
        delegate.setEventHandler(handler);
    }

    /**
     * @param handler called instead of the stdin handler when the user types Ctrl-C and the interrupt event is off
     */
    void interruptHandler(Runnable handler) {
        this.interruptHandler = handler;
    }

    /**
     * @return the handler as it was set, the Vert.x terminal compares it with its own
     */
    @Override
    public Consumer<int[]> getStdinHandler() {
        return stdinHandler;
    }

    @Override
    public void setStdinHandler(Consumer<int[]> handler) {
        stdinHandler = handler;
        if (handler == null) {
            delegate.setStdinHandler(null);
            return;
        }
        delegate.setStdinHandler(new Consumer<int[]>() {
            @Override
            public void accept(int[] codePoints) {
                Runnable interrupt = interruptHandler;
                if (interrupt != null && contains(codePoints, CTRL_C)) {
                    interrupt.run();
                    return;
                }
                handler.accept(codePoints);
            }
        });
    }

    private static boolean contains(int[] codePoints, int codePoint) {
        for (int c : codePoints) {
            if (c == codePoint) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Consumer<int[]> stdoutHandler() {
        Consumer<int[]> out = delegate.stdoutHandler();
        int[][] prompt = styledPrompt;
        if (prompt == null || out == null) {
            return out;
        }
        return new Consumer<int[]>() {
            @Override
            public void accept(int[] codePoints) {
                // the readline writes its prompt in one go
                out.accept(Arrays.equals(codePoints, prompt[0]) ? prompt[1] : codePoints);
            }
        };
    }

    /**
     * Sets the prompt of the next readline, which holds ANSI escape sequences. The termd readline cannot hold them:
     * it is given the prompt without them, and the prompt is written with them.
     *
     * @param plain the prompt the readline is given
     * @param styled the prompt written to the terminal, null to write the plain one
     */
    void styledPrompt(String plain, String styled) {
        styledPrompt = styled == null || styled.equals(plain) ? null
                : new int[][] { Helper.toCodePoints(plain), Helper.toCodePoints(styled) };
    }

    @Override
    public void setCloseHandler(Consumer<Void> closeHandler) {
        delegate.setCloseHandler(closeHandler);
    }

    @Override
    public Consumer<Void> getCloseHandler() {
        return delegate.getCloseHandler();
    }

    /**
     * Closes with an exit status: the plain close of the termd connection calls {@link ChatTtyCommand#close()}, which
     * only handles the end of the client input.
     */
    @Override
    public void close() {
        delegate.close(0);
    }

    @Override
    public void close(int exit) {
        delegate.close(exit);
    }

    @Override
    public void execute(Runnable task) {
        delegate.execute(task);
    }

    @Override
    public void schedule(Runnable task, long delay, TimeUnit unit) {
        delegate.schedule(task, delay, unit);
    }
}
