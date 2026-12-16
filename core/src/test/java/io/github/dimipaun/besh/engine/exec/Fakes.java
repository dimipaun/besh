package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.Meter;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Executor.Stage;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.security.DefaultLimits;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** Test-local fakes: a context, stages and an output that records records and errors in arrival order. */
final class Fakes {
    private Fakes() {
    }

    /** Events in arrival order: "R:" + line or json, "E:" + message. */
    static class Sink implements Output {
        final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public boolean emit(Record r) {
            events.add("R:" + (r.isText() ? r.line() : r.fields()));
            return true;
        }

        @Override
        public boolean print(String line) {
            events.add("R:" + line);
            return true;
        }

        @Override
        public void err(String message) {
            events.add("E:" + message);
        }

        List<String> errors() {
            return events.stream().filter(e -> e.startsWith("E:")).map(e -> e.substring(2)).toList();
        }
    }

    static Context ctx(Duration limit, AtomicBoolean cancelled) {
        return ctx(DefaultLimits.builder().maxExecutionTime(limit).build(), cancelled);
    }

    static Context ctx(io.github.dimipaun.besh.spi.Limits limits, AtomicBoolean cancelled) {
        return ctx(limits, cancelled, Meter.unlimited());
    }

    /** A stage context whose Context.charge/release go to {@code meter}. */
    static Context ctx(io.github.dimipaun.besh.spi.Limits limits, AtomicBoolean cancelled, Meter meter) {
        return (Context) Proxy.newProxyInstance(Context.class.getClassLoader(), new Class<?>[] {Context.class},
                (p, m, a) -> switch (m.getName()) {
                    case "isCancelled" -> cancelled.get();
                    case "limits" -> limits;
                    case "deadline" -> Instant.now().plus(Duration.ofHours(1));
                    case "rawArgs" -> List.of();
                    case "variables" -> Map.of();
                    case "user" -> "tester";
                    case "charge" -> meter.charge((Long) a[0]);
                    case "release" -> { meter.release((Long) a[0]); yield null; }
                    case "refused" -> { meter.refused(); yield null; }
                    default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    static Stage stage(ShellCommand c) {
        return new Stage(c, ctx(Duration.ofSeconds(30), new AtomicBoolean()));
    }

    static Stage stage(ShellCommand c, AtomicBoolean cancelled) {
        return new Stage(c, ctx(Duration.ofSeconds(30), cancelled));
    }

    static Stage stage(ShellCommand c, AtomicBoolean cancelled, Duration limit) {
        return new Stage(c, ctx(limit, cancelled));
    }

    /** A custom Limits (not DefaultLimits) whose max execution time is too big for Instant arithmetic. */
    static Stage hugeLimitStage(ShellCommand c) {
        var base = DefaultLimits.builder().build();
        var limits = (io.github.dimipaun.besh.spi.Limits) Proxy.newProxyInstance(Fakes.class.getClassLoader(),
                new Class<?>[] {io.github.dimipaun.besh.spi.Limits.class}, (p, m, a) ->
                        m.getName().equals("maxExecutionTime") ? Duration.ofSeconds(Long.MAX_VALUE) : m.invoke(base, a));
        return new Stage(c, ctx(limits, new AtomicBoolean()));
    }

    static Stage stage(ShellCommand c, Duration limit) {
        return new Stage(c, ctx(limit, new AtomicBoolean()));
    }

    /** Emits the given text lines, then returns the status. */
    static ShellCommand source(int status, String... lines) {
        return (in, out, c) -> {
            for (String l : lines) {
                if (!out.print(l)) {
                    break;
                }
            }
            return status;
        };
    }

    /** Emits numbered lines until emit says stop or the run is cancelled; counts what it sent. */
    static ShellCommand endless(java.util.concurrent.atomic.AtomicInteger sent, int status) {
        return (in, out, c) -> {
            while (!c.isCancelled() && out.print("n" + sent.incrementAndGet())) {
                // keep going
            }
            return status;
        };
    }

    /** Blocks until interrupted (cancellation), then returns 124 like the toolbox does. */
    static ShellCommand sleeper() {
        return (in, out, c) -> {
            try {
                Thread.sleep(60_000);
                return 0;
            } catch (InterruptedException e) {
                return 124;
            }
        };
    }

    /** Passes lines through. */
    static ShellCommand cat(int status) {
        return (in, out, c) -> {
            for (String l = in.readLine(); l != null; l = in.readLine()) {
                if (!out.print(l)) {
                    break;
                }
            }
            return status;
        };
    }

    /** Passes the first n lines and stops, like head. */
    static ShellCommand head(int n) {
        return (in, out, c) -> {
            for (int i = 0; i < n; i++) {
                String l = in.readLine();
                if (l == null || !out.print(l)) {
                    break;
                }
            }
            return 0;
        };
    }

    /** Builds a package-private-constructor exception (the real ones are only made by their own package). */
    static RuntimeException make(Class<? extends RuntimeException> type) {
        try {
            for (var k : type.getDeclaredConstructors()) {
                k.setAccessible(true);
                Object[] args = new Object[k.getParameterCount()];
                Class<?>[] types = k.getParameterTypes();
                for (int i = 0; i < args.length; i++) {
                    args[i] = types[i] == String.class ? "secret-detail"
                            : types[i].isEnum() ? types[i].getEnumConstants()[0] : null;
                }
                return (RuntimeException) k.newInstance(args);
            }
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException(type.getName());
    }
}
