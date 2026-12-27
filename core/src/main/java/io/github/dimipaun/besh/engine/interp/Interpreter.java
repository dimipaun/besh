package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.engine.plan.Plan;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Evaluates a script AST: variables (any JSON value), expansion without word splitting, {@code $(...)}, the
 * list operators, {@code if}/{@code while}/{@code for}, {@code errexit}/{@code nounset}/{@code pipefail}, and
 * redirects and {@code @path} through the {@link FileStager} only (D22).
 *
 * <p>Security: every command is checked with {@link Authorizer#mayRun(String, String, java.util.List)} just
 * before it runs, wherever it sits (F10, F41), and audited (D10). Variable values are data and are never parsed
 * (F40); the interpreter has no parser. An unknown command and a denied one fail identically (F50).
 */
public final class Interpreter {
    final CommandRegistry registry;
    final Executor executor;
    final FileStager stager;
    final Authorizer authorizer;
    final Auditor auditor;
    final Limits limits;
    /** Test hook: the most bytes any one capture held live. */
    /** Test hook: the longest string a concatenation held while being built. */
    final java.util.concurrent.atomic.AtomicLong peakConcat = new java.util.concurrent.atomic.AtomicLong();
    final java.util.concurrent.atomic.AtomicLong peakCapture = new java.util.concurrent.atomic.AtomicLong();
    /** Test hook: receives each request's {@link Budget} when its session starts. */
    volatile java.util.function.Consumer<Budget> budgetHook;
    /** Test hook: receives each request's {@link Session} when it starts. */
    volatile java.util.function.Consumer<Session> sessionHook;

    /**
     * Creates an interpreter.
     *
     * @param registry where commands are found and bound
     * @param executor runs each pipeline
     * @param stager holds staged objects and uploads
     * @param authorizer the run-time check
     * @param auditor receives one entry per executed command
     * @param limits the bounds
     */
    public Interpreter(CommandRegistry registry, Executor executor, FileStager stager, Authorizer authorizer,
            Auditor auditor, Limits limits) {
        this.registry = registry;
        this.executor = executor;
        this.stager = stager;
        this.authorizer = authorizer;
        this.auditor = auditor;
        this.limits = limits;
    }

    /**
     * One run's inputs.
     *
     * @param user the authenticated user
     * @param variables the initial variables, JSON values; data, never authority (F11)
     * @param files {@code File} headers: script path to upload handle, or {@code /dev/null}
     * @param flags {@code errexit}, {@code nounset}, {@code pipefail}
     * @param deadline when the run is cancelled (the executor enforces it per pipeline, the interpreter between statements)
     * @param cancelled true once the caller cancelled the run
     * @param asked the plan's {@link Plan.Ok#asked()}: a {@link ConfirmWhen} command at any other position is refused
     *     when it asks for confirmation
     * @param computed the plan's {@link Plan.Ok#computed()}: the argument words refused when they turn out to be options
     */
    public record Request(String user, Map<String, Object> variables, Map<String, String> files, Set<String> flags,
            Instant deadline, BooleanSupplier cancelled, Set<Position> asked, Set<Position> computed) {
        public Request {
            asked = Set.copyOf(asked);
            computed = Set.copyOf(computed);
        }

        /**
         * A run without a plan's two sets: every {@link ConfirmWhen} prompt is refused, and no argument is checked.
         *
         * @param user as above
         * @param variables as above
         * @param files as above
         * @param flags as above
         * @param deadline as above
         * @param cancelled as above
         */
        public Request(String user, Map<String, Object> variables, Map<String, String> files, Set<String> flags,
                Instant deadline, BooleanSupplier cancelled) {
            this(user, variables, files, flags, deadline, cancelled, Set.of(), Set.of());
        }
    }

    /**
     * What a run left behind.
     *
     * @param status the shell exit status
     * @param variables the final variables (F27). If the request's own variables are over {@code maxVariableBytes}
     *     the run fails with status 1 and this is the request's variables unchanged (they were valid input, and an
     *     empty map would make the client wipe them), or empty if they could not fit the {@code end} event
     *     ({@code maxOutputBytes}) at all
     * @param downloads script path of each {@code > @path} target to the staged object holding it, for the {@code file} event
     */
    public record Result(int status, Map<String, Object> variables, Map<String, String> downloads) {
    }

    /**
     * Runs a script. Errors go to {@code out.err} with a position; this never throws for a script error. An
     * internal accounting error (a budget release below zero) is clamped, never thrown, and ends the run with
     * status 1 and a fixed message.
     *
     * @param script the script
     * @param request the inputs
     * @param out where the output goes
     * @return the status, final variables and downloads
     */
    public Result run(Node.Script script, Request request, Output out) {
        Session s = new Session(this, request);
        Store store = new Store(s.budget);
        Result res;
        try {
            res = run(script, request, out, s, store);
        } finally {
            try {
                s.deleteCopies(); // the request's in-<uuid> copies go, whatever happened; out- files stay for the download
            } finally {
                store.close(); // the session's budget ends at zero, whatever happened
            }
        }
        if (s.budget.corrupted) { // a double release was clamped: report it here, never from a finally
            out.err(script.position() + ": internal accounting error");
            return new Result(1, res.variables(), res.downloads());
        }
        return res;
    }

    private Result run(Node.Script script, Request request, Output out, Session s, Store store) {
        long max = limits.maxVariableBytes();
        int depth = Math.max(limits.maxVarNestingDepth(), limits.maxLiteralNestingDepth());
        for (Map.Entry<String, Object> e : request.variables().entrySet()) { // the request's variables are the first charge
            long size = Expander.size(e.getValue(), max, depth);
            if (size > max || !store.fits(e.getKey(), size, max) || !store.put(e.getKey(), e.getValue(), size, 0)) {
                out.err(script.position() + ": variable exceeds the size limit");
                return new Result(1, requestVariables(request), Map.of());
            }
        }
        Run r = new Run(s, store, out, 0, 0);
        int status;
        try {
            status = r.exec(script, false);
        } catch (StackOverflowError | LinkageError e) {
            out.err(script.position() + ": script is nested too deeply");
            status = 1;
        } catch (OutOfMemoryError e) { // the last line of defence: a fixed fatal status, like the executor's
            r = null;
            store.vars.clear(); // release what the run held before reporting
            out.err(script.position() + ": out of resources");
            return new Result(1, Map.of(), Map.copyOf(s.downloads()));
        }
        return new Result(status, Collections.unmodifiableMap(r.vars), Map.copyOf(s.downloads()));
    }

    /**
     * The variables to hand back when the request's own are over the limit. They were valid input and the client
     * keeps them on a failed run, so they are returned unchanged (an {@code end} with {@code {}} would wipe them),
     * unless they cannot fit the {@code end} event at all ({@code maxOutputBytes}), then none.
     */
    private Map<String, Object> requestVariables(Request request) {
        long cap = limits.maxOutputBytes();
        long total = 0;
        int depth = Math.max(limits.maxVarNestingDepth(), limits.maxLiteralNestingDepth());
        for (Map.Entry<String, Object> e : request.variables().entrySet()) {
            total += Store.entry(e.getKey(), Expander.size(e.getValue(), cap, depth));
            if (total < 0 || total > cap) {
                return Map.of();
            }
        }
        return Collections.unmodifiableMap(new java.util.LinkedHashMap<>(request.variables()));
    }
}
