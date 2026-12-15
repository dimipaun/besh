package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.*;
import picocli.CommandLine.*;

/** Keeps the last N items; N is bounded by the buffered-row cap. */
@Command(name = "tail", description = "Last N records or lines")
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public final class Tail implements ShellCommand {
    @Option(names = "-n", defaultValue = "10") int n;

    @Override
    public int run(Input in, Output out, Context ctx) {
        if (Rows.overCap("tail", n, ctx, out)) return 1;
        Deque<Record> last = new ArrayDeque<>();
        for (Record r; (r = in.read()) != null;) {
            if (n == 0) continue;
            if (last.size() == n) last.removeFirst();
            last.addLast(r);
        }
        for (Record r : last) if (!out.emit(r)) break;
        return 0;
    }
}
