package io.github.dimipaun.besh.api;

import java.util.Map;

/** Receives the results of a run, in order. The protocol layer turns these calls into wire events. */
public interface ResultSink {

    /**
     * Receives a result record.
     *
     * @param record the record
     * @return false once the consumer wants no more; the producer must then stop and the run ends
     *         early, still reporting one {@link #end}
     */
    boolean record(Record record);

    /**
     * Receives a message from the error channel. It is not always an error: {@code time} sends the elapsed time.
     *
     * @param message the message, with its position when it has one
     */
    void error(String message);

    /**
     * Receives a finished download of a {@code > @path} redirect.
     *
     * @param name the target name as typed
     * @param downloadUrl where the client can fetch it
     */
    void file(String name, String downloadUrl);

    /**
     * Ends the run. Called once, last.
     *
     * @param status the exit status
     * @param variables the final script variables
     */
    void end(int status, Map<String, Object> variables);

    /**
     * Says whether the consumer is gone although no call here has reported it, so that a run which sends nothing can
     * still be stopped. {@link ShellService#run} asks repeatedly while the run is going; the first true cancels it.
     * May be called from any thread, also while another method of this sink is running, and must not block. A throw
     * counts as true. The default never cancels.
     *
     * @return true once the run should stop
     */
    default boolean cancelled() {
        return false;
    }
}
