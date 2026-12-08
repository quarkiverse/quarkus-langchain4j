package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import org.apache.sshd.common.io.IoOutputStream;

import io.termd.core.ssh.TtyCommand;
import io.termd.core.tty.TtyConnection;

/**
 * The termd command of a shell or of a one shot command.
 * <p>
 * When the client sends the end of its input, SSHD closes the data receiver of the channel, and the termd command
 * then ends the session at once, with exit status 0. That loses the answer of a route still running, as with
 * {@code ssh host "question" < /dev/null}, so the end of the input is handed to {@code inputEnd} instead.
 * <p>
 * Writes to a channel that is closing are dropped, see {@link ClosedChannelSafeOutputStream}.
 */
class ChatTtyCommand extends TtyCommand {

    private final Runnable inputEnd;

    ChatTtyCommand(Consumer<TtyConnection> handler, Runnable inputEnd) {
        super(StandardCharsets.UTF_8, handler);
        this.inputEnd = inputEnd;
    }

    @Override
    public void setIoOutputStream(IoOutputStream out) {
        super.setIoOutputStream(new ClosedChannelSafeOutputStream(out));
    }

    /**
     * Called by SSHD when the input of the client ends, and by the plain {@code close()} of the termd connection, so
     * the session must be closed with {@code TtyConnection.close(int)}, as {@link ShellTtyConnection} and
     * {@link SshCommand} do.
     */
    @Override
    public void close() {
        inputEnd.run();
    }
}
