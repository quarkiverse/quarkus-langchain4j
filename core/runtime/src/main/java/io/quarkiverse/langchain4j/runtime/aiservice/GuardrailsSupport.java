package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import jakarta.enterprise.inject.spi.CDI;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.guardrail.ChatExecutor;
import dev.langchain4j.guardrail.GuardrailRequestParams;
import dev.langchain4j.guardrail.InputGuardrailRequest;
import dev.langchain4j.guardrail.OutputGuardrailException;
import dev.langchain4j.guardrail.OutputGuardrailRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.service.guardrail.GuardrailService;
import io.quarkiverse.langchain4j.guardrails.NoopChatExecutor;
import io.quarkiverse.langchain4j.guardrails.OutputTokenAccumulator;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent.AccumulatedResponseEvent;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent.ChatEventType;
import io.smallrye.mutiny.Multi;

public class GuardrailsSupport {
    static UserMessage executeInputGuardrails(GuardrailService guardrailService, UserMessage userMessage,
            AiServiceMethodCreateInfo methodCreateInfo, GuardrailRequestParams guardrailRequestParams) {
        var um = userMessage;

        if (guardrailService.hasInputGuardrails(methodCreateInfo)) {
            var request = InputGuardrailRequest.builder()
                    .userMessage(userMessage)
                    .commonParams(guardrailRequestParams)
                    .build();

            um = guardrailService.executeGuardrails(methodCreateInfo, request);
        }

        return um;
    }

    static <T> T executeOutputGuardrails(GuardrailService guardrailService, AiServiceMethodCreateInfo methodCreateInfo,
            ChatResponse response, ChatExecutor chatExecutor, GuardrailRequestParams guardrailRequestParams) {

        T result = null;

        if (guardrailService.hasOutputGuardrails(methodCreateInfo)) {
            var chatMemory = new OutputGuardrailChatMemory((CommittableChatMemory) guardrailRequestParams.chatMemory());
            var request = OutputGuardrailRequest.builder()
                    .responseFromLLM(response)
                    .chatExecutor(chatExecutor)
                    .requestParams(guardrailRequestParams.toBuilder().chatMemory(chatMemory).build())
                    .build();

            boolean rejectedAnswerRemoved = false;
            try {
                result = guardrailService.executeGuardrails(methodCreateInfo, request);
            } catch (OutputGuardrailException e) {
                rejectedAnswerRemoved = e.result() != null && e.result().shouldRemoveViolatingMessage();
                throw e;
            } finally {
                chatMemory.complete(rejectedAnswerRemoved);
            }
        }

        return result;
    }

    static boolean isOutputGuardrailRetry(Throwable t) {
        return (t instanceof OutputGuardrailException) &&
                t.getMessage().toLowerCase().contains("the guardrails have reached the maximum number of retries.");
    }

    static class OutputGuardrailStreamingMapper
            implements Function<Object, Object> {
        private final GuardrailService guardrailService;
        private final AiServiceMethodCreateInfo methodCreateInfo;
        private final boolean isStringMulti;
        private final GuardrailRequestParams guardrailRequestParams;

        OutputGuardrailStreamingMapper(GuardrailService guardrailService, AiServiceMethodCreateInfo methodCreateInfo,
                GuardrailRequestParams guardrailRequestParams, boolean isStringMulti) {
            this.guardrailService = guardrailService;
            this.methodCreateInfo = methodCreateInfo;
            this.isStringMulti = isStringMulti;
            this.guardrailRequestParams = guardrailRequestParams;
        }

        private Object apply(ChatEvent chunk) {
            if (chunk.getEventType() == ChatEventType.AccumulatedResponse) {
                var accumulatedChunk = (ChatEvent.AccumulatedResponseEvent) chunk;
                var metadata = accumulatedChunk.getMetadata();
                var guardrailResult = executeOutputGuardrails(
                        guardrailService,
                        methodCreateInfo,
                        ChatResponse.builder()
                                .aiMessage(AiMessage.from(accumulatedChunk.getMessage()))
                                .build(),
                        new NoopChatExecutor(),
                        guardrailRequestParams);

                if (guardrailResult instanceof ChatResponse) {
                    String message = ((ChatResponse) guardrailResult).aiMessage().text();
                    return isStringMulti ? message : new AccumulatedResponseEvent(message, metadata);
                } else if (guardrailResult instanceof String) {
                    return isStringMulti ? (String) guardrailResult
                            : new AccumulatedResponseEvent((String) guardrailResult, metadata);
                } else if (guardrailResult != null) {
                    return isStringMulti ? guardrailResult.toString()
                            : new AccumulatedResponseEvent(guardrailResult.toString(), metadata);
                }
            }

            return chunk;
        }

        private Object apply(String chunk) {
            var guardrailResult = executeOutputGuardrails(
                    guardrailService,
                    methodCreateInfo,
                    ChatResponse.builder()
                            .aiMessage(AiMessage.from(chunk))
                            .build(),
                    new NoopChatExecutor(),
                    guardrailRequestParams);

            if (guardrailResult instanceof ChatResponse) {
                return ((ChatResponse) guardrailResult).aiMessage().text();
            } else if (guardrailResult instanceof String) {
                return (String) guardrailResult;
            } else if (guardrailResult != null) {
                // TODO is this really needed
                return guardrailResult.toString();
            }

            return chunk;
        }

        @Override
        public Object apply(Object chunk) {
            if (chunk instanceof ChatEvent) {
                return apply((ChatEvent) chunk);
            } else if (chunk instanceof String) {
                return apply((String) chunk);
            }

            return chunk;
        }
    }

