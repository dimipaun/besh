package io.github.dimipaun.besh.engine.interp;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.api.OrderedRecord;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import java.io.IOException;
import java.io.Reader;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads an upload line by line under the session {@link Budget}: a line is charged while it is read (so a huge
 * single line is refused before it is materialized, never read whole), and a record is charged by the same walk
 * used for captures. {@link #held} is what the current line still has charged; the caller releases it once the
 * record has been handed on. JSON lines parse with the same value model as {@code RecordJson.fromJson} but under
 * token, depth, string and number bounds derived from {@code maxVariableBytes}.
 */
final class UploadLines {
    /** The line (or its parsed record) is itself over the bound; a full budget is {@link SizeBudgetExceeded}, not this. */
    static final class TooBig extends Exception {
        TooBig() {
            super(null, null, false, false);
        }
    }

    static final String TOO_BIG = "input line exceeds the size limit";

    private static final int BLOCK = 1024;

    private final Reader rd;
    private final Budget budget;
    private final long max;
    private final int depth;
    private final ObjectMapper mapper;
    long held;
    private long reserved;

    /** True while a refused charge is worth waiting for: records this source queued are still draining. */
    private final java.util.function.BooleanSupplier mayWait;

    UploadLines(Reader rd, Budget budget, Limits lim) {
        this(rd, budget, lim, () -> false);
    }

    UploadLines(Reader rd, Budget budget, Limits lim, java.util.function.BooleanSupplier mayWait) {
        this.rd = rd;
        this.budget = budget;
        this.mayWait = mayWait;
        this.max = lim.maxVariableBytes();
        this.depth = Math.max(lim.maxVarNestingDepth(), lim.maxLiteralNestingDepth());
        int cap = (int) Math.min(max, Integer.MAX_VALUE);
        StreamReadConstraints c = StreamReadConstraints.builder().maxNestingDepth(depth)
                .maxTokenCount(Math.max(1, max / Expander.ELEMENT)).maxStringLength(cap).maxNameLength(cap)
                .maxDocumentLength(cap).maxNumberLength(Expander.MAX_NUMBER).build();
        this.mapper = new ObjectMapper(JsonFactory.builder().streamReadConstraints(c)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /** The next line (a {@code \r\n} ends it too), or null at the end; {@link #held} is its length. */
    String next() throws IOException, TooBig {
        StringBuilder sb = new StringBuilder();
        reserved = 0;
        int c = rd.read();
        if (c == -1) {
            return null;
        }
        for (; c != -1 && c != '\n'; c = rd.read()) {
            if (sb.length() == reserved) {
                try {
                    reserve();
                } catch (SizeBudgetExceeded e) {
                    if (overMax(sb.length(), c)) { // a line that is itself too long is TooBig whatever else the budget holds
                        throw new TooBig();
                    }
                    throw e;
                }
            }
            sb.append((char) c);
        }
        int n = sb.length();
        if (n > 0 && sb.charAt(n - 1) == '\r') {
            sb.setLength(--n);
        }
        give(reserved - n); // charged ahead of the characters read; keep exactly the line
        return sb.toString();
    }

    /** Counts the rest of the line without keeping it: true if it ends up longer than the bound. */
    private boolean overMax(long n, int c) throws IOException {
        for (; c != -1 && c != '\n'; c = rd.read()) {
            if (++n > max) {
                return true;
            }
        }
        return false;
    }

    private void reserve() throws TooBig {
        if (reserved >= max) { // the line itself is over the bound, whatever the budget holds
            throw new TooBig();
        }
        long step = Math.min(BLOCK, max - reserved);
        while (!charge(step)) {
            if (step == 1) {
                { budget.refused(); throw new SizeBudgetExceeded(); }
            }
            step = 1;
        }
        reserved += step;
        held += step;
    }

    /** Charges, waiting for the consumers to drain what this source queued; false once nothing more can drain (or on interrupt, which the flag tells). */
    private boolean charge(long n) {
        while (!budget.tryCharge(n)) {
            if (!mayWait.getAsBoolean()) {
                return false;
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private void give(long n) {
        if (n > 0) {
            budget.release(n);
            held -= n;
            reserved -= n;
        }
    }

    /** Charges what a text record of {@code line} costs beyond the line itself (the record shares the string). */
    void chargeText(String line) throws TooBig {
        chargeExtra(Expander.size(Record.text(line), max, depth) - line.length());
    }

    /** Parses one JSON object line (bounded), charging the record's size; the line's own charge stays until released. */
    Record parse(String line) throws IOException, TooBig {
        @SuppressWarnings("unchecked")
        Map<String, Object> m = mapper.readValue(line, LinkedHashMap.class);
        if (m == null) {
            throw new IllegalArgumentException("expected a JSON object");
        }
        finite(m);
        Record r = new OrderedRecord(m, false);
        chargeExtra(Expander.size(r, max, depth));
        return r;
    }

    private void chargeExtra(long n) throws TooBig {
        if (n < 0 || held + n > max) { // negative: nested too deeply; else the line and its record alone are over the bound
            throw new TooBig();
        }
        if (n > 0) {
            if (!charge(n)) {
                { budget.refused(); throw new SizeBudgetExceeded(); }
            }
            held += n;
        }
    }

    /** Gives back everything the current line holds. */
    void release() {
        budget.release(held);
        held = 0;
        reserved = 0;
    }

    private static void finite(Object v) {
        if (v instanceof Double d && !d.isInfinite() && !d.isNaN()) {
            return;
        }
        if (v instanceof Double) {
            throw new IllegalArgumentException("non-finite number");
        }
        if (v instanceof Map<?, ?> m) {
            m.values().forEach(UploadLines::finite);
        } else if (v instanceof Collection<?> c) {
            c.forEach(UploadLines::finite);
        }
    }
}
