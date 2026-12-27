package io.github.dimipaun.besh.render;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Renderer;

/** Renders one compact JSON line per record. A text record shows as {@code {"line":"..."}}. */
public final class JsonRenderer implements Renderer {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Creates the renderer. */
    public JsonRenderer() {
    }

    @Override
    public String render(List<Record> records) {
        StringBuilder sb = new StringBuilder();
        for (Record r : records) {
            sb.append(json(r.fields())).append('\n');
        }
        return sb.toString();
    }

    static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("value is not JSON-serializable: " + e.getOriginalMessage(), e);
        }
    }
}
