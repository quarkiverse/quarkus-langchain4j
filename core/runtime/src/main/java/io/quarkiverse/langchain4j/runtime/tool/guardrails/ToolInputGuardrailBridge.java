package io.quarkiverse.langchain4j.runtime.tool.guardrails;

import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Function;

import org.jboss.logging.Logger;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSource;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.guardrail.GuardrailRequestParams;
import dev.langchain4j.guardrail.ToolInputGuardrailRequest;
import dev.langchain4j.guardrail.ToolInputGuardrailResult;
import dev.langchain4j.guardrail.ToolOutputGuardrailRequest;
import dev.langchain4j.guardrail.ToolOutputGuardrailResult;
import dev.langchain4j.guardrail.config.ToolInputGuardrailsConfig;
import dev.langchain4j.service.guardrail.GuardedToolExecution;
import dev.langchain4j.service.guardrail.GuardedToolInput;
import dev.langchain4j.service.guardrail.ToolGuardrailStage;
import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import io.quarkiverse.langchain4j.guardrails.ToolGuardrailException;
import io.quarkiverse.langchain4j.guardrails.ToolInvocationContext;
import io.quarkiverse.langchain4j.runtime.BlockingToolNotAllowedException;
import io.quarkiverse.langchain4j.runtime.tool.ToolMethodCreateInfo;
import io.quarkus.arc.Arc;

/**
 * Runs the tool input guardrails of the extension where the tool loop of LangChain4j runs its own ones: before the
 * tool call policy and the approval of a tool call. So nobody is asked to approve a call that a guardrail rejects, and
 * the call that is approved is the call that runs, with the arguments as the guardrails left them.
 * <p>
 * Only the input guardrails move. The output guardrails stay in {@link ToolGuardrailsWrapper}, around the tool, and a
 * tool given to {@link #bind(AiServiceTool)} with any other executor than an {@link InputGuardedToolExecutor} keeps
 * its input guardrails there too.
 * <p>
 * The guardrails of LangChain4j that a tool provider sets on an {@link AiServiceTool} run too, with the tool guardrail
 * service of LangChain4j: the input ones after the ones of the extension, the output ones around the tool.
 * <p>
 * Temporary: it goes away when the tool guardrails of LangChain4j replace the ones of the extension.
 */
public final class ToolInputGuardrailBridge implements dev.langchain4j.service.guardrail.ToolGuardrailService {

    public static final ToolInputGuardrailBridge INSTANCE = new ToolInputGuardrailBridge();

    private static final Logger log = Logger.getLogger(ToolInputGuardrailBridge.class);

    // created on first use: its configuration creates a prompt template, which must not happen when a native image is built
    private volatile dev.langchain4j.service.guardrail.ToolGuardrailService langChain4jGuardrailService;

    private ToolInputGuardrailBridge() {
    }

    /**
     * Whether the input guardrails of the tool can run before its calls are decided.
     */
    public static boolean hasInputGuardrails(ToolMethodCreateInfo methodCreateInfo) {
        return methodCreateInfo != null
                && methodCreateInfo.getInputGuardrails() != null
                && methodCreateInfo.getInputGuardrails().hasGuardrails();
    }

    @Override
    public ToolKey bind(AiServiceTool tool) {
        ToolMethodCreateInfo methodCreateInfo = null;
        if (tool.toolExecutor() instanceof InputGuardedToolExecutor inputGuardedToolExecutor) {
            methodCreateInfo = inputGuardedToolExecutor.delegate().getMethodCreateInfo();
        }
        return new Key(tool.toolSpecification(), tool.toolSource(),
                hasInputGuardrails(methodCreateInfo) ? methodCreateInfo : null, langChain4jKey(tool));
    }

    private ToolKey langChain4jKey(AiServiceTool tool) {
        if (tool.toolInputGuardrails().isEmpty() && tool.toolOutputGuardrails().isEmpty()) {
            return null;
        }
        // the key does not need the executor, which LangChain4j would only search for annotations
        return langChain4jGuardrailService().bind(tool.toBuilder().toolExecutor(UnusedToolExecutor.INSTANCE).build());
    }

