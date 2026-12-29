package io.quarkiverse.langchain4j;

import static dev.langchain4j.service.IllegalConfigurationException.illegalConfiguration;

import java.util.Collection;
import java.util.concurrent.Executor;
import java.util.function.Function;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.image.ImageModel;
import dev.langchain4j.service.AiServiceContext;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.policy.ToolCallApprover;
import dev.langchain4j.service.tool.policy.ToolCallPolicy;
import dev.langchain4j.service.tool.search.ToolSearchStrategy;
import dev.langchain4j.spi.services.AiServicesFactory;
import io.quarkiverse.langchain4j.runtime.AiServicesRecorder;
import io.quarkiverse.langchain4j.runtime.ToolsRecorder;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceClassCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceMethodCreateInfo;
import io.quarkiverse.langchain4j.runtime.aiservice.AiServiceMethodImplementationSupport;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatMemoryFlushStrategy;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatMemorySeeder;
import io.quarkiverse.langchain4j.runtime.aiservice.QuarkusAiServiceContext;
import io.quarkiverse.langchain4j.runtime.aiservice.SystemMessageProvider;
import io.quarkiverse.langchain4j.runtime.aiservice.SystemMessageProviderWithContext;
import io.quarkiverse.langchain4j.runtime.aiservice.ThinkingHandler;
import io.quarkiverse.langchain4j.runtime.aiservice.ToolApprovalSupport;
import io.quarkiverse.langchain4j.runtime.devui.ToolErrorLog;
import io.quarkus.arc.Arc;
import io.quarkus.arc.ArcContainer;
import io.quarkus.arc.InstanceHandle;

public class QuarkusAiServicesFactory implements AiServicesFactory {

    @Override
    public <T> QuarkusAiServices<T> create(AiServiceContext context) {
        QuarkusAiServices<T> aiServices;
        if (context instanceof QuarkusAiServiceContext) {
            aiServices = new QuarkusAiServices<>(context);
        } else {
            // the context is always empty (except for the aiServiceClass) anyway and never escapes, so we can just use our own type
            aiServices = new QuarkusAiServices<>(new QuarkusAiServiceContext(context.aiServiceClass));
        }
        registerToolErrorLog(aiServices);
        return aiServices;
    }

    private static void registerToolErrorLog(AiServices<?> aiServices) {
        ArcContainer container = Arc.container();
        if (container == null) {
            return;
        }
        InstanceHandle<ToolErrorLog> toolErrorLog = container.instance(ToolErrorLog.class);
        if (toolErrorLog.isAvailable()) {
            aiServices.registerListener(toolErrorLog.get());
        }
    }

    public static class InstanceHolder {
        public static final QuarkusAiServicesFactory INSTANCE = new QuarkusAiServicesFactory();
    }

    public static class QuarkusAiServices<T> extends AiServices<T> {

        public QuarkusAiServices(AiServiceContext context) {
            super(context);
        }

        @Override
        public AiServices<T> tools(Collection<Object> objectsWithTools) {
            ToolsRecorder.populateToolMetadata(objectsWithTools, context.toolService.toolSpecifications(),
                    context.toolService.toolExecutors());
            return this;
        }

        @Override
        public AiServices<T> toolCallPolicy(ToolCallPolicy toolCallPolicy) {
            quarkusAiServiceContext().toolCallPolicy(toolCallPolicy);
            return this;
        }

        @Override
        public AiServices<T> toolCallApprover(ToolCallApprover toolCallApprover) {
            quarkusAiServiceContext().toolCallApprover(toolCallApprover);
            return this;
        }

        public AiServices<T> toolHallucinationStrategy(Object toolHallucinationStrategy) {
            context.toolService.hallucinatedToolNameStrategy(
                    (Function<ToolExecutionRequest, ToolExecutionResultMessage>) toolHallucinationStrategy);
            return this;
        }

        @Override
        public AiServices<T> toolSearchStrategy(ToolSearchStrategy toolSearchStrategy) {
            quarkusAiServiceContext().setToolSearchStrategy(toolSearchStrategy);
            return this;
        }

        public AiServices<T> chatMemorySeeder(ChatMemorySeeder chatMemorySeeder) {
            quarkusAiServiceContext().chatMemorySeeder = chatMemorySeeder;
            return this;
        }

        public AiServices<T> thinkingHandler(ThinkingHandler thinkingHandler) {
            quarkusAiServiceContext().thinkingHandler = thinkingHandler;
            return this;
        }

