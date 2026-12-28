package io.quarkiverse.langchain4j.test.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.exception.AsyncNotSupportedException;
import dev.langchain4j.exception.ToolArgumentsException;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrail;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrailRequest;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrailResult;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrails;
import io.quarkiverse.langchain4j.guardrails.ToolOutputGuardrail;
import io.quarkiverse.langchain4j.guardrails.ToolOutputGuardrailRequest;
import io.quarkiverse.langchain4j.guardrails.ToolOutputGuardrailResult;
import io.quarkiverse.langchain4j.guardrails.ToolOutputGuardrails;
import io.quarkiverse.langchain4j.runtime.ToolsRecorder;
import io.quarkus.test.QuarkusExtensionTest;
import io.smallrye.common.annotation.NonBlocking;
import io.smallrye.common.annotation.RunOnVirtualThread;
import io.smallrye.mutiny.Uni;
import io.vertx.core.Handler;
import io.vertx.core.Vertx;

class AsyncToolExecutorTest {

    @RegisterExtension
    static final QuarkusExtensionTest application = new QuarkusExtensionTest()
            .withApplicationRoot(new Consumer<JavaArchive>() {
                @Override
                public void accept(JavaArchive archive) {
                    archive.addClasses(TestTools.class, RejectInput.class, RejectOutput.class);
                }
            });

    @Inject
    Vertx vertx;

    private TestTools tools;
    private Map<String, ToolExecutor> executors;

    @BeforeEach
    void registerTools() {
        tools = new TestTools();
        executors = new HashMap<>();
        ToolsRecorder.populateToolMetadata(List.of(tools), new ArrayList<>(), executors);
    }

    @ParameterizedTest
    @ValueSource(strings = { "stage", "uni" })
    void returnsBeforeTheToolCompletesOnTheEventLoop(String name) throws Exception {
        CompletableFuture<ToolExecutionResult> result = startPendingTool(name);
        tools.pending.complete("ready");
        ToolExecutionResult value = result.get(5, TimeUnit.SECONDS);
        assertThat(value.result()).isEqualTo("ready");
        assertThat(value.resultText()).isEqualTo("ready");
    }

    @ParameterizedTest
    @ValueSource(strings = { "stage", "uni" })
    void propagatesCancellationToTheToolFuture(String name) throws Exception {
        CompletableFuture<ToolExecutionResult> result = startPendingTool(name);
        try {
            assertThat(result.cancel(false)).isTrue();
            assertThat(tools.pending).isCancelled();
        } finally {
            tools.pending.cancel(false);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "stage", "uni" })
    void propagatesToolFailure(String name) throws Exception {
        CompletableFuture<ToolExecutionResult> result = startPendingTool(name);
        IllegalStateException failure = new IllegalStateException("Tool failed");
        tools.pending.completeExceptionally(failure);
        assertThat(result).failsWithin(5, TimeUnit.SECONDS).withThrowableThat().withCause(failure);
    }

    @Test
    void preservesArgumentsAndInvocationContextForImmediateResults() throws Exception {
        ToolExecutionResult result = executeAsync("lookup", "{\"key\":\"city\"}").get(5, TimeUnit.SECONDS);
        assertThat(result.resultText()).isEqualTo("session:city");
    }

    @Test
    void reportsImmediateToolFailuresThroughTheFuture() {
        assertThat(executeAsync("fails", "{}")).failsWithin(5, TimeUnit.SECONDS).withThrowableThat()
                .withCause(tools.failure);
    }

    @Test
    void reportsInvalidArgumentsThroughTheFuture() {
        assertThat(executeAsync("required", "null")).failsWithin(5, TimeUnit.SECONDS).withThrowableThat()
                .withCauseInstanceOf(ToolArgumentsException.class);
        assertThat(tools.called).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = { "blocking", "virtual", "inputGuarded", "outputGuarded" })
    void declinesUnsupportedToolsWithoutInvokingThem(String name) {
        assertThat(executeAsync(name, "{}")).failsWithin(5, TimeUnit.SECONDS).withThrowableThat()
                .withCauseInstanceOf(AsyncNotSupportedException.class);
        assertThat(tools.called).isFalse();
    }

    private CompletableFuture<ToolExecutionResult> startPendingTool(String name) throws Exception {
        CompletableFuture<CompletableFuture<ToolExecutionResult>> returned = new CompletableFuture<>();
        vertx.runOnContext(new Handler<Void>() {
            @Override
            public void handle(Void ignored) {
                try {
                    returned.complete(executeAsync(name, "{}"));
                } catch (Throwable failure) {
                    returned.completeExceptionally(failure);
                }
            }
        });
        try {
            CompletableFuture<ToolExecutionResult> result = returned.get(5, TimeUnit.SECONDS);
            assertThat(result).isNotDone();
            return result;
        } catch (Exception | AssertionError failure) {
            tools.pending.cancel(false);
            throw failure;
        }
    }

    private CompletableFuture<ToolExecutionResult> executeAsync(String name, String arguments) {
        ToolExecutionRequest request = ToolExecutionRequest.builder().name(name).arguments(arguments).build();
        return executors.get(name).executeAsync(request, InvocationContext.builder().chatMemoryId("session").build());
    }

    public static class TestTools {
        final CompletableFuture<String> pending = new CompletableFuture<>();
        final IllegalStateException failure = new IllegalStateException("Immediate failure");
        boolean called;

        @Tool
        public CompletionStage<String> stage() {
            return pending;
        }

        @Tool
        public Uni<String> uni() {
            return Uni.createFrom().completionStage(pending);
        }

        @Tool
        @NonBlocking
        public String lookup(String key, InvocationContext context) {
            return context.chatMemoryId() + ":" + key;
        }

        @Tool
        public CompletionStage<String> fails() {
            throw failure;
        }

        @Tool
        public CompletionStage<String> required(String value) {
            called = true;
            return CompletableFuture.completedFuture(value);
        }

        @Tool
        public String blocking() {
            called = true;
            return "blocking";
        }

        @Tool
        @RunOnVirtualThread
        public String virtual() {
            called = true;
            return "virtual";
        }

        @Tool
        @ToolInputGuardrails(RejectInput.class)
        public CompletionStage<String> inputGuarded() {
            called = true;
            return CompletableFuture.completedFuture("guarded");
        }

        @Tool
        @ToolOutputGuardrails(RejectOutput.class)
        public CompletionStage<String> outputGuarded() {
            called = true;
            return CompletableFuture.completedFuture("guarded");
        }
    }

    @Singleton
    public static class RejectInput implements ToolInputGuardrail {
        @Override
        public ToolInputGuardrailResult validate(ToolInputGuardrailRequest request) {
            return ToolInputGuardrailResult.failure("Rejected");
        }
    }

    @Singleton
    public static class RejectOutput implements ToolOutputGuardrail {
        @Override
        public ToolOutputGuardrailResult validate(ToolOutputGuardrailRequest request) {
            return ToolOutputGuardrailResult.failure("Rejected");
        }
    }
}
