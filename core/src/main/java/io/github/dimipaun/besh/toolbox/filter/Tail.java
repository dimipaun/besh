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
        if (Rows.negative("tail", n, out)) return 1;
        if (Rows.overCap("tail", n, ctx, out)) return 1;
        if (n == 0) return 0;
        Deque<Rows.Kept> last = new ArrayDeque<>();
        long held = 0;
        try {
            for (Record r; (r = in.read()) != null;) {
                if (Rows.cancelled(ctx)) return Rows.CANCELLED;
                long cost = Rows.keep(r, ctx);
                held += cost;
                last.addLast(new Rows.Kept(r, cost));
                if (last.size() > n) {
                    long old = last.removeFirst().cost();
                    ctx.release(old);
                    held -= old;
                }
            }
            for (Rows.Kept k; (k = last.pollFirst()) != null;) { // polled: the deque must not keep an emitted row alive
                if (Rows.cancelled(ctx)) return Rows.CANCELLED;
                ctx.release(k.cost());
                held -= k.cost();
                if (!out.emit(k.row())) break;
            }
            return 0;
        } finally {
            ctx.release(held);
        }
    }
}
