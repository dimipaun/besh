package io.github.dimipaun.besh.api;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** The engine entry point the protocol layer drives: plan a script, run it, complete a line. */
public interface ShellService {

    /**
     * Plans a script without running it. Plan-time authorization covers every command, including
     * those inside blocks and substitutions.
     *
     * @param user the authenticated user
     * @param script the script text
     * @param vars the script variables
     * @param files path to handle map from the request
     * @param flags request flags such as {@code errexit}, {@code nounset}, {@code pipefail}
     * @param confirmed true when the user has confirmed the script's confirm items
     * @return {@link Prepared.Ready}, {@link Prepared.Denied} or {@link Prepared.Missing}
     */
    Prepared prepare(String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags, boolean confirmed);

    /**
     * Runs a script. Plans again, so a denied script runs nothing.
     *
     * @param user the authenticated user
     * @param script the script text
     * @param vars the script variables
     * @param files path to handle map
     * @param flags request flags
     * @param confirmed whether confirm items were confirmed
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
     * @return the candidates
     */
    List<Candidate> complete(String user, String line, int cursor, Map<String, Object> vars);

    /** The outcome of {@link #prepare}. */
    sealed interface Prepared permits Prepared.Ready, Prepared.Denied, Prepared.Missing {

        /** The script may run. */
        record Ready() implements Prepared {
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
         * @param items the missing files and confirmations
         */
        record Missing(List<Item> items) implements Prepared {
        }
    }

    /**
     * One missing item.
     *
     * @param kind what is needed
     * @param name the file path for an upload, or the command name for a confirmation
     * @param prompt the confirmation question, or null for an upload
     */
    record Item(Kind kind, String name, String prompt) {

        /** The kind of missing item. */
        public enum Kind {
            /** A file the client must upload. */
            UPLOAD,
            /** A confirmation the user must give. */
            CONFIRM
        }
    }
}
