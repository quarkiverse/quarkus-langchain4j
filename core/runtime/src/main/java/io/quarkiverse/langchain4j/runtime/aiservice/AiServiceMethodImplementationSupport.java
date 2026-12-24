package io.quarkiverse.langchain4j.runtime.aiservice;

import static dev.langchain4j.agent.tool.ReturnBehavior.IMMEDIATE;
import static dev.langchain4j.agent.tool.ReturnBehavior.IMMEDIATE_IF_LAST;
import static dev.langchain4j.model.chat.Capability.RESPONSE_FORMAT_JSON_SCHEMA;
import static dev.langchain4j.model.chat.request.ResponseFormatType.JSON;
import static dev.langchain4j.service.AiServices.removeToolMessages;
import static dev.langchain4j.service.AiServices.verifyModerationIfNeeded;
import static dev.langchain4j.service.IllegalConfigurationException.illegalConfiguration;
import static io.quarkiverse.langchain4j.runtime.ResponseSchemaUtil.hasResponseSchema;

import java.lang.reflect.Array;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;

import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.config.ConfigValue;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.eclipse.microprofile.context.ThreadContext;
import org.jboss.logging.Logger;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.audio.Audio;
import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.AudioContent;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.PdfFileContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.message.VideoContent;
import dev.langchain4j.data.pdf.PdfFile;
import dev.langchain4j.data.video.Video;
import dev.langchain4j.guardrail.ChatExecutor;
import dev.langchain4j.guardrail.GuardrailRequestParams;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.invocation.InvocationParameters;
import dev.langchain4j.invocation.LangChain4jManaged;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.PromptTemplate;
import dev.langchain4j.model.input.structured.StructuredPrompt;
import dev.langchain4j.model.input.structured.StructuredPromptProcessor;
import dev.langchain4j.model.moderation.Moderation;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.observability.api.event.AiServiceCompletedEvent;
import dev.langchain4j.observability.api.event.AiServiceErrorEvent;
import dev.langchain4j.observability.api.event.AiServiceRequestIssuedEvent;
import dev.langchain4j.observability.api.event.AiServiceResponseReceivedEvent;
import dev.langchain4j.observability.api.event.AiServiceStartedEvent;
import dev.langchain4j.observability.api.event.RetrievalAugmentedEvent;
import dev.langchain4j.rag.AugmentationRequest;
import dev.langchain4j.rag.AugmentationResult;
import dev.langchain4j.rag.query.Metadata;
import dev.langchain4j.service.AiServiceContext;
import dev.langchain4j.service.AiServiceTokenStream;
import dev.langchain4j.service.AiServiceTokenStreamParameters;
import dev.langchain4j.service.Result;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.V;
import dev.langchain4j.service.guardrail.ToolGuardrailService;
import dev.langchain4j.service.output.ServiceOutputParser;
import dev.langchain4j.service.tool.AiServiceTool;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import dev.langchain4j.service.tool.ToolService;
import dev.langchain4j.service.tool.ToolServiceContext;
import dev.langchain4j.service.tool.ToolServiceResult;
import dev.langchain4j.service.tool.policy.ToolApprovalMarker;
import dev.langchain4j.service.tool.policy.ToolApprovalResponse;
import dev.langchain4j.service.tool.policy.ToolCallPolicyUtils;
import dev.langchain4j.spi.ServiceHelper;
import io.quarkiverse.langchain4j.AudioUrl;
import io.quarkiverse.langchain4j.ImageUrl;
import io.quarkiverse.langchain4j.PdfUrl;
import io.quarkiverse.langchain4j.VideoUrl;
import io.quarkiverse.langchain4j.memory.HistoryViewChatMemory;
import io.quarkiverse.langchain4j.response.ResponseAugmenterParams;
import io.quarkiverse.langchain4j.runtime.ContextLocals;
import io.quarkiverse.langchain4j.runtime.QuarkusServiceOutputParser;
import io.quarkiverse.langchain4j.runtime.ResponseSchemaUtil;
import io.quarkiverse.langchain4j.runtime.ToolCallsLimitExceededException;
import io.quarkiverse.langchain4j.runtime.aiservice.GuardrailsSupport.OutputGuardrailStreamingMapper;
import io.quarkiverse.langchain4j.runtime.config.AiServiceConfig;
import io.quarkiverse.langchain4j.runtime.skills.SkillsConfigurator;
import io.quarkiverse.langchain4j.runtime.tool.QuarkusToolExecutor;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.InputGuardedToolExecutor;
import io.quarkiverse.langchain4j.runtime.tool.guardrails.ToolInputGuardrailBridge;
import io.quarkiverse.langchain4j.runtime.types.TypeSignatureParser;
import io.quarkiverse.langchain4j.runtime.types.TypeUtil;
import io.quarkiverse.langchain4j.spi.DefaultMemoryIdProvider;
import io.quarkus.arc.Arc;
import io.quarkus.arc.InstanceHandle;
import io.quarkus.runtime.BlockingOperationControl;
import io.quarkus.virtual.threads.VirtualThreadsRecorder;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.infrastructure.Infrastructure;
import io.vertx.core.Context;

/**
 * Provides the basic building blocks that the generated Interface methods call
 * into
 */
public class AiServiceMethodImplementationSupport {

    private static final Logger log = Logger.getLogger(AiServiceMethodImplementationSupport.class);
    private static final int DEFAULT_MAX_TOOL_CALLS_PER_RESPONSE = 0;
    private static final boolean DEFAULT_EXECUTE_TOOLS_CONCURRENTLY = false;
    private static final String USER_MESSAGE_ANNOTATION = "dev.langchain4j.service.UserMessage";
    private static final List<DefaultMemoryIdProvider> DEFAULT_MEMORY_ID_PROVIDERS;

    private static final ServiceOutputParser SERVICE_OUTPUT_PARSER = new QuarkusServiceOutputParser(); // TODO: this
                                                                                                       // might need to
                                                                                                       // be improved

    static {
        var defaultMemoryIdProviders = ServiceHelper.loadFactories(
                DefaultMemoryIdProvider.class);
        if (defaultMemoryIdProviders.isEmpty()) {
            DEFAULT_MEMORY_ID_PROVIDERS = Collections.emptyList();
        } else {
            DEFAULT_MEMORY_ID_PROVIDERS = new ArrayList<>(defaultMemoryIdProviders);
            DEFAULT_MEMORY_ID_PROVIDERS.sort(new Comparator<>() {
                @Override
                public int compare(DefaultMemoryIdProvider o1, DefaultMemoryIdProvider o2) {
                    return Integer.compare(o1.priority(), o2.priority());
                }
            });
        }
    }

    /**
     * This method is called by the implementations of each ai service method.
     */
    public Object implement(Input input) {
        if (ContextLocals.duplicatedContextActive()) {
            ContextLocals.put(AiServiceConstants.AI_SERVICE_CLASS_NAME, input.context.aiServiceClass.getName());
            ContextLocals.put(AiServiceConstants.AI_SERVICE_METHODNAME, input.createInfo.getMethodName());
        }

        QuarkusAiServiceContext context = input.context;
        AiServiceMethodCreateInfo createInfo = input.createInfo;
        Object[] methodArgs = input.methodArgs;
        ModelProvider modelProvider;
        ChatRequestParameters defaultRequestParameters;

        if (context.chatModel != null) {
            var chatModel = context.effectiveChatModel(createInfo, methodArgs);
            modelProvider = chatModel.provider();
            defaultRequestParameters = chatModel.defaultRequestParameters();
        } else {
            var streamingChatModel = context.effectiveStreamingChatModel(createInfo, methodArgs);
            modelProvider = streamingChatModel.provider();
            defaultRequestParameters = streamingChatModel.defaultRequestParameters();
        }

        InvocationContext invocationContext = InvocationContext.builder()
                .invocationId(UUID.randomUUID())
                .interfaceName(context.aiServiceClass.getName())
                .methodName(createInfo.getMethodName())
                .modelProvider(modelProvider)
                .methodArguments((methodArgs != null) ? Arrays.asList(methodArgs) : List.of())
                .chatMemoryId(
                        memoryId(context, createInfo, methodArgs))
                .invocationParameters(findInvocationParams(methodArgs))
                .managedParameters(LangChain4jManaged.current())
                .defaultRequestParameters(defaultRequestParameters)
                .timestampNow()
                .build();

        // TODO: add validation
        try {
            var result = doImplement(createInfo, invocationContext, context);

            return result;
        } catch (Exception e) {

            // New firing
            context.eventListenerRegistrar.fireEvent(
                    AiServiceErrorEvent.builder()
                            .invocationContext(invocationContext)
                            .error(e)
                            .build());

            throw e;
        }
    }

    private static Object doImplement(AiServiceMethodCreateInfo methodCreateInfo, InvocationContext invocationContext,
            QuarkusAiServiceContext context) {
        if (TypeUtil.isMultiOrFlowPublisher(methodCreateInfo.getReturnType())
                && !BlockingOperationControl.isBlockingAllowed()) {
            // this a special case where we can't block, so we need to delegate the to a worker pool
            // as so many of the things done in LangChain4j are blocking
            return Multi.createFrom().deferred(
                    () -> ((Multi<?>) doImplement0(methodCreateInfo, invocationContext, context)))
                    .runSubscriptionOn(createExecutor());
        } else {
            return doImplement0(methodCreateInfo, invocationContext, context);
        }
    }

    private static Object doImplement0(AiServiceMethodCreateInfo methodCreateInfo, InvocationContext invocationContext,
            QuarkusAiServiceContext context) {
        ToolApprovalSupport.Resume resume = new ToolApprovalSupport.Resume();
        try {
            return doImplement1(methodCreateInfo, invocationContext, context, resume);
        } catch (Throwable failure) {
            if (resume.suspendedAiMessage != null && !(failure instanceof VirtualMachineError)) {
                // the suspension is off, and the messages of a failed invocation are not committed: no call of the
                // resumed reply may stay without a result in the chat memory
                ToolApprovalMarker.storeMissingResults(resume.chatMemory, resume.suspendedAiMessage, failure);
            }
            throw failure;
        }
    }

