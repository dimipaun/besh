package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Reaches a nested value by dotted path; emits {last-segment: value}, or the object itself when it is one. */
@Command(name = "get", description = "Get a nested value by dotted path")
@Accepts(InputKind.RECORDS)
@Emits(OutputKind.RECORDS)
public final class Get implements ShellCommand {
    @Parameters(index = "0", paramLabel = "PATH") String path;

    @Override
    @SuppressWarnings("unchecked")
    public int run(Input in, Output out, Context ctx) {
        String name = path.substring(path.lastIndexOf('.') + 1);
        for (Record r; (r = in.read()) != null;) {
            Object v = Rows.get(r.fields(), path);
            if (v == null) continue;
            Record rec = v instanceof Map<?, ?> m ? new OrderedRecord((Map<String, Object>) m, false) : Record.of(name, v);
            if (!out.emit(rec)) break;
        }
        return 0;
    }
}
