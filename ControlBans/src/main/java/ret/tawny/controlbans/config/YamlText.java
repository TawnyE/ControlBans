package ret.tawny.controlbans.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Line-level helpers for editing YAML files as <b>text</b>.
 *
 * <p>The plugin never rewrites {@code config.yml} or the locale files with a
 * YAML dump: that would throw away the owner's comments, their key order and
 * their inline comments. Everything in here works on the raw lines instead,
 * so a merge can insert or replace a single value while every other byte of
 * the file stays exactly as it was.</p>
 *
 * <p>These helpers are deliberately "good enough YAML" and not a parser: they
 * understand the subset of YAML that Bukkit configuration files use (nested
 * mappings, block sequences, scalars, comments).</p>
 */
public final class YamlText {

    private YamlText() {
    }

    // ------------------------------------------------------------------
    // Line splitting
    // ------------------------------------------------------------------

    /** Splits text into lines, dropping the empty element after a trailing newline. */
    public static List<String> splitLines(String text) {
        String[] parts = text.split("\r?\n", -1);
        int length = parts.length;
        if (text.endsWith("\n")) {
            length--; // trailing newline produces a synthetic empty final element
        }
        List<String> lines = new ArrayList<>(Math.max(length, 1));
        for (int i = 0; i < length; i++) {
            lines.add(parts[i]);
        }
        return lines;
    }

    /** Detects the newline convention used by the text ("\r\n" or "\n"). */
    public static String detectNewline(String text) {
        int idx = text.indexOf('\n');
        return (idx > 0 && text.charAt(idx - 1) == '\r') ? "\r\n" : "\n";
    }

    /** Joins lines back into text, optionally with a trailing newline. */
    public static String joinLines(List<String> lines, String newline, boolean trailingNewline) {
        StringBuilder result = new StringBuilder(String.join(newline, lines));
        if (trailingNewline) {
            result.append(newline);
        }
        return result.toString();
    }

    // ------------------------------------------------------------------
    // Line inspection
    // ------------------------------------------------------------------

