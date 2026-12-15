package io.github.dimipaun.besh.spi;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Receives audit entries: one per request and one per executed command. */
public interface Auditor {

    /**
     * Records a request.
     *
     * @param entry the request entry
     */
    void request(RequestEntry entry);

    /**
     * Records an executed command with its resolved arguments.
     *
     * @param entry the command entry
     */
    void command(CommandEntry entry);

    /**
     * A request audit entry.
     *
     * @param time when the request arrived
     * @param user the authenticated user, or null if none
     * @param script the script text
     * @param status the HTTP status returned to the client
     * @param duration how long the request took
     */
    record RequestEntry(Instant time, String user, String script, int status, Duration duration) {
    }

    /**
     * A command audit entry.
     *
     * @param time when the command started
     * @param user the authenticated user
     * @param command the command name
     * @param args the resolved arguments
     * @param status the exit status
     * @param duration how long the command ran
     */
    record CommandEntry(Instant time, String user, String command, List<Object> args, int status,
            Duration duration) {
    }
}
