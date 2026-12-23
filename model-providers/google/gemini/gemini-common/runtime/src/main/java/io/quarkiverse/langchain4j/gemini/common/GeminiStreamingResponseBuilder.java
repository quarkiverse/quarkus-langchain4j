package io.quarkiverse.langchain4j.gemini.common;

import static dev.langchain4j.internal.Utils.isNullOrBlank;
import static dev.langchain4j.model.output.FinishReason.TOOL_EXECUTION;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.exception.ContentFilteredException;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import io.quarkiverse.langchain4j.gemini.common.GenerateContentResponse.Candidate;
import io.quarkiverse.langchain4j.gemini.common.GenerateContentResponse.Candidate.Part;
import io.quarkiverse.langchain4j.gemini.common.GenerateContentResponse.UsageMetadata;

/**
 * A builder class for constructing streaming responses from Gemini AI model.
 * This class accumulates partial responses and builds a final response.
 */
class GeminiStreamingResponseBuilder {

    private final StringBuilder contentBuilder;
    private final List<ToolExecutionRequest> functionCalls;

    private final AtomicReference<String> id = new AtomicReference<>();
    private final AtomicReference<String> modelName = new AtomicReference<>();
    private final AtomicReference<TokenUsage> tokenUsage = new AtomicReference<>();
    private final AtomicReference<FinishReason> finishReason = new AtomicReference<>();
    private final AtomicReference<ContentFilteredException> blocked = new AtomicReference<>();

    /**
     * Constructs a new GeminiStreamingResponseBuilder.
     */
    public GeminiStreamingResponseBuilder() {
        this.contentBuilder = new StringBuilder();
        this.functionCalls = new ArrayList<>();
    }

    /**
     * The text and the function calls carried by a single streamed frame, to be reported through
     * {@code onPartialResponse} and {@code onCompleteToolCall} respectively.
     */
    record TextAndTools(Optional<String> maybeText, List<ToolExecutionRequest> tools) {

        static final TextAndTools EMPTY = new TextAndTools(Optional.empty(), List.of());
    }

    /**
     * Appends a partial response to the builder.
     *
     * @param partialResponse the partial response from Gemini AI
     * @return the text of the partial response (empty if it carries no valid text) and the function calls it carries
     *         (empty if none) - Gemini sends each function call complete in one part, never argument by argument
     */
    public TextAndTools append(GenerateContentResponse partialResponse) {
        if (partialResponse == null) {
            return TextAndTools.EMPTY;
        }

        updateId(partialResponse);
        updateModelName(partialResponse);
        updateTokenUsage(partialResponse.usageMetadata());

        if (partialResponse.candidates() == null || partialResponse.candidates().isEmpty()) {
            // Gemini returns no candidates when the prompt is blocked; the reason is in promptFeedback instead
            if (partialResponse.promptFeedback() != null && partialResponse.promptFeedback().blockReason() != null) {
                finishReason.set(FinishReason.CONTENT_FILTER);
                blocked.set(GenerateContentResponseHandler.promptBlocked(partialResponse.promptFeedback()));
            }
            return TextAndTools.EMPTY;
        }

        Candidate firstCandidate = partialResponse.candidates().get(0);
        updateFinishReason(firstCandidate);

        Candidate.Content content = firstCandidate.content();
        if (content == null || content.parts() == null) {
            return TextAndTools.EMPTY;
        }

        AiMessage message = fromGPartsToAiMessage(content.parts());
        updateContentAndFunctionCalls(message);

        return new TextAndTools(Optional.ofNullable(message.text()),
                message.hasToolExecutionRequests() ? message.toolExecutionRequests() : List.of());
    }

    /**
     * Returns the exception describing why the prompt or the response was blocked, or {@code null} if it was not blocked.
     */
    public ContentFilteredException blockedException() {
        return blocked.get();
    }

