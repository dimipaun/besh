package io.github.dimipaun.besh.api;

import java.util.Map;

/** Suggests completions for a partly typed line. Offers only commands the user may run, and never an option or value of a command
 * the user may not run. */
public interface Completer {

    /**
     * Completes a line.
     *
     * @param user the authenticated user
     * @param line the script text typed so far
     * @param cursor the cursor offset in the line, from 0
     * @param vars the script variables
     * @return the candidates and whether a local file belongs at the cursor (after {@code @})
     */
    Completion complete(String user, String line, int cursor, Map<String, Object> vars);
}