    private static Object doImplement1(AiServiceMethodCreateInfo methodCreateInfo, InvocationContext invocationContext,
            QuarkusAiServiceContext context, ToolApprovalSupport.Resume resume) {
        boolean isRunningOnWorkerThread = !Context.isOnEventLoopThread();
        Object[] methodArgs = invocationContext.methodArguments().toArray(Object[]::new);
        Object memoryId = invocationContext.chatMemoryId();

        var chatMemory = context.hasChatMemory() ? context.chatMemoryService.getOrCreateChatMemory(memoryId) : null;
        if (methodCreateInfo.isChatMemoryMayBlock() && chatMemory instanceof HistoryViewChatMemory
                && TypeUtil.isTokenStream(methodCreateInfo.getReturnType())
                && !BlockingOperationControl.isBlockingAllowed()) {
            // the view is computed when the memory is read below, on the caller thread, and may call a model
            throw new IllegalStateException("The AI service method '" + methodCreateInfo.getInterfaceName() + "#"
                    + methodCreateInfo.getMethodName() + "' returns a TokenStream and was called on the event loop, but "
                    + "its chat memory may block when it is read (for example to compact the conversation). Call it from "
                    + "a worker thread (e.g. annotate the endpoint with @Blocking) or return a Multi instead.");
        }
        CommittableChatMemory committableChatMemory = determineCommittableChatMemory(chatMemory,
                context.chatMemoryFlushStrategy);

        // a resume method takes a ToolApprovalResponse instead of a user message: it continues the conversation that
        // the chat memory holds, from the reply whose tool calls waited for approval
        ToolApprovalResponse toolApprovalResponse = ToolApprovalSupport.toolApprovalResponse(methodArgs);
        boolean resuming = toolApprovalResponse != null;
        // A resumed invocation continues the method that suspended: the resume method only says how the result is
        // returned (blocking or streamed) and brings the arguments that are not kept with a suspension. The tools, the
        // response format, the output guardrails and the response augmenter are the ones of the method that suspended.
        if (resuming) {
            ToolApprovalSupport.ensureCanResume(methodCreateInfo, chatMemory);
        }
        final AiServiceMethodCreateInfo continuedMethod = resuming
                ? ToolApprovalSupport.suspendedMethod(context, methodCreateInfo, toolApprovalResponse)
                : methodCreateInfo;
        ToolApprovalSupport.ensureSameContent(methodCreateInfo, continuedMethod);

        Optional<SystemMessage> systemMessage = resuming ? Optional.empty()
                : prepareSystemMessage(methodCreateInfo, methodArgs, context, memoryId,
                        committableChatMemory, invocationContext);

        boolean supportsJsonSchema = supportsJsonSchema(context, methodCreateInfo, methodArgs);

        UserMessage userMessage;
        String userMessageTemplate;
        Map<String, Object> templateVariables;
        // a small memory window can have dropped the user message of a resumed conversation
        boolean userMessageDropped = false;
        if (resuming) {
            // a resume has no user message of its own: the invocation continues with the one of the suspended method
            userMessage = UserMessage.findLast(committableChatMemory.messages()).orElse(null);
            if (userMessage == null) {
                // The invocation is resumed all the same, as nothing else could take the suspension off the
                // conversation. What asks for the user message, such as a tool provider, gets an empty one. It is
                // neither sent to the model nor added to the chat memory: a resume continues with what the memory holds.
                userMessageDropped = true;
                userMessage = UserMessage.from("");
            }
            userMessageTemplate = continuedMethod.getUserMessageTemplate();
            templateVariables = Map.of();
        } else {
            PreparedUserMessage preparedUserMessage = prepareUserMessage(context, methodCreateInfo, methodArgs, memoryId,
                    supportsJsonSchema);
            userMessage = preparedUserMessage.userMessage();
            userMessageTemplate = preparedUserMessage.template();
            templateVariables = preparedUserMessage.variables();
        }

        Type returnType = methodCreateInfo.getReturnType();
        boolean isMulti = TypeUtil.isMultiOrFlowPublisher(returnType);

        final boolean isStringMulti = (isMulti && returnType instanceof ParameterizedType
                && TypeUtil.isTypeOf(((ParameterizedType) returnType).getActualTypeArguments()[0], String.class));
        if (TypeUtil.isImage(returnType) || TypeUtil.isResultImage(returnType)) {
            return doImplementGenerateImage(methodCreateInfo, context, invocationContext, systemMessage, userMessage, memoryId,
                    returnType,
                    userMessageTemplate, templateVariables);
        }

        // New firing
        if (!userMessageDropped) {
            context.eventListenerRegistrar.fireEvent(
                    AiServiceStartedEvent.builder()
                            .invocationContext(invocationContext)
                            .systemMessage(systemMessage)
                            .userMessage(userMessage)
                            .build());
        }

        boolean needsMemorySeed = !resuming && needsMemorySeed(context, memoryId); // we need to know figure this out before we add
        // the system and user message

        boolean hasMethodSpecificTools = continuedMethod.getToolClassInfo() != null
                && !continuedMethod.getToolClassInfo().isEmpty();
        List<ToolSpecification> toolSpecifications = hasMethodSpecificTools ? continuedMethod.getToolSpecifications()
                : context.toolService.toolSpecifications();
        Map<String, ToolExecutor> toolExecutors = hasMethodSpecificTools ? continuedMethod.getToolExecutors()
                : context.toolService.toolExecutors();
        // the dynamic tool providers add to it from the thread that runs the tool loop
        Map<String, ReturnBehavior> toolReturnBehaviors = new ConcurrentHashMap<>();
        // the tools as their tool providers described them: they say whether a tool requires approval
        Map<String, AiServiceTool> providedTools = new HashMap<>();

        toolSpecifications = toolSpecifications != null ? new ArrayList<>(toolSpecifications) : new ArrayList<>();
        toolExecutors = toolExecutors != null ? new HashMap<>(toolExecutors) : new HashMap<>();
        for (ToolProvider toolProvider : context.toolService.toolProviders()) {
            if (toolProvider.isDynamic()) {
                // evaluated before each LLM call instead, see createToolServiceContext
                continue;
            }
            ToolProviderRequest request = new QuarkusToolProviderRequest(invocationContext, userMessage,
                    continuedMethod.getMcpClientNames());
            ToolProviderResult result = toolProvider.provideTools(request);
            for (AiServiceTool tool : result.aiServiceTools()) {
                toolReturnBehaviors.put(tool.name(), tool.returnBehavior());
                providedTools.put(tool.name(), tool);
            }
            for (ToolSpecification specification : result.tools().keySet()) {
                toolSpecifications.add(specification);
                toolExecutors.put(specification.name(), result.tools().get(specification));
            }
        }

        // @Skills annotation support — resolve per-method or class-level skills
        List<String> effectiveSkillNames = continuedMethod.getSkillNames();
        if (effectiveSkillNames == null && context instanceof QuarkusAiServiceContext) {
            effectiveSkillNames = ((QuarkusAiServiceContext) context).classLevelSkillNames;
        }
        String skillsSystemMessage = null;
        SkillsConfigurator skillsConfigurator = effectiveSkillNames == null ? null
                : Arc.container().select(SkillsConfigurator.class).get();
        ToolProvider skillsToolProvider = skillsConfigurator == null ? null
                : skillsConfigurator.createToolProvider(effectiveSkillNames);
        boolean dynamicToolProvider = context.hasDynamicToolProvider()
                || (skillsToolProvider != null && skillsToolProvider.isDynamic());
        if (skillsToolProvider != null) {
            if (!skillsToolProvider.isDynamic()) {
                ToolProviderRequest skillsRequest = new QuarkusToolProviderRequest(invocationContext, userMessage,
                        continuedMethod.getMcpClientNames());
                ToolProviderResult skillsResult = skillsToolProvider.provideTools(skillsRequest);
                for (ToolSpecification spec : skillsResult.tools().keySet()) {
                    toolSpecifications.add(spec);
                    toolExecutors.put(spec.name(), skillsResult.tools().get(spec));
                }
            }
            skillsSystemMessage = skillsConfigurator.buildSkillsSystemMessage(effectiveSkillNames);
        }

        // the user message before RAG augmentation; it is what gets stored in the chat memory when
        // AiServices.storeRetrievedContentInChatMemory(false) was requested
        UserMessage originalUserMessage = userMessage;

        // Whether a tool call of this invocation can need a decision before it runs. The calls are then decided by
        // the upstream ToolService (tool call policy and tools that require approval), round by round.
        boolean toolsRequireApproval = ToolApprovalSupport.anyRequiresApproval(toolExecutors);
        boolean providedToolsRequireApproval = ToolApprovalSupport.anyRequiresApproval(providedTools.values());
        // The tools of a tool provider are only known now. When one of them requires approval and the method cannot
        // return a suspension, the ToolService fails the round of such a call.
        if (toolsRequireApproval || (providedToolsRequireApproval && chatMemory != null
                && ToolApprovalSupport.canReturnSuspension(methodCreateInfo.getReturnType()))) {
            context.suspendForMarkedTools();
        }
        boolean toolApprovalActive = toolsRequireApproval || context.hasToolCallPolicy() || providedToolsRequireApproval;
        if (toolApprovalActive && !resuming && chatMemory != null) {
            // a new message while tool calls wait for approval: fails before anything else sees the message
            ToolApprovalMarker.ensureNoSuspendedRound(committableChatMemory.messages(), memoryId);
        }

        AugmentationResult augmentationResult = null;
        if (context.retrievalAugmentor != null && !resuming) {
            Metadata metadata = Metadata.builder()
                    .chatMessage(userMessage)
                    .systemMessage(systemMessage.orElse(null))
                    .chatMemory(committableChatMemory.messages())
                    .invocationContext(invocationContext)
                    .build();
            AugmentationRequest augmentationRequest = new AugmentationRequest(userMessage, metadata);

            augmentationResult = context.retrievalAugmentor.augment(augmentationRequest);

            // New firing
            context.eventListenerRegistrar.fireEvent(
                    RetrievalAugmentedEvent.builder()
                            .invocationContext(invocationContext)
                            .chatMessage(userMessage)
                            .contents(augmentationResult.contents())
                            .build());

            userMessage = (UserMessage) augmentationResult.chatMessage();
        }

        var guardrailService = context.guardrailService();

        var guardrailParams = GuardrailRequestParams.builder()
                .chatMemory(chatMemory)
                .augmentationResult(augmentationResult)
                .userMessageTemplate(userMessageTemplate)
                .variables(templateVariables)
                .invocationContext(invocationContext)
                .aiServiceListenerRegistrar(context.eventListenerRegistrar)
                .build();
        var outputGuardrailParams = guardrailParams.toBuilder().chatMemory(committableChatMemory).build();

        if (!resuming) {
            userMessage = GuardrailsSupport.executeInputGuardrails(guardrailService, userMessage, methodCreateInfo,
                    guardrailParams);
        }

        List<ChatMessage> messagesToSend;
        if (resuming) {
            messagesToSend = committableChatMemory.messages();
        } else if (context.hasChatMemory()) {
            // with storeRetrievedContentInChatMemory(false) the memory keeps the user message as it was before RAG
            // augmentation, while the model is still sent the augmented one (mirrors upstream DefaultAiServices)
            ChatMessage userMessageToStore = (augmentationResult != null && !context.storeRetrievedContentInChatMemory)
                    ? originalUserMessage
                    : userMessage;
            messagesToSend = createMessagesToSendForExistingMemory(systemMessage, userMessage, userMessageToStore,
                    committableChatMemory, needsMemorySeed, context, methodCreateInfo);
        } else {
            messagesToSend = createMessagesToSendForNoMemory(systemMessage, userMessage, needsMemorySeed, context,
                    methodCreateInfo);
            // Seed the local memory so the tool-execution loop can read back the conversation history
            for (ChatMessage msg : messagesToSend) {
                committableChatMemory.add(msg);
            }
        }

        if (skillsSystemMessage != null) {
            boolean appended = false;
            for (int i = 0; i < messagesToSend.size(); i++) {
                if (messagesToSend.get(i) instanceof dev.langchain4j.data.message.SystemMessage existing) {
                    messagesToSend.set(i,
                            dev.langchain4j.data.message.SystemMessage.from(existing.text() + "\n\n" + skillsSystemMessage));
                    appended = true;
                    break;
                }
            }
            if (!appended) {
                messagesToSend.add(0, dev.langchain4j.data.message.SystemMessage.from(skillsSystemMessage));
            }
        }

        if (TypeUtil.isTokenStream(returnType)) {
            // NOTE - only the quarkus-specific output guardrails aren't implemented using a
            // TokenStream
            // Upstream supports it
            if (!resuming) {
                committableChatMemory.commit(); // for streaming cases, we really have to commit because all alternatives
                                                // are worse
            }
            // the token stream decides about the tool calls itself, and runs a suspended round as it was decided
            ToolServiceContext tokenStreamToolServiceContext = createToolServiceContext(context, continuedMethod,
                    invocationContext, originalUserMessage, messagesToSend, toolSpecifications, toolExecutors,
                    toolReturnBehaviors, providedTools, skillsToolProvider, null);
            if (resuming) {
                prepareStreamedResume(context, toolApprovalResponse, tokenStreamToolServiceContext, messagesToSend,
                        memoryId);
            }
            var aiServiceTokenStreamParams = tokenStreamParameters(context, invocationContext, messagesToSend,
                    tokenStreamToolServiceContext,
                    augmentationResult,
                    new ToolExecutionDispatchingStreamingChatModel(
                            context.effectiveStreamingChatModel(methodCreateInfo, methodArgs), context, methodCreateInfo,
                            toolExecutors, dynamicToolProvider, null, false, null))
                    .toolApprovalResponse(toolApprovalResponse)
                    .methodKey(continuedMethod)
                    .commonGuardrailParams(outputGuardrailParams)
                    .build();
            return new AiServiceTokenStream(aiServiceTokenStreamParams);
        }

        var actualAugmentationResult = augmentationResult;
        var actualUserMessage = userMessage;

        if (isMulti) {
            if (!resuming) {
                committableChatMemory.commit(); // for streaming cases, we really have to commit because all alternatives
                                                // are worse
            }
            var hasUpstreamGuardrails = continuedMethod.getOutputGuardrails().hasGuardrails();
            List<ToolSpecification> invocationToolSpecifications = toolSpecifications;
            Map<String, ToolExecutor> invocationToolExecutors = toolExecutors;
            Function<OutputGuardrailAttempts, Multi<ChatEvent>> tokenStreamMulti = new Function<>() {
                @Override
                public Multi<ChatEvent> apply(OutputGuardrailAttempts attempts) {
                    return new TokenStreamMulti(context, invocationContext, methodCreateInfo, methodArgs,
                            invocationToolExecutors, dynamicToolProvider, actualAugmentationResult != null,
                            // the dynamic tool providers are re-evaluated where the tools are executed, and may block,
                            // and so may the tool call policy and the chat memory when a suspension is taken off
                            continuedMethod.isSwitchToWorkerThreadForToolExecution() || dynamicToolProvider
                                    || toolApprovalActive,
                            isRunningOnWorkerThread,
                            new TokenStreamMulti.TokenStreamFactory() {
                                @Override
                                public TokenStream create(ToolExecutionDispatchingStreamingChatModel streamingChatModel,
                                        AtomicBoolean cancelled) {
                                    boolean retry = attempts.start(streamingChatModel);
                                    List<ChatMessage> messages = attempts.messagesToSend();
                                    ToolServiceContext toolServiceContext = createToolServiceContext(context,
                                            continuedMethod, invocationContext, originalUserMessage, messages,
                                            invocationToolSpecifications, invocationToolExecutors, toolReturnBehaviors,
                                            providedTools, skillsToolProvider, cancelled);
                                    if (retry) {
                                        // the tools that ran before the rejected answer belong to the same turn
                                        ToolService.recordCallsOfTheTurn(toolServiceContext,
                                                ToolCallPolicyUtils.callsSinceTheUserMessage(attempts.conversation()));
                                    } else if (resuming) {
                                        prepareStreamedResume(context, toolApprovalResponse, toolServiceContext, messages,
                                                memoryId);
                                    }
                                    // no method key: the output guardrails are applied to the Multi below, not by the
                                    // stream
                                    return new AiServiceTokenStream(tokenStreamParameters(context, invocationContext,
                                            messages, toolServiceContext, actualAugmentationResult, streamingChatModel)
                                            // a retry follows the answer that ended the resumed invocation
                                            .toolApprovalResponse(retry ? null : toolApprovalResponse)
                                            .build());
                                }
                            });
                }
            };

            Multi<?> stream;
            if (hasUpstreamGuardrails) {
                // each subscription of the caller has its own attempts, and a retry goes on with them
                stream = Multi.createFrom().deferred(new Supplier<Multi<?>>() {
                    @Override
                    public Multi<?> get() {
                        OutputGuardrailAttempts attempts = new OutputGuardrailAttempts(messagesToSend, chatMemory);
                        return GuardrailsSupport.accumulate(tokenStreamMulti.apply(attempts), continuedMethod)
                                .map(
                                        new OutputGuardrailStreamingMapper(
                                                guardrailService,
                                                continuedMethod,
                                                outputGuardrailParams,
                                                isStringMulti,
                                                attempts))
                                .onFailure(GuardrailsSupport::isOutputGuardrailRetry)
                                .retry()
                                .atMost(continuedMethod.getOutputGuardrails().getMaxRetriesAsSetByConfig());
                    }
                });
            } else {
                stream = tokenStreamMulti.apply(new OutputGuardrailAttempts(messagesToSend, chatMemory));
                stream = stream.filter(event -> !isStringMulti || event instanceof ChatEvent.PartialResponseEvent)
                        .map(event -> {
                            if (isStringMulti && (event instanceof ChatEvent.PartialResponseEvent)) {
                                return ((ChatEvent.PartialResponseEvent) event).getChunk();
                            }

                            return event;
                        });
            }

            return stream.plug(m -> ResponseAugmenterSupport.apply(m, continuedMethod,
                    new ResponseAugmenterParams(actualUserMessage, chatMemory, actualAugmentationResult,
                            userMessageTemplate, templateVariables)));
        }

        Future<Moderation> moderationFuture = resuming ? null
                : triggerModerationIfNeeded(context, methodCreateInfo, messagesToSend);

        ToolServiceContext toolServiceContext = createToolServiceContext(context, continuedMethod, invocationContext,
                originalUserMessage, messagesToSend, toolSpecifications, toolExecutors, toolReturnBehaviors, providedTools,
                skillsToolProvider, null);

        ChatModel chatModel = context.effectiveChatModel(methodCreateInfo, methodArgs);
        Function<ChatRequest, ChatResponse> chatModelInvoker = new Function<ChatRequest, ChatResponse>() {
            @Override
            public ChatResponse apply(ChatRequest request) {
                log.debug("Attempting to obtain AI response");
                ChatResponse nextResponse = chatModel.chat(request);
                log.debug("AI response obtained");
                ensureToolCallsWithinLimit(context, nextResponse);
                return nextResponse;
            }
        };

        // a resumed invocation sends its requests with the parameters of the method that suspended
        ChatRequest untransformedChatRequest = createChatRequest(continuedMethod, messagesToSend, chatModel,
                toolServiceContext.effectiveTools(), findChatRequestParameters(methodCreateInfo, methodArgs));
        ChatRequest chatRequest = context.chatRequestTransformer.apply(untransformedChatRequest, memoryId);
        // also calls the model again when an output guardrail asks for it
        ChatExecutor chatExecutor = ChatExecutor.builder(chatModel)
                .chatRequest(chatRequest)
                .invocationContext(invocationContext)
                .eventListenerRegistrar(context.eventListenerRegistrar)
                .build();
        ChatRequestParameters parametersAfterToolExecution = parametersAfterToolExecution(context,
                chatModel.defaultRequestParameters(), untransformedChatRequest.parameters());

        // The tool loop of LangChain4j executes the tools that the model requests and calls the model with their
        // results, until the model gives its final response, a tool ends the loop with an immediate return, or a tool
        // call has to wait for approval. It adds the responses of the model and the results of the tools to the chat
        // memory, which is committed below.
        ToolServiceResult toolServiceResult;
        if (resuming) {
            // checks that the response answers the calls that wait for approval, and takes the suspension off the chat
            // memory, before any call runs
            AiMessage suspendedAiMessage = ToolApprovalSupport.takeOffSuspension(context, toolApprovalResponse, chatMemory,
                    committableChatMemory, toolServiceContext, memoryId, resume);
            List<ChatMessage> resumedMessages = committableChatMemory.messages();
            ToolService.recordCallsOfTheTurn(toolServiceContext,
                    ToolCallPolicyUtils.callsSinceTheUserMessage(resumedMessages));
            // runs the suspended calls as they were decided, and goes on with the loop
            toolServiceResult = context.toolService.resumeInferenceAndToolsLoop(context, memoryId, suspendedAiMessage,
                    toolApprovalResponse, parametersAfterToolExecution, resumedMessages, committableChatMemory,
                    invocationContext, toolServiceContext, chatModelInvoker);
        } else {
            log.debug("Attempting to obtain AI response");

            ChatResponse firstResponse = chatExecutor.execute();

            log.debug("AI response obtained");

            // New firing
            context.eventListenerRegistrar.fireEvent(
                    AiServiceResponseReceivedEvent.builder()
                            .invocationContext(invocationContext)
                            .request(chatRequest)
                            .response(firstResponse)
                            .build());

            verifyModerationIfNeeded(moderationFuture);
            ensureToolCallsWithinLimit(context, firstResponse);

            toolServiceResult = context.toolService.executeInferenceAndToolsLoop(context, memoryId,
                    firstResponse, parametersAfterToolExecution, messagesToSend, committableChatMemory, invocationContext,
                    toolServiceContext, chatModelInvoker);
        }

        if (toolServiceResult.toolApprovalRequest() != null) {
            // The invocation is suspended: no call of the last response ran, and there is no final response. The loop
            // added that response to the chat memory with the calls that wait for approval.
            if (!TypeUtil.isResult(returnType)) {
                throw illegalConfiguration(
                        "A tool call of the AI service method '%s#%s' requires approval, but the method "
                                + "does not return Result<T>, which carries the calls to approve",
                        methodCreateInfo.getInterfaceName(), methodCreateInfo.getMethodName());
            }
            committableChatMemory.commit();
            // the suspended response, which holds the tool calls, is the last intermediate response
            List<ChatResponse> intermediateResponses = new ArrayList<>(toolServiceResult.intermediateResponses());
            intermediateResponses.add(toolServiceResult.finalResponse());
            var suspendedResult = Result.builder()
                    .content(null)
                    .tokenUsage(toolServiceResult.aggregateTokenUsage())
                    .sources(augmentationResult == null ? null : augmentationResult.contents())
                    .finishReason(FinishReason.TOOL_EXECUTION)
                    .toolExecutions(toolServiceResult.toolExecutions())
                    .intermediateResponses(intermediateResponses)
                    .toolApprovalRequest(toolServiceResult.toolApprovalRequest())
                    .build();
            context.eventListenerRegistrar.fireEvent(
                    AiServiceCompletedEvent.builder()
                            .invocationContext(invocationContext)
                            .result(suspendedResult)
                            .build());
            return suspendedResult;
        }

        if (toolServiceResult.immediateToolReturn()) {
            return immediateToolReturn(context, invocationContext, methodCreateInfo, returnType, toolReturnBehaviors,
                    committableChatMemory, augmentationResult, toolServiceResult);
        }

        ChatResponse response = toolServiceResult.finalResponse();

        // the tool loop handled a response for each round of tools and the final one, and on a resume the suspended one
        int roundTrips = toolServiceResult.intermediateResponses().size() + (resuming ? 2 : 1);
        // the model can answer a reprompt with tool execution requests, which the guardrails must not validate
        ToolAwareRepromptExecutor repromptExecutor = new ToolAwareRepromptExecutor(chatExecutor, context,
                continuedMethod.getInterfaceName(), memoryId, parametersAfterToolExecution, invocationContext,
                toolServiceContext, chatModelInvoker, toolServiceResult, roundTrips);
        Object guardrailResult;
        try {
            guardrailResult = GuardrailsSupport.executeOutputGuardrails(guardrailService, continuedMethod, response,
                    repromptExecutor, outputGuardrailParams);
        } catch (ToolAwareRepromptExecutor.ImmediateToolReturn e) {
            ToolServiceResult repromptResult = e.toolServiceResult();
            // The chat memory gets the tool calls that ended the invocation and their results in place of the answer
            // that the guardrails rejected, as if the model had made those calls instead.
            AiMessage toolCalls = repromptResult.finalResponse().aiMessage();
            committableChatMemory.replaceLastAiMessage(toolCalls);
            List<ToolExecution> lastRoundToolExecutions = lastRoundToolExecutions(repromptResult);
            for (int i = 0; i < lastRoundToolExecutions.size(); i++) {
                ToolExecutionRequest request = toolCalls.toolExecutionRequests().get(i);
                ToolExecution toolExecution = lastRoundToolExecutions.get(i);
                committableChatMemory.add(ToolExecutionResultMessage.builder()
                        .id(request.id())
                        .toolName(request.name())
                        .contents(toolExecution.resultContents())
                        .isError(toolExecution.hasFailed())
                        .attributes(toolExecution.attributes())
                        .build());
            }
            return immediateToolReturn(context, invocationContext, methodCreateInfo, returnType, toolReturnBehaviors,
                    committableChatMemory, augmentationResult, repromptResult);
        }

        if (guardrailResult instanceof ChatResponse guardrailChatResponse) {
            AiMessage validatedAiMessage = guardrailChatResponse.aiMessage();
            if (validatedAiMessage != null && !validatedAiMessage.equals(response.aiMessage())) {
                committableChatMemory.replaceLastAiMessage(validatedAiMessage);
            }
            response = guardrailChatResponse;
        }

        // everything worked as expected so let's commit the messages
        committableChatMemory.commit();

        var responseAugmenterParam = new ResponseAugmenterParams(userMessage, committableChatMemory, augmentationResult,
                userMessageTemplate, templateVariables);

        if ((guardrailResult != null) && TypeUtil.isTypeOf(returnType, guardrailResult.getClass())) {
            context.eventListenerRegistrar.fireEvent(
                    AiServiceCompletedEvent.builder()
                            .invocationContext(invocationContext)
                            .result(guardrailResult)
                            .build());

            return ResponseAugmenterSupport.invoke(guardrailResult, continuedMethod, responseAugmenterParam);
        }

        response = ChatResponse.builder().aiMessage(response.aiMessage()).metadata(response.metadata()).build();

        emitThinkingIfPresent(response, context, invocationContext);

        if (TypeUtil.isResult(returnType)) {
            var parsedResponse = SERVICE_OUTPUT_PARSER.parse(
                    response,
                    TypeUtil.resultTypeParam((ParameterizedType) returnType));
            parsedResponse = ResponseAugmenterSupport.invoke(parsedResponse, continuedMethod, responseAugmenterParam);
            // Result#finalResponse() is the response that the ChatModel returned, before a guardrail rewrote it, and
            // the finish reason is taken from it
            ChatResponse finalResponse = repromptExecutor.finalResponse();
            var result = Result.builder()
                    .content(parsedResponse)
                    .tokenUsage(repromptExecutor.tokenUsage())
                    .sources(augmentationResult == null ? null : augmentationResult.contents())
                    .finishReason(finalResponse.finishReason())
                    .toolExecutions(repromptExecutor.toolExecutions())
                    .intermediateResponses(repromptExecutor.intermediateResponses())
                    .finalResponse(finalResponse)
                    .build();

            context.eventListenerRegistrar.fireEvent(
                    AiServiceCompletedEvent.builder()
                            .invocationContext(invocationContext)
                            .result(result)
                            .build());

            return result;
        }

        var augmentedResponse = ResponseAugmenterSupport.invoke(
                SERVICE_OUTPUT_PARSER.parse(response, returnType),
                continuedMethod, responseAugmenterParam);

        context.eventListenerRegistrar.fireEvent(
                AiServiceCompletedEvent.builder()
                        .invocationContext(invocationContext)
                        .result(augmentedResponse)
                        .build());

        return augmentedResponse;
    }

