package io.github.dimipaun.besh.spi;

import java.util.List;
import io.github.dimipaun.besh.api.Record;

/** Turns records into text for a client that asks for server-side rendering. */
public interface Renderer {

    /**
     * Renders records.
     *
     * @param records all the records to render
     * @return the text, ending with a newline when non-empty
     */
    String render(List<Record> records);
}
