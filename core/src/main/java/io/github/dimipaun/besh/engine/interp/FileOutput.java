package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.record.RecordJson;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** A redirect target: a text record is its plain line, any other record one JSON line through the T5 codec. A null stream discards (the {@code /dev/null} File value). */
final class FileOutput implements Output {
    private final Output errTo;
    private final OutputStream os;
    boolean failed;

    FileOutput(Output errTo, OutputStream os) {
        this.errTo = errTo;
        this.os = os;
    }

    @Override
    public boolean emit(Record r) {
        if (os == null) {
            return true;
        }
        try {
            os.write(((r.isText() ? r.line() : RecordJson.toJson(r)) + "\n").getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (IOException | RuntimeException e) {
            failed = true;
            return false;
        }
    }

    @Override
    public boolean print(String line) {
        return emit(Record.text(line));
    }

    @Override
    public void err(String message) {
        errTo.err(message);
    }

    void close() {
        if (os != null) {
            try {
                os.close();
            } catch (IOException | RuntimeException e) {
                failed = true;
            }
        }
    }
}
