package io.github.dimipaun.besh.toolbox.filter;

import io.github.dimipaun.besh.Meter;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import picocli.CommandLine;

/** Runs a command against fake input; unused Context and Limits methods throw. */
final class Harness {
    final List<Record> out = new ArrayList<>();
    final List<String> errors = new ArrayList<>();
    int status;
    int pulled;
    Meter meter = Meter.unlimited();

    static Harness run(ShellCommand cmd, List<Record> in, int maxRows, int stopAfter, String... args) {
        return run(cmd, in, maxRows, stopAfter, Integer.MAX_VALUE, args);
    }

    /** Context.isCancelled turns true once {@code cancelAfter} records have been read. */
    static Harness run(ShellCommand cmd, List<Record> in, int maxRows, int stopAfter, int cancelAfter, String... args) {
        return run(cmd, in, maxRows, stopAfter, cancelAfter, Meter.unlimited(), args);
    }

    /** Runs with a memory budget of {@code budget} bytes behind Context.charge/release. */
    static Harness runWithBudget(ShellCommand cmd, List<Record> in, long budget, String... args) {
        return run(cmd, in, 1000, Integer.MAX_VALUE, Integer.MAX_VALUE, new Meter(budget), args);
    }

    static Harness run(ShellCommand cmd, List<Record> in, int maxRows, int stopAfter, int cancelAfter, Meter meter, String... args) {
        new CommandLine(cmd).parseArgs(args);
        Harness h = new Harness();
        h.meter = meter;
        Iterator<Record> it = in.iterator();
        Input input = new Input() {
            public Record read() {
                if (!it.hasNext()) return null;
                h.pulled++;
                return it.next();
            }
            public String readLine() {
                Record r = read();
                return r == null ? null : r.line();
            }
        };
        Output output = new Output() {
            public boolean emit(Record r) {
                h.out.add(r);
                return h.out.size() < stopAfter;
            }
            public boolean print(String line) {
                return emit(Record.text(line));
            }
            public void err(String m) {
                h.errors.add(m);
            }
        };
        Limits limits = (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
                (p, m, a) -> switch (m.getName()) {
                    case "maxBufferedRows" -> maxRows;
                    case "maxVariableBytes" -> meter.limit;
                    case "maxVarNestingDepth", "maxLiteralNestingDepth" -> 32;
                    default -> fail(m.getName());
                });
        Context ctx = (Context) Proxy.newProxyInstance(Context.class.getClassLoader(), new Class<?>[] {Context.class},
                (p, m, a) -> switch (m.getName()) {
                    case "limits" -> limits;
                    case "isCancelled" -> h.pulled >= cancelAfter;
                    case "charge" -> meter.charge((Long) a[0]);
                    case "release" -> { meter.release((Long) a[0]); yield null; }
                    default -> fail(m.getName());
                });
        h.status = cmd.run(input, output, ctx);
        return h;
    }

    static Harness run(ShellCommand cmd, List<Record> in, String... args) {
        return run(cmd, in, 1000, Integer.MAX_VALUE, args);
    }

    private static Object fail(String name) {
        throw new UnsupportedOperationException(name);
    }

    static Record r(Object... kv) {
        return Record.of(kv);
    }

    static List<Object> values(Harness h, String field) {
        return h.out.stream().map(x -> x.fields().get(field)).toList();
    }

    static List<String> lines(Harness h) {
        return h.out.stream().map(Record::line).toList();
    }

    static List<Record> text(String... lines) {
        return Arrays.stream(lines).map(Record::text).toList();
    }
}
