package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolService;
import io.quarkiverse.langchain4j.runtime.tool.QuarkusToolExecutor;

/**
 * The tool service of the AI services of the extension. langchain4j-agentic implements its cross-agent compensation
 * with two listeners that it registers on the tool service of an agent, and that LangChain4j notifies from
 * {@link ToolService#processToolResults}, with the compensating actions it finds by reflection on the tools. The tool
 * calling loop of the extension does not go through that method, and its tools are {@link QuarkusToolExecutor}s, which
 * LangChain4j does not compensate, so this class keeps the listeners for that loop to notify them. Only the loop of
 * the blocking AI service methods does: the tools executed by a streaming method are not compensated.
 */
public class QuarkusToolService extends ToolService {

    private BiConsumer<ToolExecution, Consumer<ToolExecution>> compensableToolExecutionListener;
    private Consumer<InvocationContext> toolExecutionErrorListener;

    @Override
    public void onCompensableToolExecution(BiConsumer<ToolExecution, Consumer<ToolExecution>> listener) {
        super.onCompensableToolExecution(listener);
        this.compensableToolExecutionListener = listener;
    }

    @Override
    public void onToolExecutionError(Consumer<InvocationContext> listener) {
        super.onToolExecutionError(listener);
        this.toolExecutionErrorListener = listener;
    }

    /**
     * Notifies the successful execution of a tool, which is registered for a later compensation when the tool has a
     * compensating action.
     */
    public void toolExecuted(ToolExecutor toolExecutor, ToolExecution toolExecution) {
        if (compensableToolExecutionListener != null && toolExecutor instanceof QuarkusToolExecutor quarkusToolExecutor
                && quarkusToolExecutor.hasCompensatingAction()) {
            compensableToolExecutionListener.accept(toolExecution, new Consumer<ToolExecution>() {
                @Override
                public void accept(ToolExecution execution) {
                    quarkusToolExecutor.compensate(execution);
                }
            });
        }
    }

    /**
     * Notifies that at least one of the tools requested by a response of the model failed, which starts the
     * compensation of the tools executed until then.
     */
    public void toolExecutionFailed(InvocationContext invocationContext) {
        if (toolExecutionErrorListener != null) {
            toolExecutionErrorListener.accept(invocationContext);
        }
    }
}
