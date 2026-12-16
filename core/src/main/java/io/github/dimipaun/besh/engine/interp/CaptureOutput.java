package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.record.RecordJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Collects a substitution's output, bounded by {@code Limits.maxCaptureBytes()} (F45). */
final class CaptureOutput implements Output {
    final List<Record> records = new ArrayList<>();
    boolean overflow;
    private final Output errTo;
    private final long max;
    private long bytes;

    CaptureOutput(Output errTo, long max) {
        this.errTo = errTo;
        this.max = max;
    }

    @Override
    public boolean emit(Record r) {
        if (overflow) {
            return false;
        }
        try {
            bytes += 1 + (r.isText() ? r.line() : RecordJson.toJson(r)).getBytes(StandardCharsets.UTF_8).length; // +1: the NDJSON newline, so empty lines cost and the record count is bounded by max
        } catch (RuntimeException e) {
            overflow = true;
            return false;
        }
        if (bytes > max) {
            overflow = true;
            return false;
        }
        records.add(r);
        return true;
    }

    @Override
    public boolean print(String line) {
        return emit(Record.text(line));
    }

    @Override
    public void err(String message) {
        errTo.err(message);
    }

    /** One text record is its line; anything else is the list of records (D9). */
    Object value() {
        return records.size() == 1 && records.get(0).isText() ? records.get(0).line() : List.copyOf(records);
    }
}
