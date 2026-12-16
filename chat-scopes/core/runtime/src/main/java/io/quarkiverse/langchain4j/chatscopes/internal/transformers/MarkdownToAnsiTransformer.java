package io.quarkiverse.langchain4j.chatscopes.internal.transformers;

import java.util.ArrayList;
import java.util.List;

import jakarta.inject.Singleton;

import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.CustomBlock;
import org.commonmark.node.Document;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.ListBlock;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;

import io.quarkiverse.langchain4j.chatscopes.ErrorEvent;
import io.quarkiverse.langchain4j.chatscopes.EventTransformer;
import io.quarkiverse.langchain4j.chatscopes.ThinkingEvent;

/**
 * Converts markdown into text decorated with ANSI escape sequences, suitable for display in a terminal.
 * <p>
 * Headings, emphasis, inline code, code blocks, links, block quotes, lists and thematic breaks are rendered with
 * terminal styles. Raw HTML is passed through unchanged.
 * <p>
 * {@link #thinkingConvert(String)} renders the same elements in a lighter style, faint and italic without bold, for
 * the thinking text of a model. {@link #errorConvert(String)} renders them in red, for error messages.
 */
@EventTransformer("markdown-to-ansi")
@Singleton
public class MarkdownToAnsiTransformer {

    static final String ESC = "\u001B[";
    static final String RESET = ESC + "0m";

    static final String BOLD = "1";
    static final String DIM = "2";
    static final String ITALIC = "3";
    static final String UNDERLINE = "4";
    static final String CYAN = "36";
    static final String BLUE = "34";
    static final String YELLOW = "33";
    static final String MAGENTA = "35";
    static final String GREEN = "32";
    static final String WHITE = "37";
    static final String GRAY = "90";
    static final String RED = "31";

    /**
     * The styles of the rendered elements. Each style is a list of SGR codes.
     */
    private static final class Theme {
        final String[] base;
        final String[] heading1;
        final String[] heading2;
        final String[] heading3;
        final String[] strong;
        final String[] emphasis;
        final String[] code;
        final String[] codeBlock;
        final String[] link;
        final String[] muted;
        final String[] quote;
        final String[] quoteBar;
        final String[] marker;

        Theme(String[] base, String[] heading1, String[] heading2, String[] heading3, String[] strong,
                String[] emphasis, String[] code, String[] codeBlock, String[] link, String[] muted, String[] quote,
                String[] quoteBar, String[] marker) {
            this.base = base;
            this.heading1 = heading1;
            this.heading2 = heading2;
            this.heading3 = heading3;
            this.strong = strong;
            this.emphasis = emphasis;
            this.code = code;
            this.codeBlock = codeBlock;
            this.link = link;
            this.muted = muted;
            this.quote = quote;
            this.quoteBar = quoteBar;
            this.marker = marker;
        }
    }

    private static final String[] NONE = {};

    private static final Theme DEFAULT_THEME = new Theme(
            NONE, // base
            new String[] { BOLD, UNDERLINE, MAGENTA }, // heading 1
            new String[] { BOLD, BLUE }, // heading 2
            new String[] { BOLD, CYAN }, // heading 3 and below
            new String[] { BOLD }, // strong
            new String[] { ITALIC }, // emphasis
            new String[] { YELLOW }, // inline code
            new String[] { GREEN }, // code block
            new String[] { UNDERLINE, BLUE }, // link
            new String[] { DIM }, // muted: link destinations, images, thematic breaks
            new String[] { ITALIC }, // block quote
            new String[] { DIM }, // block quote bar
            new String[] { BOLD }); // list marker

    /**
     * Faint and italic throughout. Bold is avoided: most terminals cannot show bold and faint text together.
     */
    private static final Theme THINKING_THEME = new Theme(
            new String[] { DIM, ITALIC }, // base
            new String[] { UNDERLINE, MAGENTA }, // heading 1
            new String[] { BLUE }, // heading 2
            new String[] { CYAN }, // heading 3 and below
            new String[] { WHITE }, // strong
            new String[] { UNDERLINE }, // emphasis, the text is already italic
            new String[] { YELLOW }, // inline code
            new String[] { GREEN }, // code block
            new String[] { UNDERLINE, BLUE }, // link
            new String[] { GRAY }, // muted: link destinations, images, thematic breaks
            NONE, // block quote, the text is already italic
            new String[] { DIM, GRAY }, // block quote bar
            new String[] { DIM }); // list marker