    /**
     * Builds the complete response from all accumulated partial responses.
     *
     * @return a Response object containing the complete AiMessage, token usage,
     *         and finish reason
     */
    public ChatResponse build() {
        AiMessage aiMessage = createAiMessage();

        FinishReason finishReason = this.finishReason.get();
        if (aiMessage.hasToolExecutionRequests()) {
            finishReason = TOOL_EXECUTION;
        }

        return ChatResponse.builder()
                .aiMessage(aiMessage)
                .metadata(ChatResponseMetadata.builder()
                        .id(id.get())
                        .modelName(modelName.get())
                        .tokenUsage(tokenUsage.get())
                        .finishReason(finishReason)
                        .build())
                .build();
    }

    private void updateId(GenerateContentResponse response) {
        if (!isNullOrBlank(response.responseId())) {
            id.set(response.responseId());
        }
    }

    private void updateModelName(GenerateContentResponse response) {
        if (!isNullOrBlank(response.modelVersion())) {
            modelName.set(response.modelVersion());
        }
    }

    private void updateTokenUsage(UsageMetadata usageMetadata) {
        if (usageMetadata != null) {
            this.tokenUsage.set(GenerateContentResponseHandler.getTokenUsage(usageMetadata));
        }
    }

    private void updateFinishReason(Candidate candidate) {
        if (candidate.finishReason() != null) {
            this.finishReason.set(fromGFinishReasonToFinishReason(candidate.finishReason()));
            ContentFilteredException responseBlocked = GenerateContentResponseHandler
                    .responseBlocked(candidate.finishReason());
            if (responseBlocked != null) {
                blocked.set(responseBlocked);
            }
        }
    }

    private void updateContentAndFunctionCalls(AiMessage message) {
        Optional.ofNullable(message.text()).ifPresent(contentBuilder::append);
        if (message.hasToolExecutionRequests()) {
            functionCalls.addAll(message.toolExecutionRequests());
        }
    }

    private AiMessage createAiMessage() {
        String text = contentBuilder.toString();
        return AiMessage.builder()
                .text(text.isEmpty() ? null : text)
                .toolExecutionRequests(functionCalls)
                .build();
    }

    static AiMessage fromGPartsToAiMessage(List<Part> parts) {
        StringBuilder fullText = new StringBuilder();
        List<Part> functionCallParts = new ArrayList<>();

        for (Part part : parts) {
            String text = part.text();
            if (text != null && !text.isEmpty()) {
                if (!fullText.isEmpty()) {
                    fullText.append("\n\n");
                }
                fullText.append(text);
            }

            if (part.functionCall() != null) {
                functionCallParts.add(part);
            }
        }

        if (functionCallParts.isEmpty()) {
            return AiMessage.from(fullText.toString());
        }
        List<ToolExecutionRequest> toolExecutionRequests = new ArrayList<>(functionCallParts.size());
        for (Part functionCallPart : functionCallParts) {
            toolExecutionRequests.add(GenerateContentResponseHandler.toToolExecutionRequest(functionCallPart));
        }
        return AiMessage.builder()
                .text(fullText.isEmpty() ? null : fullText.toString())
                .toolExecutionRequests(toolExecutionRequests)
                .build();
    }

    static FinishReason fromGFinishReasonToFinishReason(
            io.quarkiverse.langchain4j.gemini.common.GenerateContentResponse.FinishReason geminiFinishReason) {
        switch (geminiFinishReason) {
            case STOP:
                return FinishReason.STOP;
            case BLOCKLIST:
            case PROHIBITED_CONTENT:
            case RECITATION:
            case SPII:
            case SAFETY:
            case LANGUAGE:
            case MODEL_ARMOR:
                return FinishReason.CONTENT_FILTER;
            case MAX_TOKENS:
                return FinishReason.LENGTH;
            case MALFORMED_FUNCTION_CALL:
            case FINISH_REASON_UNSPECIFIED:
            case OTHER:
                return FinishReason.OTHER;
            default:
                return FinishReason.OTHER;
        }
    }
}
