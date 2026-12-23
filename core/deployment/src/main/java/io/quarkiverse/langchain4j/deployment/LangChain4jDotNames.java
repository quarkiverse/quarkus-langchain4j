package io.quarkiverse.langchain4j.deployment;

import org.jboss.jandex.DotName;

import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.pdf.PdfFile;
import dev.langchain4j.exception.ToolArgumentsException;
import dev.langchain4j.exception.ToolExecutionException;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.model.audio.AudioTranscriptionModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.decision.DecisionModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.image.ImageModel;
import dev.langchain4j.model.input.structured.StructuredPrompt;
import dev.langchain4j.model.input.structured.StructuredPromptProcessor;
import dev.langchain4j.model.moderation.ModerationModel;
import dev.langchain4j.model.output.structured.Description;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.Moderate;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.UserName;
import dev.langchain4j.service.guardrail.InputGuardrails;
import dev.langchain4j.service.guardrail.OutputGuardrails;
import dev.langchain4j.service.tool.ToolErrorContext;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallApprover;
import dev.langchain4j.service.tool.policy.ToolCallPolicy;
import dev.langchain4j.service.tool.search.ToolSearchStrategy;
import dev.langchain4j.web.search.WebSearchEngine;
import dev.langchain4j.web.search.WebSearchTool;
import io.quarkiverse.langchain4j.AudioUrl;
import io.quarkiverse.langchain4j.CreatedAware;
import io.quarkiverse.langchain4j.DefaultToolExecutionErrorHandler;
import io.quarkiverse.langchain4j.HandleToolArgumentError;
import io.quarkiverse.langchain4j.HandleToolExecutionError;
import io.quarkiverse.langchain4j.ImageUrl;
import io.quarkiverse.langchain4j.ModelName;
import io.quarkiverse.langchain4j.OnThinking;
import io.quarkiverse.langchain4j.PdfUrl;
import io.quarkiverse.langchain4j.RegisterAiService;
import io.quarkiverse.langchain4j.SeedMemory;
import io.quarkiverse.langchain4j.SharedMemory;
import io.quarkiverse.langchain4j.VideoUrl;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrail;
import io.quarkiverse.langchain4j.guardrails.ToolInputGuardrails;
import io.quarkiverse.langchain4j.guardrails.ToolOutputGuardrail;
import io.quarkiverse.langchain4j.guardrails.ToolOutputGuardrails;
import io.quarkiverse.langchain4j.runtime.aiservice.ChatEvent;
import io.quarkiverse.langchain4j.runtime.aiservice.QuarkusAiServiceContextQualifier;
import io.quarkiverse.langchain4j.runtime.aiservice.ThinkingEmitted;

public class LangChain4jDotNames {
    public static final DotName CHAT_MODEL = DotName.createSimple(ChatModel.class);
    public static final DotName STREAMING_CHAT_MODEL = DotName.createSimple(StreamingChatModel.class);
    public static final DotName SCORING_MODEL = DotName.createSimple(ScoringModel.class);
    public static final DotName EMBEDDING_MODEL = DotName.createSimple(EmbeddingModel.class);
    public static final DotName MODERATION_MODEL = DotName.createSimple(ModerationModel.class);
    public static final DotName IMAGE_MODEL = DotName.createSimple(ImageModel.class);
    public static final DotName AUDIO_TRANSCRIPTION_MODEL = DotName.createSimple(AudioTranscriptionModel.class);
    public static final DotName DECISION_MODEL = DotName.createSimple(DecisionModel.class);
    public static final DotName CHAT_MESSAGE = DotName.createSimple(ChatMessage.class);
    public static final DotName TOKEN_STREAM = DotName.createSimple(TokenStream.class);
    public static final DotName OUTPUT_GUARDRAILS = DotName.createSimple(OutputGuardrails.class);
    public static final DotName INPUT_GUARDRAILS = DotName.createSimple(InputGuardrails.class);
    public static final DotName TOOL_OUTPUT_GUARDRAILS = DotName.createSimple(ToolOutputGuardrails.class);
    public static final DotName TOOL_INPUT_GUARDRAILS = DotName.createSimple(ToolInputGuardrails.class);
    public static final DotName TOOL_OUTPUT_GUARDRAIL = DotName.createSimple(ToolOutputGuardrail.class);
    public static final DotName TOOL_INPUT_GUARDRAIL = DotName.createSimple(ToolInputGuardrail.class);
    static final DotName AI_SERVICES = DotName.createSimple(AiServices.class);
    static final DotName CREATED_AWARE = DotName.createSimple(CreatedAware.class);
    public static final DotName SYSTEM_MESSAGE = DotName.createSimple(SystemMessage.class);
    public static final DotName USER_MESSAGE = DotName.createSimple(UserMessage.class);
    public static final DotName AI_MESSAGE = DotName.createSimple(AiMessage.class);
    static final DotName USER_NAME = DotName.createSimple(UserName.class);
    static final DotName IMAGE_URL = DotName.createSimple(ImageUrl.class);
    static final DotName AUDIO_URL = DotName.createSimple(AudioUrl.class);
    static final DotName PDF_URL = DotName.createSimple(PdfUrl.class);
    static final DotName VIDEO_URL = DotName.createSimple(VideoUrl.class);
    static final DotName MODERATE = DotName.createSimple(Moderate.class);
    public static final DotName ON_THINKING = DotName.createSimple(OnThinking.class);
    public static final DotName THINKING_EMITTED = DotName.createSimple(ThinkingEmitted.class);
    static final DotName MEMORY_ID = DotName.createSimple(MemoryId.class);
    static final DotName DESCRIPTION = DotName.createSimple(Description.class);
    static final DotName STRUCTURED_PROMPT = DotName.createSimple(StructuredPrompt.class);
    static final DotName STRUCTURED_PROMPT_PROCESSOR = DotName.createSimple(StructuredPromptProcessor.class);
    static final DotName DEFAULT_TOOL_EXECUTION_ERROR_HANDLER = DotName.createSimple(DefaultToolExecutionErrorHandler.class);
    public static final DotName V = DotName.createSimple(dev.langchain4j.service.V.class);