    private static class ChatResponseAccumulator {
        private final StringBuilder stringBuilder;
        private ChatResponseMetadata metadata;
        private ChatEvent suspension;

        ChatResponseAccumulator() {
            this.stringBuilder = new StringBuilder();
            this.metadata = null;
        }

    }

    /**
     * Accumulates the partial responses of a stream into what the output guardrails are applied to.
     * <p>
     * A stream that ends with tool calls to approve has no response to guard yet: the
     * {@link ChatEvent.ToolApprovalRequestedEvent} is passed on as it is, as a blocking method returns its suspended
     * result before the output guardrails. The guardrails are applied to the response of the resumed invocation.
     */
    public static Multi<ChatEvent> accumulate(Multi<ChatEvent> upstream,
            AiServiceMethodCreateInfo methodCreateInfo) {
        OutputTokenAccumulator accumulator;
        synchronized (AiServiceMethodImplementationSupport.class) {
            accumulator = methodCreateInfo.getOutputTokenAccumulator();
            if (accumulator == null) {
                String cn = methodCreateInfo.getOutputTokenAccumulatorClassName();
                if (cn == null) {
                    return upstream.collect()
                            .in(ChatResponseAccumulator::new, (chatResponseAccumulator, chatEvent) -> {
                                if (chatEvent
                                        .getEventType() == ChatEventType.PartialResponse) {
                                    chatResponseAccumulator.stringBuilder.append(
                                            ((ChatEvent.PartialResponseEvent) chatEvent)
                                                    .getChunk());
                                }
                                if (chatEvent
                                        .getEventType() == ChatEventType.Completed) {
                                    chatResponseAccumulator.metadata = ((ChatEvent.ChatCompletedEvent) chatEvent)
                                            .getChatResponse().metadata();
                                }
                                if (chatEvent
                                        .getEventType() == ChatEventType.ToolApprovalRequested) {
                                    chatResponseAccumulator.suspension = chatEvent;
                                }
                            })
                            .map(acc -> acc.suspension != null ? acc.suspension
                                    : new AccumulatedResponseEvent(
                                            acc.stringBuilder.toString(), acc.metadata))
                            .toMulti();
                }
                try {
                    Class<? extends OutputTokenAccumulator> clazz = Class
                            .forName(cn, true, Thread.currentThread().getContextClassLoader())
                            .asSubclass(OutputTokenAccumulator.class);
                    accumulator = CDI.current().select(clazz).get();
                    methodCreateInfo.setOutputTokenAccumulator(accumulator);
                } catch (Exception e) {
                    throw new RuntimeException(
                            "Could not find " + OutputTokenAccumulator.class.getSimpleName() + " implementation class: " + cn,
                            e);
                }
            }
        }
        var actual = accumulator;
        AtomicReference<ChatResponseMetadata> metadataAtomicReference = new AtomicReference<>();
        AtomicReference<ChatEvent> suspension = new AtomicReference<>();
        Multi<ChatEvent> accumulated = upstream.invoke(it -> {
            if (it.getEventType() == ChatEvent.ChatEventType.Completed) {
                metadataAtomicReference.set(((ChatEvent.ChatCompletedEvent) it)
                        .getChatResponse().metadata());
            }
            if (it.getEventType() == ChatEvent.ChatEventType.ToolApprovalRequested) {
                suspension.set(it);
            }
        }).filter(it -> it.getEventType() == ChatEvent.ChatEventType.PartialResponse)
                .map(it -> ((ChatEvent.PartialResponseEvent) it).getChunk())
                .plug(actual::accumulate)
                .map(s -> new ChatEvent.AccumulatedResponseEvent(s,
                        Optional.ofNullable(metadataAtomicReference.get()).orElse(ChatResponseMetadata.builder().build())));
        // the tool calls to approve end the stream, after what the accumulator still had to emit
        Multi<ChatEvent> suspensionAtTheEnd = Multi.createFrom().deferred(new Supplier<Multi<? extends ChatEvent>>() {
            @Override
            public Multi<? extends ChatEvent> get() {
                ChatEvent event = suspension.getAndSet(null);
                if (event == null) {
                    return Multi.createFrom().empty();
                }
                return Multi.createFrom().item(event);
            }
        });
        return Multi.createBy().concatenating().streams(accumulated, suspensionAtTheEnd);

    }
}
