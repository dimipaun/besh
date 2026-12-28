package io.github.dimipaun.besh.http.wire;

import io.github.dimipaun.besh.api.Record;
import java.util.Map;

/** One NDJSON event of a 200 response (docs/protocol.md, "Events"). Clients ignore types they do not know. */
public sealed interface Event {

    /** {@return the wire {@code type}} */
    String type();

    /**
     * A result record.
     *
     * @param record the record
     */
    record Out(Record record) implements Event {
        @Override public String type() {
            return "out";
        }
    }

    /**
     * A message from the error channel, not always an error: {@code time} sends the elapsed time.
     *
     * @param message the message
     */
    record Err(String message) implements Event {
        @Override public String type() {
            return "err";
        }
    }

    /**
     * A finished {@code > @path} result.
     *
     * @param name the target as typed
     * @param download the download URL
     */
    record File(String name, String download) implements Event {
        @Override public String type() {
            return "file";
        }
    }

    /**
     * A completion candidate.
     *
     * @param text the suggestion
     * @param description its description, possibly null
     */
    record Candidate(String text, String description) implements Event {
        @Override public String type() {
            return "candidate";
        }
    }

    /** Completion after {@code @}: the client completes a path on its own machine. */
    record LocalFile() implements Event {
        @Override public String type() {
            return "localFile";
        }
    }

    /** Liveness signal after silence; it also makes a disconnect detectable. */
    record Ping() implements Event {
        @Override public String type() {
            return "ping";
        }
    }

    /**
     * The script was handed to the host, which runs it later.
     *
     * @param id the host's id for the job
     */
    record Detached(String id) implements Event {
        @Override public String type() {
            return "detached";
        }
    }

    /**
     * The last event, sent exactly once.
     *
     * @param status the exit status
     * @param vars all script-level variables
     */
    record End(int status, Map<String, Object> vars) implements Event {
        /** Deep-copies {@code vars}, so the event cannot change after it is built. */
        public End {
            vars = ScriptRequest.copy(vars);
        }

        @Override public String type() {
            return "end";
        }
    }
}
