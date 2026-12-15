package io.github.dimipaun.besh.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Default immutable {@link Record}. The field map is copied on construction, so later changes to the
 * source map do not show through. Nested values are not copied; callers should pass immutable values.
 * Two records are equal when they have the same fields in the same order and the same text flag.
 */
public final class OrderedRecord implements Record {
    private final Map<String, Object> fields;
    private final boolean text;

    /**
     * Creates a record.
     *
     * @param fields the fields, in iteration order; copied
     * @param text whether this is a text record
     * @throws IllegalArgumentException if {@code text} is true and there is no {@code line} field
     */
    public OrderedRecord(Map<String, Object> fields, boolean text) {
        if (text && !fields.containsKey("line")) {
            throw new IllegalArgumentException("a text record needs a 'line' field");
        }
        this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        this.text = text;
    }

    @Override
    public Map<String, Object> fields() {
        return fields;
    }

    @Override
    public boolean isText() {
        return text;
    }

    @Override
    public String line() {
        Object v = fields.get("line");
        return v == null ? null : v.toString();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof OrderedRecord r && text == r.text
                && java.util.List.copyOf(fields.entrySet()).equals(java.util.List.copyOf(r.fields.entrySet()));
    }

    @Override
    public int hashCode() {
        return Objects.hash(java.util.List.copyOf(fields.entrySet()), text);
    }

    @Override
    public String toString() {
        return (text ? "text" : "record") + fields;
    }
}
