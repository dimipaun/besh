package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.lang.Position;

/** An error in the script, always with a position. Fatal errors (nounset, limits, cancellation) stop the script. */
final class ScriptError extends RuntimeException {
    final transient Position pos;
    final boolean fatal;

    ScriptError(Position pos, String message, boolean fatal) {
        super(message, null, false, false);
        this.pos = pos;
        this.fatal = fatal;
    }
}
