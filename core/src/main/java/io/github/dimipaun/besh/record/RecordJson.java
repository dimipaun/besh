package io.github.dimipaun.besh.record;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.github.dimipaun.besh.api.OrderedRecord;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.util.LineEndReader;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compact JSON and NDJSON codec for {@link Record}. A text record renders as {@code {"line":...}}.
 * Nested records are written as their fields (a nested text record as {@code {"line":...}}); read back,
 * every nested object is a {@link Map}, not a Record. Integers read back as Integer, Long or BigInteger,
 * never as doubles; other numbers read as Double.
 *
 * <p>Reading yields structured records: a text record written then read comes back with
 * {@code isText()} false and a single {@code line} field, so consumers needing plain text must treat a
 * lone {@code line} field specially.
 *
 * <p>Input is untrusted and read fail-closed: duplicate keys, non-finite numbers (NaN, Infinity, or a
 * literal such as {@code 1E400} that overflows a double) and anything past the configured bounds throw
 * {@link IllegalArgumentException}. The static methods use {@link #DEFAULT}, bounded only by Jackson's
 * defaults; use {@link #bounded} for tighter limits.
 */
public final class RecordJson {
    /** Codec with Jackson's default nesting limit and no line or record limit. */
    public static final RecordJson DEFAULT = bounded(1000, Integer.MAX_VALUE, Integer.MAX_VALUE);

    private final ObjectMapper mapper;
    private final int maxDepth;
    private final int maxLineChars;
    private final int maxRecords;

    private RecordJson(ObjectMapper mapper, int maxDepth, int maxLineChars, int maxRecords) {
        this.mapper = mapper;
        this.maxDepth = maxDepth;
        this.maxLineChars = maxLineChars;
        this.maxRecords = maxRecords;
    }

    /**
     * Creates a codec that enforces bounds on reads and, for {@code maxDepth}, writes, each failing with {@link IllegalArgumentException}.
     *
     * @param maxDepth maximum JSON nesting depth
     * @param maxLineChars maximum characters in one NDJSON line, or in one {@link #fromJson} input
     * @param maxRecords maximum records {@link #readNdjson} accepts
     * @return the codec
     */
    public static RecordJson bounded(int maxDepth, int maxLineChars, int maxRecords) {
        JsonFactory f = JsonFactory.builder()
                .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(maxDepth).build())
                .streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(maxDepth).build())
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .build();
        // A nested Record would otherwise be written as a bean; write its fields like a top-level record.
        SimpleModule mod = new SimpleModule().addSerializer(Record.class, new JsonSerializer<Record>() {
            @Override
            public void serialize(Record r, JsonGenerator g, SerializerProvider p) throws IOException {
                p.defaultSerializeValue(r.fields(), g);
            }
        });
        ObjectMapper m = new ObjectMapper(f).registerModule(mod).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        return new RecordJson(m, maxDepth, maxLineChars, maxRecords);
    }

    /**
     * Renders a record as one compact JSON object, fields in order, using {@link #DEFAULT}.
     *
     * @param record the record
     * @return the JSON text, with no newline
     * @throws IllegalArgumentException if a field is not serialisable or is a non-finite number
     */
    public static String toJson(Record record) {
        return DEFAULT.write(record);
    }

    /**
     * Parses one JSON object into a structured record, keeping field order, using {@link #DEFAULT}.
     *
     * @param json the JSON text
     * @return the record
     * @throws IllegalArgumentException if the text is not exactly one JSON object
     */
    public static Record fromJson(String json) {
        return DEFAULT.read(json);
    }

    /**
     * Writes records as NDJSON using {@link #DEFAULT}.
     *
     * @param out the destination
     * @param records the records
     * @throws IOException if writing fails
     */
    public static void writeNdjson(Writer out, Iterable<? extends Record> records) throws IOException {
        DEFAULT.write(out, records);
    }

    /**
     * Reads NDJSON using {@link #DEFAULT}.
     *
     * @param in the source
     * @return the records in order
     * @throws IOException if reading fails
     * @throws IllegalArgumentException if a line is not a JSON object
     */
    public static List<Record> readNdjson(Reader in) throws IOException {
        return DEFAULT.read(in);
    }

    /**
     * Renders a record as one compact JSON object, fields in order.
     *
     * @param record the record
     * @return the JSON text, with no newline
     * @throws IllegalArgumentException if a field is not serialisable or is a non-finite number
     */
    public String write(Record record) {
        checkFinite(record.fields());
        try {
            return mapper.writeValueAsString(record.fields());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("record is not JSON-serialisable: " + e.getOriginalMessage(), e);
        } catch (StackOverflowError e) { // backstop: checkFinite already bounds depth, but Jackson's own walk recurses
            throw new IllegalArgumentException("record is not JSON-serialisable: nesting too deep");
        }
    }

    /**
     * Parses one JSON object into a structured record, keeping field order.
     *
     * @param json the JSON text
     * @return the record
     * @throws IllegalArgumentException if the text is not exactly one JSON object, or breaks a bound
     */
    public Record read(String json) {
        if (json.length() > maxLineChars) {
            throw new IllegalArgumentException("invalid JSON: input exceeds " + maxLineChars + " characters");
        }
        try {
            JsonNode node = mapper.readTree(json);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("expected a JSON object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = mapper.treeToValue(node, LinkedHashMap.class);
            checkFinite(m);
            return new OrderedRecord(m, false);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("invalid JSON: " + e.getOriginalMessage(), e);
        }
    }

    /**
     * Writes records as NDJSON: one compact object per line, each ended by a newline.
     *
     * @param out the destination
     * @param records the records
     * @throws IOException if writing fails
     */
    public void write(Writer out, Iterable<? extends Record> records) throws IOException {
        for (Record r : records) {
            out.write(write(r));
            out.write('\n');
        }
    }

    /**
     * Reads NDJSON, skipping blank lines; a line ends at {@code \n}, {@code \r\n} or a lone {@code \r}.
     *
     * @param in the source
     * @return the records in order
     * @throws IOException if reading fails
     * @throws IllegalArgumentException if a line is not a JSON object, or a bound is broken
     */
    public List<Record> read(Reader in) throws IOException {
        List<Record> out = new ArrayList<>();
        Reader src = new LineEndReader(in);
        StringBuilder sb = new StringBuilder();
        for (int c = 0; c != -1; ) {
            sb.setLength(0);
            while ((c = src.read()) != -1 && c != '\n') {
                if (sb.length() >= maxLineChars) {
                    throw new IllegalArgumentException("invalid JSON: line exceeds " + maxLineChars + " characters");
                }
                sb.append((char) c);
            }
            String line = sb.toString();
            if (line.isBlank()) continue;
            if (out.size() >= maxRecords) {
                throw new IllegalArgumentException("too many records: more than " + maxRecords);
            }
            out.add(read(line));
        }
        return out;
    }

    /**
     * Walks the value without recursion, so the verdict never depends on the stack size: a non-finite number,
     * nesting deeper than {@code maxDepth}, or a container reachable from itself fails. A shared (non-cyclic)
     * container is fine. Messages never echo the values.
     */
    private void checkFinite(Object root) {
        Set<Object> open = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object[]> todo = new ArrayDeque<>();
        todo.push(new Object[] {root, 1});
        while (!todo.isEmpty()) {
            Object[] f = todo.pop();
            Object v = f[0];
            int depth = (Integer) f[1];
            if (depth < 0) { // leaving a container
                open.remove(v);
                continue;
            }
            if (v instanceof Double d && !Double.isFinite(d) || v instanceof Float x && !Float.isFinite(x)) {
                throw new IllegalArgumentException("non-finite number is not valid JSON: " + v);
            }
            if (!(v instanceof Map || v instanceof Collection || v instanceof Record)) continue;
            if (depth > maxDepth) {
                throw new IllegalArgumentException("record is not JSON-serialisable: nesting deeper than " + maxDepth);
            }
            if (!open.add(v)) throw new IllegalArgumentException("record is not JSON-serialisable: cycle");
            todo.push(new Object[] {v, -1});
            if (v instanceof Record r) todo.push(new Object[] {r.fields(), depth}); // a Record and its fields are one JSON level
            else if (v instanceof Map<?, ?> m) m.values().forEach(c -> todo.push(new Object[] {c, depth + 1}));
            else ((Collection<?>) v).forEach(c -> todo.push(new Object[] {c, depth + 1}));
        }
    }
}
