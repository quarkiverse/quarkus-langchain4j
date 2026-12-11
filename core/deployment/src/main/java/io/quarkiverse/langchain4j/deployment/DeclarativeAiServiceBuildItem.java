package io.quarkiverse.langchain4j.deployment;

import java.util.List;
import java.util.Optional;

import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;

import io.quarkus.builder.item.MultiBuildItem;

/**
 * Represents the metadata collected from the usages of {@link io.quarkiverse.langchain4j.RegisterAiService}
 */
public final class DeclarativeAiServiceBuildItem extends MultiBuildItem {

    private final ClassInfo serviceClassInfo;
    private final DotName chatLanguageModelSupplierClassDotName;
    private final DotName streamingChatLanguageModelSupplierClassDotName;
    private final List<ClassInfo> toolClassInfos;
    private final DotName toolProviderClassDotName;
    private final DotName toolSearchStrategyClassDotName;
    private final DotName toolCallPolicyClassDotName;
    private final DotName toolCallApproverClassDotName;
    private final DotName toolHallucinationStrategyClassDotName;

    private final DotName chatMemoryProviderSupplierClassDotName;
    private final DotName retrievalAugmentorSupplierClassDotName;
    private final boolean customRetrievalAugmentorSupplierClassIsABean;
    private final DotName moderationModelSupplierDotName;
    private final DotName imageModelSupplierDotName;
    private final DotName chatMemorySeederClassDotName;
    private final DotName thinkingHandlerClassDotName;
    private final DotName systemMessageProviderClassDotName;
    private final DotName cdiScope;
    private DotName defaultMemoryIdProviderClassDotName;
    private final String chatModelName;
    private final String moderationModelName;
    private final String imageModelName;
    private final Optional<String> beanName;
    private final DeclarativeAiServiceInputGuardrails inputGuardrails;
    private final DeclarativeAiServiceOutputGuardrails outputGuardrails;
    private final DotName toolArgumentsErrorHandlerDotName;
    private final DotName toolExecutionErrorHandlerDotName;
    private final Integer maxToolCallingRoundTrips;
    private final Integer maxToolCallsPerResponse;
    private final boolean allowContinuousForcedToolCalling;
    private final Boolean executeToolsConcurrently;
    private final boolean makeDefaultBean;
    private final boolean shouldThrowExceptionOnEventError;
    private final boolean storeRetrievedContentInChatMemory;
    private final DotName chatMemoryFlushStrategySupplierClassDotName;
    private final List<String> skillNames;
    private final boolean hasMethodLevelSkills;

