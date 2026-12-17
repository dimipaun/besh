package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.ExpressionEngine;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.StagedObjects;
import io.github.dimipaun.besh.expr.SimpleExpressionEngine;
import io.github.dimipaun.besh.spi.Limits;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** One stage's context; its expression engine is bound to this stage's limits, deadline and cancellation. */
final class StageContext implements Context {
    private final Session s;
    private final Map<String, Object> vars;
    private final List<Object> args;
    private final int depth;
    private final AtomicLong refusals; // the final refusals of the run that owns this stage (not of its siblings)
    private long held; // this stage's net charge; guarded by this
    private boolean closed;

    StageContext(Session s, Map<String, Object> vars, List<Object> args, int depth, AtomicLong refusals) {
        this.s = s;
        this.refusals = refusals;
        this.depth = depth;
        this.vars = vars; // the store's shared immutable snapshot
        this.args = Collections.unmodifiableList(args);
    }

    @Override public String user() { return s.req.user(); }
    @Override public Map<String, Object> variables() { return vars; }
    @Override public boolean isCancelled() { return s.cancelled(); }
    @Override public StagedObjects staged() { return s.staged; }
    @Override public List<Object> rawArgs() { return args; }
    @Override public Limits limits() { return s.cfg.limits; }
    @Override public Instant deadline() { return s.req.deadline(); }

    /** Charges the session budget on behalf of this stage; refused once {@link #close()} settled the run. */
    @Override
    public synchronized boolean charge(long bytes) {
        if (bytes < 0 || closed || !s.budget.tryCharge(bytes)) {
            return false; // not counted here: a waiting pipe retries; the caller says when the refusal is final
        }
        held += bytes;
        return true;
    }

    @Override
    public synchronized void refused() {
        if (!closed) { // an abandoned stage's late refusal must not fail a run that already settled
            refusals.incrementAndGet();
        }
    }

    /** Gives back at most what this stage still holds, so a stray or late release cannot corrupt the budget. */
    @Override
    public synchronized void release(long bytes) {
        long n = Math.min(bytes, held);
        if (!closed && n > 0) {
            held -= n;
            s.budget.release(n);
        }
    }

    /** What this stage's context holds right now: for a source stage, the records its pipe still has queued. */
    synchronized long held() {
        return held;
    }

    /** The run is over: gives back whatever a stage leaked and refuses (or ignores) anything an abandoned stage does later. */
    synchronized void close() {
        closed = true;
        s.budget.release(held);
        held = 0;
    }

    @Override
    public ExpressionEngine expressions() {
        return new SimpleExpressionEngine(s.cfg.limits, s.req.deadline(), this::isCancelled);
    }

    @Override
    public int runBlock(Block block, Map<String, Object> bindings, Output output) {
        if (!(block instanceof BlockHandle h) || h.session() != s) {
            throw new IllegalArgumentException("not a block of this run");
        }
        if (s.dead) { // an earlier block died of a fatal error: the run is ending, say nothing more
            return 1;
        }
        try {
            s.step(h.node().position()); // each element counts against the run-wide budget
        } catch (ScriptError e) {
            s.dead = true; // out of the loop budget is fatal: the remaining elements must not run
            output.err(e.pos + ": " + e.getMessage());
            return 1;
        }
        long max = s.cfg.limits.maxVariableBytes();
        long cost = h.store().copyCost(); // the block run's copy of the variable map, from the shared budget
        if (!s.budget.tryCharge(cost)) {
            s.dead = true;
            output.err(h.node().position() + ": variable exceeds the size limit");
            return 1;
        }
        Store v = null;
        try {
            v = h.store().copy();
            for (Map.Entry<String, Object> b : bindings.entrySet()) { // host bindings are variables too
                long size = Expander.size(b.getValue(), max, Math.max(s.cfg.limits.maxVarNestingDepth(), s.cfg.limits.maxLiteralNestingDepth()));
                if (size > max || !v.fits(b.getKey(), size, max)) {
                    output.err(h.node().position() + ": variable exceeds the size limit");
                    return 1;
                }
                if (!v.put(b.getKey(), b.getValue(), size, 0)) {
                    s.dead = true;
                    output.err(h.node().position() + ": variable exceeds the size limit");
                    return 1;
                }
            }
            // the depth carries through: a block a host command runs from inside a stage nests below that stage
            Run r = new Run(s, v, output, Math.max(h.depth(), depth), 0);
            try {
                int st = r.execBlock(h.node());
                if (r.fatal) {
                    s.dead = true;
                }
                return st;
            } finally {
                refusals.addAndGet(r.refusals.get()); // the block's cuts belong to the run that owns this stage
            }
        } catch (StackOverflowError | LinkageError e) {
            output.err(h.node().position() + ": block is nested too deeply");
            return 1;
        } finally {
            if (v != null) v.close();
            s.budget.release(cost);
        }
    }
}
