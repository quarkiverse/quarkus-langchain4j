package io.quarkiverse.langchain4j.runtime.tool;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

import org.jboss.logging.Logger;

import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.image.Image;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.exception.ToolArgumentsException;
import dev.langchain4j.internal.Json;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.service.tool.ToolCompensatingAction;
import dev.langchain4j.service.tool.ToolExecution;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import io.quarkiverse.langchain4j.QuarkusJsonCodecFactory;
import io.quarkiverse.langchain4j.runtime.BlockingToolNotAllowedException;
import io.quarkiverse.langchain4j.runtime.prompt.Mappable;
import io.quarkus.virtual.threads.VirtualThreadsRecorder;
import io.smallrye.mutiny.Uni;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectReader;

public class QuarkusToolExecutor implements ToolExecutor {

    private static final Logger log = Logger.getLogger(QuarkusToolExecutor.class);

    // same normalization upstream's ToolArgumentsParser (formerly ToolExecutionRequestUtil) applies
    // when the arguments the LLM produced are not valid JSON at the first attempt. Trailing commas are
    // not stripped with a regex (that would also eat a ",]" inside a string value) but tolerated by
    // Jackson itself through JsonReadFeature.ALLOW_TRAILING_COMMA during the retry.
    private static final Pattern LEADING_TRAILING_QUOTE_PATTERN = Pattern.compile("^\"|\"$");
    private static final Pattern ESCAPED_QUOTE_PATTERN = Pattern.compile("\\\\\"");

    private final Context context;

    public record Context(Object tool, String toolInvokerName, String methodName, String argumentMapperClassName,
            ToolMethodCreateInfo.ExecutionModel executionModel, ReturnBehavior returnBehavior,
            boolean propagateToolExecutionExceptions, ToolMethodCreateInfo methodCreateInfo) {
    }

    /**
     * Gets the tool method metadata including guardrail configuration.
     *
     * @return the method create info, or null if not available
     */
    public ToolMethodCreateInfo getMethodCreateInfo() {
        return context.methodCreateInfo;
    }

    public interface Wrapper {

        ToolExecutionResult wrap(ToolExecutionRequest toolExecutionRequest, InvocationContext invocationContext,
                BiFunction<ToolExecutionRequest, InvocationContext, ToolExecutionResult> fun, QuarkusToolExecutor executor);
    }

    public QuarkusToolExecutor(Context context) {
        this.context = context;
    }

    public ReturnBehavior returnBehavior() {
        return context.returnBehavior;
    }

    @Override
    public String execute(ToolExecutionRequest toolExecutionRequest, Object memoryId) {
        return executeWithContext(toolExecutionRequest, InvocationContext.builder().chatMemoryId(memoryId).build())
                .resultText();
    }

    @Override
    public ToolExecutionResult executeWithContext(ToolExecutionRequest request, InvocationContext invocationContext) {
        log.debugv("About to execute {0}", request);

        // TODO Tools invocation are "imperative"
        // TODO This method is called from the caller thread
        // TODO So, we need to handle the dispatch here, depending on the caller thread and the tool invocation
        // TODO Note that we need to return a String in an imperative manner.
        // TODO We may have to check who's going to call this method from a non-blocking thread to handle the dispatch there.

        ToolInvoker invokerInstance = createInvokerInstance();
        Object[] params = prepareArguments(request, invokerInstance.methodMetadata(), invocationContext);
        // When required to block, we are invoked on a worker thread (stream with blocking tools).
        switch (context.executionModel) {
            case BLOCKING:
                if (io.vertx.core.Context.isOnEventLoopThread()) {
                    throw new BlockingToolNotAllowedException("Cannot execute blocking tools on event loop thread");
                }
                return invoke(params, invokerInstance);
            case NON_BLOCKING:
                return invoke(params, invokerInstance);
            case VIRTUAL_THREAD:
                if (io.vertx.core.Context.isOnEventLoopThread()) {
                    throw new BlockingToolNotAllowedException("Cannot execute virtual thread tools on event loop thread");
                }
                try {
                    return VirtualThreadsRecorder.getCurrent().submit(() -> invoke(params, invokerInstance))
                            .get();
                } catch (Exception e) {
                    if (e instanceof CompletionException) {
                        if (e.getCause() instanceof RuntimeException) {
                            throw (RuntimeException) e.getCause();
                        } else {
                            throw new RuntimeException(e);
                        }
                    } else if (e instanceof RuntimeException) {
                        throw (RuntimeException) e;
                    } else {
                        throw new RuntimeException(e);
                    }
                }
            default:
                throw new IllegalStateException("Unknown execution model: " + context.executionModel);
        }
    }

