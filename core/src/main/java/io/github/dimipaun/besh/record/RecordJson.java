package io.github.dimipaun.besh.record;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.api.OrderedRecord;
import io.github.dimipaun.besh.api.Record;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact JSON and NDJSON codec for {@link Record}. A text record renders as {@code {"line":...}}.
 * Integers read back as Integer, Long or BigInteger, never as doubles; other numbers read as Double.
 * Reading yields structured records, so a text flag does not survive a round trip.
 */
public final class RecordJson {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private RecordJson() {}

    /**
     * Renders a record as one compact JSON object, fields in order.
     *
     * @param record the record
     * @return the JSON text, with no newline
     */
    public static String toJson(Record record) {
        try {
            return MAPPER.writeValueAsString(record.fields());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("record is not JSON-serialisable: " + e.getOriginalMessage(), e);
        }
    }

    /**
     * Parses one JSON object into a structured record, keeping field order.
     *
     * @param json the JSON text
     * @return the record
     * @throws IllegalArgumentException if the text is not exactly one JSON object
     */
    public static Record fromJson(String json) {
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("expected a JSON object: " + json);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = MAPPER.treeToValue(node, LinkedHashMap.class);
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
    public static void writeNdjson(Writer out, Iterable<? extends Record> records) throws IOException {
        for (Record r : records) {
            out.write(toJson(r));
            out.write('\n');
        }
    }

    /**
     * Reads NDJSON, skipping blank lines.
     *
     * @param in the source
     * @return the records in order
     * @throws IOException if reading fails
     * @throws IllegalArgumentException if a line is not a JSON object
     */
    public static List<Record> readNdjson(Reader in) throws IOException {
        List<Record> out = new ArrayList<>();
        BufferedReader br = in instanceof BufferedReader b ? b : new BufferedReader(in);
        for (String line; (line = br.readLine()) != null; ) {
            if (!line.isBlank()) out.add(fromJson(line));
        }
        return out;
    }
}
