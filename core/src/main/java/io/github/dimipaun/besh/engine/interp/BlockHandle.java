package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.lang.ast.Node;
import java.util.Map;

/** The opaque {@link Block}: keeps the syntax tree and the variables visible where the block was written (F41). */
record BlockHandle(Node.Block node, Session session, Map<String, Object> vars, int depth) implements Block {
    @Override
    public String toString() {
        return "{block}";
    }
}