    /**
     * The tools of an invocation, as the tool loop of LangChain4j needs them: the tools to send with the first request,
     * and what it takes to execute the ones that the model requests, and to find the tools of the next requests.
     *
     * @param toolReturnBehaviors the return behaviours of the tools of the tool providers, to which the ones of the other
     *        tools of the invocation are added
     * @param skillsToolProvider the tool provider of the skills of {@code @Skills}, or {@code null}; it is evaluated
     *        again before each request when it is dynamic, as it is when a skill has tools of its own
     * @param cancelled set when the invocation is cancelled, after which its tools are not executed any more, or
     *        {@code null} if the invocation cannot be cancelled
     */
    private static ToolServiceContext createToolServiceContext(QuarkusAiServiceContext context,
            AiServiceMethodCreateInfo methodCreateInfo, InvocationContext invocationContext, UserMessage userMessage,
            List<ChatMessage> messages, List<ToolSpecification> toolSpecifications,
            Map<String, ToolExecutor> toolExecutors, Map<String, ReturnBehavior> toolReturnBehaviors,
            Map<String, AiServiceTool> providedTools, ToolProvider skillsToolProvider, AtomicBoolean cancelled) {
        Map<String, ToolSpecification> toolSpecificationsByName = new HashMap<>();
        for (ToolSpecification toolSpecification : toolSpecifications) {
            toolSpecificationsByName.put(toolSpecification.name(), toolSpecification);
        }
        Map<String, ToolExecutor> invocationToolExecutors = new HashMap<>(toolExecutors);
        // what the tool call policy decides with: whether a tool requires approval, and where it comes from
        Map<String, AiServiceTool> tools = new HashMap<>();
        // the tool input guardrails run before the policy and the approval, as the ones of LangChain4j do
        Map<String, ToolGuardrailService.ToolKey> toolGuardrailKeys = new HashMap<>();
        for (Map.Entry<String, ToolExecutor> toolExecutor : toolExecutors.entrySet()) {
            String toolName = toolExecutor.getKey();
            if (toolExecutor.getValue() instanceof QuarkusToolExecutor quarkusToolExecutor) {
                toolReturnBehaviors.put(toolName, quarkusToolExecutor.returnBehavior());
            }
            AiServiceTool tool = providedTools.get(toolName);
            if (tool == null || tool.toolExecutor() != toolExecutor.getValue()) {
                ToolSpecification toolSpecification = toolSpecificationsByName.get(toolName);
                if (toolSpecification == null) {
                    // not sent to the model with the first request, such as a tool that the tool search has to find
                    toolSpecification = ToolSpecification.builder().name(toolName).build();
                }
                tool = ToolApprovalSupport.aiServiceTool(toolSpecification, toolExecutor.getValue(),
                        toolReturnBehaviors.get(toolName));
            }
            ToolExecutor invocationToolExecutor = toolExecutor.getValue();
            if (invocationToolExecutor instanceof QuarkusToolExecutor quarkusToolExecutor
                    && ToolInputGuardrailBridge.hasInputGuardrails(quarkusToolExecutor.getMethodCreateInfo())) {
                // the input guardrails of the tool run with the key, so its executor runs the tool without them
                invocationToolExecutor = new InputGuardedToolExecutor(quarkusToolExecutor);
                tool = tool.toBuilder().toolExecutor(invocationToolExecutor).build();
            }
            toolGuardrailKeys.put(toolName, ToolInputGuardrailBridge.INSTANCE.bind(tool));
            if (cancelled != null) {
                invocationToolExecutor = new CancellableToolExecutor(invocationToolExecutor, cancelled);
                tool = tool.toBuilder().toolExecutor(invocationToolExecutor).build();
            }
            invocationToolExecutors.put(toolName, invocationToolExecutor);
            tools.put(toolName, tool);
        }
        List<ToolProvider> dynamicToolProviders = new ArrayList<>();
        for (ToolProvider toolProvider : context.toolService.toolProviders()) {
            if (toolProvider.isDynamic()) {
                dynamicToolProviders.add(new InvocationToolProvider(toolProvider, userMessage,
                        methodCreateInfo.getMcpClientNames(), toolReturnBehaviors, cancelled));
            }
        }
        if (skillsToolProvider != null && skillsToolProvider.isDynamic()) {
            dynamicToolProviders.add(new InvocationToolProvider(skillsToolProvider, userMessage,
                    methodCreateInfo.getMcpClientNames(), toolReturnBehaviors, cancelled));
        }
        ToolServiceContext toolServiceContext = ToolServiceContext.builder()
                .effectiveTools(toolSpecifications)
                .availableTools(toolSpecifications)
                .toolExecutors(invocationToolExecutors)
                .returnBehaviors(toolReturnBehaviors)
                .dynamicToolProviders(dynamicToolProviders)
                .tools(tools)
                .toolGuardrailService(ToolInputGuardrailBridge.INSTANCE)
                .toolGuardrailKeys(toolGuardrailKeys)
                // names the method in a suspension, so that a resume continues it
                .methodKey(ToolApprovalSupport.methodKey(methodCreateInfo))
                .build();
        if (context.toolSearchService != null) {
            // only the search tools are sent upfront: the tool loop adds the tools that the model finds with them
            toolServiceContext = context.toolSearchService.adjust(toolServiceContext, messages, invocationContext);
        }
        // the tool loop evaluates the dynamic tool providers again before each of the next requests
        return ToolService.refreshDynamicProviders(toolServiceContext, messages, invocationContext);
    }

