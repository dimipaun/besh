package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.spi.Limits;
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import picocli.CommandLine;

/** Test doubles and a runner that binds options through picocli like the real registry does. */
final class Fakes {
    static final String FAIL_MID_READ = "\0fail";

    static final class Result {
        final List<Record> records = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        int status;

        List<String> lines() {
            return records.stream().map(r -> r.isText() ? r.line() : r.fields().toString()).toList();
        }
    }

    static Limits limits(int maxRegexLen, long maxOut, long maxVar) {
        return (Limits) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {Limits.class},
                (p, m, a) -> switch (m.getName()) {
                    case "maxRegexInputLength" -> (Object) maxRegexLen;
                    case "maxBufferedRows" -> (Object) 100;
                    case "maxOutputBytes" -> (Object) maxOut;
                    case "maxVariableBytes" -> (Object) maxVar;
                    case "maxVarNestingDepth", "maxLiteralNestingDepth" -> (Object) 32;
                    default -> m.getReturnType() == int.class ? 0 : m.getReturnType() == long.class ? 0L : null;
                });
    }

    static Result run(ShellCommand cmd, List<String> argv, List<Object> rawArgs, Map<String, String> staged,
            List<Record> input) {
        return run(cmd, argv, rawArgs, staged, input, Instant.now().plusSeconds(60));
    }

    static Result run(ShellCommand cmd, List<String> argv, List<Object> rawArgs, Map<String, String> staged,
            List<Record> input, Instant deadline) {
        return run(cmd, argv, rawArgs, staged, input, deadline, () -> false, 1000);
    }

    static Result run(ShellCommand cmd, List<String> argv, List<Object> rawArgs, Map<String, String> staged,
            List<Record> input, Instant deadline, java.util.function.BooleanSupplier cancelled, int maxRegexLen) {
        return run(cmd, argv, rawArgs, staged, input, deadline, cancelled, maxRegexLen, 1_000_000L);
    }

    static Result run(ShellCommand cmd, List<String> argv, List<Object> rawArgs, Map<String, String> staged,
            List<Record> input, Instant deadline, java.util.function.BooleanSupplier cancelled, int maxRegexLen,
            long maxOut) {
        // like PicocliAdapter: '@file' arguments are data, never an argument file
        return run(cmd, argv, rawArgs, staged, input, deadline, cancelled, maxRegexLen, maxOut, 1L << 20);
    }

    static Result run(ShellCommand cmd, List<String> argv, List<Object> rawArgs, Map<String, String> staged,
            List<Record> input, Instant deadline, java.util.function.BooleanSupplier cancelled, int maxRegexLen,
            long maxOut, long maxVar) {
        new CommandLine(cmd).setExpandAtFiles(false).parseArgs(argv.toArray(String[]::new));
        return exec(cmd, rawArgs, staged, input, deadline, cancelled, maxRegexLen, maxOut, maxVar);
    }

    /** Binds through the real registry and PicocliAdapter, as a script would. */
    static Result runReal(String name, List<Object> args, Map<String, String> staged, List<Record> input) {
        var reg = new io.github.dimipaun.besh.engine.registry.DefaultCommandRegistry();
        ConvertCommands.all().forEach(reg::register);
        return exec(reg.instantiate(name, args), args, staged, input, Instant.now().plusSeconds(60), () -> false,
                1000, 1_000_000L, 1L << 20);
    }

    /** Runs with a small {@code maxVariableBytes}. */
    static Result runBounded(ShellCommand cmd, List<String> argv, Map<String, String> staged, List<Record> input,
            long maxVar) {
        new CommandLine(cmd).setExpandAtFiles(false).parseArgs(argv.toArray(String[]::new));
        return exec(cmd, List.of(), staged, input, Instant.now().plusSeconds(60), () -> false, 1000, 1_000_000L, maxVar);
    }

    private static Result exec(ShellCommand cmd, List<Object> rawArgs, Map<String, String> staged,
            List<Record> input, Instant deadline, java.util.function.BooleanSupplier cancelled, int maxRegexLen,
            long maxOut, long maxVar) {
        Result res = new Result();
        Iterator<Record> it = input.iterator();
        Input in = new Input() {
            public Record read() {
                return it.hasNext() ? it.next() : null;
            }

            public String readLine() {
                Record r = read();
                return r == null ? null : r.isText() ? r.line() : r.fields().toString();
            }
        };
        Output out = new Output() {
            public boolean emit(Record r) {
                return res.records.add(r);
            }

            public boolean print(String l) {
                return res.records.add(Record.text(l));
            }

            public void err(String m) {
                res.errors.add(m);
            }
        };
        StagedObjects so = new StagedObjects() {
            public List<String> names() {
                return List.copyOf(staged.keySet());
            }

            public InputStream open(String n) throws IOException {
                String v = staged.get(n);
                if (v == null) throw new FileNotFoundException(n);
                if (v.equals(FAIL_MID_READ)) return new InputStream() {
                    public int read() throws IOException { throw new IOException("disk"); }
                };
                return new ByteArrayInputStream(v.getBytes(StandardCharsets.UTF_8));
            }

            public OutputStream create(String n) {
                throw new UnsupportedOperationException();
            }
        };
        Limits lim = limits(maxRegexLen, maxOut, maxVar);
        Context ctx = new Context() {
            public String user() { return "u"; }
            public Map<String, Object> variables() { return Map.of(); }
            public boolean isCancelled() { return cancelled.getAsBoolean(); }
            public ExpressionEngine expressions() { throw new UnsupportedOperationException(); }
            public StagedObjects staged() { return so; }
            public List<Object> rawArgs() { return rawArgs; }
            public Limits limits() { return lim; }
            public Instant deadline() { return deadline; }
            public int runBlock(Block b, Map<String, Object> bindings, Output o) { throw new UnsupportedOperationException(); }
        };
        res.status = cmd.run(in, out, ctx);
        return res;
    }

    static List<Record> text(String... lines) {
        return Arrays.stream(lines).map(Record::text).toList();
    }

}
