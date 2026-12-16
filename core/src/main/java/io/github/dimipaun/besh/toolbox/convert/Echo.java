package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import java.util.List;
import java.util.Map;
import picocli.CommandLine.Command;

/** Injects its arguments into the pipe: a string as text, a record as a record, a list as one record per element. */
@Command(name = "echo", description = "Emit strings as text, records as records, lists as one record per element")
@Accepts(InputKind.NONE)
@Emits(OutputKind.ANY)
public class Echo implements ShellCommand {
    // picocli only sees the arguments as strings (and must accept any of them, "-x" and "@path" included); the typed
    // values come from ctx.rawArgs(), like the other commands' raw arguments.
    @picocli.CommandLine.Unmatched List<String> values;

    @Override
    @SuppressWarnings("unchecked")
    public int run(Input in, Output out, Context ctx) {
        for (Object arg : ctx.rawArgs()) {
            if (arg instanceof String s) {
                if (!out.print(s)) return 0;
            } else if (arg instanceof Map<?, ?> || arg instanceof Record) { // the interpreter builds literals as Records, a Var arrives as a Map
                if (!out.emit(asRecord(arg))) return 0;
            } else if (arg instanceof List<?> l) {
                for (Object e : l) {
                    if (!(e instanceof Map<?, ?> || e instanceof Record)) return bad(out);
                    if (!out.emit(asRecord(e))) return 0;
                }
            } else {
                return bad(out);
            }
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static Record asRecord(Object o) {
        return o instanceof Record r ? r : new OrderedRecord((Map<String, Object>) o, false);
    }

    private static int bad(Output out) {
        out.err("echo: pipe elements must be records; quote a string to emit text");
        return 2;
    }
}