    /**
     * What a streamed resume checks before its token stream starts: that the response answers the calls that wait for
     * approval, with the tools they were decided for. The token stream takes the suspension off the chat memory when it
     * starts.
     */
    private static void prepareStreamedResume(QuarkusAiServiceContext context, ToolApprovalResponse toolApprovalResponse,
            ToolServiceContext toolServiceContext, List<ChatMessage> messages, Object memoryId) {
        ToolApprovalMarker.suspendedReplyAnsweredBy(toolApprovalResponse, messages, memoryId);
        context.toolService.ensureResumable(toolApprovalResponse, toolServiceContext);
        ToolService.recordCallsOfTheTurn(toolServiceContext, ToolCallPolicyUtils.callsSinceTheUserMessage(messages));
    }

    /**
     * What the token streams of the {@code TokenStream} and of the {@code Multi} methods have in common.
     *
     * @param streamingChatModel the model of the invocation, which the token stream calls
     */
    private static AiServiceTokenStreamParameters.Builder tokenStreamParameters(QuarkusAiServiceContext context,
            InvocationContext invocationContext, List<ChatMessage> messages, ToolServiceContext toolServiceContext,
            AugmentationResult augmentationResult, StreamingChatModel streamingChatModel) {
        return AiServiceTokenStreamParameters.builder()
                .messages(messages)
                .toolServiceContext(toolServiceContext)
                .retrievedContents(augmentationResult != null ? augmentationResult.contents() : null)
                .context(context)
                .invocationContext(invocationContext)
                .streamingChatModel(streamingChatModel)
                .toolExecutor(context.toolService.executor())
                // required by the token stream, which executes the tools with the handlers of the tool service
                .toolArgumentsErrorHandler(context.toolService.argumentsErrorHandler())
                .toolExecutionErrorHandler(context.toolService.executionErrorHandler());
    }