    public DeclarativeAiServiceBuildItem(
            ClassInfo serviceClassInfo,
            DotName chatLanguageModelSupplierClassDotName,
            DotName streamingChatLanguageModelSupplierClassDotName,
            List<ClassInfo> toolClassInfos,
            DotName chatMemoryProviderSupplierClassDotName,
            DotName retrievalAugmentorSupplierClassDotName,
            boolean customRetrievalAugmentorSupplierClassIsABean,
            DotName moderationModelSupplierDotName,
            DotName imageModelSupplierDotName,
            DotName chatMemorySeederClassDotName,
            DotName thinkingHandlerClassDotName,
            DotName systemMessageProviderClassDotName,
            DotName cdiScope,
            String chatModelName,
            String moderationModelName,
            String imageModelName,
            DotName toolProviderClassDotName,
            DotName toolSearchStrategyClassDotName,
            Optional<String> beanName,
            DotName toolHallucinationStrategyClassDotName,
            DeclarativeAiServiceInputGuardrails inputGuardrails,
            DeclarativeAiServiceOutputGuardrails outputGuardrails,
            DotName toolArgumentsErrorHandlerDotName,
            DotName toolExecutionErrorHandlerDotName,
            Integer maxToolCallingRoundTrips,
            Integer maxToolCallsPerResponse,
            boolean allowContinuousForcedToolCalling,
            Boolean executeToolsConcurrently,
            boolean makeDefaultBean, boolean shouldThrowExceptionOnEventError,
            boolean storeRetrievedContentInChatMemory,
            DotName chatMemoryFlushStrategySupplierClassDotName,
            List<String> skillNames,
            boolean hasMethodLevelSkills,
            DotName toolCallPolicyClassDotName,
            DotName toolCallApproverClassDotName) {
        this.toolCallPolicyClassDotName = toolCallPolicyClassDotName;
        this.toolCallApproverClassDotName = toolCallApproverClassDotName;
        this.serviceClassInfo = serviceClassInfo;
        this.chatLanguageModelSupplierClassDotName = chatLanguageModelSupplierClassDotName;
        this.streamingChatLanguageModelSupplierClassDotName = streamingChatLanguageModelSupplierClassDotName;
        this.toolClassInfos = toolClassInfos;
        this.chatMemoryProviderSupplierClassDotName = chatMemoryProviderSupplierClassDotName;
        this.retrievalAugmentorSupplierClassDotName = retrievalAugmentorSupplierClassDotName;
        this.customRetrievalAugmentorSupplierClassIsABean = customRetrievalAugmentorSupplierClassIsABean;
        this.moderationModelSupplierDotName = moderationModelSupplierDotName;
        this.imageModelSupplierDotName = imageModelSupplierDotName;
        this.chatMemorySeederClassDotName = chatMemorySeederClassDotName;
        this.thinkingHandlerClassDotName = thinkingHandlerClassDotName;
        this.systemMessageProviderClassDotName = systemMessageProviderClassDotName;
        this.cdiScope = cdiScope;
        this.chatModelName = chatModelName;
        this.moderationModelName = moderationModelName;
        this.imageModelName = imageModelName;
        this.toolProviderClassDotName = toolProviderClassDotName;
        this.toolSearchStrategyClassDotName = toolSearchStrategyClassDotName;
        this.beanName = beanName;
        this.toolHallucinationStrategyClassDotName = toolHallucinationStrategyClassDotName;
        this.inputGuardrails = inputGuardrails;
        this.outputGuardrails = outputGuardrails;
        this.toolArgumentsErrorHandlerDotName = toolArgumentsErrorHandlerDotName;
        this.toolExecutionErrorHandlerDotName = toolExecutionErrorHandlerDotName;
        this.maxToolCallingRoundTrips = maxToolCallingRoundTrips;
        this.maxToolCallsPerResponse = maxToolCallsPerResponse;
        this.allowContinuousForcedToolCalling = allowContinuousForcedToolCalling;
        this.executeToolsConcurrently = executeToolsConcurrently;
        this.makeDefaultBean = makeDefaultBean;
        this.shouldThrowExceptionOnEventError = shouldThrowExceptionOnEventError;
        this.storeRetrievedContentInChatMemory = storeRetrievedContentInChatMemory;
        this.chatMemoryFlushStrategySupplierClassDotName = chatMemoryFlushStrategySupplierClassDotName;
        this.skillNames = skillNames;
        this.hasMethodLevelSkills = hasMethodLevelSkills;
    }

    public ClassInfo getServiceClassInfo() {
        return serviceClassInfo;
    }

    public DotName getChatLanguageModelSupplierClassDotName() {
        return chatLanguageModelSupplierClassDotName;
    }

    public DotName getStreamingChatLanguageModelSupplierClassDotName() {
        return streamingChatLanguageModelSupplierClassDotName;
    }

    public List<ClassInfo> getToolClassInfos() {
        return toolClassInfos;
    }

    public DotName getChatMemoryProviderSupplierClassDotName() {
        return chatMemoryProviderSupplierClassDotName;
    }

    public DotName getRetrievalAugmentorSupplierClassDotName() {
        return retrievalAugmentorSupplierClassDotName;
    }

    public boolean isCustomRetrievalAugmentorSupplierClassIsABean() {
        return customRetrievalAugmentorSupplierClassIsABean;
    }

    public DotName getModerationModelSupplierDotName() {
        return moderationModelSupplierDotName;
    }

    public DotName getImageModelSupplierDotName() {
        return imageModelSupplierDotName;
    }

    public DotName getChatMemorySeederClassDotName() {
        return chatMemorySeederClassDotName;
    }

