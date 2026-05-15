package io.quarkiverse.langchain4j.runtime.aiservice;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.BeforeToolExecution;
import dev.langchain4j.service.tool.ToolExecution;

class RecordingTokenStream implements TokenStream {

    private final TokenStream delegate;
    private final ChatHistoryRecorder recorder;

    private Consumer<String> partialResponseHandler;
    private BiConsumer<PartialResponse, PartialResponseContext> partialResponseWithContextHandler;
    private Consumer<PartialThinking> partialThinkingHandler;
    private BiConsumer<PartialThinking, PartialThinkingContext> partialThinkingWithContextHandler;
    private Consumer<PartialToolCall> partialToolCallHandler;
    private BiConsumer<PartialToolCall, PartialToolCallContext> partialToolCallWithContextHandler;
    private Consumer<List<Content>> contentsHandler;
    private Consumer<ChatResponse> intermediateResponseHandler;
    private Consumer<BeforeToolExecution> beforeToolExecutionHandler;
    private Consumer<Object> unmappedRawEventHandler;
    private Consumer<ToolExecution> toolExecutionHandler;
    private Consumer<ChatResponse> completeResponseHandler;
    private Consumer<Throwable> errorHandler;
    private boolean errorHandlingConfigured;

    RecordingTokenStream(TokenStream delegate, ChatHistoryRecorder recorder) {
        this.delegate = delegate;
        this.recorder = recorder;
    }

    @Override
    public TokenStream onPartialResponse(Consumer<String> handler) {
        this.partialResponseHandler = chunk -> {
            recorder.partial(chunk);
            handler.accept(chunk);
        };
        return this;
    }

    @Override
    public TokenStream onPartialResponseWithContext(
            BiConsumer<PartialResponse, PartialResponseContext> handler) {
        this.partialResponseWithContextHandler = (partialResponse, context) -> {
            recorder.partial(partialResponse.text());
            handler.accept(partialResponse, new PartialResponseContext(recordingHandle(context.streamingHandle())));
        };
        return this;
    }

    @Override
    public TokenStream onPartialThinking(Consumer<PartialThinking> handler) {
        this.partialThinkingHandler = handler;
        return this;
    }

    @Override
    public TokenStream onPartialThinkingWithContext(
            BiConsumer<PartialThinking, PartialThinkingContext> handler) {
        this.partialThinkingWithContextHandler = new BiConsumer<PartialThinking, PartialThinkingContext>() {
            @Override
            public void accept(PartialThinking partialThinking, PartialThinkingContext context) {
                handler.accept(partialThinking, new PartialThinkingContext(recordingHandle(context.streamingHandle())));
            }
        };
        return this;
    }

    @Override
    public TokenStream onPartialToolCall(Consumer<PartialToolCall> handler) {
        this.partialToolCallHandler = handler;
        return this;
    }

    @Override
    public TokenStream onPartialToolCallWithContext(
            BiConsumer<PartialToolCall, PartialToolCallContext> handler) {
        this.partialToolCallWithContextHandler = new BiConsumer<PartialToolCall, PartialToolCallContext>() {
            @Override
            public void accept(PartialToolCall partialToolCall, PartialToolCallContext context) {
                handler.accept(partialToolCall, new PartialToolCallContext(recordingHandle(context.streamingHandle())));
            }
        };
        return this;
    }

    @Override
    public TokenStream onRetrieved(Consumer<List<Content>> handler) {
        this.contentsHandler = handler;
        return this;
    }

    @Override
    public TokenStream onIntermediateResponse(Consumer<ChatResponse> handler) {
        this.intermediateResponseHandler = handler;
        return this;
    }

    @Override
    public TokenStream beforeToolExecution(Consumer<BeforeToolExecution> handler) {
        this.beforeToolExecutionHandler = handler;
        return this;
    }

    @Override
    public TokenStream onUnmappedRawEvent(Consumer<Object> handler) {
        this.unmappedRawEventHandler = handler;
        return this;
    }

    @Override
    public TokenStream onToolExecuted(Consumer<ToolExecution> handler) {
        this.toolExecutionHandler = handler;
        return this;
    }

    @Override
    public TokenStream onCompleteResponse(Consumer<ChatResponse> handler) {
        this.completeResponseHandler = handler;
        return this;
    }

    @Override
    public TokenStream onError(Consumer<Throwable> handler) {
        this.errorHandler = handler;
        this.errorHandlingConfigured = true;
        return this;
    }

    @Override
    public TokenStream ignoreErrors() {
        this.errorHandler = null;
        this.errorHandlingConfigured = true;
        return this;
    }

    @Override
    public void start() {
        if (partialResponseHandler != null) {
            delegate.onPartialResponse(partialResponseHandler);
        }
        if (partialResponseWithContextHandler != null) {
            delegate.onPartialResponseWithContext(partialResponseWithContextHandler);
        }
        if (partialThinkingHandler != null) {
            delegate.onPartialThinking(partialThinkingHandler);
        }
        if (partialThinkingWithContextHandler != null) {
            delegate.onPartialThinkingWithContext(partialThinkingWithContextHandler);
        }
        if (partialToolCallHandler != null) {
            delegate.onPartialToolCall(partialToolCallHandler);
        }
        if (partialToolCallWithContextHandler != null) {
            delegate.onPartialToolCallWithContext(partialToolCallWithContextHandler);
        }
        if (contentsHandler != null) {
            delegate.onRetrieved(contentsHandler);
        }
        if (intermediateResponseHandler != null) {
            delegate.onIntermediateResponse(intermediateResponseHandler);
        }
        if (beforeToolExecutionHandler != null) {
            delegate.beforeToolExecution(beforeToolExecutionHandler);
        }
        if (toolExecutionHandler != null) {
            delegate.onToolExecuted(toolExecutionHandler);
        }
        if (unmappedRawEventHandler != null) {
            delegate.onUnmappedRawEvent(unmappedRawEventHandler);
        }
        delegate.onCompleteResponse(recordingCompleteHandler(completeResponseHandler));
        if (errorHandlingConfigured) {
            delegate.onError(recordingErrorHandler(errorHandler));
        }
        try {
            delegate.start();
        } catch (RuntimeException | Error e) {
            recorder.failed(e);
            throw e;
        }
    }

    private StreamingHandle recordingHandle(StreamingHandle handle) {
        return new StreamingHandle() {
            @Override
            public void cancel() {
                handle.cancel();
                recorder.cancelled();
            }

            @Override
            public boolean isCancelled() {
                return handle.isCancelled();
            }
        };
    }

    private Consumer<ChatResponse> recordingCompleteHandler(Consumer<ChatResponse> userHandler) {
        return response -> {
            recorder.streamCompleted(response);
            if (userHandler != null) {
                userHandler.accept(response);
            }
        };
    }

    private Consumer<Throwable> recordingErrorHandler(Consumer<Throwable> userHandler) {
        return error -> {
            recorder.failed(error);
            if (userHandler != null) {
                userHandler.accept(error);
            }
        };
    }
}