    /**
     * The parameters of the requests that follow a round of tools. The tool loop of LangChain4j takes them from the
     * first request, and only replaces the tool specifications.
     */
    static ChatRequestParameters parametersAfterToolExecution(QuarkusAiServiceContext context,
            ChatRequestParameters modelDefaultParameters, ChatRequestParameters parameters) {
        if (modelDefaultParameters != null && modelDefaultParameters.toolChoice() == ToolChoice.REQUIRED
                && !context.allowContinuousForcedToolCalling) {
            // This code is needed to avoid a infinite-loop when using the AiService
            // in combination with the tool-choice option set to REQUIRED.
            // If the tool-choice option is not set to AUTO after calling the tool,
            // the model may continuously reselect the same tool in subsequent responses,
            // even though the tool has already been invoked.
            return parameters.defaultedBy(ChatRequestParameters.builder().toolChoice(ToolChoice.AUTO).build());
        }
        return parameters;
    }

    /**
     * @throws ToolCallsLimitExceededException if the response requests more tool calls than the AI service allows in a
     *         single response, in which case none of them is executed
     */
    static void ensureToolCallsWithinLimit(QuarkusAiServiceContext context, ChatResponse response) {
        Integer limit = context.maxToolCallsPerResponse;
        if (limit == null || limit <= 0 || !response.aiMessage().hasToolExecutionRequests()) {
            return;
        }
        int toolCalls = response.aiMessage().toolExecutionRequests().size();
        if (toolCalls > limit) {
            throw new ToolCallsLimitExceededException(limit, toolCalls);
        }
    }

    /**
     * Ends an invocation whose tool loop a tool with an immediate return ended. The method returns the {@code Result} of
     * the loop, or the value that the tools returned.
     */
    private static Object immediateToolReturn(QuarkusAiServiceContext context, InvocationContext invocationContext,
            AiServiceMethodCreateInfo methodCreateInfo, Type returnType, Map<String, ReturnBehavior> toolReturnBehaviors,
            CommittableChatMemory committableChatMemory, AugmentationResult augmentationResult,
            ToolServiceResult toolServiceResult) {
        if (!TypeUtil.isResult(returnType)) {
            // Resolve the value first: an unresolvable return type is a configuration error, and the
            // messages of a failed invocation are not committed, like on every other failure path.
            // The value comes from the round that ended the loop, also when rounds of other tools preceded it.
            List<ToolExecution> lastRoundToolExecutions = lastRoundToolExecutions(toolServiceResult);
            List<ReturnBehavior> returnBehaviors = new ArrayList<>(lastRoundToolExecutions.size());
            for (ToolExecution toolExecution : lastRoundToolExecutions) {
                returnBehaviors.add(
                        toolReturnBehaviors.getOrDefault(toolExecution.request().name(), ReturnBehavior.TO_LLM));
            }
            Object immediateReturnValue = resolveImmediateReturnValue(returnType, returnBehaviors,
                    lastRoundToolExecutions, methodCreateInfo);
            // The tool deliberately ended the conversation turn, so this is a success path: persist the
            // messages added during the tool loop and report completion, exactly like the Result<T> path below.
            committableChatMemory.commit();
            context.eventListenerRegistrar.fireEvent(
                    AiServiceCompletedEvent.builder()
                            .invocationContext(invocationContext)
                            .result(immediateReturnValue)
                            .build());
            return immediateReturnValue;
        }
        committableChatMemory.commit();
        var result = Result.builder()
                .content(null)
                .tokenUsage(toolServiceResult.aggregateTokenUsage())
                .sources(augmentationResult == null ? null : augmentationResult.contents())
                .finishReason(FinishReason.TOOL_EXECUTION)
                .toolExecutions(toolServiceResult.toolExecutions())
                .intermediateResponses(toolServiceResult.intermediateResponses())
                .finalResponse(toolServiceResult.finalResponse())
                .build();

        context.eventListenerRegistrar.fireEvent(
                AiServiceCompletedEvent.builder()
                        .invocationContext(invocationContext)
                        .result(result)
                        .build());

        return result;
    }

    /**
     * The tool executions of the round that ended the tool loop with an immediate return. The loop records the
     * executions of every round, one for each tool execution request and in their order, and its final response is
     * then the one that requested the tools of the last round.
     */
    private static List<ToolExecution> lastRoundToolExecutions(ToolServiceResult toolServiceResult) {
        List<ToolExecution> toolExecutions = toolServiceResult.toolExecutions();
        int lastRoundSize = toolServiceResult.finalResponse().aiMessage().toolExecutionRequests().size();
        return toolExecutions.subList(toolExecutions.size() - lastRoundSize, toolExecutions.size());
    }

    private static boolean resolvesToType(Object o, Type returnType) {
        return o != null && returnType instanceof Class
                && ((Class) returnType).isAssignableFrom(o.getClass());
    }

    /**
     * Resolves the value an AI service method that does not return {@code Result<T>} yields when a tool declaring
     * {@link ReturnBehavior#IMMEDIATE} / {@link ReturnBehavior#IMMEDIATE_IF_LAST} ends the tool-calling loop.
     *
     * @throws dev.langchain4j.service.IllegalConfigurationException when the value cannot be resolved from the tool
     *         executions, in which case the method must be declared to return {@code Result<T>}
     */
    private static Object resolveImmediateReturnValue(Type returnType, List<ReturnBehavior> returnBehaviors,
            List<ToolExecution> toolExecutions, AiServiceMethodCreateInfo methodCreateInfo) {
        if (returnType.equals(void.class) || returnType.equals(Void.class)) {
            // return type is void, so just return.
            log.debug("return type is void so just return null");
            return null;
        }

        // can't automatically return if there are any TO_LLM behaviors
        if (returnBehaviors.stream().allMatch(rb -> rb == IMMEDIATE || rb == IMMEDIATE_IF_LAST)) {
            int numNullResults = 0;
            ToolExecution lastNonNullResult = null;
            for (ToolExecution execution : toolExecutions) {
                if (execution.resultObject() != null) {
                    lastNonNullResult = execution;
                } else {
                    numNullResults++;
                }
            }
            boolean returnTypeNullable = !(returnType instanceof Class) || !((Class) returnType).isPrimitive()
                    || ((Class) returnType).equals(void.class);

            if (returnTypeNullable && numNullResults == toolExecutions.size()) {
                // if all results are null, we can return null
                return null;
            } else if (numNullResults + 1 == toolExecutions.size()) {
                Object o = lastNonNullResult.resultObject();
                if (resolvesToType(o, returnType)) {
                    // if only one tool result returns non-null, we can return it
                    return lastNonNullResult.resultObject();
                }
            }
            // Cannot resolve return type.  Need to barf.
        }
        throw illegalConfiguration(
                "AI Service method '%s' call cannot resolve return type from tool executions with ReturnBehavior.%s/%s.  Use %s as your return type.",
                methodCreateInfo.getMethodName(), IMMEDIATE, IMMEDIATE_IF_LAST, Result.class.getName());
    }

    private static void emitThinkingIfPresent(ChatResponse response,
            QuarkusAiServiceContext context,
            InvocationContext invocationContext) {
        ThinkingHandler handler = context.thinkingHandler;
        if (handler == null) {
            return;
        }
        if (response == null || response.aiMessage() == null) {
            return;
        }
        String thinking = response.aiMessage().thinking();
        if (thinking == null || thinking.isBlank()) {
            return;
        }
        ThinkingEmitted event = new DefaultThinkingEmitted(thinking,
                invocationContext.methodName(),
                context.aiServiceClass,
                invocationContext.chatMemoryId(),
                Instant.now());
        try {
            handler.emit(event);
        } catch (Throwable e) {
            log.debugf(e, "@OnThinking handler on %s threw an exception", context.aiServiceClass.getName());
        }
    }

