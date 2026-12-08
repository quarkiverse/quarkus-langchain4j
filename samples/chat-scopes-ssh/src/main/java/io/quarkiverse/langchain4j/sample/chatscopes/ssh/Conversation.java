package io.quarkiverse.langchain4j.sample.chatscopes.ssh;

import io.quarkiverse.langchain4j.chatscopes.ChatScoped;

/**
 * State of one conversation. Each SSH session is its own conversation, so each one gets its own instance, which is
 * destroyed when the session ends.
 */
@ChatScoped
public class Conversation {

    private int lines;

    public int next() {
        return ++lines;
    }
}