    public DotName getThinkingHandlerClassDotName() {
        return thinkingHandlerClassDotName;
    }

    public DotName getSystemMessageProviderClassDotName() {
        return systemMessageProviderClassDotName;
    }

    public DotName getCdiScope() {
        return cdiScope;
    }

    public String getChatModelName() {
        return chatModelName;
    }

    public String getModerationModelName() {
        return moderationModelName;
    }

    public String getImageModelName() {
        return imageModelName;
    }

    public DotName getToolProviderClassDotName() {
        return toolProviderClassDotName;
    }

    /**
     * The supplier of the tool call policy, or {@code null} when the AI service has none.
     */
    public DotName getToolCallPolicyClassDotName() {
        return toolCallPolicyClassDotName;
    }

    /**
     * The supplier of the tool call approver, or {@code null} when the AI service has none.
     */
    public DotName getToolCallApproverClassDotName() {
        return toolCallApproverClassDotName;
    }

    public DotName getToolSearchStrategyClassDotName() {
        return toolSearchStrategyClassDotName;
    }

    public Optional<String> getBeanName() {
        return beanName;
    }

    public DotName getToolHallucinationStrategyClassDotName() {
        return toolHallucinationStrategyClassDotName;
    }

    public DeclarativeAiServiceInputGuardrails getInputGuardrails() {
        return inputGuardrails;
    }

    public DeclarativeAiServiceOutputGuardrails getOutputGuardrails() {
        return outputGuardrails;
    }

    public DotName getToolArgumentsErrorHandlerDotName() {
        return toolArgumentsErrorHandlerDotName;
    }

    public DotName getToolExecutionErrorHandlerDotName() {
        return toolExecutionErrorHandlerDotName;
    }

    public boolean isMakeDefaultBean() {
        return makeDefaultBean;
    }

    public boolean isShouldThrowExceptionOnEventError() {
        return shouldThrowExceptionOnEventError;
    }

    public boolean isStoreRetrievedContentInChatMemory() {
        return storeRetrievedContentInChatMemory;
    }

    public record DeclarativeAiServiceInputGuardrails(List<ClassInfo> inputGuardrailClassInfos) {
        public List<String> asClassNames() {
            return this.inputGuardrailClassInfos.stream()
                    .map(classInfo -> classInfo.name().toString())
                    .toList();
        }
    }

    public record DeclarativeAiServiceOutputGuardrails(List<ClassInfo> outputGuardrailClassInfos, int maxRetries,
            int actualMaxRetries) {
        public DeclarativeAiServiceOutputGuardrails(List<ClassInfo> outputGuardrailClassInfos, int maxRetries) {
            this(outputGuardrailClassInfos, maxRetries, maxRetries);
        }

        public List<String> asClassNames() {
            return this.outputGuardrailClassInfos.stream()
                    .map(classInfo -> classInfo.name().toString())
                    .toList();
        }
    }

    public Integer getMaxToolCallingRoundTrips() {
        return maxToolCallingRoundTrips;
    }

    public Integer getMaxToolCallsPerResponse() {
        return maxToolCallsPerResponse;
    }

    public boolean isAllowContinuousForcedToolCalling() {
        return allowContinuousForcedToolCalling;
    }

    public Boolean getExecuteToolsConcurrently() {
        return executeToolsConcurrently;
    }

    public DotName getChatMemoryFlushStrategySupplierClassDotName() {
        return chatMemoryFlushStrategySupplierClassDotName;
    }

    public DotName getDefaultMemoryIdProviderClassDotName() {
        return defaultMemoryIdProviderClassDotName;
    }

    public void setDefaultMemoryIdProviderClassDotName(DotName defaultMemoryIdProviderClassDotName) {
        this.defaultMemoryIdProviderClassDotName = defaultMemoryIdProviderClassDotName;
    }

    /**
     * @return the skill names from {@code @Skills}, or null if not configured.
     *         An empty list means all skills.
     */
    public List<String> getSkillNames() {
        return skillNames;
    }

    public boolean hasMethodLevelSkills() {
        return hasMethodLevelSkills;
    }

}