    private static InvocationParameters findInvocationParams(Object[] args) {
        if (args == null) {
            return new InvocationParameters();
        }
        for (Object arg : args) {
            if (arg != null && arg instanceof InvocationParameters) {
                return (InvocationParameters) arg;
            }
        }
        return new InvocationParameters();
    }

    static Optional<ChatRequestParameters> findChatRequestParameters(AiServiceMethodCreateInfo createInfo,
            Object[] methodArgs) {
        if (createInfo.getChatRequestParametersParamPosition().isPresent() && methodArgs != null) {
            Object arg = methodArgs[createInfo.getChatRequestParametersParamPosition().get()];
            if (arg instanceof ChatRequestParameters params) {
                return Optional.of(params);
            }
        }
        return Optional.empty();
    }

    static ChatRequest createChatRequest(AiServiceMethodCreateInfo methodCreateInfo, List<ChatMessage> messagesToSend,
            ChatModel chatModel, List<ToolSpecification> toolSpecifications,
            Optional<ChatRequestParameters> userChatRequestParameters) {
        DefaultChatRequestParameters.Builder<?> parametersBuilder;
        var jsonSchema = supportsJsonSchema(chatModel)
                ? methodCreateInfo.getResponseSchemaInfo().structuredOutputSchema()
                : Optional.<JsonSchema> empty();

        if (jsonSchema.isPresent()) {
            parametersBuilder = constructStructuredResponseParams(toolSpecifications, jsonSchema.get());
        } else {
            parametersBuilder = ChatRequestParameters.builder();
            if (toolSpecifications != null) {
                parametersBuilder.toolSpecifications(toolSpecifications);
            }
        }

        ChatRequestParameters defaultParams = parametersBuilder.build();
        ChatRequestParameters effectiveParams = userChatRequestParameters
                .map(p -> p.defaultedBy(defaultParams))
                .orElse(defaultParams);

        return ChatRequest.builder()
                .messages(messagesToSend)
                .parameters(effectiveParams)
                .build();
    }

    private static Object doImplementGenerateImage(AiServiceMethodCreateInfo methodCreateInfo,
            QuarkusAiServiceContext context, InvocationContext invocationContext,
            Optional<SystemMessage> systemMessage, UserMessage userMessage,
            Object memoryId, Type returnType, String userMessageTemplate, Map<String, Object> templateVariables) {

        // New firing
        context.eventListenerRegistrar.fireEvent(
                AiServiceStartedEvent.builder()
                        .invocationContext(invocationContext)
                        .systemMessage(systemMessage)
                        .userMessage(userMessage)
                        .build());

        // TODO: does it make sense to use the retrievalAugmentor here? What good would
        // be for us telling the LLM to use this or that information to create an
        // image?
        AugmentationResult augmentationResult = null;

        // TODO: we can only support input guardrails for now as it is tied to AiMessage
        var chatMemory = context.hasChatMemory() ? context.chatMemoryService.getChatMemory(memoryId) : null;
        var guardrailParams = GuardrailRequestParams.builder()
                .chatMemory(chatMemory)
                .augmentationResult(augmentationResult)
                .userMessageTemplate(userMessageTemplate)
                .variables(templateVariables)
                .invocationContext(invocationContext)
                .aiServiceListenerRegistrar(context.eventListenerRegistrar)
                .build();
        var um = GuardrailsSupport.executeInputGuardrails(context.guardrailService(), userMessage, methodCreateInfo,
                guardrailParams);

        var imagePrompt = systemMessage
                .map(sm -> "%s\n%s".formatted(sm.text(), um.singleText()))
                .orElseGet(um::singleText);

        context.eventListenerRegistrar.fireEvent(
                AiServiceRequestIssuedEvent.builder()
                        .invocationContext(invocationContext)
                        .request(
                                ChatRequest.builder()
                                        .messages(UserMessage.from(imagePrompt))
                                        .build())
                        .build());

        Response<Image> imageResponse = context.imageModel.generate(imagePrompt);

        // New firing
        context.eventListenerRegistrar.fireEvent(
                AiServiceCompletedEvent.builder()
                        .invocationContext(invocationContext)
                        .result(imageResponse.content())
                        .build());

        if (TypeUtil.isImage(returnType)) {
            return imageResponse.content();
        } else if (TypeUtil.isResultImage(returnType)) {
            return Result.builder()
                    .content(imageResponse)
                    .tokenUsage(imageResponse.tokenUsage())
                    .sources(augmentationResult == null ? null : augmentationResult.contents())
                    .finishReason(imageResponse.finishReason())
                    .build();
        } else {
            throw new IllegalStateException("Unsupported return type: " + returnType);
        }
    }

    private static boolean needsMemorySeed(QuarkusAiServiceContext context, Object memoryId) {
        if (context.chatMemorySeeder == null) {
            return false;
        }

        if (!context.hasChatMemory()) {
            return false;
        }

        ChatMemory chatMemory = context.chatMemoryService.getChatMemory(memoryId);
        // if the chat memory is not empty, so we don't seed it
        return chatMemory.messages().isEmpty();
    }

    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    private static List<ChatMessage> createMessagesToSendForExistingMemory(Optional<SystemMessage> systemMessage,
            ChatMessage userMessage,
            ChatMessage userMessageToStore,
            CommittableChatMemory chatMemory,
            boolean needsMemorySeed,
            QuarkusAiServiceContext context,
            AiServiceMethodCreateInfo methodCreateInfo) {
        if (systemMessage.isPresent()) {
            chatMemory.add(systemMessage.get());
        }

        if (needsMemorySeed) {
            // the seed messages always need to come after the system message and before the
            // user message
            List<ChatMessage> seedChatMessages = context.chatMemorySeeder
                    .seed(new ChatMemorySeeder.Context(methodCreateInfo.getMethodName()));
            for (ChatMessage seedChatMessage : seedChatMessages) {
                chatMemory.add(seedChatMessage);
            }
        }

        if (userMessageToStore == userMessage) {
            chatMemory.add(userMessage);
            return chatMemory.messages();
        }

        chatMemory.add(userMessageToStore);
        List<ChatMessage> result = new ArrayList<>(chatMemory.messages());
        if (!result.isEmpty() && result.get(result.size() - 1) == userMessageToStore) {
            result.set(result.size() - 1, userMessage);
        } else {
            result.add(userMessage);
        }
        return result;
    }

    @SuppressWarnings("OptionalUsedAsFieldOrParameterType")
    private static List<ChatMessage> createMessagesToSendForNoMemory(Optional<SystemMessage> systemMessage,
            ChatMessage userMessage,
            boolean needsMemorySeed,
            QuarkusAiServiceContext context,
            AiServiceMethodCreateInfo methodCreateInfo) {
        List<ChatMessage> result = new ArrayList<>();
        if (systemMessage.isPresent()) {
            result.add(systemMessage.get());
        }
        if (needsMemorySeed) {
            result.addAll(context.chatMemorySeeder
                    .seed(new ChatMemorySeeder.Context(methodCreateInfo.getMethodName())));
        }
        result.add(userMessage);
        return result;
    }

    private static DefaultChatRequestParameters.Builder<?> constructStructuredResponseParams(
            List<ToolSpecification> toolSpecifications, JsonSchema jsonSchema) {
        return ChatRequestParameters.builder()
                .toolSpecifications(toolSpecifications)
                .responseFormat(ResponseFormat.builder().type(JSON).jsonSchema(jsonSchema).build());
    }

    private static boolean supportsJsonSchema(ChatModel chatModel) {
        return (chatModel != null) && chatModel.supportedCapabilities().contains(RESPONSE_FORMAT_JSON_SCHEMA);
    }

    private static boolean supportsJsonSchema(QuarkusAiServiceContext context,
            AiServiceMethodCreateInfo methodCreateInfo,
            Object[] methodArgs) {
        return supportsJsonSchema(context.effectiveChatModel(methodCreateInfo, methodArgs));
    }

    private static Future<Moderation> triggerModerationIfNeeded(QuarkusAiServiceContext context,
            AiServiceMethodCreateInfo createInfo,
            List<ChatMessage> messages) {
        Future<Moderation> moderationFuture = null;
        if (createInfo.isRequiresModeration()) {
            log.debug("Moderation is required and it will be executed in the background");

            // TODO: don't occupy a worker thread for this and instead use the reactive API
            // provided by the client

            ExecutorService defaultExecutor = (ExecutorService) Infrastructure.getDefaultExecutor();
            moderationFuture = defaultExecutor.submit(new Callable<>() {
                @Override
                public Moderation call() {
                    List<ChatMessage> messagesToModerate = removeToolMessages(messages);
                    log.debug("Attempting to moderate messages");
                    var result = context.moderationModel.moderate(messagesToModerate).content();
                    log.debug("Moderation completed");
                    return result;
                }
            });
        }
        return moderationFuture;
    }

    private static Optional<SystemMessage> prepareSystemMessage(AiServiceMethodCreateInfo createInfo,
            Object[] methodArgs,
            QuarkusAiServiceContext context,
            Object memoryId,
            CommittableChatMemory committableChatMemory,
            InvocationContext invocationContext) {
        List<ChatMessage> previousChatMessages = committableChatMemory.messages();

        if (createInfo.getSystemMessageInfo().isEmpty()) {
            if (context.systemMessageProviderWithContext != null) {
                return Optional.ofNullable(context.systemMessageProviderWithContext.apply(invocationContext))
                        .map(SystemMessage::new);
            }
            return context.systemMessageProvider.apply(memoryId).map(SystemMessage::new);
        }
        AiServiceMethodCreateInfo.TemplateInfo systemMessageInfo = createInfo.getSystemMessageInfo().get();
        Map<String, Object> templateParams = new HashMap<>();
        Map<String, Integer> nameToParamPosition = systemMessageInfo.nameToParamPosition();
        for (var entry : nameToParamPosition.entrySet()) {
            if (entry.getKey() != null) {
                templateParams.put(entry.getKey(), methodArgs[entry.getValue()]);
            }
        }

        templateParams.put(ResponseSchemaUtil.templateParam(),
                createInfo.getResponseSchemaInfo().outputFormatInstructions());
        templateParams.put("chat_memory", previousChatMessages);
        Optional<String> maybeText = systemMessageInfo.text();
        if (maybeText.isPresent()) {
            return Optional.of(PromptTemplate.from(maybeText.get()).apply(templateParams).toSystemMessage());
        } else {
            return Optional.empty();
        }
    }

