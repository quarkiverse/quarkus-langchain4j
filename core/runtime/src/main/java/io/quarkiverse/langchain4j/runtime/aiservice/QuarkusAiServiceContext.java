package io.quarkiverse.langchain4j.runtime.aiservice;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;

import org.eclipse.microprofile.config.ConfigProvider;

import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.image.ImageModel;
import dev.langchain4j.service.AiServiceContext;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolService;
import dev.langchain4j.service.tool.policy.ToolCallApprover;
import dev.langchain4j.service.tool.policy.ToolCallPolicy;
import dev.langchain4j.service.tool.search.ToolSearchService;
import dev.langchain4j.service.tool.search.ToolSearchStrategy;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.runtime.config.AiServiceConfig;
import io.quarkiverse.langchain4j.spi.DefaultMemoryIdProvider;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;

public class QuarkusAiServiceContext extends AiServiceContext {

    public ChatMemorySeeder chatMemorySeeder;
    public ThinkingHandler thinkingHandler;
    public ImageModel imageModel;
    public Integer maxToolCallingRoundTrips;
    public Integer maxToolCallsPerResponse;
    public boolean allowContinuousForcedToolCalling;
    /**
     * Whether the tools are executed concurrently, using the executor of the {@link ToolService}
     */
    public boolean executeToolsConcurrently;
    public DefaultMemoryIdProvider defaultMemoryIdProvider;
    public ChatMemoryFlushStrategy chatMemoryFlushStrategy = ChatMemoryFlushStrategy.DEFERRED;
    public ToolSearchService toolSearchService;
    /**
     * The tool call policy of the application, which decides about the tool calls before they run, or {@code null}.
     */
    private ToolCallPolicy toolCallPolicy;
    public List<String> classLevelSkillNames;

    private boolean hasChatMemoryProvider;

    // needed by Arc
    public QuarkusAiServiceContext() {
        super(null);
        this.toolService = new ToolService();
        this.toolService.maxToolCallingRoundTrips(AiServiceConfig.DEFAULT_MAX_TOOL_CALLING_ROUND_TRIPS);
    }

    public QuarkusAiServiceContext(Class<?> aiServiceClass) {
        super(aiServiceClass);
        this.toolService = new ToolService();
        this.toolService.maxToolCallingRoundTrips(AiServiceConfig.DEFAULT_MAX_TOOL_CALLING_ROUND_TRIPS);
    }

    public void setMaxToolCallingRoundTrips(int value) {
        this.maxToolCallingRoundTrips = value;
        this.toolService.maxToolCallingRoundTrips(value);
    }

    /**
     * The {@link #toolSearchService} narrows the tools sent with the first request of an invocation, and the
     * {@link ToolService} needs the strategy as well, to add the tools that the model finds to the next requests.
     */
    public void setToolSearchStrategy(ToolSearchStrategy toolSearchStrategy) {
        this.toolSearchService = new ToolSearchService(toolSearchStrategy);
        this.toolService.toolSearchStrategy(toolSearchStrategy);
    }

    /**
     * Uses the configuration for the limits on tool calls that were not set on this AI service. It is called once this
     * AI service is configured, because the tool loop of LangChain4j reads the limit on round trips from the
     * {@link ToolService}.
     */
    public void applyConfiguredToolLimits() {
        if (maxToolCallingRoundTrips == null || maxToolCallingRoundTrips <= 0) {
            toolService.maxToolCallingRoundTrips(AiServiceMethodImplementationSupport.configuredMaxToolCallingRoundTrips());
        }
        if (maxToolCallsPerResponse == null || maxToolCallsPerResponse == 0) {
            maxToolCallsPerResponse = AiServiceMethodImplementationSupport.configuredMaxToolCallsPerResponse();
        }
    }

