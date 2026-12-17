package io.quarkiverse.langchain4j.deployment;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Year;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;

import jakarta.enterprise.inject.Instance;

import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.jboss.jandex.DotName;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.decision.listener.DecisionModelListener;
import io.quarkiverse.langchain4j.ModelBuilderCustomizer;
import io.quarkiverse.langchain4j.auth.ModelAuthProvider;
import io.quarkiverse.langchain4j.guardrails.OutputGuardrailAccumulator;
import io.quarkiverse.langchain4j.response.AiResponseAugmenter;
import io.quarkiverse.langchain4j.response.ResponseAugmenter;
import io.smallrye.common.annotation.Blocking;
import io.smallrye.common.annotation.NonBlocking;
import io.smallrye.common.annotation.RunOnVirtualThread;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.Uni;

public class DotNames {

    public static final DotName VOID = DotName.createSimple(void.class);
    public static final DotName BOOLEAN = DotName.createSimple(Boolean.class);
    public static final DotName PRIMITIVE_BOOLEAN = DotName.createSimple(boolean.class);
    public static final DotName BYTE = DotName.createSimple(Byte.class);
    public static final DotName PRIMITIVE_BYTE = DotName.createSimple(byte.class);
    public static final DotName CHARACTER = DotName.createSimple(Character.class);
    public static final DotName PRIMITIVE_CHAR = DotName.createSimple(char.class);
    public static final DotName DOUBLE = DotName.createSimple(Double.class);
    public static final DotName PRIMITIVE_DOUBLE = DotName.createSimple(double.class);
    public static final DotName FLOAT = DotName.createSimple(Float.class);
    public static final DotName PRIMITIVE_FLOAT = DotName.createSimple(float.class);
    public static final DotName INTEGER = DotName.createSimple(Integer.class);
    public static final DotName PRIMITIVE_INT = DotName.createSimple(int.class);
    public static final DotName LONG = DotName.createSimple(Long.class);
    public static final DotName PRIMITIVE_LONG = DotName.createSimple(long.class);
    public static final DotName SHORT = DotName.createSimple(Short.class);
    public static final DotName PRIMITIVE_SHORT = DotName.createSimple(short.class);
    public static final DotName BIG_INTEGER = DotName.createSimple(BigInteger.class);
    public static final DotName BIG_DECIMAL = DotName.createSimple(BigDecimal.class);
    public static final DotName STRING = DotName.createSimple(String.class);
    public static final DotName URI = DotName.createSimple(java.net.URI.class);
    public static final DotName URL = DotName.createSimple(java.net.URL.class);
    public static final DotName UUID = DotName.createSimple(java.util.UUID.class);
    public static final DotName COLLECTION = DotName.createSimple(Collection.class);
    public static final DotName LIST = DotName.createSimple(List.class);
    public static final DotName SET = DotName.createSimple(Set.class);
    public static final DotName MULTI = DotName.createSimple(Multi.class);
    public static final DotName FLOW_PUBLISHER = DotName.createSimple(Flow.Publisher.class);
    public static final DotName UNI = DotName.createSimple(Uni.class);
    public static final DotName BLOCKING = DotName.createSimple(Blocking.class);
    public static final DotName NON_BLOCKING = DotName.createSimple(NonBlocking.class);
    public static final DotName COMPLETION_STAGE = DotName.createSimple(CompletionStage.class);
    public static final DotName RUN_ON_VIRTUAL_THREAD = DotName.createSimple(RunOnVirtualThread.class);

    public static final DotName INSTANT = DotName.createSimple(Instant.class);
    public static final DotName LOCAL_DATE = DotName.createSimple(LocalDate.class);
    public static final DotName LOCAL_DATE_TIME = DotName.createSimple(LocalDateTime.class);
    public static final DotName LOCAL_TIME = DotName.createSimple(LocalTime.class);
    public static final DotName OFFSET_DATE_TIME = DotName.createSimple(OffsetDateTime.class);
    public static final DotName OFFSET_TIME = DotName.createSimple(OffsetTime.class);
    public static final DotName YEAR = DotName.createSimple(Year.class);
    public static final DotName YEAR_MONTH = DotName.createSimple(YearMonth.class);

    public static final DotName OBJECT = DotName.createSimple(Object.class.getName());
    public static final DotName OBJECT_ARRAY = DotName.createSimple(Object[].class.getName());
    public static final DotName RECORD = DotName.createSimple(Record.class);
    public static final DotName CDI_INSTANCE = DotName.createSimple(Instance.class);

    public static final DotName EXECUTOR = DotName.createSimple(Executor.class);

    public static final DotName THROWABLE = DotName.createSimple(Throwable.class);
    public static final DotName EXCEPTION = DotName.createSimple(Exception.class);

    public static final DotName CHAT_MODEL_LISTENER = DotName.createSimple(ChatModelListener.class);
    public static final DotName DECISION_MODEL_LISTENER = DotName.createSimple(DecisionModelListener.class);
    public static final DotName MODEL_AUTH_PROVIDER = DotName.createSimple(ModelAuthProvider.class);
    public static final DotName MODEL_BUILDER_CUSTOMIZER = DotName.createSimple(ModelBuilderCustomizer.class);
    public static final DotName TOOL = DotName.createSimple(Tool.class);

    public static final DotName REGISTER_REST_CLIENT = DotName.createSimple(RegisterRestClient.class);

    public static final DotName OUTPUT_GUARDRAIL_ACCUMULATOR = DotName.createSimple(OutputGuardrailAccumulator.class);

    /**
     * The {@link AiResponseAugmenter} interface.
     */
    public static final DotName AI_RESPONSE_AUGMENTER = DotName.createSimple(AiResponseAugmenter.class);

    /**
     * The {@link ResponseAugmenter} annotation.
     */
    public static final DotName RESPONSE_AUGMENTER_ANNOTATION = DotName.createSimple(ResponseAugmenter.class);
}
