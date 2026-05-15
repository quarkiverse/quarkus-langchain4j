package io.quarkiverse.langchain4j.runtime.aiservice;

import static dev.langchain4j.agent.tool.ReturnBehavior.IMMEDIATE;
import static dev.langchain4j.agent.tool.ReturnBehavior.IMMEDIATE_IF_LAST;
import static dev.langchain4j.internal.Exceptions.runtime;
import static dev.langchain4j.model.chat.Capability.RESPONSE_FORMAT_JSON_SCHEMA;
import static dev.langchain4j.model.chat.request.ResponseFormatType.JSON;
import static dev.langchain4j.model.output.TokenUsage.sum;
import static dev.langchain4j.service.AiServices.removeToolMessages;
import static dev.langchain4j.service.AiServices.verifyModerationIfNeeded;
import static dev.langchain4j.service.IllegalConfigurationException.illegalConfiguration;
import static io.quarkiverse.langchain4j.runtime.ResponseSchemaUtil.hasResponseSchema;
import static io.quarkiverse.langchain4j.runtime.aiservice.ChatRequestParametersUtil.effectiveChatRequestParameters;
import static java.util.Objects.nonNull;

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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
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
import dev.langchain4j.model.output.TokenUsage;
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
import dev.langchain4j.service.output.ServiceOutputParser;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderRequest;
import dev.langchain4j.service.tool.ToolProviderResult;
import dev.langchain4j.service.tool.ToolServiceContext;
import dev.langchain4j.service.tool.search.ToolSearchService;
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
                        memoryId(createInfo, methodArgs, context.hasChatMemoryProvider(), context.defaultMemoryIdProvider))
                .invocationParameters(findInvocationParams(methodArgs))
                .managedParameters(LangChain4jManaged.current())
                .defaultRequestParameters(defaultRequestParameters)
                .timestampNow()
                .build();

        ChatHistoryRecorder recorder = newRecorder(context, invocationContext);

        // TODO: add validation
        try {
            var result = doImplement(createInfo, invocationContext, context, recorder);

            return result;
        } catch (Exception e) {
            if (recorder != null) {
                recorder.failed(e);
            }

            // New firing
            context.eventListenerRegistrar.fireEvent(
                    AiServiceErrorEvent.builder()
                            .invocationContext(invocationContext)
                            .error(e)
                            .build());

            throw e;
        }
    }

    private static ChatHistoryRecorder newRecorder(QuarkusAiServiceContext context, InvocationContext invocationContext) {
        return context.chatHistoryStore == null ? null : new ChatHistoryRecorder(context.chatHistoryStore, invocationContext);
    }

    private static Object doImplement(AiServiceMethodCreateInfo methodCreateInfo, InvocationContext invocationContext,
            QuarkusAiServiceContext context, ChatHistoryRecorder recorder) {
        if (TypeUtil.isMultiOrFlowPublisher(methodCreateInfo.getReturnType())
                && !BlockingOperationControl.isBlockingAllowed()) {
            // this a special case where we can't block, so we need to delegate the to a worker pool
            // as so many of the things done in LangChain4j are blocking
            return Multi.createFrom().deferred(new Supplier<Multi<?>>() {
                @Override
                public Multi<?> get() {
                    ChatHistoryRecorder subscriptionRecorder = newRecorder(context, invocationContext);
                    try {
                        Multi<?> multi = (Multi<?>) doImplement0(methodCreateInfo, invocationContext, context,
                                subscriptionRecorder);
                        if (subscriptionRecorder != null) {
                            multi = subscriptionRecorder.recordFailure(multi);
                        }
                        return multi;
                    } catch (RuntimeException e) {
                        if (subscriptionRecorder != null) {
                            subscriptionRecorder.failed(e);
                        }
                        throw e;
                    }
                }
            }).runSubscriptionOn(createExecutor());
        } else {
            return doImplement0(methodCreateInfo, invocationContext, context, recorder);
        }
    }

    private static Object doImplement0(AiServiceMethodCreateInfo methodCreateInfo, InvocationContext invocationContext,
            QuarkusAiServiceContext context, ChatHistoryRecorder recorder) {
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

        Optional<SystemMessage> systemMessage = prepareSystemMessage(methodCreateInfo, methodArgs, context, memoryId,
                committableChatMemory, invocationContext);

        boolean supportsJsonSchema = supportsJsonSchema(context, methodCreateInfo, methodArgs);

        UserMessage userMessage = prepareUserMessage(context, methodCreateInfo, methodArgs, supportsJsonSchema);

        if (recorder != null && userMessage != null) {
            recorder.userMessage(userMessage);
        }

        Map<String, Object> templateVariables = getTemplateVariables(methodArgs, methodCreateInfo.getUserMessageInfo());

        Type returnType = methodCreateInfo.getReturnType();
        boolean isMulti = TypeUtil.isMultiOrFlowPublisher(returnType);

        final boolean isStringMulti = (isMulti && returnType instanceof ParameterizedType
                && TypeUtil.isTypeOf(((ParameterizedType) returnType).getActualTypeArguments()[0], String.class));
        if (TypeUtil.isImage(returnType) || TypeUtil.isResultImage(returnType)) {
            Object image = doImplementGenerateImage(methodCreateInfo, context, invocationContext, systemMessage,
                    userMessage, memoryId, returnType, templateVariables);
            recordCompleted(recorder, null);
            return image;
        }

        // New firing
        context.eventListenerRegistrar.fireEvent(
                AiServiceStartedEvent.builder()
                        .invocationContext(invocationContext)
                        .systemMessage(systemMessage)
                        .userMessage(userMessage)
                        .build());

        boolean needsMemorySeed = needsMemorySeed(context, memoryId); // we need to know figure this out before we add
                                                                      // the system and user message

        boolean hasMethodSpecificTools = methodCreateInfo.getToolClassInfo() != null
                && !methodCreateInfo.getToolClassInfo().isEmpty();
        List<ToolSpecification> toolSpecifications = hasMethodSpecificTools ? methodCreateInfo.getToolSpecifications()
                : context.toolService.toolSpecifications();
        Map<String, ToolExecutor> toolExecutors = hasMethodSpecificTools ? methodCreateInfo.getToolExecutors()
                : context.toolService.toolExecutors();
        Map<String, ReturnBehavior> toolReturnBehaviors = new HashMap<>();

        toolSpecifications = toolSpecifications != null ? new ArrayList<>(toolSpecifications) : new ArrayList<>();
        toolExecutors = toolExecutors != null ? new HashMap<>(toolExecutors) : new HashMap<>();
        for (ToolProvider toolProvider : context.toolService.toolProviders()) {
            if (toolProvider.isDynamic()) {
                // evaluated before each LLM call instead, see DynamicToolProviders
                continue;
            }
            ToolProviderRequest request = new QuarkusToolProviderRequest(invocationContext, userMessage,
                    methodCreateInfo.getMcpClientNames());
            ToolProviderResult result = toolProvider.provideTools(request);
            result.aiServiceTools().stream().forEach(tool -> toolReturnBehaviors.put(tool.name(), tool.returnBehavior()));
            for (ToolSpecification specification : result.tools().keySet()) {
                toolSpecifications.add(specification);
                toolExecutors.put(specification.name(), result.tools().get(specification));
            }
        }
        List<ToolProvider> dynamicProviders = context.toolService.toolProviders().stream()
                .filter(ToolProvider::isDynamic)
                .toList();
        DynamicToolProviders dynamicToolProviders = dynamicProviders.isEmpty() ? null
                : new DynamicToolProviders(dynamicProviders, invocationContext, userMessage,
                        methodCreateInfo.getMcpClientNames());

        // @Skills annotation support — resolve per-method or class-level skills
        List<String> effectiveSkillNames = methodCreateInfo.getSkillNames();
        if (effectiveSkillNames == null && context instanceof QuarkusAiServiceContext) {
            effectiveSkillNames = ((QuarkusAiServiceContext) context).classLevelSkillNames;
        }
        String skillsSystemMessage = null;
        if (effectiveSkillNames != null) {
            SkillsConfigurator configurator = Arc.container().select(SkillsConfigurator.class).get();
            ToolProviderRequest skillsRequest = new QuarkusToolProviderRequest(invocationContext, userMessage,
                    methodCreateInfo.getMcpClientNames());
            ToolProviderResult skillsResult = configurator.createToolProvider(effectiveSkillNames)
                    .provideTools(skillsRequest);
            for (ToolSpecification spec : skillsResult.tools().keySet()) {
                toolSpecifications.add(spec);
                toolExecutors.put(spec.name(), skillsResult.tools().get(spec));
            }
            skillsSystemMessage = configurator.buildSkillsSystemMessage(effectiveSkillNames);
        }

        // the user message before RAG augmentation; it is what gets stored in the chat memory when
        // AiServices.storeRetrievedContentInChatMemory(false) was requested
        UserMessage originalUserMessage = userMessage;
        AugmentationResult augmentationResult = null;
        if (context.retrievalAugmentor != null) {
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
                .userMessageTemplate(methodCreateInfo.getUserMessageTemplate())
                .variables(templateVariables)
                .invocationContext(invocationContext)
                .aiServiceListenerRegistrar(context.eventListenerRegistrar)
                .build();

        userMessage = GuardrailsSupport.executeInputGuardrails(guardrailService, userMessage, methodCreateInfo,
                guardrailParams);

        List<ChatMessage> messagesToSend;
        if (context.hasChatMemory()) {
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
            committableChatMemory.commit(); // for streaming cases, we really have to commit because all alternatives
                                            // are worse
            if (dynamicToolProviders != null) {
                // the upstream streaming handler re-evaluates the dynamic providers before the subsequent LLM calls
                dynamicToolProviders.refresh(messagesToSend, toolSpecifications, toolExecutors, toolReturnBehaviors,
                        null);
            }
            var aiServiceTokenStreamParams = AiServiceTokenStreamParameters.builder()
                    .messages(messagesToSend)
                    .toolServiceContext(ToolServiceContext.builder()
                            .effectiveTools(toolSpecifications)
                            .availableTools(toolSpecifications)
                            .toolExecutors(toolExecutors)
                            .returnBehaviors(toolReturnBehaviors)
                            .dynamicToolProviders(dynamicToolProviders != null ? dynamicToolProviders.providers() : null)
                            .build())
                    .retrievedContents((augmentationResult != null ? augmentationResult.contents() : null))
                    .context(context)
                    .invocationContext(invocationContext)
                    .methodKey(methodCreateInfo)
                    .toolExecutor(context.toolService.executor())
                    .toolArgumentsErrorHandler((e, c) -> {
                        throw new RuntimeException(e);
                    })
                    .toolExecutionErrorHandler((e, c) -> ToolErrorHandlerResult.text(e.getMessage()))
                    .commonGuardrailParams(
                            GuardrailRequestParams.builder()
                                    .chatMemory(committableChatMemory)
                                    .augmentationResult(augmentationResult)
                                    .userMessageTemplate(methodCreateInfo.getUserMessageTemplate())
                                    .variables(templateVariables)
                                    .invocationContext(invocationContext)
                                    .aiServiceListenerRegistrar(context.eventListenerRegistrar)
                                    .build())
                    .build();
            TokenStream tokenStream = new AiServiceTokenStream(aiServiceTokenStreamParams);
            if (recorder != null) {
                tokenStream = new RecordingTokenStream(tokenStream, recorder);
            }
            return tokenStream;
        }

        var actualAugmentationResult = augmentationResult;
        var actualUserMessage = userMessage;

        if (isMulti) {
            committableChatMemory.commit(); // for streaming cases, we really have to commit because all alternatives
                                            // are worse
            var hasUpstreamGuardrails = methodCreateInfo.getOutputGuardrails().hasGuardrails();
            Multi<?> stream = new TokenStreamMulti(messagesToSend, toolSpecifications, toolExecutors, toolReturnBehaviors,
                    dynamicToolProviders,
                    (augmentationResult != null ? augmentationResult.contents() : null), context, invocationContext, memoryId,
                    // the dynamic tool providers are re-evaluated where the tools are executed, and may block
                    methodCreateInfo.isSwitchToWorkerThreadForToolExecution() || dynamicToolProviders != null,
                    isRunningOnWorkerThread,
                    methodCreateInfo, methodArgs);

            if (hasUpstreamGuardrails) {
                stream = stream.filter(o -> o instanceof ChatEvent)
                        .map(ChatEvent.class::cast)
                        .plug(s -> GuardrailsSupport.accumulate(s, methodCreateInfo))
                        .map(
                                new OutputGuardrailStreamingMapper(
                                        guardrailService,
                                        methodCreateInfo,
                                        GuardrailRequestParams.builder()
                                                .chatMemory(committableChatMemory)
                                                .augmentationResult(augmentationResult)
                                                .userMessageTemplate(methodCreateInfo.getUserMessageTemplate())
                                                .variables(templateVariables)
                                                .invocationContext(invocationContext)
                                                .aiServiceListenerRegistrar(context.eventListenerRegistrar)
                                                .build(),
                                        isStringMulti))
                        .onFailure(GuardrailsSupport::isOutputGuardrailRetry)
                        .retry()
                        .atMost(methodCreateInfo.getOutputGuardrails().getMaxRetriesAsSetByConfig());
            } else {
                stream = stream.filter(event -> !isStringMulti || event instanceof ChatEvent.PartialResponseEvent)
                        .map(event -> {
                            if (isStringMulti && (event instanceof ChatEvent.PartialResponseEvent)) {
                                return ((ChatEvent.PartialResponseEvent) event).getChunk();
                            }

                            return event;
                        });
            }

            if (recorder != null) {
                stream = recorder.attach(stream);
            }

            stream = stream.plug(m -> ResponseAugmenterSupport.apply(m, methodCreateInfo,
                    new ResponseAugmenterParams(actualUserMessage, chatMemory, actualAugmentationResult,
                            methodCreateInfo.getUserMessageTemplate(), templateVariables)));

            return stream;
        }

        Future<Moderation> moderationFuture = triggerModerationIfNeeded(context, methodCreateInfo, messagesToSend);

        // adjust() narrows the upfront catalog to the search tools; the full catalog survives in the returned
        // context so tools the model later finds can be re-added each round (see addFoundTools below).
        ToolSearchService toolSearchService = context.toolSearchService;
        ToolServiceContext toolSearchContext = null;
        if (toolSearchService != null) {
            toolSearchContext = toolSearchService.adjust(
                    new ToolServiceContext.Builder()
                            .effectiveTools(toolSpecifications)
                            .availableTools(toolSpecifications)
                            .toolExecutors(toolExecutors)
                            .build(),
                    messagesToSend, invocationContext);
            toolSpecifications = new ArrayList<>(toolSearchContext.effectiveTools());
            toolExecutors = new HashMap<>(toolSearchContext.toolExecutors());
        }
        if (dynamicToolProviders != null) {
            toolSearchContext = dynamicToolProviders.refresh(messagesToSend, toolSpecifications, toolExecutors,
                    toolReturnBehaviors, toolSearchContext);
        }

        log.debug("Attempting to obtain AI response");

        ChatRequest chatRequest = context.chatRequestTransformer
                .apply(createChatRequest(context, methodCreateInfo, methodArgs, messagesToSend, toolSpecifications),
                        memoryId);
        ChatExecutor chatExecutor = ChatExecutor.builder(context.effectiveChatModel(methodCreateInfo, methodArgs))
                .chatRequest(chatRequest)
                .invocationContext(invocationContext)
                .eventListenerRegistrar(context.eventListenerRegistrar)
                .build();

        ChatResponse response = chatExecutor.execute();

        log.debug("AI response obtained");

        // New firing
        context.eventListenerRegistrar.fireEvent(
                AiServiceResponseReceivedEvent.builder()
                        .invocationContext(invocationContext)
                        .request(chatRequest)
                        .response(response)
                        .build());

        TokenUsage tokenUsageAccumulator = response.tokenUsage();

        verifyModerationIfNeeded(moderationFuture);

        int maxSequentialToolExecutions = context.maxToolCallingRoundTrips != null
                && context.maxToolCallingRoundTrips > 0
                        ? context.maxToolCallingRoundTrips
                        : getMaxSequentialToolExecutions();
        int executionsLeft = maxSequentialToolExecutions;
        List<ToolExecution> allToolExecutions = new ArrayList<>();
        List<ChatResponse> intermediateResponses = new ArrayList<>();
        while (true) {
            if (executionsLeft-- == 0) {
                throw runtime("Something is wrong, exceeded %s sequential tool executions",
                        maxSequentialToolExecutions);
            }

            AiMessage aiMessage = response.aiMessage();
            committableChatMemory.add(aiMessage);

            if (!aiMessage.hasToolExecutionRequests()) {
                break;
            }
            intermediateResponses.add(response);

            List<ToolExecution> toolExecutions = new ArrayList<>();
            List<ToolExecutionResultMessage> toolResults = new ArrayList<>();
            List<ToolExecutionResult> rawToolResults = new ArrayList<>();
            List<ToolExecutionRequest> toolExecutionRequests = aiMessage.toolExecutionRequests();
            int maxToolCallsPerResponse;
            if (context.maxToolCallsPerResponse != null && context.maxToolCallsPerResponse != 0) {
                maxToolCallsPerResponse = context.maxToolCallsPerResponse;
            } else {
                maxToolCallsPerResponse = getMaxToolCallsPerResponse();
            }
            if (maxToolCallsPerResponse > 0) {
                log.debugv("maxToolCallsPerResponse limit set to {0}", maxToolCallsPerResponse);
            }
            // When the tools are executed concurrently, all of them are executed before the loop below processes
            // their results in request order. Otherwise, the loop below executes each tool in turn and processes
            // its result before moving on to the next tool.
            List<ToolExecutionResult> concurrentToolExecutionResults = null;
            if (context.executeToolsConcurrently && toolExecutionRequests.size() > 1) {
                // Only the tools within the limit are executed; the loop below throws ToolCallsLimitExceededException
                // once it reaches the limit
                int toolsToExecute = maxToolCallsPerResponse > 0
                        ? Math.min(toolExecutionRequests.size(), maxToolCallsPerResponse)
                        : toolExecutionRequests.size();
                concurrentToolExecutionResults = executeToolsConcurrently(context, invocationContext, toolExecutors,
                        toolExecutionRequests.subList(0, toolsToExecute));
            }
            int toolCallsCount = 0;
            List<ReturnBehavior> returnBehaviors = new ArrayList<>(toolExecutionRequests.size());
            boolean anyToolErrored = false;
            for (ToolExecutionRequest toolExecutionRequest : toolExecutionRequests) {
                if (maxToolCallsPerResponse > 0 && toolCallsCount >= maxToolCallsPerResponse) {
                    throw new ToolCallsLimitExceededException(maxToolCallsPerResponse, toolExecutionRequests.size());
                }
                ToolExecutor toolExecutor = toolExecutors.get(toolExecutionRequest.name());
                ToolExecutionResult toolExecutionResult;
                if (concurrentToolExecutionResults != null) {
                    toolExecutionResult = concurrentToolExecutionResults.get(toolCallsCount);
                } else {
                    log.debugv("Attempting to execute tool {0}", toolExecutionRequest);
                    toolExecutionResult = context.toolService.executeTool(
                            invocationContext, toolExecutors, toolExecutionRequest, null, null);
                }
                toolCallsCount++;

                // New firing
                context.eventListenerRegistrar.fireEvent(
                        dev.langchain4j.observability.api.event.ToolExecutedEvent.builder()
                                .invocationContext(invocationContext)
                                .request(toolExecutionRequest)
                                .resultContents(toolExecutionResult.resultContents())
                                .isError(toolExecutionResult.isError())
                                .build());

                ToolExecutionResultMessage toolExecutionResultMessage = ToolExecutionResultMessageUtil
                        .from(toolExecutionRequest, toolExecutionResult);

                ToolExecution toolExecution = ToolExecution.builder()
                        .request(toolExecutionRequest)
                        .result(toolExecutionResult)
                        .invocationContext(invocationContext)
                        .build();
                toolExecutions.add(toolExecution);
                allToolExecutions.add(toolExecution);
                toolResults.add(toolExecutionResultMessage);
                rawToolResults.add(toolExecutionResult);

                anyToolErrored = anyToolErrored || toolExecutionResult.isError();
                if (toolExecutor instanceof QuarkusToolExecutor quarkusExecutor) {
                    returnBehaviors.add(quarkusExecutor.returnBehavior());
                } else {
                    returnBehaviors.add(toolReturnBehaviors.getOrDefault(toolExecutionRequest.name(), ReturnBehavior.TO_LLM));
                }
            }
            for (ToolExecutionResultMessage toolResult : toolResults) {
                committableChatMemory.add(toolResult);
            }
            if (shouldReturnImmediately(anyToolErrored, returnBehaviors)) {
                if (!TypeUtil.isResult(returnType)) {
                    // Resolve the value first: an unresolvable return type is a configuration error, and the
                    // messages of a failed invocation are not committed, like on every other failure path.
                    Object immediateReturnValue = resolveImmediateReturnValue(returnType, returnBehaviors, toolExecutions,
                            methodCreateInfo);
                    // The tool deliberately ended the conversation turn, so this is a success path: persist the
                    // messages added during the tool loop and report completion, exactly like the Result<T> path below.
                    committableChatMemory.commit();
                    if (recorder != null) {
                        recorder.completed(null);
                    }
                    context.eventListenerRegistrar.fireEvent(
                            AiServiceCompletedEvent.builder()
                                    .invocationContext(invocationContext)
                                    .result(immediateReturnValue)
                                    .build());
                    return immediateReturnValue;
                }
                committableChatMemory.commit();
                ChatResponse finalResponse = intermediateResponses.remove(intermediateResponses.size() - 1);
                var result = Result.builder()
                        .content(null)
                        .tokenUsage(tokenUsageAccumulator)
                        .sources(augmentationResult == null ? null : augmentationResult.contents())
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .toolExecutions(toolExecutions)
                        .intermediateResponses(intermediateResponses)
                        .finalResponse(finalResponse)
                        .build();

                if (recorder != null) {
                    String toolTurnText = finalResponse.aiMessage().text();
                    recorder.completed(toolTurnText == null || toolTurnText.isBlank() ? null : toolTurnText);
                }

                context.eventListenerRegistrar.fireEvent(
                        AiServiceCompletedEvent.builder()
                                .invocationContext(invocationContext)
                                .result(result)
                                .build());

                return result;
            }

            if (toolSearchService != null) {
                toolSearchContext = ToolSearchService.addFoundTools(toolSearchContext, rawToolResults);
                toolSpecifications = new ArrayList<>(toolSearchContext.effectiveTools());
            }
            if (dynamicToolProviders != null) {
                toolSearchContext = dynamicToolProviders.refresh(committableChatMemory.messages(), toolSpecifications,
                        toolExecutors, toolReturnBehaviors, toolSearchContext);
            }

            log.debug("Attempting to obtain AI response");
            ChatModel effectiveChatModel = context.effectiveChatModel(methodCreateInfo, methodArgs);
            DefaultChatRequestParameters.Builder<?> parametersBuilder = ChatRequestParameters.builder();
            if (supportsJsonSchema(effectiveChatModel)) {
                Optional<JsonSchema> jsonSchema = methodCreateInfo.getResponseSchemaInfo().structuredOutputSchema();
                if (jsonSchema.isPresent()) {
                    parametersBuilder = constructStructuredResponseParams(toolSpecifications, jsonSchema.get());
                } else {
                    parametersBuilder.toolSpecifications(toolSpecifications);
                }
            } else {
                parametersBuilder.toolSpecifications(toolSpecifications);
            }

            if (nonNull(context.chatModel.defaultRequestParameters())) {
                var toolChoice = context.chatModel.defaultRequestParameters().toolChoice();
                if (nonNull(toolChoice) && toolChoice.equals(ToolChoice.REQUIRED)
                        && !context.allowContinuousForcedToolCalling) {
                    // This code is needed to avoid a infinite-loop when using the AiService
                    // in combination with the tool-choice option set to REQUIRED.
                    // If the tool-choice option is not set to AUTO after calling the tool,
                    // the model may continuously reselect the same tool in subsequent responses,
                    // even though the tool has already been invoked.
                    parametersBuilder.toolChoice(ToolChoice.AUTO);
                }
            }

            ChatRequestParameters defaultParams = parametersBuilder.build();
            Optional<ChatRequestParameters> userParams = findChatRequestParameters(methodCreateInfo, methodArgs);
            ChatRequestParameters effectiveParams = effectiveChatRequestParameters(defaultParams, userParams);

            ChatRequest request = context.chatRequestTransformer.apply(ChatRequest.builder()
                    .messages(committableChatMemory.messages())
                    .parameters(effectiveParams)
                    .build(), memoryId);
            response = effectiveChatModel.chat(request);
            log.debug("AI response obtained");

            // New firing
            context.eventListenerRegistrar.fireEvent(
                    AiServiceResponseReceivedEvent.builder()
                            .invocationContext(invocationContext)
                            .request(request)
                            .response(response)
                            .build());

            tokenUsageAccumulator = sum(tokenUsageAccumulator, response.tokenUsage());
        }

        // The last response the model produced, i.e. the first one without tool execution requests.
        // Captured before the output guardrails run, because Result#finalResponse() is documented as the
        // response returned by the ChatModel, which is what upstream's ToolServiceResult#finalResponse()
        // holds as well.
        ChatResponse finalModelResponse = response;

        String userMessageTemplate = methodCreateInfo.getUserMessageTemplate();
        var guardrailResult = GuardrailsSupport.executeOutputGuardrails(guardrailService, methodCreateInfo, response,
                chatExecutor,
                GuardrailRequestParams.builder()
                        .chatMemory(committableChatMemory)
                        .augmentationResult(augmentationResult)
                        .userMessageTemplate(methodCreateInfo.getUserMessageTemplate())
                        .variables(templateVariables)
                        .invocationContext(invocationContext)
                        .aiServiceListenerRegistrar(context.eventListenerRegistrar)
                        .build());

        if (guardrailResult instanceof ChatResponse guardrailChatResponse) {
            AiMessage validatedAiMessage = guardrailChatResponse.aiMessage();
            if (validatedAiMessage != null && !validatedAiMessage.equals(response.aiMessage())) {
                committableChatMemory.replaceLastAiMessage(validatedAiMessage);
            }
            response = guardrailChatResponse;
        }

        // everything worked as expected so let's commit the messages
        committableChatMemory.commit();

        String recordedAgentText = response.aiMessage().text();

        var responseAugmenterParam = new ResponseAugmenterParams(userMessage, committableChatMemory, augmentationResult,
                userMessageTemplate, templateVariables);

        if ((guardrailResult != null) && TypeUtil.isTypeOf(returnType, guardrailResult.getClass())) {
            context.eventListenerRegistrar.fireEvent(
                    AiServiceCompletedEvent.builder()
                            .invocationContext(invocationContext)
                            .result(guardrailResult)
                            .build());

            Object augmentedGuardrailResult = ResponseAugmenterSupport.invoke(guardrailResult, methodCreateInfo,
                    responseAugmenterParam);
            recordCompleted(recorder, recordedAgentText);
            return augmentedGuardrailResult;
        }

        response = ChatResponse.builder().aiMessage(response.aiMessage()).metadata(response.metadata()).build();

        emitThinkingIfPresent(response, context, invocationContext);

        if (TypeUtil.isResult(returnType)) {
            var parsedResponse = SERVICE_OUTPUT_PARSER.parse(
                    response,
                    TypeUtil.resultTypeParam((ParameterizedType) returnType));
            parsedResponse = ResponseAugmenterSupport.invoke(parsedResponse, methodCreateInfo, responseAugmenterParam);
            recordCompleted(recorder, recordedAgentText);
            var result = Result.builder()
                    .content(parsedResponse)
                    .tokenUsage(tokenUsageAccumulator)
                    .sources(augmentationResult == null ? null : augmentationResult.contents())
                    .finishReason(response.finishReason())
                    .toolExecutions(allToolExecutions)
                    .intermediateResponses(intermediateResponses)
                    .finalResponse(finalModelResponse)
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
                methodCreateInfo, responseAugmenterParam);
        recordCompleted(recorder, recordedAgentText);

        context.eventListenerRegistrar.fireEvent(
                AiServiceCompletedEvent.builder()
                        .invocationContext(invocationContext)
                        .result(augmentedResponse)
                        .build());

        return augmentedResponse;
    }

    private static void recordCompleted(ChatHistoryRecorder recorder, String agentText) {
        if (recorder != null) {
            recorder.completed(agentText);
        }
    }

    private static boolean resolvesToType(Object o, Type returnType) {
        return o != null && returnType instanceof Class
                && ((Class) returnType).isAssignableFrom(o.getClass());
    }

    public static boolean shouldReturnImmediately(boolean anyToolErrored, List<ReturnBehavior> returnBehaviors) {
        if (anyToolErrored) {
            return false; // if any tool call failed, LLM should receive an error so that it can attempt to fix it
        }
        if (returnBehaviors.isEmpty()) {
            return false;
        }
        if (returnBehaviors.get(returnBehaviors.size() - 1) == IMMEDIATE_IF_LAST) {
            return true;
        }
        return returnBehaviors.stream().allMatch(rb -> rb == IMMEDIATE || rb == IMMEDIATE_IF_LAST);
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

    static ChatRequest createChatRequest(QuarkusAiServiceContext context,
            AiServiceMethodCreateInfo methodCreateInfo, Object[] methodArgs,
            List<ChatMessage> messagesToSend, List<ToolSpecification> toolSpecifications) {

        return createChatRequest(methodCreateInfo, messagesToSend,
                context.effectiveChatModel(methodCreateInfo, methodArgs),
                toolSpecifications,
                findChatRequestParameters(methodCreateInfo, methodArgs));
    }

    private static Object doImplementGenerateImage(AiServiceMethodCreateInfo methodCreateInfo,
            QuarkusAiServiceContext context, InvocationContext invocationContext,
            Optional<SystemMessage> systemMessage, UserMessage userMessage,
            Object memoryId, Type returnType, Map<String, Object> templateVariables) {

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
                .userMessageTemplate(methodCreateInfo.getUserMessageTemplate())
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

    private static UserMessage prepareUserMessage(AiServiceContext context, AiServiceMethodCreateInfo createInfo,
            Object[] methodArgs, boolean supportsJsonSchema) {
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
            return toUserMessage(userName, finalContents);

        } else if (userMessageInfo.paramPosition().isPresent()) {
            Integer paramIndex = userMessageInfo.paramPosition().get();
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
            return toUserMessage(userName, finalContents);
        } else {
            // There is no user message text, but there may still be multimodal arguments
            // (Content, Image, Audio, Video, PdfFile, ...) that have to reach the model.
            List<Content> finalContents = new ArrayList<>();
            handleSpecialContentTypes(createInfo, methodArgs, finalContents);
            if (!finalContents.isEmpty()) {
                return toUserMessage(userName, finalContents);
            }

            // create a user message that instructs the model to ignore it's content
            return EmptyUserMessage.INSTANCE;
        }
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

    private static Object memoryId(AiServiceMethodCreateInfo createInfo, Object[] methodArgs,
            boolean hasChatMemoryProvider, DefaultMemoryIdProvider defaultMemoryIdProvider) {
        if (createInfo.getMemoryIdParamPosition().isPresent()) {
            return methodArgs[createInfo.getMemoryIdParamPosition().get()];
        }

        if (hasChatMemoryProvider) {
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

    private static int getMaxSequentialToolExecutions() {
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

    private static int getMaxToolCallsPerResponse() {
        return ConfigProvider.getConfig()
                .getOptionalValue("quarkus.langchain4j.ai-service.max-tool-calls-per-response", Integer.class)
                .orElse(DEFAULT_MAX_TOOL_CALLS_PER_RESPONSE);
    }

    public static boolean isExecuteToolsConcurrentlyGloballyEnabled() {
        return ConfigProvider.getConfig()
                .getOptionalValue("quarkus.langchain4j.ai-service.execute-tools-concurrently", Boolean.class)
                .orElse(DEFAULT_EXECUTE_TOOLS_CONCURRENTLY);
    }

    /**
     * Executes the requested tools concurrently. The results are returned in request order.
     */
    private static List<ToolExecutionResult> executeToolsConcurrently(QuarkusAiServiceContext context,
            InvocationContext invocationContext, Map<String, ToolExecutor> toolExecutors,
            List<ToolExecutionRequest> toolExecutionRequests) {
        return executeToolsConcurrently(context, invocationContext, toolExecutors, toolExecutionRequests, null, null);
    }

    static List<ToolExecutionResult> executeToolsConcurrently(QuarkusAiServiceContext context,
            InvocationContext invocationContext, Map<String, ToolExecutor> toolExecutors,
            List<ToolExecutionRequest> toolExecutionRequests, Consumer<BeforeToolExecution> beforeToolExecution,
            Consumer<ToolExecution> afterToolExecution) {
        Executor executor = context.toolService.effectiveToolExecutor();
        List<CompletableFuture<ToolExecutionResult>> futures = new ArrayList<>(toolExecutionRequests.size());
        for (ToolExecutionRequest toolExecutionRequest : toolExecutionRequests) {
            log.debugv("Attempting to execute tool {0} concurrently", toolExecutionRequest);
            futures.add(CompletableFuture.supplyAsync(new Supplier<>() {
                @Override
                public ToolExecutionResult get() {
                    return context.toolService.executeTool(invocationContext, toolExecutors, toolExecutionRequest,
                            beforeToolExecution, afterToolExecution);
                }
            }, executor));
        }
        // The results are awaited in request order and the first failure is rethrown.
        // All the tools are awaited before the failure is rethrown (like ToolService#combineToolResultsCollectingErrors
        // of LangChain4j, not its blocking loop), because the tools share the request context of the caller,
        // which is destroyed once the call returns
        // TODO: replace with structured concurrency (StructuredTaskScope) once the minimum JDK supports it
        List<ToolExecutionResult> results = new ArrayList<>(futures.size());
        Throwable failure = null;
        for (CompletableFuture<ToolExecutionResult> future : futures) {
            try {
                results.add(future.join());
            } catch (CompletionException e) {
                if (failure == null) {
                    failure = e.getCause();
                }
            }
        }
        if (failure != null) {
            // rethrown as is, so that callers see the same exception as when the tools are executed sequentially
            sneakyThrow(failure);
        }
        return results;
    }

    private static <E extends Throwable> void sneakyThrow(Throwable e) throws E {
        throw (E) e;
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

    private static boolean isImmediateReturnTool(String toolName, ToolExecutor toolExecutor,
            Set<String> immediateReturnToolNames) {
        // Check if the executor itself declares immediate return behavior
        if (toolExecutor instanceof QuarkusToolExecutor quarkusExecutor) {
            if (quarkusExecutor.returnBehavior() == ReturnBehavior.IMMEDIATE) {
                return true;
            }
        }

        // Otherwise, check if the tool name is in the immediate return set
        return immediateReturnToolNames.contains(toolName);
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
}
