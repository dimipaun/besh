package io.github.dimipaun.besh.engine.plan;

import io.github.dimipaun.besh.lang.ast.Node;
import java.util.List;
import java.util.Optional;

/**
 * What planning can say about the arguments of a command before the script runs. One instance serves one planning of
 * one script, on one thread, and holds that request's variables and flags.
 *
 * <p>A part of an argument is <em>computed</em> when only the run can tell its value: {@code $(...)}, a variable the
 * script binds anywhere, {@code $?}, any variable inside a block, a spread, {@code @path}, and under {@code nounset}
 * a request variable that is missing (F68). Everything else is <em>known</em>: literals, quoted text, request
 * variables the script never binds, blocks, and record and list literals of those. An argument is computed when any
 * part of it is. A block argument is known whatever its body holds: "inside a block" is about the arguments of the
 * commands in that body.
 *
 * <p>The implementation promises, for every method:
 * <ul>
 *   <li>Nothing the script or its variables hold makes it throw, and nothing in the script runs.</li>
 *   <li>It leaves nothing behind: no staged object, no budget still charged.</li>
 *   <li>Lists are in source order and must not be modified. The list itself is not shared with the run, but its
 *       elements may be the request's own objects. They cover the arguments only, not the command name or the
 *       redirects.</li>
 * </ul>
 * The values are those before {@code CommandRegistry.rewrite}, which is the caller's job. The caller also authorizes
 * the command by name before it asks about its arguments (F50).
 */
public interface PlanArguments {

    /**
     * The expanded arguments of a command, equal to what the run will give, except that a block is a stand-in
     * {@code Block} that binds the same way but cannot be run (F67). An element may be null (JSON null), so
     * {@code List.copyOf} does not take this list.
     *
     * @param c a command of the planned script
     * @return the arguments; empty when any is computed, or when expansion fails, also for lack of budget. Empty
     *     therefore does not imply that {@link #computed} names a word. A failed expansion is no plan error: the
     *     run expands again and may succeed; see {@link Plan.Ok#computed}
     */
    Optional<List<Object>> known(Node.Command c);

    /**
     * The same list with each computed part replaced by {@code text}. Literal text around the part is kept, so
     * {@code --company=$x} becomes {@code --company=<computed>} (F64). A computed part that is a whole argument gives
     * the string {@code text}, and a spread gives that one value, whatever number the run will give. The result is
     * for finding out whether the command may ask, never for authorizing it.
     *
     * @param c a command of the planned script
     * @param text the placeholder, taken as plain text and never expanded
     * @return the arguments; empty when the expansion fails, also for lack of budget, which can depend on the length of
     *     {@code text}; the run may still succeed
     */
    Optional<List<Object>> standIn(Node.Command c, String text);

    /**
     * The argument words that hold a computed part, also inside quotes and record or list literals. This expands
     * nothing, so it answers also when {@link #known} and {@link #standIn} are empty because an expansion failed.
     *
     * @param c a command of the planned script
     * @return those of {@code c.args()} that are computed; empty when all are known
     */
    List<Node.Word> computed(Node.Command c);

    /**
     * Whether planning must stop: its deadline has passed or the request was cancelled (F70). Once true it stays
     * true. The caller asks before each command and then answers {@code Invalid}; the other methods do not
     * check for themselves.
     *
     * @return true when planning must stop
     */
    boolean expired();
}
