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
}