    /**
     * Tracks whether a {@link ChatMemoryProvider} (as opposed to a single shared {@link ChatMemory}) backs this
     * context. The {@link DefaultMemoryIdProvider} chain must only be consulted when a provider is configured;
     * consulting it for a single shared memory yields a non-default memory id that the single-memory
     * {@code ChatMemoryService} cannot resolve, leading to a {@link NullPointerException} when the service is
     * invoked inside an active request scope.
     */
    public void toolCallPolicy(ToolCallPolicy toolCallPolicy) {
        this.toolCallPolicy = toolCallPolicy;
        this.toolService.toolCallPolicy(toolCallPolicy);
    }

    public void toolCallApprover(ToolCallApprover toolCallApprover) {
        this.toolService.toolCallApprover(toolCallApprover);
    }

    public boolean hasToolCallPolicy() {
        return toolCallPolicy != null;
    }

    public ToolCallPolicy toolCallPolicy() {
        return toolCallPolicy;
    }

    /**
     * Tells the {@link ToolService} that an invocation of this AI service can suspend, because one of its {@code @Tool}
     * methods requires approval.
     * <p>
     * The {@link ToolService} otherwise only knows the tools that are registered on it as {@code AiServiceTool}s, which
     * the tools of a Quarkus AI service are not (the ones of a {@code @ToolBox} are not even tools of the service).
     * What a method needs to suspend was validated when the application was built.
     */
    public void suspendForMarkedTools() {
        toolService.toolApprovalEnabled(true);
    }

    public boolean hasChatMemoryProvider() {
        return hasChatMemoryProvider;
    }

    @Override
    public void initChatMemories(ChatMemory chatMemory) {
        super.initChatMemories(chatMemory);
        this.hasChatMemoryProvider = false;
    }

    @Override
    public void initChatMemories(ChatMemoryProvider chatMemoryProvider) {
        super.initChatMemories(chatMemoryProvider);
        this.hasChatMemoryProvider = true;
    }

    /**
     * This is called by the {@code close} method of AiServices registered with {@link RegisterAiService}
     * when the bean's scope is closed.
     * <p>
     * In-memory references to known memory ids are always released to avoid leaks for long-lived
     * AI services. The underlying {@link dev.langchain4j.store.memory.chat.ChatMemoryStore} is only
     * cleared when {@code quarkus.langchain4j.chat-memory.clear-on-close} is {@code true} (the default);
     * setting it to {@code false} lets persistent stores keep their data across application restarts.
     */
    public void close() {
        if (!hasChatMemory()) {
            return;
        }
        if (shouldClearOnClose()) {
            chatMemoryService.clearAll();
        } else {
            for (Object id : new ArrayList<>(chatMemoryService.getChatMemoryIDs())) {
                chatMemoryService.evictChatMemory(id);
            }
        }
    }

    private static boolean shouldClearOnClose() {
        return ConfigProvider.getConfig()
                .getOptionalValue("quarkus.langchain4j.chat-memory.clear-on-close", Boolean.class)
                .orElse(Boolean.TRUE);
    }

    public void clearChatMemory() {
        if (hasChatMemory()) {
            chatMemoryService.clearAll();
        }
    }

    /**
     * This is called by the {@code remove(Object... ids)} method of AiServices when a user manually requests removal of chat
     * memories
     * via {@link io.quarkiverse.langchain4j.ChatMemoryRemover}
     */
    @SuppressWarnings("unused")
    public void removeChatMemoryIds(Object... ids) {
        if (!hasChatMemory()) {
            return;
        }
        for (Object id : ids) {
            ChatMemory chatMemory = chatMemoryService.evictChatMemory(id);
            if (chatMemory != null) {
                chatMemory.clear();
            }
        }
    }

    /**
     * This is called by the {@code manageChatMemory(Object... ids)} method of AiServices when a user manually requests that
     * the AI service manage the lifecycle of chat memories provided
     * via {@link io.quarkiverse.langchain4j.ChatMemoryRemover}
     */
    @SuppressWarnings("unused")
    public void manageChatMemoryIds(Object... ids) {
        if (!hasChatMemory()) {
            return;
        }
        for (Object id : ids) {
            chatMemoryService.getOrCreateChatMemory(id);
        }
    }

    @SuppressWarnings("unused")
    public Collection<Object> getAllChatMemoryIds() {
        if (!hasChatMemory()) {
            return Collections.emptyList();
        }
        return chatMemoryService.getChatMemoryIDs();
    }

