package io.quarkiverse.langchain4j.chatscopes.ssh;

import io.quarkiverse.langchain4j.chatscopes.EventType;

/**
 * Changes the prompt of the SSH shell, for the rest of the session or until the next change:
 *
 * <pre>
 * ctx.response().event(new PromptChange("flight>"));
 * </pre>
 *
 * A space is added after the prompt. An empty or null prompt brings back the default one, read from
 * {@code META-INF/ssh-prompt.txt}. The event can also be sent with a plain string,
 * {@code ctx.response().event(PromptChange.TYPE, "flight>")}. One shot commands have no prompt and ignore it.
 *
 * @param prompt the new prompt
 */
@EventType(PromptChange.TYPE)
public record PromptChange(String prompt) {

    /**
     * The event type.
     */
    public static final String TYPE = "PromptChange";

    public String toString() {
        return prompt;
    }
}
