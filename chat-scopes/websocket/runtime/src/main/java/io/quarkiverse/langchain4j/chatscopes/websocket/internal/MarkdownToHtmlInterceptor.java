package io.quarkiverse.langchain4j.chatscopes.websocket.internal;

import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;

import dev.langchain4j.service.Result;
import io.quarkiverse.langchain4j.chatscopes.MarkdownToHtml;
import io.quarkiverse.langchain4j.chatscopes.internal.transformers.MarkdownToHtmlTransformer;

@Interceptor
@MarkdownToHtml
public class MarkdownToHtmlInterceptor {

    @AroundInvoke
    public Object invoke(InvocationContext ctx) throws Exception {
        Object value = ctx.proceed();
        if (value instanceof String) {
            return MarkdownToHtmlTransformer.markdownToHtml((String) value);
        } else if (value instanceof Result) {
            Result result = (Result) value;
            if (result.content() == null || !(result.content() instanceof String)) {
                return value;
            }
            String content = (String) result.content();
            content = MarkdownToHtmlTransformer.markdownToHtml(content);
            return Result.builder().content(content).build();
        } else {
            return value;
        }
    }

}
