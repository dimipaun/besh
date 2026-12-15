package io.github.dimipaun.besh.api;

/** Where a stage sends its results. Records and text go down one ordered stream; errors go to a separate channel. */
public interface Output {

    /**
     * Sends a structured record downstream.
     *
     * @param record the record
     * @return false once downstream wants no more, in which case the producer should stop
     */
    boolean emit(Record record);

    /**
     * Sends a text line downstream as a text record.
     *
     * @param line the text, without a newline
     * @return false once downstream wants no more
     */
    boolean print(String line);

    /**
     * Sends a message to the error channel.
     *
     * @param message the message
     */
    void err(String message);
}
