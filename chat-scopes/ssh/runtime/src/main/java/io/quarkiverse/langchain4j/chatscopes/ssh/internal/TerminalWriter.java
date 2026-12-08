package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

/**
 * Writes what chat routes send to the terminal of an SSH session. Routes may send from any thread, a streaming
 * route for instance, so writes are serialized. Line feeds are turned into CRLF by the terminal.
 */
abstract class TerminalWriter {

    static final String DIM = "\u001b[2m";
    static final String RED = "\u001b[31m";
    private static final String RESET = "\u001b[0m";

    private final boolean ansi;
    private boolean midLine;

    /**
     * @param ansi whether colors are written, only when the client allocated a terminal
     */
    TerminalWriter(boolean ansi) {
        this.ansi = ansi;
    }

    /**
     * Writes to the terminal, a line feed is written as CRLF.
     */
    protected abstract void write(String data);

    synchronized void line(String text) {
        line(text, null);
    }

    synchronized void line(String text, String color) {
        endLine();
        String normalized = normalize(text);
        if (color != null && ansi) {
            write(color + normalized + RESET + "\n");
        } else {
            write(normalized + "\n");
        }
    }

    /**
     * Writes a part of a streamed message, the line is ended by the next message or when the route completes.
     */
    synchronized void chunk(String text) {
        if (text.isEmpty()) {
            return;
        }
        String normalized = normalize(text);
        write(normalized);
        midLine = !normalized.endsWith("\n");
    }

    synchronized void endLine() {
        if (midLine) {
            write("\n");
            midLine = false;
        }
    }

    private static String normalize(String text) {
        return text.replace("\r\n", "\n");
    }
}
