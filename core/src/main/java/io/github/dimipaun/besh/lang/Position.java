package io.github.dimipaun.besh.lang;

/** A source location: 0-based character offset, 1-based line and 1-based column (F37). */
public record Position(int offset, int line, int column) {
    @Override
    public String toString() {
        return line + ":" + column;
    }
}
