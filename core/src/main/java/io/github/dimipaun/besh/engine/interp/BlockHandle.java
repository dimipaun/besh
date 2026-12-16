package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.lang.ast.Node;

/**
 * The opaque {@link Block}: keeps the syntax tree and a snapshot of the variables visible where the block was
 * written (F41). The snapshot shares its values but is charged in full to the variable budget of whoever holds
 * the block, because it keeps those values alive.
 */
record BlockHandle(Node.Block node, Session session, Store store, int depth) implements Block {
    @Override
    public String toString() {
        return "{block}";
    }
}
