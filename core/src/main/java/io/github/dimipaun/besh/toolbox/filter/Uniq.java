package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Drops repeated records, compared by a field or by the whole record or line. */
@Command(name = "uniq", description = "Drop repeated records or lines")
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public final class Uniq implements ShellCommand {
    @Parameters(arity = "0..1", paramLabel = "FIELD") String field;

    @Override
    public int run(Input in, Output out, Context ctx) {
        Set<Object> seen = new HashSet<>();
        for (Record r; (r = in.read()) != null;) {
            if (!seen.add(Objects.requireNonNullElse(Rows.key(r, field), "\0missing"))) continue;
            if (Rows.overCap("uniq", seen.size(), ctx, out)) return 1;
            if (!out.emit(r)) break;
        }
        return 0;
    }
}
