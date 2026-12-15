package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Passes the first N items and stops its upstream as soon as emit says downstream is done. */
@Command(name = "head", description = "First N records or lines")
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public final class Head implements ShellCommand {
    @Option(names = "-n", defaultValue = "10") int n;

    @Override
    public int run(Input in, Output out, Context ctx) {
        if (Rows.negative("head", n, out)) return 1;
        for (int i = 0; i < n; i++) {
            if (Rows.cancelled(ctx)) return Rows.CANCELLED;
            Record r = in.read();
            if (r == null || !out.emit(r)) break;
        }
        return 0;
    }
}
