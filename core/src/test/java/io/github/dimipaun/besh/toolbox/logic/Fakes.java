package io.github.dimipaun.besh.toolbox.logic;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.ExpressionEngine;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.StagedObjects;
import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import picocli.CommandLine;

/** Test doubles: a fake expression engine ("field == value" or "a > b", with $var), input, output and context. */
final class Fakes {
    private static final ObjectMapper JSON = new ObjectMapper();

    private Fakes() {
    }

    static final class Out implements Output {
        final List<Record> records = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        int acceptMax = Integer.MAX_VALUE;

        @Override public boolean emit(Record r) {
            records.add(r);
            return records.size() < acceptMax;
        }

        @Override public boolean print(String line) {
            return emit(Record.text(line));
        }

        @Override public void err(String m) {
            errors.add(m);
        }

        List<String> lines() {
            return records.stream().map(r -> r.isText() ? r.line() : r.fields().toString()).toList();
        }
    }

    static Input input(Record... records) {
        Iterator<Record> it = List.of(records).iterator();
        return new Input() {
            @Override public Record read() {
                return it.hasNext() ? it.next() : null;
            }

            @Override public String readLine() {
                Record r = read();
                if (r == null) {
                    return null;
                }
                try {
                    return r.isText() ? r.line() : JSON.writeValueAsString(r.fields());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
    }

    /** An endless-looking stream of {@code total} records that counts how many were read. */
    static final class Counting implements Input {
        final java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        private final int total;
        private final java.util.function.IntFunction<Record> make;

        Counting(int total, java.util.function.IntFunction<Record> make) {
            this.total = total;
            this.make = make;
        }

        @Override public Record read() {
            int n = reads.getAndIncrement();
            return n < total ? make.apply(n) : null;
        }

        @Override public String readLine() {
            Record r = read();
            return r == null ? null : r.line();
        }
    }

    static final ExpressionEngine ENGINE = (expr, vars) -> {
        String[] p = expr.trim().split("\\s+");
        if (p.length != 3) {
            throw new IllegalArgumentException("bad expression at column 1: " + expr);
        }
        Predicate<Record> pred = r -> {
            Object l = p[0].startsWith("$") ? vars.get(p[0].substring(1)) : r.fields().get(p[0]);
            Object rhs = p[2].startsWith("$") ? vars.get(p[2].substring(1)) : p[2];
            return switch (p[1]) {
                case "==" -> String.valueOf(l).equals(String.valueOf(rhs));
                case ">" -> Double.parseDouble(String.valueOf(l)) > Double.parseDouble(String.valueOf(rhs));
                default -> throw new IllegalArgumentException("bad operator " + p[1]);
            };
        };
        return pred;
    };

    static Limits limitsOf(int regexInput) {
        return (Limits) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {Limits.class},
                (proxy, m, a) -> m.getName().equals("maxRegexInputLength") ? (Object) regexInput : null);
    }

    static Context ctx(Map<String, Object> vars, Instant deadline, int regexInput, List<Object> rawArgs,
            BiFunction<Map<String, Object>, Output, Integer> block) {
        return ctx(vars, deadline, regexInput, rawArgs, block, () -> false);
    }

    static Context ctx(Map<String, Object> vars, Instant deadline, int regexInput, List<Object> rawArgs,
            BiFunction<Map<String, Object>, Output, Integer> block, BooleanSupplier cancelled) {
        return new Context() {
            @Override public String user() { return "u"; }
            @Override public Map<String, Object> variables() { return vars; }
            @Override public boolean isCancelled() { return cancelled.getAsBoolean(); }
            @Override public ExpressionEngine expressions() { return ENGINE; }
            @Override public StagedObjects staged() { return null; }
            @Override public List<Object> rawArgs() { return rawArgs; }
            @Override public Limits limits() { return limitsOf(regexInput); }
            @Override public Instant deadline() { return deadline; }
            @Override public int runBlock(Block b, Map<String, Object> bindings, Output o) {
                return block.apply(bindings, o);
            }
        };
    }

    static Context ctx(Map<String, Object> vars) {
        return ctx(vars, Instant.now().plusSeconds(60), 10_000, List.of(), (b, o) -> 0);
    }

    static <T> T parse(T cmd, String... args) {
        new CommandLine(cmd).parseArgs(args);
        return cmd;
    }
}
