package io.github.dimipaun.besh.lang;

/** A lexed token. {@code text} is the raw source slice; {@code position} is where it starts. */
public record Token(Type type, String text, Position position) {

    // Keywords (if, then, fi, for, do, done, each, while) are lexed as WORD; the parser recognises them at command position.
    public enum Type {
        WORD, SINGLE_QUOTED, DOUBLE_QUOTED, VARIABLE, BRACED_VARIABLE, COMMAND_SUBSTITUTION,
        SPREAD, PATH, RECORD_LITERAL, LIST_LITERAL, BLOCK_OPEN, BLOCK_CLOSE,
        PIPE, SEMICOLON, NEWLINE, AND_IF, OR_IF, AMPERSAND, REDIRECT_OUT, REDIRECT_IN,
        /** Lexed only so the parser can reject it: append is not in v1 (F49). */
        REDIRECT_APPEND,
        COMMENT, EOF
    }
}
