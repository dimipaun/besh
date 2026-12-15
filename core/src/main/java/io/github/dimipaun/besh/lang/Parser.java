package io.github.dimipaun.besh.lang;

import io.github.dimipaun.besh.lang.ast.Node;

public interface Parser {
    /** Parses a script; throws {@link ParseException} with a position on any error. */
    Node.Script parse(String source);
}
