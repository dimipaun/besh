package io.github.dimipaun.besh.api;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** The engine entry point the protocol layer drives: plan a script, run it, complete a line. */
public interface ShellService {

    /**
     * The {@link #prepare} flag of a script that a host will run later, from its own job. Such a script cannot use
     * {@code @path}, since handles expire. {@link #run} ignores the flag.
     */
    String DETACH = "detach";

    /**
     * Plans a script without running it. Plan-time authorization covers every command, including
     * those inside blocks and substitutions. A denial is decided before any missing item is reported
     * (F50), and before any plan error other than a parse error. An {@link Prepared.Invalid} never names a
     * command the user may not run (F50). Confirm items appear only when nothing else is missing (F38).
     *
     * @param user the authenticated user
     * @param script the script text
     * @param vars the script variables
     * @param files path to handle map from the request; a value of {@code /dev/null} (the reserved
     *     {@code File: <path>=/dev/null}) discards that {@code @path} output
     * @param flags request flags such as {@code errexit}, {@code nounset}, {@code pipefail}. With {@link #DETACH},
     *     the first {@code @path} in script order, input or output, is an {@link Prepared.Invalid}, decided after
     *     denials and plan errors and before any missing item, and a {@link Prepared.Ready} is audited as one request
     *     with status 0
     * @param confirmed true only after the protocol layer verified an HMAC token bound to this request
     *         (F17, F44); a caller-supplied flag is never trusted
     * @return {@link Prepared.Ready}, {@link Prepared.Invalid}, {@link Prepared.Denied} or
     *         {@link Prepared.Missing}
     */
    Prepared prepare(String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags, boolean confirmed);

    /**
     * Runs a script. Plans again and executes nothing unless {@link #prepare} would return
     * {@link Prepared.Ready}: denials, missing files and missing confirmations all run nothing.
     * Interrupting the calling thread cancels the run and unwinds the pipeline (F21).
     *
     * @param user the authenticated user
     * @param script the script text
     * @param vars the script variables
     * @param files path to handle map
     * @param flags request flags
     * @param confirmed true only after the protocol layer verified an HMAC token bound to this request
     *         (F17, F44); a caller-supplied flag is never trusted
     * @param sink receives records, errors, file downloads and the end
     */
    void run(String user, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            boolean confirmed, ResultSink sink);

    /**
     * Completes a line.
     *
     * @param user the authenticated user
     * @param line the script text
     * @param cursor the cursor offset from 0
     * @param vars the script variables
     * @return the candidates and whether a local file belongs at the cursor (after {@code @})
     */
    Completion complete(String user, String line, int cursor, Map<String, Object> vars);

    /** The outcome of {@link #prepare}. */
    sealed interface Prepared permits Prepared.Ready, Prepared.Invalid, Prepared.Denied,
            Prepared.Missing {

        /** The script may run. */
        record Ready() implements Prepared {
        }

        /**
         * The script does not parse or plan (the 400 case).
         *
         * @param message what is wrong
         * @param line the 1-based line of the error
         * @param column the 1-based column of the error
         */
        record Invalid(String message, int line, int column) implements Prepared {
        }

        /**
         * Commands the user may not run. Unknown commands are listed here too, so the two look the same.
         *
         * @param commands the denied command names
         */
        record Denied(List<String> commands) implements Prepared {
        }

        /**
         * Items the client must supply before the script can run.
         *
         * @param items the missing files, variables and confirmations
         */
        record Missing(List<Item> items) implements Prepared {
        }
    }

    /**
     * One missing item.
     *
     * @param kind what is needed
     * @param name the file path for an upload, the command name for a confirmation, or the variable name
     * @param prompt the confirmation question, or null for an upload
     */
    record Item(Kind kind, String name, String prompt) {

        /** The kind of missing item. */
        public enum Kind {
            /** A file the client must upload. */
            UPLOAD,
            /** A confirmation the user must give. */
            CONFIRM,
            /** A script variable the script reads but the request did not supply; the name is the variable. */
            VARIABLE
        }
    }
}