    private dev.langchain4j.service.guardrail.ToolGuardrailService langChain4jGuardrailService() {
        dev.langchain4j.service.guardrail.ToolGuardrailService service = langChain4jGuardrailService;
        if (service == null) {
            synchronized (this) {
                service = langChain4jGuardrailService;
                if (service == null) {
                    service = dev.langchain4j.service.guardrail.ToolGuardrailService
                            .builder(ToolInputGuardrailBridge.class).build();
                    langChain4jGuardrailService = service;
                }
            }
        }
        return service;
    }

    @Override
    public ToolInputGuardrailsConfig toolInputGuardrailsConfig() {
        // LangChain4j only reads it for the note it adds to the result of a tool whose arguments a guardrail rewrote,
        // in the steps this class replaces: the guardrails of the extension rewrite the arguments without a note.
        // Nothing implements the interface here on purpose: initializing it creates a prompt template, which must
        // not happen when a native image is built.
        throw new UnsupportedOperationException("The tool input guardrails of the extension have no such configuration");
    }

    @Override
    public boolean hasInputGuardrails(ToolKey key) {
        Key bridgeKey = key(key);
        return bridgeKey.methodCreateInfo != null || (bridgeKey.langChain4jKey != null
                && langChain4jGuardrailService().hasInputGuardrails(bridgeKey.langChain4jKey));
    }

    @Override
    public boolean hasOutputGuardrails(ToolKey key) {
        ToolKey langChain4jKey = key(key).langChain4jKey;
        return langChain4jKey != null && langChain4jGuardrailService().hasOutputGuardrails(langChain4jKey);
    }

    @Override
    public GuardedToolInput guardInput(ToolKey key, ToolExecutionRequest request, GuardrailRequestParams requestParams) {
        Key bridgeKey = key(key);
        if (bridgeKey.methodCreateInfo == null && bridgeKey.langChain4jKey == null) {
            return GuardedToolInput.passed(request);
        }
        if (io.vertx.core.Context.isOnEventLoopThread()) {
            throw new BlockingToolNotAllowedException(
                    "Cannot execute guardrails tools on the event loop thread. Make sure your tool function is marked or detected as blocking.");
        }
        GuardedToolInput input = bridgeKey.methodCreateInfo != null
                ? guardInput(bridgeKey.methodCreateInfo, request, requestParams)
                : GuardedToolInput.passed(request);
        if (!input.passed() || bridgeKey.langChain4jKey == null) {
            return input;
        }
        return langChain4jGuardrailService().guardInput(bridgeKey.langChain4jKey, input.toolExecutionRequest(),
                requestParams);
    }

    private static GuardedToolInput guardInput(ToolMethodCreateInfo methodCreateInfo, ToolExecutionRequest request,
            GuardrailRequestParams requestParams) {
        try {
            return GuardedToolInput.passed(guardrailService().executeInputGuardrails(request, methodCreateInfo,
                    new ToolInvocationContext(requestParams.invocationContext())));
        } catch (ToolGuardrailException e) {
            if (e.isFatal()) {
                log.errorv("Input guardrail failed fatally for tool {0}: {1}", request.name(), e.getMessage());
                throw e;
            }
            // not fatal: the tool does not run, and the model gets the failure as the result of its call
            log.warnv("Input guardrail failed for tool {0}: {1}", request.name(), e.getMessage());
            return GuardedToolInput.rejected(GuardedToolExecution.builder()
                    .toolExecutionRequest(request)
                    .result(ToolExecutionResult.builder()
                            .isError(true)
                            .resultText("Input validation failed: " + e.getMessage())
                            .build())
                    .failedStage(ToolGuardrailStage.INPUT)
                    .build());
        }
    }

