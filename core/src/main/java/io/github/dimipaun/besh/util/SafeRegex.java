package io.github.dimipaun.besh.util;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * A compiled regular expression in the RE2 dialect, run in time linear in the input (see {@link RegexGuard}).
 * Immutable and thread-safe: one instance may be shared by many threads. This is the only regex type besh code outside
 * this class may use; {@code java.util.regex} is not used for user-supplied patterns (a fixed, safe pattern exists in
 * {@code InMemoryFileStager}), and no RE2/J type appears in a public signature.
 *
 * <p>Dialect differences from {@code java.util.regex} that users will hit (in {@code matches}, {@code t2r --pattern},
 * {@code grep}):
 * <ul>
 *   <li>no backreferences ({@code (a)\1}), no lookahead or lookbehind ({@code (?=..)}, {@code (?<=..)}), no atomic
 *       groups, no possessive quantifiers ({@code a*+}); these are syntax errors;
 *   <li>repeat counts are at most 1000, and nested repeats whose product is too large are refused;
 *   <li>named groups are {@code (?P<name>...)} (RE2/J also accepts {@code (?<name>...)});
 *   <li>{@code \Z} is not supported (use {@code \z} for end of text); {@code $} without MULTILINE matches only at the
 *       very end of the text;
 *   <li>Unicode classes are {@code \pL}, {@code \p{Greek}}, {@code \PL}; {@code \p{Alpha}}, {@code \p{javaLowerCase}}
 *       and POSIX-style {@code \p{Lower}} are not Java's;
 *   <li>only the flags {@link #CASE_INSENSITIVE}, {@link #MULTILINE} and {@link #DOTALL} exist; Java's COMMENTS,
 *       LITERAL, UNICODE_CASE, CANON_EQ, UNIX_LINES and UNICODE_CHARACTER_CLASS have no equivalent (inline
 *       {@code (?i)}, {@code (?m)}, {@code (?s)}, {@code (?U)} work inside the pattern).
 * </ul>
 *
 * <p>A literal-prefix search inside the engine is O(n*m) in input and pattern length, but every read still goes
 * through the deadline check.
 *
 * <p>Callers must still cap pattern length themselves before building a pattern from user data; {@link #compile}
 * refuses anything over {@value #MAX_PATTERN_LENGTH} chars as a backstop.
 */
public final class SafeRegex {
    /** Case-insensitive matching. */
    public static final int CASE_INSENSITIVE = 1;
    /** {@code ^} and {@code $} match at line boundaries. */
    public static final int MULTILINE = 2;
    /** {@code .} matches a newline. */
    public static final int DOTALL = 4;
    /** Longest accepted pattern, in chars. */
    public static final int MAX_PATTERN_LENGTH = 4096;

    /** Deepest accepted group nesting; checked before RE2/J parses, so it does not depend on the JDK or stack size. */
    public static final int MAX_NESTING_DEPTH = 256;

    private static final int KNOWN_FLAGS = CASE_INSENSITIVE | MULTILINE | DOTALL;

    final Pattern pattern;
    private final List<String> groupNames;

    private SafeRegex(Pattern pattern) {
        this.pattern = pattern;
        var names = new String[pattern.groupCount()];
        pattern.namedGroups().forEach((name, index) -> names[index - 1] = name);
        this.groupNames = Collections.unmodifiableList(Arrays.asList(names));
    }

    /** Number of capture groups (named or not), not counting the whole match. */
    public int groupCount() {
        return groupNames.size();
    }

    /** Immutable list indexed by group number minus one (groups 1..n): the group's name, or null if unnamed. */
    public List<String> groupNames() {
        return groupNames;
    }

    /**
     * Compiles a pattern.
     *
     * @param flags any combination of {@link #CASE_INSENSITIVE}, {@link #MULTILINE}, {@link #DOTALL}
     * @throws RegexSyntaxException if the pattern is too long, too deeply nested, malformed or outside the RE2 dialect; the message never
     *     contains the pattern
     * @throws IllegalArgumentException if {@code flags} has an unknown bit
     * @throws NullPointerException if {@code pattern} is null
     */
    public static SafeRegex compile(String pattern, int flags) {
        Objects.requireNonNull(pattern, "pattern");
        if ((flags & ~KNOWN_FLAGS) != 0) throw new IllegalArgumentException("unsupported regex flags");
        if (pattern.length() > MAX_PATTERN_LENGTH) throw new RegexSyntaxException("pattern too long", -1);
        if (nestingDepth(pattern) > MAX_NESTING_DEPTH) throw new RegexSyntaxException("pattern too deeply nested", -1);
        int f = 0;
        if ((flags & CASE_INSENSITIVE) != 0) f |= Pattern.CASE_INSENSITIVE;
        if ((flags & MULTILINE) != 0) f |= Pattern.MULTILINE;
        if ((flags & DOTALL) != 0) f |= Pattern.DOTALL;
        try {
            return new SafeRegex(Pattern.compile(pattern, f));
        } catch (StackOverflowError e) {
            throw new RegexSyntaxException("pattern too deeply nested", -1);
        } catch (PatternSyntaxException e) {
            // getDescription() is RE2's fixed error code; getMessage()/getPattern() would echo the pattern.
            throw new RegexSyntaxException("invalid regex: " + e.getDescription(), e.getIndex());
        }
    }

    /**
     * Deepest '(' nesting, skipping escapes, \Q..\E and character classes. Conservative: the class scan follows RE2's
     * class grammar (validated against RE2/J by fuzzing), and a miss would only under-count if RE2 closed a class
     * earlier than the scan; the StackOverflowError catch in {@link #compile} stays as the backstop.
     */
    private static int nestingDepth(String p) {
        int depth = 0, max = 0;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '\\') {
                if (p.startsWith("\\Q", i)) {
                    int end = p.indexOf("\\E", i + 2);
                    if (end < 0) break;
                    i = end + 1;
                } else {
                    i++;
                }
            } else if (c == '[') {
                i = classEnd(p, i);
            } else if (c == '(') {
                max = Math.max(max, ++depth);
            } else if (c == ')' && depth > 0) {
                depth--;
            }
        }
        return max;
    }

    /** Index of the ']' RE2 closes the class opened at {@code i} on, or p.length() if it never closes. */
    private static int classEnd(String p, int i) {
        i++;
        if (p.startsWith("^", i)) i++;
        for (boolean first = true; i < p.length() && (first || p.charAt(i) != ']'); first = false) {
            int e;
            if (p.startsWith("[:", i) && (e = p.indexOf(":]", i)) >= 0) {
                i = e + 2;
            } else if (p.startsWith("\\p", i) || p.startsWith("\\P", i)) {
                i = p.startsWith("{", i + 2) ? ((e = p.indexOf('}', i)) < 0 ? p.length() : e + 1) : i + 3;
            } else if (p.startsWith("\\", i) && i + 1 < p.length() && "dDsSwW".indexOf(p.charAt(i + 1)) >= 0) {
                i += 2;
            } else {
                i = classChar(p, i);
                if (p.startsWith("-", i) && !p.startsWith("-]", i)) i = classChar(p, i + 1);
            }
        }
        return i;
    }

    /** Index past one class char: a plain char, \x{..}, \xHH, up to 3 octal digits, or a backslash and one char. */
    private static int classChar(String p, int i) {
        if (!p.startsWith("\\", i)) return i + 1;
        if (p.startsWith("x{", i + 1)) {
            int e = p.indexOf('}', i);
            return e < 0 ? p.length() : e + 1;
        }
        if (p.startsWith("x", i + 1)) return Math.min(p.length(), i + 4);
        int j = i + 1;
        while (j < p.length() && j < i + 4 && p.charAt(j) >= '0' && p.charAt(j) <= '7') j++;
        return j > i + 1 ? j : i + 2;
    }
}
