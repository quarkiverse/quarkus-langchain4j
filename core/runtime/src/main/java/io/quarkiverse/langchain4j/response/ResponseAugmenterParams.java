package io.quarkiverse.langchain4j.response;

import java.util.Map;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.rag.AugmentationResult;

/**
 * Represents the parameter passed to {@link AiResponseAugmenter} methods.
 *
 * @param userMessage the user message, cannot be {@code null}. It is empty for an invocation that was resumed after
 *        the approval of its tool calls, if the chat memory does not hold its user message any more
 * @param memory the memory, can be {@code null} or empty
 * @param augmentationResult the augmentation result, can be {@code null}
 * @param userMessageTemplate the user message template, cannot be {@code null}
 * @param variables the variable to be used with userMessageTemplate, cannot be {@code null}
 */
public record ResponseAugmenterParams(UserMessage userMessage, ChatMemory memory,
        AugmentationResult augmentationResult, String userMessageTemplate,
        Map<String, Object> variables) {

}
