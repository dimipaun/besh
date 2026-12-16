package io.github.dimipaun.besh.http.wire;

/** Receives the events of one 200 response, in order. */
public interface EventSink {

    /**
     * Sends an event.
     *
     * @param event the event
     * @return false once the client is gone (a failed write) or the sink is closed; the producer must stop
     */
    boolean send(Event event);

    /**
     * Reports that the {@code end} event cannot be sent (its variables cannot be delivered): one {@code err} notice
     * and no {@code end}, so the client sees a cut-off stream and keeps its variables. A sink that holds output back
     * delivers it before the notice. The default just sends the notice.
     *
     * @return false once the client is gone or the sink is closed
     */
    default boolean endRefused() {
        return send(new Event.Err("end variables exceed the output limit"));
    }
}