    @Override
    public CompletableFuture<GuardedToolInput> guardInputAsync(ToolKey key, ToolExecutionRequest request,
            GuardrailRequestParams requestParams) {
        try {
            return CompletableFuture.completedFuture(guardInput(key, request, requestParams));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public GuardedToolExecution executeToolAndOutputGuardrails(ToolKey key, ToolExecutionRequest request,
            ToolExecutionRequest guardedRequest, GuardrailRequestParams requestParams,
            Function<ToolExecutionRequest, ToolExecutionResult> tool) {
        ToolKey langChain4jKey = key(key).langChain4jKey;
        if (langChain4jKey != null) {
            return langChain4jGuardrailService().executeToolAndOutputGuardrails(langChain4jKey, request, guardedRequest,
                    requestParams, tool);
        }
        return guardedExecution(guardedRequest, tool.apply(guardedRequest));
    }

    @Override
    public CompletableFuture<GuardedToolExecution> executeToolAndOutputGuardrailsAsync(ToolKey key,
            ToolExecutionRequest request, ToolExecutionRequest guardedRequest, GuardrailRequestParams requestParams,
            Function<ToolExecutionRequest, CompletableFuture<ToolExecutionResult>> tool) {
        CompletableFuture<ToolExecutionResult> toolResult;
        try {
            ToolKey langChain4jKey = key(key).langChain4jKey;
            if (langChain4jKey != null) {
                return langChain4jGuardrailService().executeToolAndOutputGuardrailsAsync(langChain4jKey, request,
                        guardedRequest, requestParams, tool);
            }
            toolResult = tool.apply(guardedRequest);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
        CompletableFuture<GuardedToolExecution> execution = toolResult
                .thenApply(new Function<ToolExecutionResult, GuardedToolExecution>() {
                    @Override
                    public GuardedToolExecution apply(ToolExecutionResult result) {
                        return guardedExecution(guardedRequest, result);
                    }
                });
        execution.whenComplete(new BiConsumer<GuardedToolExecution, Throwable>() {
            @Override
            public void accept(GuardedToolExecution ignored, Throwable error) {
                if (execution.isCancelled()) {
                    toolResult.cancel(true);
                }
            }
        });
        return execution;
    }

    // The tool loop of LangChain4j only calls the steps above. The guardrails of the extension do not take the
    // requests of LangChain4j, so there is nothing these methods could run.

    @Override
    public ToolInputGuardrailResult executeInputGuardrails(ToolKey key, ToolInputGuardrailRequest request) {
        throw new UnsupportedOperationException("The tool input guardrails run with guardInput");
    }

    @Override
    public CompletableFuture<ToolInputGuardrailResult> executeInputGuardrailsAsync(ToolKey key,
            ToolInputGuardrailRequest request) {
        return CompletableFuture
                .failedFuture(new UnsupportedOperationException("The tool input guardrails run with guardInputAsync"));
    }

    @Override
    public ToolOutputGuardrailResult executeOutputGuardrails(ToolKey key, ToolOutputGuardrailRequest request) {
        throw new UnsupportedOperationException("The tool output guardrails run with the tool");
    }

    @Override
    public CompletableFuture<ToolOutputGuardrailResult> executeOutputGuardrailsAsync(ToolKey key,
            ToolOutputGuardrailRequest request) {
        return CompletableFuture
                .failedFuture(new UnsupportedOperationException("The tool output guardrails run with the tool"));
    }

    private static GuardedToolExecution guardedExecution(ToolExecutionRequest guardedRequest, ToolExecutionResult result) {
        return GuardedToolExecution.builder().toolExecutionRequest(guardedRequest).result(result).build();
    }

    private static ToolGuardrailService guardrailService() {
        return Arc.container().instance(ToolGuardrailService.class).get();
    }

    private static Key key(ToolKey key) {
        if (key instanceof Key bridgeKey) {
            return bridgeKey;
        }
        throw new IllegalArgumentException("Not a key of " + ToolInputGuardrailBridge.class.getName() + ": " + key);
    }

    /**
     * @param methodCreateInfo the tool method whose input guardrails run with this key, or {@code null} if none do
     * @param langChain4jKey the key of the guardrails set on the {@link AiServiceTool}, or {@code null} if it has none
     */
    private record Key(ToolSpecification toolSpecification, ToolSource toolSource,
            ToolMethodCreateInfo methodCreateInfo, ToolKey langChain4jKey) implements ToolKey {
    }

    private static final class UnusedToolExecutor implements ToolExecutor {

        private static final UnusedToolExecutor INSTANCE = new UnusedToolExecutor();

        @Override
        public String execute(ToolExecutionRequest request, Object memoryId) {
            throw new UnsupportedOperationException("The tool guardrails do not run the tool with this executor");
        }
    }
}
