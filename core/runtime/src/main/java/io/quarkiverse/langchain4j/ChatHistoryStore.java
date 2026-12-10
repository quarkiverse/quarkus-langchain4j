package io.quarkiverse.langchain4j;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.invocation.InvocationContext;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;

/**
 * SPI that users implement to record the conversation history
 * of AI service methods annotated with {@link RecordChatHistory}.
 * <p>
 * Every callback receives the {@link InvocationContext} of the turn: the memory id
 * ({@code chatMemoryId()}), the invocation id, the AI service method and the
 * {@code invocationParameters()} the caller passed in, which is the place to carry
 * per-request data such as a user id or a bearer token.
 * <p>
 * Callbacks may run on a worker or Mutiny thread, where request-scoped state may not
 * be active: read what you need from the {@link InvocationContext}, not from the
 * current request.
 * <p>
 * Every turn that records a user message ends with exactly one terminal callback:
 * {@link #onCompleted(InvocationContext)} on success (preceded by
 * {@link #onAgentMessage(InvocationContext, String)} when the agent produced text),
 * {@link #onCancelled(InvocationContext, String)} when the subscriber cancels, or
 * {@link #onError(InvocationContext, Throwable, String)} on failure.
 * <p>
 * The agent message is the final model response after output guardrails and before any
 * {@code @ResponseAugmenter}, for synchronous and streaming methods alike. For a
 * {@code Multi}, it is the text streamed to the subscriber, which includes any text the
 * model streamed before calling a tool.
 */
public interface ChatHistoryStore {

    /**
     * Called before the model is invoked, with the user message that will be sent to it,
     * including any multimodal content.
     *
     * @param context the invocation context of the turn
     * @param userMessage the user message
     */
    void onUserMessage(InvocationContext context, UserMessage userMessage);

    /**
     * Called when the agent response is fully available. For streaming responses this is
     * called once at the end with the accumulated text. Not called when a tool that returns
     * immediately ends the turn without a final model response.
     *
     * @param context the invocation context of the turn
     * @param agentMessage the text of the agent response
     */
    void onAgentMessage(InvocationContext context, String agentMessage);

    /**
     * Called for each text chunk of a streaming agent response as it is produced.
     * Not called for synchronous responses.
     *
     * @param context the invocation context of the turn
     * @param chunk the text chunk produced by the model
     */
    default void onAgentPartial(InvocationContext context, String chunk) {
    }

    /**
     * Called for every event of a {@code Multi<ChatEvent>} response, including tool calls and
     * tool results. Not called for the other return types.
     *
     * @param context the invocation context of the turn
     * @param event the event emitted to the subscriber
     */
    default void onAgentEvent(InvocationContext context, ChatEvent event) {
    }

    /**
     * Called when the turn finished successfully.
     *
     * @param context the invocation context of the turn
     */
    default void onCompleted(InvocationContext context) {
    }

    /**
     * Called when a streaming response is cancelled by the subscriber before completion.
     *
     * @param context the invocation context of the turn
     * @param partialAgentMessage the agent response accumulated so far
     */
    default void onCancelled(InvocationContext context, String partialAgentMessage) {
    }

    /**
     * Called when the turn fails after the user message was recorded.
     *
     * @param context the invocation context of the turn
     * @param error the failure that occurred
     * @param partialAgentMessage the agent response accumulated so far (may be empty)
     */
    default void onError(InvocationContext context, Throwable error, String partialAgentMessage) {
    }
}
