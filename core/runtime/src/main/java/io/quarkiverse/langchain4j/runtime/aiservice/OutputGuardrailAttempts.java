package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.OutputGuardrailException;
import dev.langchain4j.memory.ChatMemory;

/**
 * The attempts of one invocation of an AI service method that returns a {@code Multi} to get an answer that its output
 * guardrails accept.
 * <p>
 * A retry subscribes to the stream of the method again, which starts a new token stream. That token stream goes on with
 * the conversation that led to the rejected answer, so the tools that were called for that answer are not executed again.
 * After a reprompt, the model also gets the answer that was rejected and the message of the guardrail.
 * <p>
 * As for a blocking method, the accepted answer takes the place of the rejected ones in the chat memory: a rejected
 * answer is removed before the next attempt, and a reprompt is never added.
 */
final class OutputGuardrailAttempts {

    private final ChatMemory chatMemory;
    private List<ChatMessage> conversation;
    private List<ChatMessage> reprompt = List.of();
    private ToolExecutionDispatchingStreamingChatModel streamingChatModel;
    private final StringBuilder answer = new StringBuilder();
    private OutputGuardrailException rejection;

    /**
     * @param messagesToSend the messages that the first attempt sends to the model
     * @param chatMemory the chat memory of the invocation, or {@code null} if it has none
     */
    OutputGuardrailAttempts(List<ChatMessage> messagesToSend, ChatMemory chatMemory) {
        this.conversation = messagesToSend;
        this.chatMemory = chatMemory;
    }

    /**
     * Records what the output guardrails are about to validate, which is only a part of the answer when an accumulator
     * splits it.
     */
    void answered(String text) {
        answer.append(text);
    }

    void rejected(OutputGuardrailException rejection) {
        this.rejection = rejection;
    }

    /**
     * Starts an attempt.
     *
     * @param streamingChatModel the model that the token stream of this attempt calls
     * @return whether it follows an answer that the output guardrails rejected
     */
    boolean start(ToolExecutionDispatchingStreamingChatModel streamingChatModel) {
        boolean retry = rejection != null;
        if (retry) {
            continueConversation();
        }
        this.streamingChatModel = streamingChatModel;
        streamingChatModel.reprompt(reprompt);
        return retry;
    }

    private void continueConversation() {
        if (chatMemory != null) {
            new ImmediateFlushChatMemory(chatMemory).removeLastAnswer();
        }
        List<ChatMessage> messagesAfterTools = streamingChatModel.messagesAfterTools();
        if (messagesAfterTools != null) {
            conversation = withoutReprompt(messagesAfterTools);
        }
        Optional<String> message = rejection.result().getReprompt();
        reprompt = message.isPresent()
                ? List.of(AiMessage.from(answer.toString()), UserMessage.from(message.get()))
                : List.of();
        answer.setLength(0);
        rejection = null;
    }

    /**
     * Only the last rejected answer and its reprompt are sent, so the ones of the previous attempt are left out.
     */
    private List<ChatMessage> withoutReprompt(List<ChatMessage> messages) {
        List<ChatMessage> result = new ArrayList<>(messages.size());
        for (ChatMessage message : messages) {
            boolean ofReprompt = false;
            for (ChatMessage repromptMessage : reprompt) {
                ofReprompt |= message == repromptMessage;
            }
            if (!ofReprompt) {
                result.add(message);
            }
        }
        return result;
    }

    /**
     * The conversation so far, without the rejected answers and the reprompts.
     */
    List<ChatMessage> conversation() {
        return conversation;
    }

    /**
     * The messages that the attempt sends to the model first.
     */
    List<ChatMessage> messagesToSend() {
        if (reprompt.isEmpty()) {
            return conversation;
        }
        List<ChatMessage> messages = new ArrayList<>(conversation);
        messages.addAll(reprompt);
        return messages;
    }
}
