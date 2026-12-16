/**
 * The script interpreter (T9): evaluates a T4 AST through an {@code Executor}. Internal, not public API.
 *
 * <p>Recursion over the AST is bounded by {@code Limits.maxLiteralNestingDepth()} and a {@code StackOverflowError}
 * is caught at the public boundary, so a hostile script fails with an error instead of killing a thread.
 */
package io.github.dimipaun.besh.engine.interp;
