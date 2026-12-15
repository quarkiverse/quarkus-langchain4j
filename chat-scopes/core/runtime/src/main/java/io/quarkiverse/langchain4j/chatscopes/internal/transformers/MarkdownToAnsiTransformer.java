package io.quarkiverse.langchain4j.chatscopes.internal.transformers;

import java.util.ArrayList;
import java.util.List;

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

/**
 * Converts markdown into text decorated with ANSI escape sequences, suitable for display in a terminal.
 * <p>
 * Headings, emphasis, inline code, code blocks, links, block quotes, lists and thematic breaks are rendered with
 * terminal styles. Raw HTML is passed through unchanged.
 */
public final class MarkdownToAnsiTransformer {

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

    private static final Parser PARSER = Parser.builder().build();

    private static final String[] BULLETS = { "•", "◦", "▪" };
    private static final int THEMATIC_BREAK_WIDTH = 40;

    private MarkdownToAnsiTransformer() {
    }

    /**
     * Converts markdown into ANSI decorated text.
     *
     * @param markdown the markdown to convert, may be {@code null}
     * @return the ANSI decorated text, never {@code null}
     */
    public static String convert(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        Node document = PARSER.parse(markdown);
        AnsiRenderer renderer = new AnsiRenderer();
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

        private final StringBuilder out = new StringBuilder();
        private final List<Prefix> prefixes = new ArrayList<>();
        private final List<String> styles = new ArrayList<>();
        private boolean atLineStart = true;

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
            int pushed = 0;
            pushStyle(BOLD);
            pushed++;
            if (heading.getLevel() == 1) {
                pushStyle(UNDERLINE);
                pushed++;
                pushStyle(MAGENTA);
                pushed++;
            } else if (heading.getLevel() == 2) {
                pushStyle(BLUE);
                pushed++;
            } else {
                pushStyle(CYAN);
                pushed++;
            }
            visitChildren(heading);
            for (int i = 0; i < pushed; i++) {
                popStyle();
            }
        }

        @Override
        public void visit(Paragraph paragraph) {
            separateBlock(paragraph);
            visitChildren(paragraph);
        }

        @Override
        public void visit(BlockQuote blockQuote) {
            separateBlock(blockQuote);
            String bar = ESC + DIM + "m│" + RESET + " ";
            prefixes.add(new Prefix(bar, bar));
            pushStyle(ITALIC);
            visitChildren(blockQuote);
            popStyle();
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
            pushStyle(DIM);
            write("─".repeat(THEMATIC_BREAK_WIDTH));
            popStyle();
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
            pushStyle(ITALIC);
            visitChildren(emphasis);
            popStyle();
        }

        @Override
        public void visit(StrongEmphasis strongEmphasis) {
            pushStyle(BOLD);
            visitChildren(strongEmphasis);
            popStyle();
        }

        @Override
        public void visit(Code code) {
            pushStyle(YELLOW);
            write(code.getLiteral());
            popStyle();
        }

        @Override
        public void visit(Link link) {
            int start = out.length();
            pushStyle(UNDERLINE);
            pushStyle(BLUE);
            visitChildren(link);
            popStyle();
            popStyle();
            String destination = link.getDestination();
            boolean hasText = link.getFirstChild() != null;
            if (destination != null && !destination.isEmpty()
                    && (!hasText || !out.substring(start).contains(destination))) {
                pushStyle(DIM);
                write(hasText ? " (" + destination + ")" : destination);
                popStyle();
            }
        }

        @Override
        public void visit(Image image) {
            pushStyle(DIM);
            write("[image: ");
            visitChildren(image);
            write("]");
            String destination = image.getDestination();
            if (destination != null && !destination.isEmpty()) {
                write(" (" + destination + ")");
            }
            popStyle();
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
            pushStyle(GREEN);
            write(code);
            popStyle();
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

        private static String marker(ListItem listItem) {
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
                return ESC + BOLD + "m" + number + delimiter + RESET + " ";
            }
            int depth = 0;
            Node ancestor = parent != null ? parent.getParent() : null;
            while (ancestor != null) {
                if (ancestor instanceof BulletList) {
                    depth++;
                }
                ancestor = ancestor.getParent();
            }
            return ESC + BOLD + "m" + BULLETS[depth % BULLETS.length] + RESET + " ";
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
