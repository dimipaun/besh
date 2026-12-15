package io.github.dimipaun.besh.http.stub;

import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Collects events for assertions; {@link #disconnect()} makes the next send fail like a dropped client. */
public class RecordingEventSink implements EventSink {

    private final List<Event> events = new CopyOnWriteArrayList<>();
    private volatile boolean gone;

    @Override
    public boolean send(Event event) {
        if (gone) {
            return false;
        }
        events.add(event);
        return true;
    }

    /** Returns the events received so far. */
    public List<Event> events() {
        return List.copyOf(events);
    }

    /** Simulates the client going away. */
    public void disconnect() {
        gone = true;
    }
}
