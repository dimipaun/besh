package io.github.dimipaun.besh.util;

/**
 * Thrown by a command whose {@code Context.charge} was refused: the memory budget cannot hold what it would
 * keep. The executor fails the run with status 1 and a fixed text (the message carries no data), whatever the
 * position of the command in the pipeline.
 */
public final class SizeBudgetExceeded extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public SizeBudgetExceeded() {
        super("size limit exceeded (memory budget)", null, false, false);
    }
}
