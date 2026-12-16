package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.record.RecordJson;
import io.github.dimipaun.besh.spi.Limits;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Evaluates statements in one variable scope. {@code checked} is true where errexit must not fire (conditions
 * and the left of {@code &&}/{@code ||}). Every node is entered through {@link #exec}, which bounds the depth,
 * checks cancellation and turns a {@link ScriptError} into a positioned message.
 */
final class Run {
    static final int EXIT_NOT_AVAILABLE = 127;

    final Session s;
    final Map<String, Object> vars;
    final Output out;
    final Expander ex = new Expander(this);
    int depth;
    int last;
    boolean stop;
    boolean fatal;

    Run(Session s, Map<String, Object> vars, Output out, int depth, int last) {
        this.s = s;
        this.vars = vars;
        this.out = out;
        this.depth = depth;
        this.last = last;
    }

    void down(Position p) {
        if (++depth > s.cfg.limits.maxLiteralNestingDepth()) {
            depth--;
            throw new ScriptError(p, "script is nested too deeply", true);
        }
    }

    void up() {
        depth--;
    }

    int exec(Node n, boolean checked) {
        try {
            if (s.cancelled()) {
                stop = fatal = true;
                out.err(n.position() + ": cancelled");
                return last = s.timedOut() ? 124 : 130;
            }
            down(n.position());
            try {
                return last = eval(n, checked);
            } finally {
                up();
            }
        } catch (ScriptError e) {
            out.err(e.pos + ": " + e.getMessage());
            if (e.fatal) {
                stop = fatal = true;
            }
            return last = 1;
        }
    }

    private int eval(Node n, boolean checked) {
        Limits lim = s.cfg.limits;
        switch (n) {
            case Script sc -> {
                int st = 0;
                for (Node c : sc.statements()) {
                    if (stop) {
                        break;
                    }
                    st = exec(c, checked);
                }
                return st;
            }
            case ListNode l -> {
                if (l.op() == ListOp.SEQUENCE) {
                    int st = exec(l.left(), checked);
                    return stop ? st : exec(l.right(), checked);
                }
                int st = exec(l.left(), true);
                boolean runRight = l.op() == ListOp.AND ? st == 0 : st != 0;
                return stop || !runRight ? st : exec(l.right(), checked);
            }
            case Pipeline p -> {
                return pipeline(p.elements(), checked);
            }
            case Command c -> {
                return pipeline(List.of(c), checked);
            }
            case Assignment a -> {
                Object v = ex.single(a.value(), "an assigned value");
                if (size(v, a.position()) > lim.maxVariableBytes()) {
                    throw new ScriptError(a.position(), "variable exceeds the size limit", true);
                }
                vars.put(a.name(), v);
                return 0;
            }
            case If i -> {
                int c = exec(i.condition(), true);
                if (stop) {
                    return c;
                }
                return c == 0 ? exec(i.then(), checked) : i.orElse() != null ? exec(i.orElse(), checked) : 0;
            }
            case While w -> {
                int st = 0;
                for (long it = 0; !stop; ) {
                    int c = exec(w.condition(), true);
                    if (stop || c != 0) {
                        break;
                    }
                    if (++it > lim.maxLoopIterations()) {
                        throw new ScriptError(w.position(), "loop exceeds the iteration limit", true);
                    }
                    st = exec(w.body(), checked);
                }
                return st;
            }
            case For f -> {
                List<Object> items = new ArrayList<>();
                for (Word w : f.items()) {
                    List<Object> vs = ex.word(w);
                    boolean spread = w.parts().size() == 1 && w.parts().get(0) instanceof Spread;
                    if (!spread && vs.size() == 1 && vs.get(0) instanceof List<?> l) {
                        items.addAll(l);
                    } else {
                        items.addAll(vs);
                    }
                    if (items.size() > lim.maxLoopIterations()) {
                        throw new ScriptError(f.position(), "loop exceeds the iteration limit", true);
                    }
                }
                int st = 0;
                for (Object item : items) {
                    if (stop) {
                        break;
                    }
                    vars.put(f.variable(), item);
                    st = exec(f.body(), checked);
                }
                return st;
            }
            default -> throw new ScriptError(n.position(), "unsupported syntax", true);
        }
    }

    private long size(Object v, Position pos) {
        return ex.text(v, pos).getBytes(StandardCharsets.UTF_8).length;
    }

    /** Resolves, authorizes and binds each stage in order, then executes; a denied or unknown command runs nothing. */
    private int pipeline(List<Node> els, boolean checked) {
        if (els.size() > s.cfg.limits.maxPipelineDepth()) {
            throw new ScriptError(els.get(0).position(), "pipeline has too many stages", true);
        }
        List<Executor.Stage> stages = new ArrayList<>();
        Output finalOut = out;
        FileOutput file = null;
        try {
            for (int i = 0; i < els.size(); i++) {
                Node el = els.get(i);
                boolean first = i == 0, lastStage = i == els.size() - 1;
                if (!(el instanceof Command c)) {
                    Object v = ex.single(new Word(List.of((WordPart) el), el.position()), "a pipeline source");
                    stages.add(stage(source(v, el.position()), List.of()));
                    continue;
                }
                List<Object> args = ex.words(c.args());
                // authorize first, whether or not the command exists, so unknown and denied look the same (F50)
                Optional<CommandInfo> info = Optional.empty();
                boolean ok = s.cfg.authorizer.mayRun(s.req.user(), c.name(), args)
                        && (info = s.cfg.registry.find(c.name())).isPresent();
                if (!ok) {
                    out.err(c.position() + ": not available: " + c.name());
                    return finish(EXIT_NOT_AVAILABLE, checked);
                }
                for (Redirect r : c.redirects()) {
                    if (r.kind() == RedirectKind.IN) {
                        if (!first) {
                            throw new ScriptError(r.position(), "input redirect is only allowed on the first command", false);
                        }
                        stages.add(stage(inputSource(r, info.get().accepts() == InputKind.RECORDS), List.of()));
                    } else {
                        if (!lastStage) {
                            throw new ScriptError(r.position(), "output redirect is only allowed on the last command", false);
                        }
                        file = new FileOutput(out, target(r));
                        finalOut = file;
                    }
                }
                ShellCommand bound;
                try {
                    bound = s.cfg.registry.instantiate(c.name(), args);
                } catch (RuntimeException e) { // fixed text: a binder's message may echo argument values
                    throw new ScriptError(c.position(), c.name() + ": invalid arguments", false);
                }
                stages.add(stage(new AuditedCommand(bound, s.cfg.auditor, s.req.user(), c.name(), args, c.position()), args));
            }
            int st = s.cfg.executor.execute(stages, finalOut, s.flag("pipefail"));
            if (file != null && (file.failed)) {
                out.err(els.get(els.size() - 1).position() + ": cannot write the redirect target");
                st = 1;
            }
            return finish(st, checked);
        } finally {
            if (file != null) {
                file.close();
            }
        }
    }

    private int finish(int status, boolean checked) {
        if (status != 0 && !checked && s.flag("errexit")) {
            stop = true;
        }
        return status;
    }

    private Executor.Stage stage(ShellCommand c, List<Object> args) {
        return new Executor.Stage(c, new StageContext(s, vars, args));
    }

    private ShellCommand source(Object v, Position pos) {
        List<?> items = v instanceof List<?> l ? l : List.of(v);
        for (Object o : items) {
            if (!(o instanceof Record)) {
                throw new ScriptError(pos, "a pipeline source must be records", false);
            }
        }
        return (in, o, ctx) -> {
            for (Object r : items) {
                if (!o.emit((Record) r)) {
                    break;
                }
            }
            return 0;
        };
    }

    /** The target of a redirect: a staged object (user-scoped, never a server file), or null to discard. */
    private OutputStream target(Redirect r) {
        if (r.local()) {
            return s.outputTarget(localPath(r), r.position());
        }
        return s.create(ex.text(ex.single(r.target(), "a redirect target"), r.position()), r.position());
    }

    private String localPath(Redirect r) {
        if (r.target().parts().size() == 1 && r.target().parts().get(0) instanceof PathRef p) {
            return p.path();
        }
        throw new ScriptError(r.position(), "a local redirect needs a literal @path", false);
    }

    private ShellCommand inputSource(Redirect r, boolean records) {
        String name = r.local() ? s.stageInput(localPath(r), r.position())
                : ex.text(ex.single(r.target(), "a redirect source"), r.position());
        try {
            Staged.check(name);
        } catch (IllegalArgumentException e) {
            throw new ScriptError(r.position(), "invalid staged object name", false);
        }
        Position pos = r.position();
        return (in, o, ctx) -> {
            try (BufferedReader rd = new BufferedReader(new InputStreamReader(s.staged.open(name), StandardCharsets.UTF_8))) {
                for (String line; !ctx.isCancelled() && (line = rd.readLine()) != null; ) {
                    if (records ? !line.isBlank() && !o.emit(RecordJson.fromJson(line)) : !o.print(line)) {
                        break;
                    }
                }
                return 0;
            } catch (IOException | IllegalArgumentException e) {
                o.err(pos + ": cannot read the input");
                return 1;
            }
        };
    }
}