    public static final DotName MODEL_NAME = DotName.createSimple(ModelName.class);
    public static final DotName REGISTER_AI_SERVICES = DotName.createSimple(RegisterAiService.class);
    public static final DotName REGISTER_DECISION_SERVICE = DotName
            .createSimple("io.quarkiverse.langchain4j.RegisterDecisionService");
    public static final DotName THRESHOLD_PROVIDER = DotName
            .createSimple("dev.langchain4j.service.decision.ThresholdProvider");

    static final DotName BEAN_CHAT_MODEL_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanChatLanguageModelSupplier.class);

    static final DotName BEAN_STREAMING_CHAT_MODEL_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanStreamingChatLanguageModelSupplier.class);

    static final DotName CHAT_MEMORY_PROVIDER = DotName.createSimple(ChatMemoryProvider.class);

    static final DotName BEAN_CHAT_MEMORY_PROVIDER_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanChatMemoryProviderSupplier.class);

    static final DotName NO_CHAT_MEMORY_PROVIDER_SUPPLIER = DotName.createSimple(
            RegisterAiService.NoChatMemoryProviderSupplier.class);

    public static final DotName RETRIEVER = DotName.createSimple(ContentRetriever.class);
    static final DotName NO_RETRIEVER = DotName.createSimple(
            RegisterAiService.NoRetriever.class);

    public static final DotName RETRIEVAL_AUGMENTOR = DotName.createSimple(RetrievalAugmentor.class);
    static final DotName BEAN_IF_EXISTS_RETRIEVAL_AUGMENTOR_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsRetrievalAugmentorSupplier.class);

    static final DotName NO_RETRIEVAL_AUGMENTOR_SUPPLIER = DotName.createSimple(
            RegisterAiService.NoRetrievalAugmentorSupplier.class);

    static final DotName BEAN_IF_EXISTS_MODERATION_MODEL_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsModerationModelSupplier.class);

    static final DotName BEAN_IF_EXISTS_IMAGE_MODEL_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsImageModelSupplier.class);

    static final DotName BEAN_IF_EXISTS_TOOL_PROVIDER_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsToolProviderSupplier.class);

    static final DotName NO_TOOL_PROVIDER_SUPPLIER = DotName.createSimple(
            RegisterAiService.NoToolProviderSupplier.class);

    static final DotName BEAN_IF_EXISTS_TOOL_SEARCH_STRATEGY_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsToolSearchStrategySupplier.class);

    static final DotName NO_TOOL_SEARCH_STRATEGY_SUPPLIER = DotName.createSimple(
            RegisterAiService.NoToolSearchStrategySupplier.class);

    static final DotName QUARKUS_AI_SERVICE_CONTEXT_QUALIFIER = DotName.createSimple(
            QuarkusAiServiceContextQualifier.class);

    static final DotName SEED_MEMORY = DotName.createSimple(SeedMemory.class);

    static final DotName SHARED_MEMORY = DotName.createSimple(SharedMemory.class);

    static final DotName NO_SYSTEM_MESSAGE_PROVIDER_SUPPLIER = DotName.createSimple(
            RegisterAiService.NoSystemMessageProviderSupplier.class);

    static final DotName BEAN_IF_EXISTS_SYSTEM_MESSAGE_PROVIDER_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsSystemMessageProviderSupplier.class);

    static final DotName DEFAULT_CHAT_MEMORY_FLUSH_STRATEGY_SUPPLIER = DotName.createSimple(
            RegisterAiService.DefaultChatMemoryFlushStrategySupplier.class);

    static final DotName SKILLS = DotName.createSimple("io.quarkiverse.langchain4j.skills.Skills");
    static final DotName SKILL_TOOL_BOX = DotName.createSimple("io.quarkiverse.langchain4j.skills.SkillToolBox");
    static final DotName SKILL_TOOL_BOXES = DotName.createSimple("io.quarkiverse.langchain4j.skills.SkillToolBoxes");
    static final DotName SKILLS_CONFIGURATOR = DotName
            .createSimple("io.quarkiverse.langchain4j.runtime.skills.SkillsConfigurator");

    static final DotName HANDLE_TOOL_ARGUMENT_ERROR = DotName.createSimple(HandleToolArgumentError.class);
    static final DotName HANDLE_TOOL_EXECUTION_ERROR = DotName.createSimple(HandleToolExecutionError.class);

    static final DotName WEB_SEARCH_TOOL = DotName.createSimple(WebSearchTool.class);
    static final DotName WEB_SEARCH_ENGINE = DotName.createSimple(WebSearchEngine.class);
    static final DotName IMAGE = DotName.createSimple(Image.class);
    static final DotName AUDIO = DotName.createSimple(dev.langchain4j.data.audio.Audio.class);
    static final DotName PDF_FILE = DotName.createSimple(PdfFile.class);
    static final DotName VIDEO = DotName.createSimple(dev.langchain4j.data.video.Video.class);
    static final DotName CONTENT = DotName.createSimple(dev.langchain4j.data.message.Content.class);
    static final DotName RESULT = DotName.createSimple(Result.class);
    public static final DotName TOOL_PROVIDER = DotName.createSimple(ToolProvider.class);
    public static final DotName TOOL_SEARCH_STRATEGY = DotName
            .createSimple(ToolSearchStrategy.class);
    public static final DotName TOOL_CALL_POLICY = DotName.createSimple(ToolCallPolicy.class);
    static final DotName BEAN_IF_EXISTS_TOOL_CALL_POLICY_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsToolCallPolicySupplier.class);
    static final DotName NO_TOOL_CALL_POLICY_SUPPLIER = DotName.createSimple(
            RegisterAiService.NoToolCallPolicySupplier.class);
    public static final DotName TOOL_CALL_APPROVER = DotName.createSimple(ToolCallApprover.class);
    static final DotName BEAN_IF_EXISTS_TOOL_CALL_APPROVER_SUPPLIER = DotName.createSimple(
            RegisterAiService.BeanIfExistsToolCallApproverSupplier.class);
    static final DotName NO_TOOL_CALL_APPROVER_SUPPLIER = DotName.createSimple(
            RegisterAiService.NoToolCallApproverSupplier.class);
    static final DotName TOOL_APPROVAL_RESPONSE = DotName.createSimple(ToolApprovalResponse.class);
    // Using the class name to keep the McpToolBox annotation in the mcp module
    public static final DotName MCP_TOOLBOX = DotName.createSimple("io.quarkiverse.langchain4j.mcp.runtime.McpToolBox");
    public static final DotName CHAT_EVENT = DotName.createSimple(ChatEvent.class);
    public static final DotName CHAT_MEMORY = DotName.createSimple(ChatMemory.class);
    public static final DotName TOOL_ERROR_HANDLER_RESULT = DotName.createSimple(ToolErrorHandlerResult.class);
    public static final DotName TOOL_ARGUMENTS_EXCEPTION = DotName.createSimple(ToolArgumentsException.class);
    public static final DotName TOOL_EXECUTION_EXCEPTION = DotName.createSimple(ToolExecutionException.class);
    public static final DotName TOOL_ERROR_CONTEXT = DotName.createSimple(ToolErrorContext.class);
}
