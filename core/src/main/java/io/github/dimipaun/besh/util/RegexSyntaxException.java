package io.github.dimipaun.besh.util;

/**
 * Thrown by {@link SafeRegex#compile} for a pattern that is too long, uses a construct outside the RE2 dialect, or is
 * malformed. The message is a fixed reason plus the position; it never contains the pattern, because patterns can
 * come from untrusted or sensitive sources.
 */
public final class RegexSyntaxException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    private final int index;

    RegexSyntaxException(String reason, int index) {
        super(index >= 0 ? reason + " (at pattern index " + index + ")" : reason, null);
        this.index = index;
    }

    /** Position in the pattern, or -1 if unknown. */
    public int index() {
        return index;
    }
}