    /** Number of leading spaces of a line. */
    public static int indentOf(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') {
            count++;
        }
        return count;
    }

    /** True when the line is a comment (only whitespace followed by '#'). */
    public static boolean isComment(String line) {
        return line.stripLeading().startsWith("#");
    }

    /**
     * True when the line defines a YAML mapping key: not blank, not a
     * comment, not a list item, and it contains a ':' followed by a space or
     * the end of the line.
     */
    public static boolean isKeyLine(String line) {
        String trimmed = line.strip();
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.equals("-") || trimmed.startsWith("- ")) {
            return false;
        }
        return keyOf(line) != null;
    }

    /**
     * Extracts the key of a mapping line: everything before the first ':'
     * that is followed by a space or the end of the line. Returns {@code null}
     * when the line has no such key separator.
     */
    public static String keyOf(String line) {
        int colon = keySeparatorIndex(line);
        return colon < 0 ? null : line.substring(0, colon).strip();
    }

    /**
     * Everything after the key's ':' on a mapping line, trimmed; or
     * {@code null} when the line is not a mapping line.
     */
    public static String valuePart(String line) {
        int colon = keySeparatorIndex(line);
        return colon < 0 ? null : line.substring(colon + 1).strip();
    }

    /** Index of the ':' that separates key and value, or -1. */
    public static int keySeparatorIndex(String line) {
        int start = 0;
        while (start < line.length() && line.charAt(start) == ' ') {
            start++;
        }
        for (int i = start; i < line.length(); i++) {
            if (line.charAt(i) == ':' && (i + 1 == line.length() || line.charAt(i + 1) == ' ')) {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------
    // Structure lookup
    // ------------------------------------------------------------------

    /**
     * Locates the line defining the given dotted key path by tracking
     * indentation. Returns -1 when not found.
     */
    public static int findKeyLine(List<String> lines, String path) {
        List<String> pathKeys = new ArrayList<>();
        List<Integer> pathIndents = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!isKeyLine(line)) {
                continue;
            }
            int indent = indentOf(line);
            while (!pathIndents.isEmpty() && pathIndents.get(pathIndents.size() - 1) >= indent) {
                pathIndents.remove(pathIndents.size() - 1);
                pathKeys.remove(pathKeys.size() - 1);
            }
            pathKeys.add(keyOf(line));
            pathIndents.add(indent);
            if (String.join(".", pathKeys).equals(path)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * End (exclusive) of the section rooted at {@code keyIndex}: the first
     * later key line with indent less than or equal to the key's own indent,
     * with any trailing blank/comment run trimmed off.
     */
    public static int sectionEnd(List<String> lines, int keyIndex) {
        int keyIndent = indentOf(lines.get(keyIndex));
        int end = keyIndex + 1;
        while (end < lines.size()) {
            String line = lines.get(end);
            if (isKeyLine(line) && indentOf(line) <= keyIndent) {
                break;
            }
            end++;
        }
        while (end - 1 > keyIndex && (lines.get(end - 1).isBlank() || isComment(lines.get(end - 1)))) {
            end--;
        }
        return end;
    }

    /**
     * End (exclusive) of the scalar value that starts at {@code keyIndex}.
     *
     * <p>A plain YAML scalar may be wrapped over several lines:</p>
     * <pre>
     *   message: some long text that
     *     continues on the next line
     * </pre>
     * <p>Replacing only the first line would leave the continuation lines
     * behind as orphaned garbage — and that garbage breaks the YAML. The
     * whole scalar therefore has to be treated as one unit.</p>
     *
     * <p>Block values (mappings and sequences) are not scalars; their end is
     * {@link #sectionEnd}.</p>
     */
    public static int scalarValueEnd(List<String> lines, int keyIndex) {
        if (keyIndex < 0 || keyIndex >= lines.size()) {
            return keyIndex + 1;
        }
        String raw = valuePart(lines.get(keyIndex));
        if (raw == null || raw.isEmpty()) {
            return keyIndex + 1; // a block value, not a scalar
        }
        char first = raw.charAt(0);
        if (first == '"' || first == '\'' || first == '[' || first == '{') {
            // A quoted or flow scalar is normally closed on the same line.
            // When it is not, the value continues on the following lines.
            int closed = closingIndexOnLine(raw, first);
            if (closed >= 0) {
                return keyIndex + 1;
            }
            return scanForClosingLine(lines, keyIndex, first);
        }
        // A plain scalar continues on the following lines while they are more
        // indented than the key and are neither a comment, a key nor a list item.
        int indent = indentOf(lines.get(keyIndex));
        int end = keyIndex + 1;
        while (end < lines.size()) {
            String line = lines.get(end);
            if (line.isBlank() || isComment(line) || isKeyLine(line)) {
                break;
            }
            String trimmed = line.strip();
            if (trimmed.equals("-") || trimmed.startsWith("- ")) {
                break;
            }
            if (indentOf(line) <= indent) {
                break;
            }
            end++;
        }
        return end;
    }

    /**
     * Index of the character that closes the quoted/flow construct opened by
     * {@code opener}, or {@code -1} when the line does not close it.
     */
    private static int closingIndexOnLine(String raw, char opener) {
        if (opener == '"' || opener == '\'') {
            for (int i = 1; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (opener == '"' && c == '\\') {
                    i++;
                    continue;
                }
                if (c == opener) {
                    if (opener == '\'' && i + 1 < raw.length() && raw.charAt(i + 1) == '\'') {
                        i++;
                        continue;
                    }
                    return i;
                }
            }
            return -1;
        }
        // Flow collection: count the nesting depth.
        int depth = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (inSingle) {
                if (c == '\'') inSingle = false;
                continue;
            }
            if (inDouble) {
                if (c == '\\') {
                    i++;
                    continue;
                }
                if (c == '"') inDouble = false;
                continue;
            }
            if (c == '\'') {
                inSingle = true;
            } else if (c == '"') {
                inDouble = true;
            } else if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                depth--;
            }
        }
        return depth <= 0 ? raw.length() : -1;
    }

    /** Finds the line that closes a scalar that was left open on {@code keyIndex}. */
    private static int scanForClosingLine(List<String> lines, int keyIndex, char opener) {
        for (int i = keyIndex + 1; i < lines.size(); i++) {
            if (closingIndexOnLine(lines.get(i).strip(), opener) >= 0) {
                return i + 1;
            }
        }
        return keyIndex + 1;
    }

    /**
     * True when the value of the key at {@code keyIndex} is a nested block
     * (a mapping or a sequence) instead of an inline scalar.
     */
    public static boolean isBlockValue(List<String> lines, int keyIndex) {
        String raw = valuePart(lines.get(keyIndex));
        if (raw != null && !raw.isEmpty() && !raw.startsWith("#")) {
            return false; // inline value
        }
        int indent = indentOf(lines.get(keyIndex));
        for (int i = keyIndex + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || isComment(line)) {
                continue;
            }
            String trimmed = line.strip();
            if (trimmed.equals("-") || trimmed.startsWith("- ")) {
                return true; // block sequence (may share the key's indentation)
            }
            return indentOf(line) > indent;
        }
        return false;
    }

    /** Parent path of a dotted key, or an empty string for a top-level key. */
    public static String parentPathOf(String key) {
        int dot = key.lastIndexOf('.');
        return dot < 0 ? "" : key.substring(0, dot);
    }

    // ------------------------------------------------------------------
    // Removal
    // ------------------------------------------------------------------

    /**
     * Removes the given dotted key path from the text.
     *
     * <p>The whole subtree of the key is removed, together with the comment
     * block that belongs to it (the contiguous comment lines directly above
     * the key and the blank line above those). Everything else — including
     * the comments of the neighbouring keys — is left byte for byte alone.</p>
     *
     * @return the text without the key, or the unchanged text when the key
     *         does not exist
     */
    public static String removeKey(String text, String path) {
        if (text == null || path == null || path.isEmpty()) {
            return text;
        }
        List<String> lines = splitLines(text);
        int keyIndex = findKeyLine(lines, path);
        if (keyIndex < 0) {
            return text;
        }

        // The comment block directly above the key belongs to the key.
        int blockStart = keyIndex;
        while (blockStart - 1 >= 0 && isComment(lines.get(blockStart - 1))) {
            blockStart--;
        }
        if (blockStart < keyIndex && blockStart - 1 >= 0 && lines.get(blockStart - 1).isBlank()) {
            blockStart--;
        }
        int blockEnd = sectionEnd(lines, keyIndex);

        List<String> remaining = new ArrayList<>(lines.subList(0, blockStart));
        remaining.addAll(lines.subList(blockEnd, lines.size()));
        return joinLines(remaining, detectNewline(text), text.endsWith("\n"));
    }

    // ------------------------------------------------------------------
    // Editing
    // ------------------------------------------------------------------

    /**
     * Shifts the indentation of every non-blank line by {@code delta} spaces.
     * Lines that cannot be dedented far enough (when delta is negative) are
     * left untouched.
     */
    public static void shiftIndent(List<String> lines, int delta) {
        if (delta == 0) {
            return;
        }
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) {
                continue;
            }
            if (delta > 0) {
                lines.set(i, " ".repeat(delta) + line);
            } else if (indentOf(line) >= -delta) {
                lines.set(i, line.substring(-delta));
            }
        }
    }

    /** Replaces the lines {@code [from, to)} with {@code replacement}. */
    public static List<String> replaceRange(List<String> lines, int from, int to, List<String> replacement) {
        List<String> out = new ArrayList<>(lines);
        out.subList(from, to).clear();
        out.addAll(from, replacement);
        return out;
    }

    /**
     * Splits a raw value into the value itself and a trailing inline
     * comment. Quoted scalars keep their quotes, plain scalars end at the
     * first " #".
     */
    public static String[] splitValueAndComment(String rawValue) {
        if (rawValue == null || rawValue.isEmpty()) {
            return new String[]{"", ""};
        }
        int at = commentIndex(rawValue);
        if (at < 0) {
            return new String[]{rawValue.strip(), ""};
        }
        return new String[]{rawValue.substring(0, at).strip(), rawValue.substring(at).strip()};
    }

    /**
     * Index of the '#' that starts an inline comment, or -1 when the value
     * has no comment. A '#' inside a quoted scalar is part of the value.
     */
    private static int commentIndex(String raw) {
        if (raw == null || raw.isEmpty()) {
            return -1;
        }
        int start = 0;
        while (start < raw.length() && Character.isWhitespace(raw.charAt(start))) {
            start++;
        }
        if (start >= raw.length()) {
            return -1;
        }
        char first = raw.charAt(start);
        if (first == '#') {
            return start;
        }
        if (first == '"' || first == '\'') {
            int i = start + 1;
            while (i < raw.length()) {
                char c = raw.charAt(i);
                if (first == '"' && c == '\\') {
                    i += 2;
                    continue;
                }
                if (c == first) {
                    if (first == '\'' && i + 1 < raw.length() && raw.charAt(i + 1) == '\'') {
                        i += 2;
                        continue;
                    }
                    break;
                }
                i++;
            }
            if (i >= raw.length()) {
                return -1; // unterminated quote - treat the whole text as the value
            }
            int after = i + 1;
            while (after < raw.length() && Character.isWhitespace(raw.charAt(after))) {
                after++;
            }
            if (after < raw.length() && raw.charAt(after) == '#') {
                return after;
            }
            return -1;
        }
        for (int p = start; p < raw.length(); p++) {
            if (raw.charAt(p) == '#' && (p == start || Character.isWhitespace(raw.charAt(p - 1)))) {
                return p;
            }
        }
        return -1;
    }

    /**
     * Rebuilds a mapping line with a new inline value. The key, the
     * indentation, the spacing and a trailing inline comment are preserved.
     */
    public static String replaceScalarLine(String line, String newRawValue) {
        int colon = keySeparatorIndex(line);
        if (colon < 0) {
            return line;
        }
        String prefix = line.substring(0, colon + 1);
        String raw = line.substring(colon + 1);
        int commentAt = commentIndex(raw);
        String valueText = (commentAt >= 0 ? raw.substring(0, commentAt) : raw);
        String commentText = (commentAt >= 0 ? raw.substring(commentAt) : "");

        String leadingSpacing = valueText.substring(0, valueText.length() - valueText.stripLeading().length());
        String trailingSpacing = valueText.substring(valueText.stripTrailing().length());
        String comment = commentText.strip();

        StringBuilder result = new StringBuilder(prefix);
        result.append(leadingSpacing.isEmpty() ? " " : leadingSpacing);
        result.append(newRawValue);
        if (!comment.isEmpty()) {
            result.append(trailingSpacing.isEmpty() ? " " : trailingSpacing);
            result.append(comment);
        }
        return result.toString();
    }

    /**
     * Writes the version marker into the text. An existing marker is
     * replaced in place (keeping its inline comment), a missing marker is
     * inserted after the leading comment block.
     */
    public static String setMarker(String text, String markerKey, int version) {
        List<String> lines = splitLines(text);
        String newline = detectNewline(text);
        boolean trailingNewline = text.endsWith("\n") || lines.isEmpty();

        int index = findKeyLine(lines, markerKey);
        if (index >= 0) {
            lines.set(index, replaceScalarLine(lines.get(index), String.valueOf(version)));
        } else {
            int insertAt = 0;
            while (insertAt < lines.size() && (isComment(lines.get(insertAt)) || lines.get(insertAt).isBlank())) {
                insertAt++;
            }
            lines.add(insertAt, markerKey + ": " + version);
            lines.add(insertAt + 1, "");
        }
        return joinLines(lines, newline, trailingNewline);
    }
}