    private static PreparedUserMessage prepareUserMessage(AiServiceContext context, AiServiceMethodCreateInfo createInfo,
            Object[] methodArgs, Object memoryId, boolean supportsJsonSchema) {
        AiServiceMethodCreateInfo.UserMessageInfo userMessageInfo = createInfo.getUserMessageInfo();

        String userName = null;
        if (userMessageInfo.userNameParamPosition().isPresent()) {
            userName = methodArgs[userMessageInfo.userNameParamPosition().get()]
                    .toString(); // LangChain4j does this, but might want to make anything other than a String a
                                                                                                     // build time error
        }

        if (userMessageInfo.template().isPresent()) {
            AiServiceMethodCreateInfo.TemplateInfo templateInfo = userMessageInfo.template().get();
            Map<String, Object> templateVariables = getTemplateVariables(methodArgs, userMessageInfo);
            // the guardrails get the variables without the response schema, which is only added for the model
            Map<String, Object> guardrailVariables = new HashMap<>(templateVariables);
            String templateText;
            if (templateInfo.text().isPresent()) {
                templateText = templateInfo.text().get();
            } else {
                templateText = (String) methodArgs[templateInfo.methodParamPosition().get()];
            }

            boolean hasResponseSchema = createInfo.getResponseSchemaInfo().isInUserMessage().orElse(false)
                    || hasResponseSchema(templateText);

            if (hasResponseSchema && !createInfo.getResponseSchemaInfo().enabled()) {
                throw new RuntimeException(
                        "The %s placeholder cannot be used if the property quarkus.langchain4j.response-schema is set to false. Found in: %s"
                                .formatted(ResponseSchemaUtil.placeholder(), createInfo.getInterfaceName()));
            }

            if (createInfo.getResponseSchemaInfo().enabled()) {
                // No response schema placeholder found in the @SystemMessage and @UserMessage,
                // concat it to the UserMessage.
                if (!createInfo.getResponseSchemaInfo().isInSystemMessage() && !hasResponseSchema
                        && !supportsJsonSchema) {
                    templateText = templateText.concat(ResponseSchemaUtil.placeholder());
                }

                templateVariables.put(ResponseSchemaUtil.templateParam(),
                        createInfo.getResponseSchemaInfo().outputFormatInstructions());
            }

            Prompt prompt = PromptTemplate.from(templateText).apply(templateVariables);
            List<Content> finalContents = new ArrayList<>();
            finalContents.add(TextContent.from(prompt.text()));
            handleSpecialContentTypes(createInfo, methodArgs, finalContents);
            return new PreparedUserMessage(toUserMessage(userName, finalContents), createInfo.getUserMessageTemplate(),
                    guardrailVariables);

        } else if (userMessageInfo.paramPosition().isPresent()) {
            Integer paramIndex = userMessageInfo.paramPosition().get();
            // like in LangChain4j, the argument is the user message only when it is annotated with @UserMessage or is the
            // only argument of the method, without @V; otherwise a configured user message is used, if there is one
            Set<String> annotationTypes = createInfo.getParameterInfo().get(paramIndex).annotationTypes();
            if (!annotationTypes.contains(USER_MESSAGE_ANNOTATION)
                    && (annotationTypes.contains(V.class.getName()) || createInfo.getParameterInfo().size() > 1)) {
                Optional<String> providedUserMessage = context.userMessageProvider.apply(memoryId);
                if (providedUserMessage.isPresent()) {
                    return toProvidedUserMessage(providedUserMessage.get(), createInfo, methodArgs, userName,
                            supportsJsonSchema);
                }
            }
            Object argValue = methodArgs[paramIndex];
            if (argValue == null) {
                throw new IllegalArgumentException(
                        "Unable to construct UserMessage for class '" + context.aiServiceClass.getName()
                                + "' because parameter with index "
                                + paramIndex + " is null");
            }

            String text = toString(argValue);

            List<Content> finalContents = new ArrayList<>();
            finalContents
                    .add(TextContent.from(text.concat(supportsJsonSchema || !createInfo.getResponseSchemaInfo().enabled() ? ""
                            : createInfo.getResponseSchemaInfo().outputFormatInstructions())));
            handleSpecialContentTypes(createInfo, methodArgs, finalContents);
            return new PreparedUserMessage(toUserMessage(userName, finalContents), "", new HashMap<>());
        } else {
            // There is no user message text, but there may still be multimodal arguments
            // (Content, Image, Audio, Video, PdfFile, ...) that have to reach the model.
            List<Content> finalContents = new ArrayList<>();
            handleSpecialContentTypes(createInfo, methodArgs, finalContents);
            if (!finalContents.isEmpty()) {
                return new PreparedUserMessage(toUserMessage(userName, finalContents), "", new HashMap<>());
            }

            // the user message configured with AiServices.userMessage(...) or userMessageProvider(...),
            // this mirrors the fallback of LangChain4j's getUserMessageTemplate
            Optional<String> providedUserMessage = context.userMessageProvider.apply(memoryId);
            if (providedUserMessage.isPresent()) {
                return toProvidedUserMessage(providedUserMessage.get(), createInfo, methodArgs, userName,
                        supportsJsonSchema);
            }

            // create a user message that instructs the model to ignore it's content
            return new PreparedUserMessage(EmptyUserMessage.INSTANCE, "", new HashMap<>());
        }
    }

    private static PreparedUserMessage toProvidedUserMessage(String template, AiServiceMethodCreateInfo createInfo,
            Object[] methodArgs, String userName, boolean supportsJsonSchema) {
        Map<String, Object> templateVariables = new HashMap<>();
        for (var entry : createInfo.getUserMessageInfo().nameToParamPosition().entrySet()) {
            if (entry.getKey() != null) {
                templateVariables.put(entry.getKey(), transformTemplateParamValue(methodArgs[entry.getValue()]));
            }
        }
        String text = PromptTemplate.from(template).apply(templateVariables).text();
        if (createInfo.getResponseSchemaInfo().enabled() && !createInfo.getResponseSchemaInfo().isInSystemMessage()
                && !supportsJsonSchema) {
            text = text.concat(createInfo.getResponseSchemaInfo().outputFormatInstructions());
        }
        List<Content> finalContents = new ArrayList<>();
        finalContents.add(TextContent.from(text));
        handleSpecialContentTypes(createInfo, methodArgs, finalContents);
        return new PreparedUserMessage(toUserMessage(userName, finalContents), template, templateVariables);
    }

    private static UserMessage toUserMessage(String userName, List<Content> finalContents) {
        if (userName == null) {
            return UserMessage.userMessage(finalContents);
        } else {
            return UserMessage.userMessage(userName, finalContents);
        }
    }

    private static void handleSpecialContentTypes(AiServiceMethodCreateInfo createInfo, Object[] methodArgs,
            List<Content> finalContents) {
        for (int i = 0; i < methodArgs.length; i++) {
            Object methodArg = methodArgs[i];
            AiServiceMethodCreateInfo.ParameterInfo parameterInfo = createInfo.getParameterInfo().get(i);
            if (methodArg instanceof Content content) {
                // no @UserMessage annotation is required, same as for Image/Audio/Video/PdfFile arguments below
                finalContents.add(content);
            } else if (methodArg instanceof List<?> list) {
                Type javaType = TypeSignatureParser.parse(parameterInfo.typeDescriptor());
                if (javaType instanceof ParameterizedType pt) {
                    Type actualTypeArgument = pt.getActualTypeArguments()[0];
                    Class<?> typeArg = loadClass(actualTypeArgument);
                    if (Content.class.isAssignableFrom(typeArg)) {
                        for (Object o : list) {
                            finalContents.add((Content) o);
                        }
                    } else if (Image.class.isAssignableFrom(typeArg)) {
                        for (Object o : list) {
                            finalContents.add(ImageContent.from((Image) o));
                        }
                    } else if (Video.class.isAssignableFrom(typeArg)) {
                        for (Object o : list) {
                            finalContents.add(VideoContent.from((Video) o));
                        }
                    } else if (Audio.class.isAssignableFrom(typeArg)) {
                        for (Object o : list) {
                            finalContents.add(AudioContent.from((Audio) o));
                        }
                    } else if (PdfFile.class.isAssignableFrom(typeArg)) {
                        for (Object o : list) {
                            finalContents.add(PdfFileContent.from((PdfFile) o));
                        }
                    }
                }
            } else if (methodArg instanceof Video video) {
                finalContents.add(VideoContent.from(video));
            } else if (methodArg instanceof Audio audio) {
                finalContents.add(AudioContent.from(audio));
            } else if (methodArg instanceof PdfFile pdf) {
                finalContents.add(PdfFileContent.from(pdf));
            } else if (methodArg instanceof Image image) {
                finalContents.add(ImageContent.from(image));
            } else if (parameterInfo.annotationTypes().contains(VideoUrl.class.getName())) {
                VideoContent videoContent;
                if (methodArg instanceof String s) {
                    videoContent = VideoContent.from(s);
                } else if (methodArg instanceof URI u) {
                    videoContent = VideoContent.from(u);
                } else if (methodArg instanceof URL u) {
                    try {
                        videoContent = VideoContent.from(u.toURI());
                    } catch (URISyntaxException e) {
                        throw new RuntimeException(e);
                    }
                } else {
                    throw new IllegalStateException("Unsupported parameter type '" + methodArg.getClass()
                            + "' annotated with @VideoUrl. Offending AiService is '" + createInfo.getInterfaceName() + "#"
                            + createInfo.getMethodName());
                }
                finalContents.add(videoContent);
            } else if (parameterInfo.annotationTypes().contains(AudioUrl.class.getName())) {
                AudioContent audioContent;
                if (methodArg instanceof String s) {
                    audioContent = AudioContent.from(s);
                } else if (methodArg instanceof URI u) {
                    audioContent = AudioContent.from(u);
                } else if (methodArg instanceof URL u) {
                    try {
                        audioContent = AudioContent.from(u.toURI());
                    } catch (URISyntaxException e) {
                        throw new RuntimeException(e);
                    }
                } else {
                    throw new IllegalStateException("Unsupported parameter type '" + methodArg.getClass()
                            + "' annotated with @AudioUrl. Offending AiService is '" + createInfo.getInterfaceName() + "#"
                            + createInfo.getMethodName());
                }
                finalContents.add(audioContent);
            } else if (parameterInfo.annotationTypes().contains(PdfUrl.class.getName())) {
                PdfFileContent pdfFileContent;
                if (methodArg instanceof String s) {
                    pdfFileContent = PdfFileContent.from(s);
                } else if (methodArg instanceof URI u) {
                    pdfFileContent = PdfFileContent.from(u);
                } else if (methodArg instanceof URL u) {
                    try {
                        pdfFileContent = PdfFileContent.from(u.toURI());
                    } catch (URISyntaxException e) {
                        throw new RuntimeException(e);
                    }
                } else {
                    throw new IllegalStateException("Unsupported parameter type '" + methodArg.getClass()
                            + "' annotated with @PdfUrl. Offending AiService is '" + createInfo.getInterfaceName() + "#"
                            + createInfo.getMethodName());
                }
                finalContents.add(pdfFileContent);
            } else if (parameterInfo.annotationTypes().contains(ImageUrl.class.getName())) {
                ImageContent imageContent;
                if (methodArg instanceof String s) {
                    imageContent = ImageContent.from(s);
                } else if (methodArg instanceof URI u) {
                    imageContent = ImageContent.from(u);
                } else if (methodArg instanceof URL u) {
                    try {
                        imageContent = ImageContent.from(u.toURI());
                    } catch (URISyntaxException e) {
                        throw new RuntimeException(e);
                    }
                } else {
                    throw new IllegalStateException("Unsupported parameter type '" + methodArg.getClass()
                            + "' annotated with @ImageUrl. Offending AiService is '" + createInfo.getInterfaceName() + "#"
                            + createInfo.getMethodName());
                }
                finalContents.add(imageContent);
            }
        }
    }