    private ToolExecutionResult invoke(Object[] params, ToolInvoker invokerInstance) {
        try {
            if (log.isDebugEnabled()) {
                log.debugv("Attempting to invoke tool {0} with parameters {1}", context.tool, Arrays.toString(params));
            }
            Object invocationResult = invokerInstance.invoke(context.tool, params);
            if (invocationResult instanceof Uni<?>) {
                if (io.vertx.core.Context.isOnEventLoopThread()) {
                    throw new BlockingToolNotAllowedException(
                            "Cannot execute tools returning Uni on event loop thread due to a tool executor limitation");
                }
                invocationResult = ((Uni<?>) invocationResult).await().indefinitely();
            } else if (invocationResult instanceof CompletionStage<?> stage) {
                if (io.vertx.core.Context.isOnEventLoopThread()) {
                    throw new BlockingToolNotAllowedException(
                            "Cannot execute tools returning CompletionStage on event loop thread due to a tool executor limitation");
                }
                invocationResult = joinToolFuture(stage.toCompletableFuture());
            }
            if (invocationResult instanceof ToolExecutionResult ter) {
                // resultContents(), not resultText(): the latter throws when the tool returned image or
                // multiple content elements, and debugv evaluates its arguments eagerly
                log.debugv("Tool execution result passed through. result: {0} | resultContents: {1}", ter.result(),
                        ter.resultContents());
                return ter;
            }
            List<Content> resultContents = toContents(invocationResult);
            if (resultContents != null) {
                log.debugv("Tool execution result contents: {0}", resultContents);
                return ToolExecutionResult.builder().result(invocationResult).resultContents(resultContents).build();
            }
            String result = handleResult(invokerInstance, invocationResult);
            log.debugv("Tool execution result: {0}", result);
            return ToolExecutionResult.builder().result(invocationResult).resultText(result).build();
        } catch (Exception e) {
            sneakyThrow(e);
            // keep the compiler happy
            return null;
        }
    }

    /**
     * The compensating action of the tool, which is the method annotated with {@code @CompensateFor} naming it, or
     * {@code null} when the tool has none. LangChain4j runs it to undo an execution of the tool: the method is invoked
     * with the execution itself, or with the arguments the tool was executed with. When the method returns a
     * {@code Uni} or a {@code CompletionStage}, the tool is compensated when it completes.
     */
    public ToolCompensatingAction compensatingAction() {
        if (context.methodCreateInfo == null || context.methodCreateInfo.compensation() == null) {
            return null;
        }
        return new ToolCompensatingAction() {
            @Override
            public CompletableFuture<Void> compensate(ToolExecution toolExecution) {
                return QuarkusToolExecutor.this.compensate(toolExecution);
            }
        };
    }

