package io.github.dimipaun.besh.http.protocol.request;

import io.github.dimipaun.besh.http.wire.EventSink;
import java.io.OutputStream;

/** Builds the sink that writes the events of one 200 response. A sink that is {@link AutoCloseable} is closed after the run. */
@FunctionalInterface
public interface EventSinkFactory {

    /**
     * Opens a sink.
     *
     * @param body the response body, already started with status 200
     * @param renderText true for {@code Render: text}
     * @return the sink; a failed write makes {@code send} return false
     */
    EventSink open(OutputStream body, boolean renderText);
}
