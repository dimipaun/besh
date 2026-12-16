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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One stage's context; its expression engine is bound to this stage's limits, deadline and cancellation. */
final class StageContext implements Context {
    private final Session s;
    private final Map<String, Object> vars;
    private final List<Object> args;

    StageContext(Session s, Map<String, Object> vars, List<Object> args) {
        this.s = s;
        this.vars = Collections.unmodifiableMap(new LinkedHashMap<>(vars));
        this.args = Collections.unmodifiableList(args);
    }

    @Override public String user() { return s.req.user(); }
    @Override public Map<String, Object> variables() { return vars; }
    @Override public boolean isCancelled() { return s.cancelled(); }
    @Override public StagedObjects staged() { return s.staged; }
    @Override public List<Object> rawArgs() { return args; }
    @Override public Limits limits() { return s.cfg.limits; }
    @Override public Instant deadline() { return s.req.deadline(); }

    @Override
    public ExpressionEngine expressions() {
        return new SimpleExpressionEngine(s.cfg.limits, s.req.deadline(), this::isCancelled);
    }

    @Override
    public int runBlock(Block block, Map<String, Object> bindings, Output output) {
        if (!(block instanceof BlockHandle h) || h.session() != s) {
            throw new IllegalArgumentException("not a block of this run");
        }
        Map<String, Object> v = new LinkedHashMap<>(h.vars());
        v.putAll(bindings);
        try {
            return new Run(s, v, output, h.depth() + 1, 0).exec(h.node().body(), false);
        } catch (StackOverflowError e) {
            output.err(h.node().position() + ": block is nested too deeply");
            return 1;
        }
    }
}