        public AiServices<T> systemMessageProvider(SystemMessageProvider systemMessageProvider) {
            context.systemMessageProvider = memoryId -> systemMessageProvider.getSystemMessage(memoryId);
            return this;
        }

        public AiServices<T> systemMessageProvider(SystemMessageProviderWithContext systemMessageProvider) {
            context.systemMessageProviderWithContext = invocationContext -> systemMessageProvider
                    .getSystemMessage(invocationContext).orElse(null);
            return this;
        }

        public AiServices<T> imageModel(ImageModel imageModel) {
            quarkusAiServiceContext().imageModel = imageModel;
            return this;
        }

        /**
         * @deprecated Use {@link #maxToolCallingRoundTrips(int)} instead.
         */
        @Deprecated(forRemoval = true)
        @Override
        public AiServices<T> maxSequentialToolsInvocations(int maxSequentialToolsInvocations) {
            return maxToolCallingRoundTrips(maxSequentialToolsInvocations);
        }

        public AiServices<T> maxToolCallingRoundTrips(int maxToolCallingRoundTrips) {
            quarkusAiServiceContext().setMaxToolCallingRoundTrips(maxToolCallingRoundTrips);
            return this;
        }

        public AiServices<T> maxToolCallsPerResponse(Integer maxToolCallsPerResponse) {
            quarkusAiServiceContext().maxToolCallsPerResponse = maxToolCallsPerResponse;
            return this;
        }

        public AiServices<T> allowContinuousForcedToolCalling(boolean allowContinuousForcedToolCalling) {
            quarkusAiServiceContext().allowContinuousForcedToolCalling = allowContinuousForcedToolCalling;
            return this;
        }

        @Override
        public AiServices<T> executeToolsConcurrently() {
            return executeToolsConcurrently(null);
        }

        @Override
        public AiServices<T> executeToolsConcurrently(Executor executor) {
            quarkusAiServiceContext().executeToolsConcurrently = true;
            // like upstream, the executor is held by the ToolService; the default one propagates the CDI request context
            context.toolService.executeToolsConcurrently(
                    executor != null ? executor : AiServiceMethodImplementationSupport.createToolExecutor());
            return this;
        }

        public AiServices<T> chatMemoryFlushStrategy(
                ChatMemoryFlushStrategy chatMemoryFlushStrategy) {
            quarkusAiServiceContext().chatMemoryFlushStrategy = chatMemoryFlushStrategy;
            return this;
        }

        @SuppressWarnings("unchecked")
        @Override
        public T build() {
            Class<?> aiServiceClass = context.aiServiceClass;
            AiServiceClassCreateInfo classCreateInfo = AiServicesRecorder.getMetadata().get(aiServiceClass.getName());
            if (classCreateInfo == null) {
                throw new RuntimeException("Quarkus was not able to determine class '" + aiServiceClass.getName()
                        + "' as an AiService at build time. Consider annotating the class with "
                        + "'@CreatedAware'");
            }

            performBasicValidation();

            Collection<AiServiceMethodCreateInfo> methodCreateInfos = classCreateInfo.methodMap().values();
            for (var methodCreateInfo : methodCreateInfos) {
                if (methodCreateInfo.isRequiresModeration() && ((context.moderationModel == null))) {
                    throw illegalConfiguration(
                            "The @Moderate annotation is present, but the moderationModel is not set up. " +
                                    "Please ensure a valid moderationModel is configured before using the @Moderate "
                                    + "annotation.");
                }
            }

            if (!quarkusAiServiceContext().executeToolsConcurrently
                    && AiServiceMethodImplementationSupport.isExecuteToolsConcurrentlyGloballyEnabled()) {
                executeToolsConcurrently();
            }

            // an AI service created by the application is not a bean of the request scope
            ToolApprovalSupport.validate(quarkusAiServiceContext(), methodCreateInfos, false);

            quarkusAiServiceContext().applyConfiguredToolLimits();

            try {
                return (T) Class.forName(classCreateInfo.implClassName(), true, Thread.currentThread()
                        .getContextClassLoader()).getConstructor(QuarkusAiServiceContext.class)
                        .newInstance(quarkusAiServiceContext());
            } catch (Exception e) {
                throw new IllegalStateException("Unable to create class '" + classCreateInfo.implClassName(), e);
            }
        }

        private QuarkusAiServiceContext quarkusAiServiceContext() {
            return (QuarkusAiServiceContext) context;
        }

    }

}
