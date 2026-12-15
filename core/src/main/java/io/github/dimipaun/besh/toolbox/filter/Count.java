package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Counts items; with a field, only records that have it (text lines have none, so count FIELD on text is 0). Emits one {count} record. */
@Command(name = "count", description = "Count records or lines")
@Accepts(InputKind.ANY)
@Emits(OutputKind.RECORDS)
public final class Count implements ShellCommand {
    @Parameters(arity = "0..1", paramLabel = "FIELD") String field;

    @Override
    public int run(Input in, Output out, Context ctx) {
        long n = 0;
        for (Record r; (r = in.read()) != null;) {
            if (Rows.cancelled(ctx)) return Rows.CANCELLED;
            if (field == null || r.fields().get(field) != null) n++;
        }
        out.emit(Record.of("count", n));
        return 0;
    }
}
