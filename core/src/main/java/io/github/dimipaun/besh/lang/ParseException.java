package io.github.dimipaun.besh.lang;

/** A syntax error with the position of the offending token (F37). */
public class ParseException extends RuntimeException {
    private final Position position;

    public ParseException(Position position, String message) {
        super(message + " at " + position);
        this.position = position;
    }

    public Position position() {
        return position;
    }
}