    private CompletableFuture<Void> compensate(ToolExecution toolExecution) {
        ToolMethodCreateInfo.Compensation compensation = context.methodCreateInfo.compensation();
        Object[] params;
        if (compensation.takesToolExecution()) {
            params = new Object[] { toolExecution };
        } else {
            params = prepareArguments(toolExecution.request(), createInvokerInstance().methodMetadata(),
                    toolExecution.invocationContext());
        }
        Object result;
        try {
            result = createInvokerInstance(compensation.invokerClassName()).invoke(context.tool, params);
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
        // a Uni does nothing until it is subscribed
        if (result instanceof Uni<?> uni) {
            return uni.replaceWithVoid().subscribeAsCompletionStage();
        }
        if (result instanceof CompletionStage<?> completionStage) {
            return Uni.createFrom().completionStage(completionStage).replaceWithVoid().subscribeAsCompletionStage();
        }
        return CompletableFuture.completedFuture(null);
    }

    private static <E extends Throwable> void sneakyThrow(Throwable e) throws E {
        throw (E) e;
    }

    /**
     * Waits for the value of a {@code CompletionStage}-returning tool, like {@code DefaultToolExecutor} does for the
     * synchronous execution path, and rethrows the tool's own failure instead of the {@link CompletionException}
     * wrapping it, so that the tool execution error handler sees the same exception as for a blocking or
     * {@code Uni}-returning tool.
     */
    private static Object joinToolFuture(CompletableFuture<?> future) {
        try {
            return future.join();
        } catch (CompletionException e) {
            Throwable cause = e.getCause();
            sneakyThrow(cause != null ? cause : e);
            // keep the compiler happy
            return null;
        }
    }

    /**
     * Converts a tool invocation result that already is, or is made of, {@link Content} elements into the
     * contents sent back to the model, mirroring {@code DefaultToolExecutor#toContents}. Returns {@code null}
     * when the result is not content-shaped, in which case it is rendered as text by
     * {@link #handleResult(ToolInvoker, Object)} instead.
     * <p>
     * Without this, an {@code Image}- or {@code Content}-returning {@code @Tool} method would be
     * JSON-serialized into the tool result text, so the model would never actually receive the image.
     */
    private static List<Content> toContents(Object invocationResult) {
        if (invocationResult == null) {
            return null;
        }
        if (invocationResult instanceof Image image) {
            return List.of(ImageContent.from(image));
        } else if (invocationResult instanceof Content content) {
            return List.of(content);
        } else if (invocationResult instanceof Collection<?> collection
                && !collection.isEmpty()
                && collection.iterator().next() instanceof Content) {
            return collection.stream().map(Content.class::cast).toList();
        } else if (invocationResult instanceof Content[] array) {
            return List.of(array);
        }
        return null;
    }

    /**
     * Converts a tool invocation result into the text sent back to the model, mirroring
     * {@code DefaultToolExecutor}: {@code void} becomes {@code "Success"}, a {@link String} is passed through
     * unchanged, anything else is JSON-encoded. A {@code Uni<String>} or {@code CompletionStage<String>} is passed
     * through as well, since it has already been resolved to its value by the time this is called.
     */
    private static String handleResult(ToolInvoker invokerInstance, Object invocationResult) {
        if (invokerInstance.methodMetadata().isReturnsVoid()) {
            return "Success";
        }
        if (invocationResult instanceof String string) {
            return string;
        }
        // Keep tool results compact without changing the general JSON codec's formatting.
        return QuarkusJsonCodecFactory.ObjectMapperHolder.COMPACT_WRITER.writeValueAsString(invocationResult);
    }

    // TODO: cache
    private ToolInvoker createInvokerInstance() {
        return createInvokerInstance(context.toolInvokerName);
    }

    private static ToolInvoker createInvokerInstance(String invokerClassName) {
        ToolInvoker invokerInstance;
        try {
            invokerInstance = (ToolInvoker) Class.forName(invokerClassName, true, Thread.currentThread()
                    .getContextClassLoader()).getConstructor().newInstance();
        } catch (ClassNotFoundException | NoSuchMethodException | InstantiationException | IllegalAccessException
                | InvocationTargetException e) {
            throw new IllegalStateException(
                    "Unable to create instance of '" + invokerClassName
                            + "'. Please report this issue to the maintainers",
                    e);
        }
        return invokerInstance;
    }

    private static final TypeReference<Map<String, Object>> MAP_TYPE_REF = new TypeReference<>() {
    };

    private Object[] prepareArguments(ToolExecutionRequest toolExecutionRequest,
            ToolInvoker.MethodMetadata methodMetadata, InvocationContext invocationContext) {
        String argumentsJsonStr = toolExecutionRequest.arguments();
        Map<String, Object> argumentsFromRequest;
        Set<String> presentKeys;
        try {
            log.debugv("Attempting to convert {0} JSON string into args map", argumentsJsonStr);
            argumentsFromRequest = convertJsonToArguments(argumentsJsonStr, false);
            presentKeys = parseRawJsonKeys(argumentsJsonStr, false);
            log.debugv("Converted {0} JSON string into args map {1}", argumentsJsonStr, argumentsFromRequest);
        } catch (JacksonException e) {
            // LLMs sometimes emit slightly malformed JSON: a trailing comma before the closing brace, or the whole
            // object wrapped in a string (possibly with the inner quotes escaped). Upstream's DefaultToolExecutor
            // normalizes the string and parses it once more before giving up, so do the same.
            String normalizedJsonStr = normalizeJsonString(argumentsJsonStr);
            try {
                log.debugv("Retrying to convert normalized {0} JSON string into args map", normalizedJsonStr);
                argumentsFromRequest = convertJsonToArguments(normalizedJsonStr, true);
                presentKeys = parseRawJsonKeys(normalizedJsonStr, true);
            } catch (JacksonException retryException) {
                log.error(e);
                invalidMethodParams(argumentsJsonStr);
                return null; //keep the compiler happy
            }
        }

        Map<String, String> defaultValues = methodMetadata.getParameterDefaultValues();
        int expectedSize = methodMetadata.getNameToParamPosition().size();
        if (argumentsFromRequest.size() != expectedSize && defaultValues.isEmpty()) {
            invalidMethodParams(argumentsJsonStr);
        }

        Object[] finalArgs = new Object[expectedSize];

        for (var entry : argumentsFromRequest.entrySet()) {
            Integer pos = methodMetadata.getNameToParamPosition().get(entry.getKey());
            if (pos == null) {
                invalidMethodParams(argumentsJsonStr);
            } else {
                finalArgs[pos] = entry.getValue();
            }
        }

        if (!defaultValues.isEmpty()) {
            Class<? extends Mappable> mapperClass = loadMapperClass();
            for (var entry : defaultValues.entrySet()) {
                String paramName = entry.getKey();
                if (!presentKeys.contains(paramName)) {
                    Integer pos = methodMetadata.getNameToParamPosition().get(paramName);
                    if (pos != null) {
                        try {
                            Class<?> fieldType = mapperClass.getField(paramName).getType();
                            finalArgs[pos] = parseDefaultValue(entry.getValue(), paramName, fieldType);
                        } catch (NoSuchFieldException e) {
                            log.warnv("Could not find field {0} in mapper class for default value substitution",
                                    paramName);
                        }
                    }
                }
            }
        }

        substituteEmptyOptionals(methodMetadata, finalArgs);

        Object memoryId = invocationContext.chatMemoryId();
        if (memoryId != null && methodMetadata.getMemoryIdParamPosition() != null) {
            finalArgs[methodMetadata.getMemoryIdParamPosition()] = memoryId;
        }
        Object invocationParams = invocationContext.invocationParameters();
        if (invocationParams != null && methodMetadata.getInvocationParamsParamPosition() != null) {
            finalArgs[methodMetadata.getInvocationParamsParamPosition()] = invocationParams;
        }
        if (methodMetadata.getInvocationContextParamPosition() != null) {
            finalArgs[methodMetadata.getInvocationContextParamPosition()] = invocationContext;
        }
        return finalArgs;
    }

    /**
     * Passes {@link Optional#empty()} rather than {@code null} for an {@code Optional<T>} parameter the LLM
     * left out, mirroring {@code DefaultToolExecutor#createOptional}. Without this, tool code calling
     * {@code isPresent()} on a parameter it deliberately declared optional throws a
     * {@link NullPointerException} in exactly the case the {@code Optional} was meant to express.
     * <p>
     * The declared parameter types are read off the generated argument mapper, whose fields mirror the tool
     * method's parameters one for one, the same way default-value substitution above does it.
     */
    private void substituteEmptyOptionals(ToolInvoker.MethodMetadata methodMetadata, Object[] finalArgs) {
        Class<? extends Mappable> mapperClass = null;
        for (var entry : methodMetadata.getNameToParamPosition().entrySet()) {
            Integer pos = entry.getValue();
            if (pos == null || finalArgs[pos] != null) {
                continue;
            }
            if (mapperClass == null) {
                mapperClass = loadMapperClass();
            }
            try {
                if (mapperClass.getField(entry.getKey()).getType() == Optional.class) {
                    finalArgs[pos] = Optional.empty();
                }
            } catch (NoSuchFieldException e) {
                // not an LLM-supplied argument (e.g. a parameter the framework fills in), so nothing to do
            }
        }
    }

    private Set<String> parseRawJsonKeys(String argumentsJsonStr, boolean allowTrailingComma) {
        if (argumentsJsonStr == null || argumentsJsonStr.isEmpty()) {
            return Collections.emptySet();
        }
        Map<String, Object> raw = reader(allowTrailingComma).forType(MAP_TYPE_REF).readValue(argumentsJsonStr);
        if (raw == null) {
            // the JSON literal null: no arguments, so no keys either
            return Collections.emptySet();
        }
        return raw.keySet();
    }

    /**
     * The first parse attempt is strict; the retry after a failed parse additionally tolerates a trailing comma
     * before a closing brace or bracket, which Jackson handles without touching commas inside string values.
     */
    private static ObjectReader reader(boolean allowTrailingComma) {
        ObjectReader reader = QuarkusJsonCodecFactory.ObjectMapperHolder.MAPPER.reader();
        if (allowTrailingComma) {
            reader = reader.with(JsonReadFeature.ALLOW_TRAILING_COMMA);
        }
        return reader;
    }

    public static Object parseDefaultValue(String defaultValue, String parameterName, Class<?> parameterClass) {
        if (parameterClass == String.class) {
            return defaultValue;
        }
        if (parameterClass.isEnum()) {
            @SuppressWarnings({ "unchecked", "rawtypes" })
            Object enumValue = Enum.valueOf((Class<Enum>) parameterClass, defaultValue);
            return enumValue;
        }
        if (parameterClass == int.class || parameterClass == Integer.class) {
            return Integer.parseInt(defaultValue);
        }
        if (parameterClass == long.class || parameterClass == Long.class) {
            return Long.parseLong(defaultValue);
        }
        if (parameterClass == double.class || parameterClass == Double.class) {
            return Double.parseDouble(defaultValue);
        }
        if (parameterClass == float.class || parameterClass == Float.class) {
            return Float.parseFloat(defaultValue);
        }
        if (parameterClass == boolean.class || parameterClass == Boolean.class) {
            if ("true".equalsIgnoreCase(defaultValue) || "false".equalsIgnoreCase(defaultValue)) {
                return Boolean.parseBoolean(defaultValue);
            }
            throw new IllegalArgumentException(
                    String.format("Cannot parse @P(defaultValue = \"%s\") as boolean for parameter \"%s\"",
                            defaultValue, parameterName));
        }
        if (parameterClass == short.class || parameterClass == Short.class) {
            return Short.parseShort(defaultValue);
        }
        if (parameterClass == byte.class || parameterClass == Byte.class) {
            return Byte.parseByte(defaultValue);
        }
        return Json.fromJson(defaultValue, parameterClass);
    }

    private Map<String, Object> convertJsonToArguments(String argumentsJsonStr, boolean allowTrailingComma) {
        if (argumentsJsonStr == null || argumentsJsonStr.isEmpty()) {
            return Collections.emptyMap();
        }
        Mappable mappable = reader(allowTrailingComma).forType(loadMapperClass()).readValue(argumentsJsonStr);
        if (mappable == null) {
            // the JSON literal null, which upstream treats as "no arguments" as well
            return Collections.emptyMap();
        }
        return mappable.obtainFieldValuesMap();
    }

    /**
     * Removes the quotes surrounding the whole arguments string and unescapes the double quotes inside it.
     */
    private static String normalizeJsonString(String arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return arguments;
        }
        String withoutSurroundingQuotes = LEADING_TRAILING_QUOTE_PATTERN.matcher(arguments).replaceAll("");
        return ESCAPED_QUOTE_PATTERN.matcher(withoutSurroundingQuotes).replaceAll("\"");
    }

    @SuppressWarnings("unchecked")
    private Class<? extends Mappable> loadMapperClass() {
        try {
            return (Class<? extends Mappable>) Class.forName(context.argumentMapperClassName, true, Thread.currentThread()
                    .getContextClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(
                    "Unable to load argument mapper of '" + context.toolInvokerName
                            + "'. Please report this issue to the maintainers",
                    e);
        }
    }

    private void invalidMethodParams(String argumentsJsonStr) {
        throw new ToolArgumentsException("params '" + argumentsJsonStr
                + "' from request do not map onto the parameters needed by '" + context.tool.getClass().getName() + "#"
                + context.methodName
                + "'");
    }

}
