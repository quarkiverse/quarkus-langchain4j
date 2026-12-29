package io.quarkiverse.langchain4j.runtime.tool;

import java.util.List;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.ToolSpecification;
import io.quarkiverse.langchain4j.guardrails.ToolMetadata;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.ToolInputGuardrailsLiteral;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.ToolOutputGuardrailsLiteral;

public record ToolMethodCreateInfo(String methodName,
        String invokerClassName,
        ToolSpecification toolSpecification,
        String argumentMapperClassName,
        ExecutionModel executionModel,
        boolean returnsAsyncResult,
        ReturnBehavior returnBehavior,
        ToolInputGuardrailsLiteral inputGuardrails,
        ToolOutputGuardrailsLiteral outputGuardrails,
        boolean requiresApproval,
        String declaringClassName,
        List<String> parameterTypeNames,
        Compensation compensation) {

    public enum ExecutionModel {
        BLOCKING,
        NON_BLOCKING,
        VIRTUAL_THREAD
    }

    /**
     * The compensating action of a tool, the method annotated with {@code @CompensateFor} naming the tool.
     *
     * @param invokerClassName the generated invoker of the method
     * @param takesToolExecution whether the method takes the {@code ToolExecution} to compensate, instead of the
     *        arguments the tool was executed with
     */
    public record Compensation(String invokerClassName, boolean takesToolExecution) {
    }

    /**
     * Whether the tool can be executed on an event loop: it must be non-blocking and not return an asynchronous result
     * ({@code Uni}, {@code Multi} or {@code CompletionStage}), since the tool executor waits for the result.
     */
    public boolean canRunOnEventLoop() {
        return executionModel == ExecutionModel.NON_BLOCKING && !returnsAsyncResult;
    }

    /**
     * Creates ToolMetadata from the tool specification.
     * The tool instance is not available at this level and will be null.
     *
     * @return the tool metadata
     */
    public ToolMetadata getToolMetadata() {
        return new ToolMetadata(toolSpecification, null);
    }

    /**
     * Gets the input guardrails annotation literal for this tool method.
     *
     * @return the input guardrails literal, or null if none configured
     */
    public ToolInputGuardrailsLiteral getInputGuardrails() {
        return inputGuardrails;
    }

    /**
     * Gets the output guardrails annotation literal for this tool method.
     *
     * @return the output guardrails literal, or null if none configured
     */
    public ToolOutputGuardrailsLiteral getOutputGuardrails() {
        return outputGuardrails;
    }
}