    /**
     * Red throughout, for error messages. Code keeps its own color so it stays readable.
     */
    private static final Theme ERROR_THEME = new Theme(
            new String[] { RED }, // base
            new String[] { BOLD, UNDERLINE }, // heading 1
            new String[] { BOLD }, // heading 2
            new String[] { BOLD }, // heading 3 and below
            new String[] { BOLD }, // strong
            new String[] { ITALIC }, // emphasis
            new String[] { YELLOW }, // inline code
            new String[] { YELLOW }, // code block
            new String[] { UNDERLINE }, // link
            new String[] { DIM }, // muted: link destinations, images, thematic breaks
            new String[] { ITALIC }, // block quote
            new String[] { DIM, RED }, // block quote bar
            new String[] { BOLD, RED }); // list marker

    private static final Parser PARSER = Parser.builder().build();

    private static final String[] BULLETS = { "•", "◦", "▪" };
    private static final int THEMATIC_BREAK_WIDTH = 40;

    public MarkdownToAnsiTransformer() {
    }

    public String messageToAnsi(String message) {
        return convert(message);
    }

    public String thinkingtoAnsi(@ThinkingEvent String message) {
        return thinkingConvert(message);
    }

    public String errorToAnsi(@ErrorEvent String message) {
        return errorConvert(message);
    }

    /**
     * Converts markdown into ANSI decorated text.
     *
     * @param markdown the markdown to convert, may be {@code null}
     * @return the ANSI decorated text, never {@code null}
     */
    public static String convert(String markdown) {
        return render(markdown, DEFAULT_THEME);
    }

    /**
     * Converts markdown into ANSI decorated text styled as the thinking of a model: faint and italic, with lighter
     * colors and no bold.
     *
     * @param markdown the markdown to convert, may be {@code null}
     * @return the ANSI decorated text, never {@code null}
     */
    public static String thinkingConvert(String markdown) {
        return render(markdown, THINKING_THEME);
    }

    /**
     * Converts markdown into ANSI decorated text styled as an error: red, with bold headings and markers.
     *
     * @param markdown the markdown to convert, may be {@code null}
     * @return the ANSI decorated text, never {@code null}
     */
    public static String errorConvert(String markdown) {
        return render(markdown, ERROR_THEME);
    }

