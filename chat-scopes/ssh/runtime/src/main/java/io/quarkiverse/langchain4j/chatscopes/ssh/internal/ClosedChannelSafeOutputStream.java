package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.io.EOFException;
import java.io.IOException;

import org.apache.sshd.common.future.CloseFuture;
import org.apache.sshd.common.future.SshFutureListener;
import org.apache.sshd.common.io.AbstractIoWriteFuture;
import org.apache.sshd.common.io.IoOutputStream;
import org.apache.sshd.common.io.IoWriteFuture;
import org.apache.sshd.common.util.buffer.Buffer;

/**
 * The output of a channel, where writes are dropped once the channel is closing.
 * <p>
 * The termd command retries a write until the whole buffer is written, ignoring the {@link EOFException} of a closing
 * channel. A route still writing when the client disconnects would then spin forever. Dropping the data ends the
 * retries: there is nobody to read it anyway.
 */
final class ClosedChannelSafeOutputStream implements IoOutputStream {

    private final IoOutputStream delegate;

    ClosedChannelSafeOutputStream(IoOutputStream delegate) {
        this.delegate = delegate;
    }

    @Override
    public IoWriteFuture writeBuffer(Buffer buffer) throws IOException {
        if (delegate.isClosing() || delegate.isClosed()) {
            return drop(buffer);
        }
        try {
            return delegate.writeBuffer(buffer);
        } catch (EOFException e) {
            return drop(buffer);
        }
    }

    private IoWriteFuture drop(Buffer buffer) {
        buffer.rpos(buffer.wpos());
        return AbstractIoWriteFuture.fulfilled(this, Boolean.TRUE);
    }

    @Override
    public CloseFuture close(boolean immediately) {
        return delegate.close(immediately);
    }

    @Override
    public void addCloseFutureListener(SshFutureListener<CloseFuture> listener) {
        delegate.addCloseFutureListener(listener);
    }

    @Override
    public void removeCloseFutureListener(SshFutureListener<CloseFuture> listener) {
        delegate.removeCloseFutureListener(listener);
    }

    @Override
    public boolean isClosed() {
        return delegate.isClosed();
    }

    @Override
    public boolean isClosing() {
        return delegate.isClosing();
    }
}
