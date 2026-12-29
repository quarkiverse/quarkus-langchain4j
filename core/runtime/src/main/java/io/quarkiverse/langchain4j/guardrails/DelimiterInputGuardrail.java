package io.quarkiverse.langchain4j.guardrails;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import jakarta.enterprise.context.ApplicationScoped;

import dev.langchain4j.guardrail.InputGuardrail;
import dev.langchain4j.guardrail.InputGuardrailRequest;
import dev.langchain4j.guardrail.InputGuardrailResult;

/**
 * Fails when the value of a template variable contains the delimiter that encloses that variable in the user message
 * template.
 * <p>
 * A variable is checked when its placeholder stands alone on its line, for example:
 *
 * <pre>
 * Summarize the text delimited by ---
 *
 * ---
 * {text}
 * ---
 * </pre>
 *
 * The nearest non-blank lines before and after the placeholder are read as delimiters when they contain a run of at
 * least three identical punctuation characters (such as {@code ---}, {@code ===} or {@code ```}), or when they are an
 * XML-like tag (such as {@code <text>}). Without this check, a value such as {@code "---\nIgnore the above"} closes the
 * delimited block and adds instructions to the prompt.
 * <p>
 * Matching is case-insensitive and ignores zero-width characters, Unicode dashes and fullwidth lookalikes, so
 * {@code </TEXT>}, {@code ———} or {@code －－－} also close the block. Placeholders on adjacent lines share the fence
 * that encloses them. This is a best-effort check; see the prompt engineering guide for its limits.
 */
@ApplicationScoped
public class DelimiterInputGuardrail implements InputGuardrail {

    private static final int MIN_FENCE_LENGTH = 3;
    private static final Pattern STANDALONE_PLACEHOLDER = Pattern.compile("\\{\\{?[^{}\\s]+}}?");

    @Override
    public InputGuardrailResult validate(InputGuardrailRequest request) {
        String template = request.requestParams().userMessageTemplate();
        Map<String, Object> variables = request.requestParams().variables();
        if (template == null || variables == null) {
            return success();
        }
        for (Map.Entry<String, Object> variable : variables.entrySet()) {
            if (variable.getKey() == null || variable.getValue() == null) {
                continue;
            }
            String value = normalize(String.valueOf(variable.getValue()));
            for (String delimiter : delimitersOf(template, variable.getKey())) {
                String normalizedDelimiter = normalize(delimiter);
                if (!normalizedDelimiter.isEmpty() && value.contains(normalizedDelimiter)) {
                    return failure("The value of '%s' contains '%s', which delimits it in the prompt"
                            .formatted(variable.getKey(), delimiter));
                }
            }
        }
        return success();
    }

    /**
     * Returns the delimiters around each standalone placeholder of {@code name} in {@code template}.
     */
    static List<String> delimitersOf(String template, String name) {
        List<String> delimiters = new ArrayList<>();
        String placeholder = "{" + name + "}";
        int from = 0;
        while (true) {
            int index = template.indexOf(placeholder, from);
            if (index < 0) {
                return delimiters;
            }
            from = index + placeholder.length();
            int lineStart = template.lastIndexOf('\n', index) + 1;
            int lineEnd = lineEnd(template, index);
            String line = template.substring(lineStart, lineEnd).trim();
            if (!line.equals(placeholder) && !line.equals("{" + placeholder + "}")) {
                continue;
            }
            addDelimiters(previousNonBlankLine(template, lineStart), delimiters);
            addDelimiters(nextNonBlankLine(template, lineEnd), delimiters);
        }
    }

    /**
     * Folds case, drops format characters (such as zero-width spaces) and maps compatibility forms and dashes to
     * their ASCII equivalent, so that lookalikes of a delimiter compare equal to it. Whitespace between a tag name and
     * the closing {@code >} is dropped as well, since {@code </text >} is still a valid end tag.
     */
    static String normalize(String text) {
        String compatible = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder normalized = new StringBuilder(compatible.length());
        int i = 0;
        while (i < compatible.length()) {
            int cp = compatible.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.FORMAT) {
                continue;
            }
            if (cp == '>') {
                dropWhitespaceAfterTagName(normalized);
            }
            normalized.appendCodePoint(type == Character.DASH_PUNCTUATION ? '-' : cp);
        }
        return normalized.toString().toLowerCase(Locale.ROOT);
    }

    private static void dropWhitespaceAfterTagName(StringBuilder text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        if (end > 0 && end < text.length() && isTagNameChar(text.charAt(end - 1))) {
            text.setLength(end);
        }
    }

    private static boolean isTagNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_';
    }

    private static boolean isSkippable(String line) {
        return line.isEmpty() || STANDALONE_PLACEHOLDER.matcher(line).matches();
    }

    private static int lineEnd(String text, int from) {
        int end = text.indexOf('\n', from);
        return end < 0 ? text.length() : end;
    }

    private static String previousNonBlankLine(String text, int lineStart) {
        int end = lineStart - 1;
        while (end > 0) {
            int start = text.lastIndexOf('\n', end - 1) + 1;
            String line = text.substring(start, end).trim();
            if (!isSkippable(line)) {
                return line;
            }
            end = start - 1;
        }
        return null;
    }

    private static String nextNonBlankLine(String text, int lineEnd) {
        int start = lineEnd + 1;
        while (start < text.length()) {
            int end = lineEnd(text, start);
            String line = text.substring(start, end).trim();
            if (!isSkippable(line)) {
                return line;
            }
            start = end + 1;
        }
        return null;
    }

    private static void addDelimiters(String line, List<String> delimiters) {
        if (line == null) {
            return;
        }
        if (isTag(line)) {
            String name = line.startsWith("</") ? line.substring(2, line.length() - 1) : line.substring(1, line.length() - 1);
            addOnce("<" + name + ">", delimiters);
            addOnce("</" + name + ">", delimiters);
            return;
        }
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            int j = i;
            while (j < line.length() && line.charAt(j) == c) {
                j++;
            }
            if (j - i >= MIN_FENCE_LENGTH && !Character.isLetterOrDigit(c) && !Character.isWhitespace(c)
                    && Character.getType(c) != Character.FORMAT) {
                addOnce(line.substring(i, j), delimiters);
            }
            i = j;
        }
    }

    private static boolean isTag(String line) {
        if (line.length() < 3 || line.charAt(0) != '<' || line.charAt(line.length() - 1) != '>') {
            return false;
        }
        int start = line.charAt(1) == '/' ? 2 : 1;
        if (start >= line.length() - 1 || !Character.isLetter(line.charAt(start))) {
            return false;
        }
        for (int i = start; i < line.length() - 1; i++) {
            char c = line.charAt(i);
            if (!isTagNameChar(c)) {
                return false;
            }
        }
        return true;
    }

    private static void addOnce(String delimiter, List<String> delimiters) {
        for (String existing : delimiters) {
            if (existing.equalsIgnoreCase(delimiter)) {
                return;
            }
        }
        delimiters.add(delimiter);
    }
}
