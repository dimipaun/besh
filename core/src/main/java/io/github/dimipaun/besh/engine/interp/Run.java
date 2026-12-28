package io.github.dimipaun.besh.engine.interp;

import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.ConfirmWhen;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.spi.Limits;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Evaluates statements in one variable scope. {@code checked} is true where errexit must not fire (conditions
 * and the left of {@code &&}/{@code ||}). Every node is entered through {@link #exec}, which bounds the depth,
 * checks cancellation and turns a {@link ScriptError} into a positioned message.
 */
final class Run {
    static final int EXIT_NOT_AVAILABLE = 127;
    /** A {@link ConfirmWhen} command would do something the user was not shown (F74). */
    static final int EXIT_NOT_CONFIRMED = 125;

    final Session s;
    final Store store;
    final Map<String, Object> vars;
    final Output out;
    final Expander ex = new Expander(this);
    int depth;
    int last;
    boolean stop;
    boolean fatal;
    /** Final budget refusals of the stages of THIS run's pipelines: a condition or capture compares it, so no sibling run can blame it. */
    final java.util.concurrent.atomic.AtomicLong refusals = new java.util.concurrent.atomic.AtomicLong();

    Run(Session s, Store store, Output out, int depth, int last) {
        this.s = s;
        this.store = store;
        this.vars = store.vars;
        this.out = out;
        this.depth = depth;
        this.last = last;
    }

    /**
     * Depth counts only what the parser counts as nesting (compound statements, blocks, literals, substitutions).
     * A list chain or an elif chain is as long as the parser allows, so the cap has slack on top of the parser's.
     */
    private int cap() {
        return 4 * s.cfg.limits.maxLiteralNestingDepth() + 64;
    }

    void down(Position p) {
        if (++depth > cap()) {
            depth--;
            throw new ScriptError(p, "script is nested too deeply", true);
        }
    }

    void up() {
        depth--;
    }

    int exec(Node n, boolean checked) {
        return exec(n, checked, false);
    }

    /** {@code elif}: an If in an else branch runs one level below nothing, as the parser counts a chain, not its depth. */
    private int exec(Node n, boolean checked, boolean elif) {
        long mark = ex.pending; // whatever this statement charged is released when it ends, however it ends
        try {
            if (s.dead) { // a block already died of a fatal error: stop without another message
                stop = fatal = true;
                return last = 1;
            }
            if (s.cancelled()) {
                stop = fatal = true;
                out.err(n.position() + ": cancelled");
                return last = 124; // as T8 and the toolbox: a cancel and a timeout both end with 124
            }
            boolean nests = !elif && (n instanceof If || n instanceof While || n instanceof For);
            if (nests) {
                down(n.position());
            }
            try {
                return last = eval(n, checked);
            } finally {
                if (nests) {
                    up();
                }
            }
        } catch (ScriptError e) {
            if (e.getMessage() != null) {
                out.err(e.pos + ": " + e.getMessage());
            }
            if (e.fatal) {
                stop = fatal = true;
            }
            return last = 1;
        } finally {
            ex.releaseTo(mark);
        }
    }

    /** Runs a block body one level below this run's depth; too deep is an error status, never an exception. */
    int execBlock(Node.Block b) {
        try {
            down(b.position());
        } catch (ScriptError e) {
            out.err(e.pos + ": " + e.getMessage());
            return 1;
        }
        return exec(b.body(), false);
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
                long before = ex.pending;
                ex.substStatus = 0;
                Object v = ex.single(a.value(), "an assigned value");
                assign(a.name(), v, a.position(), ex.pending - before); // the value's own charge moves into the store
                int st = ex.substStatus; // as in a shell, the status of the last substitution
                finish(st, checked);
                return st;
            }
            case If i -> {
                long refused = refusals.get();
                int c = exec(i.condition(), true);
                failIfRefused(c, refused, i.position());
                if (stop) {
                    return c;
                }
                if (c == 0) {
                    return exec(i.then(), checked);
                }
                Script e = i.orElse();
                if (e != null && e.statements().size() == 1 && e.statements().get(0) instanceof If elif) {
                    return exec(elif, checked, true);
                }
                return e != null ? exec(e, checked) : 0;
            }
            case While w -> {
                int st = 0;
                while (!stop) {
                    long refused = refusals.get();
                    int c = exec(w.condition(), true);
                    failIfRefused(c, refused, w.position());
                    if (stop || c != 0) {
                        if (stop) {
                            st = c; // a fatal condition ends the loop with its own status, as `if` does
                        }
                        break;
                    }
                    s.step(w.position());
                    st = exec(w.body(), checked);
                }
                return st;
            }
            case For f -> {
                List<Object> items = new ArrayList<>();
                for (Word w : f.items()) {
                    List<Object> vs = ex.word(w);
                    boolean spread = w.parts().size() == 1 && w.parts().get(0) instanceof Spread;
                    List<?> add = !spread && vs.size() == 1 && vs.get(0) instanceof List<?> l ? l : vs;
                    if (items.size() + (long) add.size() > lim.maxLoopIterations()) {
                        throw new ScriptError(f.position(), "loop exceeds the iteration limit", true);
                    }
                    ex.charge((long) Expander.ELEMENT * add.size(), w.position()); // the item list is held for the whole loop
                    items.addAll(add);
                }
                int st = 0;
                for (Object item : items) {
                    if (stop) {
                        break;
                    }
                    s.step(f.position());
                    assign(f.variable(), item, f.position(), 0);
                    st = exec(f.body(), checked);
                }
                return st;
            }
            case Time t -> {
                long start = System.nanoTime();
                int st = exec(t.body(), checked);
                out.err(String.format(Locale.ROOT, "real %.3fs", (System.nanoTime() - start) / 1e9));
                return st;
            }
            default -> throw new ScriptError(n.position(), "unsupported syntax", true);
        }
    }

    /** A condition the budget cut reads as neither true nor false: the run ends (its pipeline already said why). */
    private void failIfRefused(int status, long refusalsBefore, Position pos) {
        if (!fatal && refusals.get() > refusalsBefore) { // a fatal condition already said why
            throw Expander.tooBig(pos); // the fixed line, positioned: a refused condition is never a silent end
        }
    }

    /**
     * Expands, finds, rewrites, authorizes and binds each stage in order, then executes; a denied or unknown
     * command runs nothing. Planning already authorized every name, so no rewrite sees a command denied by name (F52).
     * A {@link ConfirmWhen} command is refused after the authorizer allowed it, so 125 tells nothing about a denied one.
     */
    private int pipeline(List<Node> els, boolean checked) {
        if (els.size() > s.cfg.limits.maxPipelineDepth()) {
            throw new ScriptError(els.get(0).position(), "pipeline has too many stages", true);
        }
        long refusedBefore = refusals.get();
        List<Executor.Stage> stages = new ArrayList<>();
        Output finalOut = out;
        FileOutput file = null;
        String downloadPath = null;
        try {
            for (int i = 0; i < els.size(); i++) {
                Node el = els.get(i);
                boolean first = i == 0, lastStage = i == els.size() - 1;
                if (!(el instanceof Command c)) {
                    Object v = ex.single(new Word(List.of((WordPart) el), el.position()), "a pipeline source");
                    stages.add(stage(source(v, el.position()), List.of(), el.position()));
                    continue;
                }
                List<List<Object>> byWord = ex.valuesByWord(c.args());
                List<Object> args = Expander.flat(byWord);
                CommandInfo info = null;
                try {
                    info = s.cfg.registry.find(c.name()).orElse(null);
                } catch (RuntimeException e) { // a throwing lookup is an unknown command, whatever it says
                }
                String name = info == null ? c.name() : info.name(); // canonical, so an alias is judged as its command
                if (info != null) {
                    try {
                        args = Objects.requireNonNull(s.cfg.registry.rewrite(name, args)); // null is a failed rewrite (F60)
                    } catch (RuntimeException e) {
                        throw invalidArguments(c, name, e);
                    }
                }
                // ask whether or not the command exists, so unknown and denied look the same (F50)
                boolean ok;
                try {
                    // its own copy, still mutable as in 0.1.0: an authorizer that edits it must not change what is bound
                    ok = s.cfg.authorizer.mayRun(s.req.user(), name, new ArrayList<>(args)) && info != null;
                } catch (RuntimeException e) { // a throwing check is a deny, whatever it says
                    ok = false;
                }
                if (!ok) {
                    out.err(c.position() + ": not available: " + c.name()); // as typed (F59)
                    return finish(EXIT_NOT_AVAILABLE, checked);
                }
                if (hidesOption(c.args(), byWord)) {
                    out.err(c.position() + ": " + name + ": an argument computed while running must not start with '-'");
                    return finish(EXIT_NOT_CONFIRMED, checked);
                }
                ShellCommand bound;
                try {
                    bound = s.cfg.registry.instantiate(name, args);
                } catch (RuntimeException e) {
                    throw invalidArguments(c, name, e);
                }
                // a class that asks, behind a wrapper that does not show it, counts as asking
                if (!s.req.asked().contains(c.position())
                        && (bound instanceof ConfirmWhen cw ? asks(cw) : s.cfg.registry.confirmsWhen(name))) {
                    out.err(c.position() + ": " + name + ": needs confirmation");
                    return finish(EXIT_NOT_CONFIRMED, checked);
                }
                // redirects open only after the command bound, so a bad command leaves its target untouched
                Redirect second = c.redirects().stream().filter(r -> r.kind() != RedirectKind.IN).skip(1).findFirst().orElse(null);
                if (second != null) { // before anything is opened
                    throw new ScriptError(second.position(), "only one output redirect is allowed", false);
                }
                Redirect secondIn = c.redirects().stream().filter(r -> r.kind() == RedirectKind.IN).skip(1).findFirst().orElse(null);
                if (secondIn != null) { // an earlier source would be dropped silently
                    throw new ScriptError(secondIn.position(), "only one input redirect is allowed", false);
                }
                for (Redirect r : c.redirects()) {
                    if (r.kind() == RedirectKind.IN) {
                        if (!first) {
                            throw new ScriptError(r.position(), "input redirect is only allowed on the first command", false);
                        }
                        boolean recs = info.accepts() == InputKind.RECORDS;
                        stages.add(source(sc -> inputSource(r, recs, sc), r.position()));
                    } else {
                        if (!lastStage) {
                            throw new ScriptError(r.position(), "output redirect is only allowed on the last command", false);
                        }
                        downloadPath = r.local() ? localPath(r) : null;
                        file = new FileOutput(out, target(r));
                        finalOut = file;
                    }
                }
                stages.add(stage(new AuditedCommand(bound, s.cfg.auditor, s.req.user(), name, args, c.position()), args, c.position()));
            }
            int st;
            boolean crashed = false;
            try {
                Output dest = finalOut;
                Output live = new Output() { // once a fatal error ended the run, a later stage prints nothing (e.g. count)
                    public boolean emit(Record r) { return !s.dead && dest.emit(r); }
                    public boolean print(String l) { return !s.dead && dest.print(l); }
                    public void err(String m) { dest.err(m); }
                };
                st = s.cfg.executor.execute(stages, live, s.flag("pipefail"));
            } catch (RuntimeException e) { // fixed text: the message may echo data
                out.err(els.get(0).position() + ": command failed");
                st = 1;
                crashed = true;
            } finally {
                for (Executor.Stage sg : stages) { // settle what the stages kept; an abandoned stage can no longer charge
                    if (sg.context() instanceof StageContext sc) {
                        sc.close();
                    }
                }
            }
            if (s.dead) { // a block died of a fatal error: the run ends with status 1
                stop = fatal = true;
                st = 1;
            }
            if (file != null) {
                file.close(); // the quota is enforced on close, so the outcome is only known now
                // the stager has no abort: a crashed pipeline's partial staged object stays but is no download
                if (file.failed || crashed) {
                    out.err(els.get(els.size() - 1).position() + ": cannot write the redirect target");
                    st = 1;
                    if (downloadPath != null) {
                        s.dropDownload(downloadPath);
                    }
                }
            }
            if (st == 0 && refusals.get() > refusedBefore) {
                st = 1; // a refused block cut its data: a later stage must not turn that into success
            }
            if (downloadPath != null && (s.dead || refusals.get() > refusedBefore)) {
                s.dropDownload(downloadPath); // a pipeline cut by a refusal or a fatal error leaves a partial file, no download
            }
            return finish(st, checked);
        } finally {
            if (file != null) {
                file.close();
            }
        }
    }

    /**
     * Whether a word the plan could not show the user would bind as an option (F65). Judged on the words as expanded,
     * before {@code rewrite}. The plan lists only words of {@link ConfirmWhen} commands.
     */
    private boolean hidesOption(List<Word> words, List<List<Object>> byWord) {
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            StringBuilder literal = new StringBuilder();
            boolean allLiteral = literalStart(w.parts(), literal);
            if (allLiteral && literal.toString().equals("--")) {
                return false; // the binder takes no option after it
            }
            if (!s.req.computed().contains(w.position()) || literal.indexOf("=") >= 0) {
                continue; // in --name=$x the option is literal text
            }
            for (Object v : byWord.get(i)) {
                if (v == null || v instanceof Boolean || v instanceof Block || v instanceof Map
                        || v instanceof Collection || v instanceof Record) {
                    continue; // their JSON text never starts with '-', and serializing it would charge the budget
                }
                // a host object that is no JSON value (Jackson's RawValue) may bind as any text
                if (!(v instanceof String || v instanceof Number) || ex.text(v, w.position()).startsWith("-")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Appends the literal text, quoted or not, before the first part that is not literal; true if there is no such part. */
    private static boolean literalStart(List<WordPart> parts, StringBuilder to) {
        for (WordPart p : parts) {
            switch (p) {
                case Literal l -> to.append(l.text());
                case SingleQuoted q -> to.append(q.text());
                case DoubleQuoted d -> {
                    if (!literalStart(d.parts(), to)) {
                        return false;
                    }
                }
                default -> {
                    return false;
                }
            }
        }
        return true;
    }

    /** A throw or a null counts as a prompt (F73). */
    private static boolean asks(ConfirmWhen command) {
        try {
            Optional<String> prompt = command.confirmPrompt();
            return prompt == null || prompt.isPresent();
        } catch (VirtualMachineError e) { // the run's own last line of defence handles it
            throw e;
        } catch (Throwable e) {
            return true;
        }
    }

    /** Only {@code explain}'s text, or the fixed one if it breaks its contract: an exception's own message may echo argument values. */
    private ScriptError invalidArguments(Command c, String name, RuntimeException e) {
        String text = null;
        try {
            text = s.cfg.registry.explain(name, e);
        } catch (RuntimeException broken) { // the fixed text below
        }
        return new ScriptError(c.position(), name + ": " + (text == null ? "invalid arguments" : text), false);
    }

    /** Stores a value if the whole store stays within the budget; otherwise nothing changes. */
    void assign(String name, Object v, Position pos, long credit) {
        long max = s.cfg.limits.maxVariableBytes();
        long size = ex.measure(v, pos);
        if (!store.fits(name, size, max) || !store.put(name, v, size, credit)) {
            throw Expander.tooBig(pos);
        }
        ex.pending -= credit; // the store's charge replaced it
    }

    private int finish(int status, boolean checked) {
        if (status != 0 && !checked && s.flag("errexit")) {
            stop = true;
        }
        return status;
    }

    /** A stage whose command needs its own context (an input redirect's source waits on what its pipe holds). */
    private Executor.Stage source(java.util.function.Function<StageContext, ShellCommand> make, Position pos) {
        Map<String, Object> snap = store.snapshot();
        if (snap == null) {
            throw Expander.tooBig(pos);
        }
        StageContext sc = new StageContext(s, snap, List.of(), depth, refusals);
        return new Executor.Stage(make.apply(sc), sc);
    }

    private Executor.Stage stage(ShellCommand c, List<Object> args, Position pos) {
        Map<String, Object> snap = store.snapshot(); // one copy per store version, shared by every stage
        if (snap == null) {
            throw Expander.tooBig(pos);
        }
        return new Executor.Stage(c, new StageContext(s, snap, args, depth, refusals));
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

    private ShellCommand inputSource(Redirect r, boolean records, StageContext sc) {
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
                UploadLines lines = new UploadLines(rd, s.budget, s.cfg.limits, () -> !ctx.isCancelled() && sc.held() > 0);
                try {
                    for (String line; !ctx.isCancelled() && (line = lines.next()) != null; lines.release()) {
                        if (records) {
                            if (line.isBlank()) {
                                continue;
                            }
                            if (line.charAt(0) != '{') { // a plain-text line (what `> name` writes for a text record) reads back as one
                                lines.chargeText(line);
                                lines.release();
                                if (!o.emit(Record.text(line))) {
                                    break;
                                }
                                continue;
                            }
                            Record rec = lines.parse(line);
                            line = null; // the line is dropped once parsed
                            lines.release(); // hand over: whoever queues or keeps the record charges it from here, no double count
                            if (!o.emit(rec)) {
                                break;
                            }
                        } else {
                            lines.chargeText(line);
                            lines.release(); // hand over, as above
                            if (!o.print(line)) {
                                break;
                            }
                        }
                    }
                } finally {
                    lines.release(); // whatever the current line still holds, however the loop ended
                }
                return 0;
            } catch (SizeBudgetExceeded e) {
                ctx.refused(); // counted first: the sync executor cancels the stage on its own refusal
                if (ctx.isCancelled() || Thread.currentThread().isInterrupted()) {
                    return 1; // another stage failed first and said so: stop quietly
                }
                throw e; // the budget refused: this pipeline fails with the fixed text, the script goes on
            } catch (UploadLines.TooBig | StreamConstraintsException e) {
                s.dead = true; // a limit, like the others, is fatal: the run ends with status 1
                o.err(pos + ": " + UploadLines.TOO_BIG);
                return 1;
            } catch (IOException | RuntimeException e) {
                o.err(pos + ": cannot read the input");
                return 1;
            }
        };
    }
}
