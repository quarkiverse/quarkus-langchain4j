package io.quarkiverse.langchain4j.chatscopes.ssh.internal;

import java.util.regex.Pattern;

/**
 * ANSI escape sequences, as used to color a prompt.
 */
final class Ansi {

    /**
     * CSI sequences, such as colors {@code ESC[32m}, OSC sequences, such as a window title, and the other two
     * character escapes.
     */
    private static final Pattern ESCAPE = Pattern.compile(
            "\u001B\\[[0-?]*[ -/]*[@-~]|\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|\u001B[@-Z\\\\-_]");

    private Ansi() {
    }

    /**
     * @return the text without its escape sequences, what the terminal shows of it
     */
    static String strip(String text) {
        if (text.indexOf('\u001B') < 0) {
            return text;
        }
        return ESCAPE.matcher(text).replaceAll("").replace("\u001B", "");
    }
}
