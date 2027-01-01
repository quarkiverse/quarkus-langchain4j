package io.quarkiverse.langchain4j;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;

/**
 * Starts a new AI service invocation using the messages already in chat memory.
 * The service sends the stored conversation to the model without appending a user message.
 * <p>
 * For example, an external API can record a user's click on an Accept button as a user message.
 * Once that message is visible in chat memory, call {@code resume(conversationId)} to process
 * it without adding a duplicate event or a synthetic prompt.
 *
 * <pre>
 * {
 *     &#64;code
 *     &#64;RegisterAiService
 *     interface Assistant {
 *         String chat(@MemoryId String conversationId, @UserMessage String message);
 *
 *         @ResumeConversation
 *         String resume(@MemoryId String conversationId);
 *     }
 * }
 * </pre>
 *
 * The annotated method must not define a user message. The selected chat memory must be
 * configured and non-empty. The caller is responsible for providing a message sequence
 * accepted by the model provider.
 * <p>
 * The service skips retrieval augmentation and input guardrails. Validate external input
 * before storing it. The service still handles tool calls, applies output guardrails and
 * updates chat memory. To resume an invocation waiting for tool approval, use a method
 * that takes a {@code ToolApprovalResponse}.
 */
@Retention(RUNTIME)
@Target(METHOD)
public @interface ResumeConversation {
}