    private static Class<?> loadClass(Type actualTypeArgument) {
        try {
            return Class.forName(actualTypeArgument.getTypeName(), false, Thread.currentThread()
                    .getContextClassLoader());
        } catch (ClassNotFoundException e) {
            throw new RuntimeException(e);
        }
    }

    private static Map<String, Object> getTemplateVariables(Object[] methodArgs,
            AiServiceMethodCreateInfo.UserMessageInfo userMessageInfo) {
        Map<String, Object> variables = new HashMap<>();

        if (userMessageInfo.template().isPresent()) {
            AiServiceMethodCreateInfo.TemplateInfo templateInfo = userMessageInfo.template().get();
            Map<String, Integer> nameToParamPosition = templateInfo.nameToParamPosition();

            for (var entry : nameToParamPosition.entrySet()) {
                Object value = transformTemplateParamValue(methodArgs[entry.getValue()]);
                if (entry.getKey() != null) {
                    variables.put(entry.getKey(), value);
                }
            }
        }

        return variables;
    }

    private static Object transformTemplateParamValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value.getClass().isArray()) {
            // Qute does not transform these values but LangChain4j expects to be converted
            // to a [item1, item2, item3] like syntax
            return Arrays.toString((Object[]) value);
        }
        return value;
    }

    private static Object memoryId(QuarkusAiServiceContext context, AiServiceMethodCreateInfo createInfo,
            Object[] methodArgs) {
        boolean hasChatMemoryProvider = context.hasChatMemoryProvider();
        DefaultMemoryIdProvider defaultMemoryIdProvider = context.defaultMemoryIdProvider;
        if (createInfo.getMemoryIdParamPosition().isPresent()) {
            return methodArgs[createInfo.getMemoryIdParamPosition().get()];
        }

        if (hasChatMemoryProvider) {
            // a resume method continues the conversation of the method that suspended, so without a @MemoryId it
            // uses the default memory id of that method
            ToolApprovalResponse toolApprovalResponse = ToolApprovalSupport.toolApprovalResponse(methodArgs);
            if (toolApprovalResponse != null) {
                createInfo = ToolApprovalSupport.suspendedMethod(context, createInfo, toolApprovalResponse);
            }
            String perServiceSuffix = createInfo.getSharedMemoryName().isPresent()
                    ? sharedMemoryIdSuffix(createInfo.getSharedMemoryName().get())
                    : memoryIdSuffix(createInfo.getInterfaceName(), createInfo.getMethodName());
            if (defaultMemoryIdProvider != null) {
                Object memoryId = defaultMemoryIdProvider.getMemoryId();
                if (memoryId != null) {
                    return memoryId + perServiceSuffix;
                }
            }
            for (DefaultMemoryIdProvider provider : DEFAULT_MEMORY_ID_PROVIDERS) {
                Object memoryId = provider.getMemoryId();
                if (memoryId != null) {
                    return memoryId + perServiceSuffix;
                }
            }
            if (createInfo.getSharedMemoryName().isPresent()) {
                // No provider had an ambient id to offer, which happens when an application scoped AI service is
                // invoked outside a request context. Keep the suffix: @SharedMemory promises that its methods share
                // one memory, and without it they would all fall back into the plain "default" one.
                return "default" + perServiceSuffix;
            }
        }

        // fallback to the default since there is nothing else we can really use here
        return "default";
    }

    public static String memoryIdSuffix(String interfaceName, String methodName) {
        return "#" + interfaceName + "." + methodName;
    }

    public static String sharedMemoryIdSuffix(String sharedMemoryName) {
        return "#" + sharedMemoryName;
    }

    // TODO: share these methods with LangChain4j

    private static String toString(Object arg) {
        if (arg.getClass().isArray()) {
            return arrayToString(arg);
        } else if (arg.getClass().isAnnotationPresent(StructuredPrompt.class)) {
            return StructuredPromptProcessor.toPrompt(arg).text();
        } else {
            return arg.toString();
        }
    }

    private static String arrayToString(Object arg) {
        StringBuilder sb = new StringBuilder("[");
        int length = Array.getLength(arg);
        for (int i = 0; i < length; i++) {
            sb.append(toString(Array.get(arg, i)));
            if (i < length - 1) {
                sb.append(", ");
            }
        }
        sb.append("]");
        return sb.toString();
    }

    static int configuredMaxToolCallingRoundTrips() {
        Config config = ConfigProvider.getConfig();
        Optional<Integer> roundTrips = explicitlyConfigured(config,
                "quarkus.langchain4j.ai-service.max-tool-calling-round-trips");
        if (roundTrips.isPresent()) {
            return roundTrips.get();
        }
        // keep honoring the deprecated key for applications that still use it
        Optional<Integer> deprecated = explicitlyConfigured(config,
                "quarkus.langchain4j.ai-service.max-tool-executions");
        if (deprecated.isPresent()) {
            return deprecated.get();
        }
        return AiServiceConfig.DEFAULT_MAX_TOOL_CALLING_ROUND_TRIPS;
    }

    /**
     * Reads {@code name} only when it is explicitly configured. A value that comes from the config
     * mapping defaults must not count, or it would shadow an explicitly configured deprecated key.
     */
    private static Optional<Integer> explicitlyConfigured(Config config, String name) {
        ConfigValue value = config.getConfigValue(name);
        if (value.getSourceName() == null || "DefaultValuesConfigSource".equals(value.getSourceName())) {
            return Optional.empty();
        }
        return config.getOptionalValue(name, Integer.class);
    }

    static int configuredMaxToolCallsPerResponse() {
        return ConfigProvider.getConfig()
                .getOptionalValue("quarkus.langchain4j.ai-service.max-tool-calls-per-response", Integer.class)
                .orElse(DEFAULT_MAX_TOOL_CALLS_PER_RESPONSE);
    }

    public static boolean isExecuteToolsConcurrentlyGloballyEnabled() {
        return ConfigProvider.getConfig()
                .getOptionalValue("quarkus.langchain4j.ai-service.execute-tools-concurrently", Boolean.class)
                .orElse(DEFAULT_EXECUTE_TOOLS_CONCURRENTLY);
    }

    private static Executor createExecutor() {
        InstanceHandle<ManagedExecutor> executor = Arc.container().instance(ManagedExecutor.class);
        return executor.isAvailable() ? executor.get() : Infrastructure.getDefaultExecutor();
    }

    /**
     * Creates the executor on which the tools are executed concurrently.
     * The tools are executed on virtual threads rather than on the worker pool: the caller may occupy a worker
     * thread while waiting for the tools, and once the pool is exhausted by such callers the tools would never run.
     * When virtual threads are disabled, a dedicated unbounded pool of platform threads is used, because
     * Quarkus would otherwise fall back to the worker pool.
     * The CDI request context of the caller is propagated to the tools.
     */
    public static Executor createToolExecutor() {
        Executor executor = areVirtualThreadsEnabled() ? VirtualThreadsRecorder.getCurrent()
                : PlatformThreadToolExecutorHolder.EXECUTOR;
        InstanceHandle<ThreadContext> threadContext = Arc.container().instance(ThreadContext.class);
        if (!threadContext.isAvailable()) {
            return executor;
        }
        return new ContextPropagatingExecutor(executor, threadContext.get());
    }

    static boolean areVirtualThreadsEnabled() {
        return ConfigProvider.getConfig().getOptionalValue("quarkus.virtual-threads.enabled", Boolean.class)
                .orElse(true);
    }

    private static class PlatformThreadToolExecutorHolder {

        // like the default executor of LangChain4j: no limit on the number of threads, which are released when idle
        static final ExecutorService EXECUTOR = new ThreadPoolExecutor(0, Integer.MAX_VALUE, 1, TimeUnit.SECONDS,
                new SynchronousQueue<>(), new ThreadFactory() {
                    private final AtomicInteger counter = new AtomicInteger();

                    @Override
                    public Thread newThread(Runnable runnable) {
                        Thread thread = new Thread(runnable, "quarkus-langchain4j-tool-" + counter.incrementAndGet());
                        thread.setDaemon(true);
                        return thread;
                    }
                });
    }

    private static class ContextPropagatingExecutor implements Executor {

        private final Executor delegate;
        private final ThreadContext threadContext;

        private ContextPropagatingExecutor(Executor delegate, ThreadContext threadContext) {
            this.delegate = delegate;
            this.threadContext = threadContext;
        }

        @Override
        public void execute(Runnable command) {
            delegate.execute(threadContext.contextualRunnable(command));
        }
    }

    private static CommittableChatMemory determineCommittableChatMemory(ChatMemory chatMemory,
            ChatMemoryFlushStrategy chatMemoryFlushStrategy) {
        CommittableChatMemory committableChatMemory;
        if (chatMemory == null) {
            committableChatMemory = new LocalCommittableChatMemory();
        } else {
            if (chatMemoryFlushStrategy == ChatMemoryFlushStrategy.IMMEDIATE) {
                committableChatMemory = new ImmediateFlushChatMemory(chatMemory);
            } else {
                // we want to defer saving the new messages because the service could fail and be retried
                // this also avoids fetching data from the remote stores every time we ask for the messages
                committableChatMemory = new DefaultCommittableChatMemory(chatMemory);
            }
        }
        return committableChatMemory;
    }

    public static class Input {
        final QuarkusAiServiceContext context;
        final AiServiceMethodCreateInfo createInfo;
        final Object[] methodArgs;

        public Input(QuarkusAiServiceContext context, AiServiceMethodCreateInfo createInfo, Object[] methodArgs) {
            this.context = context;
            this.createInfo = createInfo;
            this.methodArgs = methodArgs;
        }
    }

    public interface Wrapper {

        Object wrap(Input input, Function<Input, Object> fun);
    }

    /**
     * The user message sent to the model, with the template it was rendered from and the variables of that template,
     * which the guardrails and response augmenters receive.
     */
    private record PreparedUserMessage(UserMessage userMessage, String template, Map<String, Object> variables) {
    }
}