    /**
     * Used to support the implementation of {@link dev.langchain4j.service.memory.ChatMemoryAccess#evictChatMemory(Object)}
     */
    @SuppressWarnings("unused")
    public boolean evictChatMemory(Object id) {
        if (!hasChatMemory()) {
            return false;
        }
        return chatMemoryService.evictChatMemory(id) != null;
    }

    /**
     * Used to support the implementation of {@link dev.langchain4j.service.memory.ChatMemoryAccess#getChatMemory(Object)}
     */
    @SuppressWarnings("unused")
    public ChatMemory getChatMemory(Object id) {
        if (!hasChatMemory()) {
            return null;
        }
        return chatMemoryService.getChatMemory(id);
    }

    public ChatModel effectiveChatModel(AiServiceMethodCreateInfo createInfo, Object[] methodArgs) {
        if (createInfo.getOverrideChatModelParamPosition().isPresent()) {
            // we have verified at build time that this is of type String
            return effectiveChatModel((String) methodArgs[createInfo.getOverrideChatModelParamPosition().get()]);
        }
        return chatModel;
    }

    private ChatModel effectiveChatModel(String modelName) {
        if (modelName == null) {
            // happens when @ModelName parameter exists but the caller passed null
            return chatModel;
        }
        InstanceHandle<ChatModel> instance = Arc.container().instance(ChatModel.class,
                ModelName.Literal.of(modelName));
        if (instance.isAvailable()) {
            return instance.get();
        }
        Set<String> availableNames = new HashSet<>();
        for (Instance.Handle<ChatModel> handle : Arc.container().select(ChatModel.class, Any.Literal.INSTANCE)
                .handles()) {
            Set<Annotation> qualifiers = handle.getBean().getQualifiers();
            for (Annotation qualifier : qualifiers) {
                if (qualifier.annotationType().equals(ModelName.class)) {
                    availableNames.add(((ModelName) qualifier).value());
                    break;
                }
            }
        }
        throw new IllegalStateException("No configured ChatModel named '" + modelName
                + "' was found. The application has made available the following named ChatModel instances: "
                + String.join(", ", availableNames));
    }

    public StreamingChatModel effectiveStreamingChatModel(AiServiceMethodCreateInfo createInfo, Object[] methodArgs) {
        if (createInfo.getOverrideChatModelParamPosition().isPresent()) {
            // we have verified at build time that this is of type String
            return effectiveStreamingChatModel((String) methodArgs[createInfo.getOverrideChatModelParamPosition().get()]);
        }
        return streamingChatModel;
    }

    /**
     * @return whether one of the tool providers of this AI service is {@linkplain ToolProvider#isDynamic() dynamic}
     */
    boolean hasDynamicToolProvider() {
        for (ToolProvider toolProvider : toolService.toolProviders()) {
            if (toolProvider.isDynamic()) {
                return true;
            }
        }
        return false;
    }

    private StreamingChatModel effectiveStreamingChatModel(String modelName) {
        if (modelName == null) {
            // happens when @ModelName parameter exists but the caller passed null
            return streamingChatModel;
        }
        InstanceHandle<StreamingChatModel> instance = Arc.container().instance(StreamingChatModel.class,
                ModelName.Literal.of(modelName));
        if (instance.isAvailable()) {
            return instance.get();
        }
        Set<String> availableNames = new HashSet<>();
        for (Instance.Handle<StreamingChatModel> handle : Arc.container().select(StreamingChatModel.class, Any.Literal.INSTANCE)
                .handles()) {
            Set<Annotation> qualifiers = handle.getBean().getQualifiers();
            for (Annotation qualifier : qualifiers) {
                if (qualifier.annotationType().equals(ModelName.class)) {
                    availableNames.add(((ModelName) qualifier).value());
                    break;
                }
            }
        }
        throw new IllegalStateException("No configured StreamingChatModel named '" + modelName
                + "' was found. The application has made available the following named StreamingChatModel instances: "
                + String.join(", ", availableNames));
    }
}