    private static String render(String markdown, Theme theme) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        Node document = PARSER.parse(markdown);
        AnsiRenderer renderer = new AnsiRenderer(theme);
        document.accept(renderer);
        return renderer.result();
    }

    /**
     * Line prefix used by containers such as block quotes and list items. The first line of a list item carries the
     * marker, the following lines are indented to align with the item content.
     */
    private static final class Prefix {
        final String first;
        final String rest;
        boolean firstUsed;

        Prefix(String first, String rest) {
            this.first = first;
            this.rest = rest;
        }

        String next() {
            if (firstUsed) {
                return rest;
            }
            firstUsed = true;
            return first;
        }
    }

    private static final class AnsiRenderer extends AbstractVisitor {

        private final Theme theme;
        private final StringBuilder out = new StringBuilder();
        private final List<Prefix> prefixes = new ArrayList<>();
        private final List<String> styles = new ArrayList<>();
        private boolean atLineStart = true;

        AnsiRenderer(Theme theme) {
            this.theme = theme;
            // the base style stays at the bottom of the stack, so it is applied to every line
            for (String code : theme.base) {
                styles.add(code);
            }
        }

        String result() {
            int end = out.length();
            while (end > 0 && out.charAt(end - 1) == '\n') {
                end--;
            }
            out.setLength(end);
            if (!styles.isEmpty()) {
                out.append(RESET);
            }
            return out.toString();
        }

        // ---- blocks ----

        @Override
        public void visit(Document document) {
            visitChildren(document);
        }

        @Override
        public void visit(Heading heading) {
            separateBlock(heading);
            String[] style;
            if (heading.getLevel() == 1) {
                style = theme.heading1;
            } else if (heading.getLevel() == 2) {
                style = theme.heading2;
            } else {
                style = theme.heading3;
            }
            pushStyles(style);
            visitChildren(heading);
            popStyles(style);
        }

        @Override
        public void visit(Paragraph paragraph) {
            separateBlock(paragraph);
            visitChildren(paragraph);
        }

        @Override
        public void visit(BlockQuote blockQuote) {
            separateBlock(blockQuote);
            String bar = styled(theme.quoteBar, "│") + " ";
            prefixes.add(new Prefix(bar, bar));
            pushStyles(theme.quote);
            visitChildren(blockQuote);
            popStyles(theme.quote);
            prefixes.remove(prefixes.size() - 1);
        }

        @Override
        public void visit(BulletList bulletList) {
            separateBlock(bulletList);
            visitChildren(bulletList);
        }

        @Override
        public void visit(OrderedList orderedList) {
            separateBlock(orderedList);
            visitChildren(orderedList);
        }

        @Override
        public void visit(ListItem listItem) {
            separateBlock(listItem);
            String marker = marker(listItem);
            String indent = " ".repeat(visibleLength(marker));
            prefixes.add(new Prefix(marker, indent));
            visitChildren(listItem);
            Prefix prefix = prefixes.remove(prefixes.size() - 1);
            if (!prefix.firstUsed) {
                // empty list item: still show its marker
                prefixes.add(prefix);
                writePrefixes();
                prefixes.remove(prefixes.size() - 1);
            }
        }

        @Override
        public void visit(FencedCodeBlock fencedCodeBlock) {
            separateBlock(fencedCodeBlock);
            writeCodeBlock(fencedCodeBlock.getLiteral());
        }

        @Override
        public void visit(IndentedCodeBlock indentedCodeBlock) {
            separateBlock(indentedCodeBlock);
            writeCodeBlock(indentedCodeBlock.getLiteral());
        }

        @Override
        public void visit(ThematicBreak thematicBreak) {
            separateBlock(thematicBreak);
            pushStyles(theme.muted);
            write("─".repeat(THEMATIC_BREAK_WIDTH));
            popStyles(theme.muted);
        }

        @Override
        public void visit(HtmlBlock htmlBlock) {
            separateBlock(htmlBlock);
            write(stripTrailingNewlines(htmlBlock.getLiteral()));
        }

        @Override
        public void visit(CustomBlock customBlock) {
            separateBlock(customBlock);
            visitChildren(customBlock);
        }

        // ---- inlines ----

        @Override
        public void visit(Text text) {
            write(text.getLiteral());
        }

        @Override
        public void visit(Emphasis emphasis) {
            pushStyles(theme.emphasis);
            visitChildren(emphasis);
            popStyles(theme.emphasis);
        }

        @Override
        public void visit(StrongEmphasis strongEmphasis) {
            pushStyles(theme.strong);
            visitChildren(strongEmphasis);
            popStyles(theme.strong);
        }

        @Override
        public void visit(Code code) {
            pushStyles(theme.code);
            write(code.getLiteral());
            popStyles(theme.code);
        }

        @Override
        public void visit(Link link) {
            int start = out.length();
            pushStyles(theme.link);
            visitChildren(link);
            popStyles(theme.link);
            String destination = link.getDestination();
            boolean hasText = link.getFirstChild() != null;
            if (destination != null && !destination.isEmpty()
                    && (!hasText || !out.substring(start).contains(destination))) {
                pushStyles(theme.muted);
                write(hasText ? " (" + destination + ")" : destination);
                popStyles(theme.muted);
            }
        }

        @Override
        public void visit(Image image) {
            pushStyles(theme.muted);
            write("[image: ");
            visitChildren(image);
            write("]");
            String destination = image.getDestination();
            if (destination != null && !destination.isEmpty()) {
                write(" (" + destination + ")");
            }
            popStyles(theme.muted);
        }

        @Override
        public void visit(SoftLineBreak softLineBreak) {
            write("\n");
        }

        @Override
        public void visit(HardLineBreak hardLineBreak) {
            write("\n");
        }

        @Override
        public void visit(HtmlInline htmlInline) {
            write(htmlInline.getLiteral());
        }

        // ---- helpers ----

        private void writeCodeBlock(String literal) {
            String code = stripTrailingNewlines(literal);
            prefixes.add(new Prefix("  ", "  "));
            pushStyles(theme.codeBlock);
            write(code);
            popStyles(theme.codeBlock);
            prefixes.remove(prefixes.size() - 1);
        }

        /**
         * Starts a new block: ends the current line and, unless the block lives in a tight list, leaves a blank line
         * between it and the previous block. The first block of a container shares the line of the container.
         */
        private void separateBlock(Node node) {
            if (out.length() == 0) {
                return;
            }
            if (node.getPrevious() == null && !(node.getParent() instanceof Document)) {
                return;
            }
            if (!atLineStart) {
                newLine();
            }
            if (!isInTightList(node)) {
                newLine();
            }
        }

        private static boolean isInTightList(Node node) {
            Node parent = node.getParent();
            if (node instanceof ListItem && parent instanceof ListBlock) {
                return ((ListBlock) parent).isTight();
            }
            if (parent instanceof ListItem && parent.getParent() instanceof ListBlock) {
                return ((ListBlock) parent.getParent()).isTight();
            }
            return false;
        }

        private String marker(ListItem listItem) {
            Node parent = listItem.getParent();
            if (parent instanceof OrderedList) {
                OrderedList list = (OrderedList) parent;
                Integer start = list.getMarkerStartNumber();
                int number = start != null ? start : 1;
                Node previous = listItem.getPrevious();
                while (previous != null) {
                    number++;
                    previous = previous.getPrevious();
                }
                String delimiter = list.getMarkerDelimiter();
                if (delimiter == null) {
                    delimiter = ".";
                }
                return styled(theme.marker, number + delimiter) + " ";
            }
            int depth = 0;
            Node ancestor = parent != null ? parent.getParent() : null;
            while (ancestor != null) {
                if (ancestor instanceof BulletList) {
                    depth++;
                }
                ancestor = ancestor.getParent();
            }
            return styled(theme.marker, BULLETS[depth % BULLETS.length]) + " ";
        }

        private void write(String text) {
            if (text == null) {
                return;
            }
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '\n') {
                    newLine();
                } else {
                    if (atLineStart) {
                        writePrefixes();
                    }
                    out.append(c);
                }
            }
        }

        private void newLine() {
            if (atLineStart) {
                // blank line: keep container decorations such as block quote bars, drop trailing indentation
                int start = out.length();
                for (Prefix prefix : prefixes) {
                    out.append(prefix.rest);
                }
                int end = out.length();
                while (end > start && out.charAt(end - 1) == ' ') {
                    end--;
                }
                out.setLength(end);
            } else if (!styles.isEmpty()) {
                out.append(RESET);
            }
            out.append('\n');
            atLineStart = true;
        }

        private void writePrefixes() {
            for (Prefix prefix : prefixes) {
                out.append(prefix.next());
            }
            atLineStart = false;
            applyStyles();
        }

        private void pushStyles(String[] codes) {
            for (String code : codes) {
                pushStyle(code);
            }
        }

        private void popStyles(String[] codes) {
            for (int i = 0; i < codes.length; i++) {
                popStyle();
            }
        }

        private void pushStyle(String code) {
            styles.add(code);
            if (!atLineStart) {
                out.append(ESC).append(code).append('m');
            }
        }

        private void popStyle() {
            styles.remove(styles.size() - 1);
            if (!atLineStart) {
                out.append(RESET);
                applyStyles();
            }
        }

        private void applyStyles() {
            if (styles.isEmpty()) {
                return;
            }
            out.append(ESC);
            for (int i = 0; i < styles.size(); i++) {
                if (i > 0) {
                    out.append(';');
                }
                out.append(styles.get(i));
            }
            out.append('m');
        }
    }

    /**
     * @return the text wrapped in the SGR codes and a reset, or the text alone when there is no code
     */
    private static String styled(String[] codes, String text) {
        if (codes.length == 0) {
            return text;
        }
        StringBuilder styled = new StringBuilder(ESC);
        for (int i = 0; i < codes.length; i++) {
            if (i > 0) {
                styled.append(';');
            }
            styled.append(codes[i]);
        }
        return styled.append('m').append(text).append(RESET).toString();
    }

    private static String stripTrailingNewlines(String text) {
        if (text == null) {
            return "";
        }
        int end = text.length();
        while (end > 0 && (text.charAt(end - 1) == '\n' || text.charAt(end - 1) == '\r')) {
            end--;
        }
        return text.substring(0, end);
    }

    private static int visibleLength(String text) {
        int length = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\u001B') {
                // skip a CSI sequence: ESC [ params final-byte
                i += 2;
                while (i < text.length() && (text.charAt(i) < '@' || text.charAt(i) > '~')) {
                    i++;
                }
                i++;
            } else {
                length++;
                i++;
            }
        }
        return length;
    }
}
