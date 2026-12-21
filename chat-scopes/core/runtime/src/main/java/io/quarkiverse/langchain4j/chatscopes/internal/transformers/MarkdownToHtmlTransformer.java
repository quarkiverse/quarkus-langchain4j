package io.quarkiverse.langchain4j.chatscopes.internal.transformers;

import jakarta.inject.Singleton;

import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import io.quarkiverse.langchain4j.chatscopes.ErrorEvent;
import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.ThinkingEvent;

@EventTransformer("markdown-to-html")
@Singleton
public class MarkdownToHtmlTransformer {
    static Parser parser;
    static HtmlRenderer renderer;

    static {
        parser = Parser.builder().build();
        renderer = HtmlRenderer.builder().build();
    }

    public static String markdownToHtml(String markdown) {
        try {
            Node document = parser.parse(markdown);
            return "<p>" + renderer.render(document) + "</p>";
        } catch (Exception e) {
            return markdown;
        }
    }

    public String messageToHtml(String message) {
        return markdownToHtml(message);
    }

    public String thinkingtoHtml(@ThinkingEvent String message) {
        return markdownToHtml(message);
    }

    public String errorToHtml(@ErrorEvent String message) {
        return markdownToHtml(message);
    }

}
