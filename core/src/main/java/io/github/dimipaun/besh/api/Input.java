package io.github.dimipaun.besh.api;

/**
 * The incoming stream of a stage, viewed as records or as lines. Both views read the same stream, so
 * a command should use one of them. Calls block until an item is available.
 */
public interface Input {

    /**
     * Returns the next record, or null at the end of the stream.
     *
     * @return the next record, or null at the end of the stream
     */
    Record read();

    /**
     * Returns the next item as text, or null at the end. A text record gives its line; a structured
     * record gives one compact JSON line (the automatic records-to-text fallback).
     *
     * @return the next line, or null
     */
    String readLine();
}
