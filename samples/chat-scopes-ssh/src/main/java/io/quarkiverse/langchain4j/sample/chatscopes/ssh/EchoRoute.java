package io.quarkiverse.langchain4j.sample.chatscopes.ssh;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import dev.langchain4j.service.UserMessage;
import io.quarkiverse.langchain4j.chatscopes.ChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ChatRouteContext;
import io.quarkiverse.langchain4j.chatscopes.DefaultChatRoute;
import io.quarkiverse.langchain4j.chatscopes.ssh.PromptChange;
import io.quarkiverse.langchain4j.chatscopes.ssh.SshSession;
import io.quarkus.security.identity.SecurityIdentity;

/**
 * Echoes back each line typed in the SSH client, numbered within the conversation.
 * <p>
 * {@code prompt <text>} changes the prompt of the shell, and {@code prompt} alone brings back the default one.
 */
@ApplicationScoped
public class EchoRoute {

    static final String PROMPT_COMMAND = "prompt";

    @Inject
    Conversation conversation;

    @Inject
    SecurityIdentity identity;

    @Inject
    ChatRouteContext ctx;

    @ChatRoute("echo")
    @DefaultChatRoute
    public String echo(@UserMessage String userMessage, SshSession ssh) {
        if (userMessage.equals(PROMPT_COMMAND) || userMessage.startsWith(PROMPT_COMMAND + " ")) {
            return changePrompt(userMessage.substring(PROMPT_COMMAND.length()).strip());
        }
        return "#" + conversation.next() + " " + identity.getPrincipal().getName() + " (from " + ssh.remoteAddress()
                + ") said: " + userMessage;
    }

    private String changePrompt(String prompt) {
        // the SSH shell shows the new prompt once this route completes, an empty one brings back the default
        ctx.response().event(new PromptChange(prompt));
        return prompt.isEmpty() ? "Prompt reset" : "Prompt changed to " + prompt;
    }
}
