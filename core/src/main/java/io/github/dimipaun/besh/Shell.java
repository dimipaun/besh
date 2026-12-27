package io.github.dimipaun.besh;

import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellService;
import io.github.dimipaun.besh.complete.DefaultCompleter;
import io.github.dimipaun.besh.engine.interp.ArgumentPlans;
import io.github.dimipaun.besh.engine.interp.Interpreter;
import io.github.dimipaun.besh.engine.plan.Plan;
import io.github.dimipaun.besh.engine.plan.Planner;
import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Parser;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.parse.ScriptParser;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.ContextPropagator;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The embeddable shell: parses, plans and runs scripts against the registered commands, and owns request-level
 * audit. Build one with {@link #builder()}.
 *
 * <p>Each request's parse, plan and run happen on a dedicated engine thread with a 1 MB stack (the parser's tree
 * ceiling is sized for at least 512 KB). The caller blocks until it finishes; interrupting the caller cancels the
 * planning or the run, and so does a sink whose {@link ResultSink#cancelled} turns true. The shell never interrupts
 * the caller.
 * Audit: a request refused at {@code prepare} (denied, invalid, missing items) is audited there with status
 * {@value #DENIED_STATUS} (denied), {@value #INVALID_STATUS} (invalid) or {@value #MISSING_STATUS} (missing), and one
 * that is ready to be detached ({@link ShellService#DETACH}) with status 0; a
 * {@code run} writes exactly one request entry, with the shell's exit status. A command that cannot run is never audited
 * as a command. The host {@link Authorizer} is wrapped so that a throw means deny.
 */
public final class Shell implements ShellService {
    /** Audit status of a request refused as denied or unknown (shell convention: cannot execute). */
    public static final int DENIED_STATUS = 126;
    /** Audit status of a request that does not parse or plan. */
    public static final int INVALID_STATUS = 2;
    /** Audit status of a request with missing files, variables or confirmations. */
    public static final int MISSING_STATUS = 1;
    private static final long ENGINE_STACK_BYTES = 1L << 20;
    private static final Duration SINK_POLL = Duration.ofMillis(100);
    private static final String DEV_NULL = "/dev/null";

    private final Auditor auditor;
    private final Limits limits;
    private final FileStager stager;
    private final Parser parser;
    private final Planner planner;
    private final Interpreter interpreter;
    private final DefaultCompleter completer;
    private final ContextPropagator propagator;

    Shell(CommandRegistry registry, Authorizer hostAuthorizer, Auditor auditor, Limits limits, FileStager stager,
            Executor executor, ContextPropagator propagator) {
        Authorizer authorizer = new FailClosed(hostAuthorizer);
        this.auditor = auditor;
        this.limits = limits;
        this.stager = stager;
        this.propagator = propagator;
        this.parser = new ScriptParser(limits);
        this.planner = new Planner(registry, authorizer, limits);
        this.interpreter = new Interpreter(registry, executor, stager, authorizer, auditor, limits);
        this.completer = new DefaultCompleter(registry, authorizer, limits);
    }

    /**
     * Starts a builder.
     *
     * @return a new builder
     */
    public static ShellBuilder builder() {
        return new ShellBuilder();
    }

    /**
     * Returns the limits every part of this shell uses.
     *
     * @return the limits
     */
    public Limits limits() {
        return limits;
    }

    /**
     * Returns the stager, for a host that mounts a staging endpoint beside the script endpoint.
     *
     * @return the stager
     */
    public FileStager stager() {
        return stager;
    }

    @Override
    public Prepared prepare(String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags, boolean confirmed) {
        Instant start = Instant.now();
        int[] status = {-1}; // stays -1 for Ready, unless detached; an escaping throwable is audited as a failure
        Throwable failure = null;
        try {
            boolean detach = flags.contains(DETACH);
            AtomicBoolean cancelled = new AtomicBoolean();
            Planned p = onEngine(() -> plan(user, script, vars, files, flags, confirmed, detach, cancelled), cancelled,
                    () -> false);
            status[0] = p.prepared instanceof Prepared.Ready ? (detach ? 0 : -1) : refusalStatus(p.prepared);
            return p.prepared;
        } catch (Throwable t) {
            status[0] = MISSING_STATUS;
            failure = t;
            throw t;
        } finally {
            if (status[0] != -1) audit(user, script, start, status[0], failure);
        }
    }

    @Override
    public void run(String user, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            boolean confirmed, ResultSink rawSink) {
        Instant start = Instant.now();
        ResultSink sink = new OnceEnd(rawSink);
        AtomicBoolean cancelled = new AtomicBoolean();
        int[] status = {1};
        Throwable failure = null;
        try {
            onEngine(() -> {
                status[0] = execute(user, script, vars, files, flags, confirmed, sink, cancelled, status);
                return null;
            }, cancelled, sink::cancelled);
        } catch (Throwable t) {
            failure = t;
            throw t;
        } finally {
            audit(user, script, start, status[0], failure);
        }
    }

    @Override
    public Completion complete(String user, String line, int cursor, Map<String, Object> vars) {
        return completer.complete(user, line, cursor, vars);
    }

    /** {@code ok} and {@code ast} are null when the script does not parse or plan. */
    private record Planned(Prepared prepared, Node.Script ast, Plan.Ok ok) {
        Planned(Prepared refused) {
            this(refused, null, null);
        }
    }

    private Planned plan(String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags, boolean confirmed, boolean detach, AtomicBoolean cancelled) {
        Interpreter.Request request = request(user, vars, files, flags, cancelled, new Plan.Ok(List.of()));
        Node.Script ast;
        try {
            ast = parser.parse(script);
        } catch (ParseException e) {
            String suffix = " at " + e.position();
            String m = e.getMessage();
            return new Planned(new Prepared.Invalid(m.endsWith(suffix) ? m.substring(0, m.length() - suffix.length()) : m,
                    e.position().line(), e.position().column()));
        }
        Needs needs = Needs.of(ast);
        Plan plan = planner.plan(user, ast, ArgumentPlans.of(interpreter, request, needs.bound, needs.inBlocks));
        if (plan instanceof Plan.Denied d) {
            return new Planned(new Prepared.Denied(d.commands()));
        }
        if (plan instanceof Plan.Invalid i) {
            return new Planned(new Prepared.Invalid(i.message(), i.position().line(), i.position().column()));
        }
        Plan.Ok ok = (Plan.Ok) plan;
        if (detach && needs.firstPath != null) {
            return new Planned(new Prepared.Invalid("a detached script cannot use @path", needs.firstPath.line(),
                    needs.firstPath.column()));
        }
        List<Item> missing = new ArrayList<>();
        for (String path : needs.paths) {
            if (!files.containsKey(path)) missing.add(new Item(Item.Kind.UPLOAD, path, null));
        }
        if (flags.contains("nounset")) {
            for (String name : needs.reads) {
                if (!vars.containsKey(name)) missing.add(new Item(Item.Kind.VARIABLE, name, null));
            }
        }
        if (missing.isEmpty() && !confirmed) {
            missing.addAll(ok.confirmations()); // confirmations only once nothing else is missing (F38)
        }
        return new Planned(missing.isEmpty() ? new Prepared.Ready() : new Prepared.Missing(missing), ast, ok);
    }

    /** One planning or one run of a request; the time limit of each counts from its own start. */
    private Interpreter.Request request(String user, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            AtomicBoolean cancelled, Plan.Ok plan) {
        return new Interpreter.Request(user, vars, files, flags, Instant.now().plus(limits.maxExecutionTime()),
                cancelled::get, plan.asked(), plan.computed());
    }

    private int execute(String user, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            boolean confirmed, ResultSink sink, AtomicBoolean cancelled, int[] refusal) {
        Map<String, Object> echo = validVars(vars);
        try {
            Planned p = plan(user, script, vars, files, flags, confirmed, false, cancelled);
            if (!(p.prepared instanceof Prepared.Ready)) {
                refusal[0] = refusalStatus(p.prepared); // audited as refused even if the sink throws
                sink.error(refusal(p.prepared));
                sink.end(refusalStatus(p.prepared), echo);
                return refusalStatus(p.prepared);
            }
            Interpreter.Result r = interpreter.run(p.ast, request(user, vars, files, flags, cancelled, p.ok),
                    new SinkOutput(sink));
            for (Map.Entry<String, String> d : r.downloads().entrySet()) {
                sink.file(d.getKey(), stager.mintDownload(user, d.getValue()).url());
            }
            sink.end(r.status(), validVars(r.variables()));
            return r.status();
        } catch (RuntimeException | StackOverflowError e) { // never echo the message: it may carry a hidden command
            sink.error("internal error");
            sink.end(refusal[0], echo); // 1 on the Ready path; the refusal status when a refusal's sink threw
            return refusal[0];
        }
    }

    private static String refusal(Prepared p) {
        return switch (p) {
            case Prepared.Denied d -> "not available: " + String.join(", ", d.commands());
            case Prepared.Invalid i -> i.line() + ":" + i.column() + ": " + i.message();
            case Prepared.Missing m -> "missing " + m.items().stream().map(Item::name).toList();
            case Prepared.Ready r -> "";
        };
    }

    private static int refusalStatus(Prepared p) {
        return p instanceof Prepared.Denied ? DENIED_STATUS : p instanceof Prepared.Invalid ? INVALID_STATUS : MISSING_STATUS;
    }

    /** An auditor failure surfaces unless another throwable is already escaping; then it rides along suppressed. */
    private void audit(String user, String script, Instant start, int status, Throwable failure) {
        try {
            auditor.request(new Auditor.RequestEntry(start, user, script, status, Duration.between(start, Instant.now())));
        } catch (Throwable a) {
            if (failure == null) throw a;
            // not self (addSuppressed would throw) and not twice (a rethrown singleton would grow without bound)
            if (a != failure && Arrays.stream(failure.getSuppressed()).noneMatch(x -> x == a)) failure.addSuppressed(a);
        }
    }

    /** Variables pass through unchanged, except values that are not plain JSON (a block): the wire layer cannot carry them. */
    private Map<String, Object> validVars(Map<String, Object> vars) {
        int depth = Math.max(limits.maxVarNestingDepth(), limits.maxLiteralNestingDepth()) + 2;
        Map<String, Object> out = new LinkedHashMap<>();
        vars.forEach((k, v) -> {
            if (json(v, depth)) out.put(k, v);
        });
        return out;
    }

    private static boolean json(Object v, int depth) {
        if (depth < 0) return false;
        return switch (v) {
            case null -> true;
            case String s -> true;
            case Boolean b -> true;
            case Double d -> Double.isFinite(d);
            case Float f -> Float.isFinite(f);
            case Number n -> true;
            case Record r -> r.fields().values().stream().allMatch(x -> json(x, depth - 1));
            case Map<?, ?> m -> m.entrySet().stream().allMatch(e -> e.getKey() instanceof String && json(e.getValue(), depth - 1));
            case Collection<?> c -> c.stream().allMatch(x -> json(x, depth - 1));
            default -> false;
        };
    }

    /**
     * Runs a job on a fresh big-stack thread; an interrupt of the caller cancels the job and is restored afterwards.
     * The job is also cancelled, once, when {@code gone} says so; the caller is then not interrupted.
     */
    private <T> T onEngine(Supplier<T> job, AtomicBoolean cancelled, BooleanSupplier gone) {
        Object[] box = new Object[2];
        Thread t = new Thread(null, propagator.wrap(() -> {
            try {
                box[0] = job.get();
            } catch (Throwable e) {
                box[1] = e;
            }
        }), "besh-engine", ENGINE_STACK_BYTES);
        t.setDaemon(true);
        t.start();
        boolean interrupted = false;
        boolean told = false;
        while (true) {
            try {
                if (t.join(SINK_POLL)) break;
                if (!told && isGone(gone)) {
                    told = true;
                    cancelled.set(true);
                    t.interrupt();
                }
            } catch (InterruptedException e) {
                interrupted = true;
                cancelled.set(true);
                t.interrupt();
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (box[1] != null) Shell.<RuntimeException>sneakyThrow((Throwable) box[1]); // a checked one too: never swallow
        @SuppressWarnings("unchecked")
        T result = (T) box[0];
        return result;
    }

    private static boolean isGone(BooleanSupplier gone) {
        try {
            return gone.getAsBoolean();
        } catch (Throwable e) { // a broken sink: stop the run, and keep waiting for the engine thread
            return true;
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable t) throws E {
        throw (E) t;
    }

    /** Passes everything through until {@code end}, which it calls at most once, even when the first call throws. */
    private static final class OnceEnd implements ResultSink {
        private final ResultSink sink;
        private volatile boolean ended;

        OnceEnd(ResultSink sink) {
            this.sink = sink;
        }

        @Override public boolean record(Record r) { return !ended && sink.record(r); }
        @Override public void error(String message) { if (!ended) sink.error(message); } // nothing after end, even a failed one
        @Override public void file(String name, String url) { if (!ended) sink.file(name, url); }
        @Override public boolean cancelled() { return sink.cancelled(); }

        @Override
        public void end(int status, Map<String, Object> vars) {
            if (ended) return;
            ended = true;
            sink.end(status, vars);
        }
    }

    private record SinkOutput(ResultSink sink) implements Output {
        @Override public boolean emit(Record r) { return sink.record(r); }
        @Override public boolean print(String line) { return sink.record(Record.text(line)); }
        @Override public void err(String message) { sink.error(message); }
    }

    /** A host authorizer that throws (on an unknown name, say) denies; the planner must see a boolean, not a 500. */
    private record FailClosed(Authorizer host) implements Authorizer {
        private static boolean deny(Throwable e) { // class only: the message may carry a hidden command
            try {
                System.getLogger("besh.authorizer").log(System.Logger.Level.WARNING,
                        "authorizer threw " + e.getClass().getName() + "; denying");
            } catch (RuntimeException ignored) { // a broken logging setup must not turn a denial into a failure
            }
            return false;
        }

        @Override
        public boolean mayRun(String user, String command) {
            try {
                return host.mayRun(user, command);
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) { // an Error from a host check (AssertionError...) denies too
                return deny(e);
            }
        }

        @Override
        public boolean mayRun(String user, String command, List<Object> args) {
            try {
                return host.mayRun(user, command, args);
            } catch (VirtualMachineError e) {
                throw e;
            } catch (Throwable e) { // an Error from a host check (AssertionError...) denies too
                return deny(e);
            }
        }
    }
}
