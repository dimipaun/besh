package io.github.dimipaun.besh.api;

import java.util.Map;

/**
 * One item in the stream between pipeline stages: an ordered map of field names to JSON values
 * (string, number, boolean, null, {@link java.util.List} or {@link java.util.Map}).
 *
 * <p>A text line travels as a record with a single {@code line} field and the text flag set
 * ({@link #text(String)}). Implementations are immutable.
 */
public interface Record {

    /**
     * Returns the fields in insertion order. The map is unmodifiable.
     *
     * @return the fields in insertion order. The map is unmodifiable
     */
    Map<String, Object> fields();

    /**
     * Returns true when this record is a text line made by {@link #text(String)}.
     *
     * @return true when this record is a text line made by {@link #text(String)}
     */
    boolean isText();

    /**
     * Returns the {@code line} field as text, or null when the record has none.
     *
     * @return the line text, or null
     */
    String line();

    /**
     * Builds a structured record from alternating names and values.
     *
     * @param keyValues name, value, name, value, ...; names must be non-null strings
     * @return an immutable record with the fields in the given order
     * @throws IllegalArgumentException if the count is odd, a name is not a string or a name repeats
     */
    static Record of(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("Record.of needs name/value pairs, got " + keyValues.length + " arguments");
        }
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (!(keyValues[i] instanceof String name)) {
                throw new IllegalArgumentException("Record.of name at position " + i + " is not a string");
            }
            if (m.containsKey(name)) {
                throw new IllegalArgumentException("Record.of has duplicate name '" + name + "'");
            }
            m.put(name, keyValues[i + 1]);
        }
        return new OrderedRecord(m, false);
    }

    /**
     * Builds a text record: one {@code line} field, flagged so a renderer prints it plainly.
     *
     * @param line the text
     * @return an immutable text record
     * @throws NullPointerException if {@code line} is null
     */
    static Record text(String line) {
        java.util.Objects.requireNonNull(line, "Record.text needs a non-null line");
        return new OrderedRecord(Map.of("line", line), true);
    }
}
