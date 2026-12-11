package io.quarkiverse.langchain4j.runtime.devui;

import java.util.concurrent.SubmissionPublisher;

import io.quarkus.arc.runtime.BeanContainer;
import io.quarkus.runtime.RuntimeValue;
import io.quarkus.runtime.annotations.Recorder;

/**
 * Exposes the {@link ToolErrorLog} bean to the Dev UI footer.
 */
@Recorder
public class ToolErrorLogRecorder {

    public RuntimeValue<SubmissionPublisher<String>> publisher(BeanContainer beanContainer) {
        return new RuntimeValue<>(beanContainer.beanInstance(ToolErrorLog.class));
    }
}
