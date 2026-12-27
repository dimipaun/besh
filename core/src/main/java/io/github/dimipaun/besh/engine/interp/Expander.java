package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.record.RecordSize;
import io.github.dimipaun.besh.api.OrderedRecord;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.record.RecordJson;
import io.github.dimipaun.besh.spi.Limits;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Words to JSON values (F46). There is no word splitting: one word is one argument, except a {@code ...} spread.
 * A word that is a single expansion keeps its type; several parts concatenate as text.
 */
final class Expander {
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
    static final int MAX_NUMBER = 400;
    private static final Object MISSING = new Object();
    private static final Pattern BRACED = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    /** Physical overhead charged per record, map or list (a text record is ~250 bytes in memory), and floor per element or String. */
    static final int CONTAINER = RecordSize.CONTAINER;
    static final int ELEMENT = RecordSize.ELEMENT;

    private final Run run;
    /**
     * What this expander has charged to the session {@link Budget} for things it built (captures, concatenations,
     * literals, argument lists), held until the enclosing statement ends ({@link Run#exec} releases back to its mark).
     */
    long pending;

    Expander(Run run) {
        this.run = run;
    }

    List<Object> words(List<Word> ws) {
        return words(ws, false);
    }

    /** As {@link #words}, but keeps apart what each word gave, in the order of {@code ws}. */
    List<List<Object>> valuesByWord(List<Word> ws) {
        return valuesByWord(ws, false);
    }

    /** Charges {@code n} bytes about to be allocated; a fatal error if the budget cannot hold them. */
    void charge(long n, Position pos) {
        if (n > 0 && !run.s.budget.tryCharge(n)) {
            throw tooBig(pos);
        }
        pending += Math.max(n, 0);
    }

    /** Gives back everything charged since {@code mark}. */
    void releaseTo(long mark) {
        if (pending > mark) {
            run.s.budget.release(pending - mark);
            pending = mark;
        }
    }

    private List<Object> words(List<Word> ws, boolean json) {
        return flat(valuesByWord(ws, json));
    }

    /** A new list of all the values; {@link #valuesByWord} charged its slots. */
    static List<Object> flat(List<List<Object>> byWord) {
        List<Object> out = new ArrayList<>();
        byWord.forEach(out::addAll);
        return out;
    }

    /**
     * The values of several words, bounded as they are built: the logical total (a floor per element, so empty
     * strings count) stops a hostile fan-out, and each element's slot in the flat list is charged before the next word.
     */
    private List<List<Object>> valuesByWord(List<Word> ws, boolean json) {
        List<List<Object>> out = new ArrayList<>(ws.size());
        long total = 0, max = run.s.cfg.limits.maxVariableBytes();
        for (Word w : ws) {
            List<Object> values = word(w, json);
            for (Object v : values) {
                total += ELEMENT + measure(v, w.position());
                if (total > max) {
                    throw tooBig(w.position());
                }
                charge(ELEMENT, w.position());
            }
            out.add(values);
        }
        return out;
    }

    /** The values of one word: one, or the elements of a spread. */
    List<Object> word(Word w) {
        return word(w, false);
    }

    /** {@code json}: inside a record or list literal, where a lone unquoted literal is a JSON scalar. */
    private List<Object> word(Word w, boolean json) {
        List<WordPart> parts = w.parts();
        if (parts.isEmpty()) {
            return List.of("");
        }
        if (json && parts.size() == 1 && parts.get(0) instanceof Literal l) {
            return java.util.Collections.singletonList(scalar(l));
        }
        if (parts.size() == 1 && parts.get(0) instanceof Spread sp) {
            Object v = part(sp.operand());
            if (!(v instanceof List<?> l)) {
                throw new ScriptError(sp.position(), "cannot spread a value that is not a list", false);
            }
            check(l, sp.position());
            charge((long) ELEMENT * l.size(), sp.position());
            List<Object> out = new ArrayList<>(l.size());
            for (Object x : l) { // a captured text line spreads as its text, not as its {"line":...} JSON (spec: spread a split)
                out.add(x instanceof Record r && r.isText() ? r.line() : x);
            }
            return out;
        }
        if (parts.size() == 1) {
            return java.util.Collections.singletonList(part(parts.get(0)));
        }
        return List.of(concat(parts));
    }

    /** One value; a word that expands to several (a spread) is an error here. */
    Object single(Word w, String what) {
        List<Object> v = word(w);
        if (v.size() != 1) {
            throw new ScriptError(w.position(), what + " must be a single value", false);
        }
        return v.get(0);
    }

    private String concat(List<WordPart> parts) {
        StringBuilder sb = new StringBuilder();
        for (WordPart p : parts) {
            if (p instanceof Spread) {
                throw new ScriptError(p.position(), "a spread must be a whole word", false);
            }
            String t = text(part(p), p.position());
            if (sb.length() + (long) t.length() > run.s.cfg.limits.maxVariableBytes()) { // stop while building, never after
                throw tooBig(p.position());
            }
            charge(2L * t.length(), p.position()); // the builder and the string it ends as
            sb.append(t);
            run.s.cfg.peakConcat.accumulateAndGet(sb.length(), Math::max);
        }
        return sb.toString();
    }

    static ScriptError tooBig(Position pos) {
        return new ScriptError(pos, "variable exceeds the size limit", true);
    }

    /** Fails if the value's logical size (shared parts counted every time) exceeds the variable limit; the walk stops early. */
    void check(Object v, Position pos) {
        measure(v, pos);
    }

    /** The value's logical size, or a fatal positioned error if it is over the limit or nested too deeply. */
    long measure(Object v, Position pos) {
        long max = run.s.cfg.limits.maxVariableBytes();
        Long known = run.store.measured(v); // a stored value was measured once, when it was assigned
        long n = known != null ? known : size(v, max, depthLimit());
        if (n == Long.MAX_VALUE) {
            throw new ScriptError(pos, "value is nested too deeply", true);
        }
        if (n > max) {
            throw tooBig(pos);
        }
        return n;
    }

    /** Logical size of a value, counting past {@code cap} no further; Long.MAX_VALUE if it nests deeper than {@code maxDepth}. */
    static long size(Object v, long cap, int maxDepth) {
        return RecordSize.size(v, cap, maxDepth, o -> o instanceof BlockHandle h ? h.store().used + h.store().copyCost() : -1);
    }

    /** Values nest as deep as a literal may be written (the parser's bound), so the walk's recursion is bounded too. */
    private int depthLimit() {
        return Math.max(run.s.cfg.limits.maxVarNestingDepth(), run.s.cfg.limits.maxLiteralNestingDepth());
    }

    /** A lone unquoted literal in a record or list literal is a JSON scalar; anything else stays text. */
    private Object scalar(Literal l) {
        String t = l.text();
        switch (t) {
            case "true": return true;
            case "false": return false;
            case "null": return null;
            default:
        }
        if (!NUMBER.matcher(t).matches()) {
            return t;
        }
        if (t.length() > MAX_NUMBER) {
            throw new ScriptError(l.position(), "number is too long", true);
        }
        try {
            if (t.indexOf('.') < 0 && t.indexOf('e') < 0 && t.indexOf('E') < 0) {
                BigInteger b = new BigInteger(t);
                return b.bitLength() < 32 ? (Object) b.intValue() : b.bitLength() < 64 ? (Object) b.longValue() : b;
            }
            double d = Double.parseDouble(t);
            if (Double.isFinite(d)) {
                return d;
            }
        } catch (NumberFormatException e) {
            // falls through to the same refusal
        }
        throw new ScriptError(l.position(), "number is not finite", true);
    }

    private Object part(WordPart p) {
        boolean nests = p instanceof CommandSubstitution || p instanceof RecordLiteral || p instanceof ListLiteral;
        if (nests) {
            run.down(p.position());
        }
        try {
            return switch (p) {
                case Literal l -> l.text();
                case SingleQuoted q -> q.text();
                case DoubleQuoted d -> concat(d.parts());
                case Variable v -> lookup(v.name(), v.fields(), v.position());
                case BracedVariable b -> braced(b);
                case CommandSubstitution c -> substitute(c);
                case PathRef r -> run.s.stageInput(r.path(), r.position());
                case RecordLiteral r -> bounded(record(r), r.position());
                case ListLiteral l -> bounded(list(l), l.position());
                case Node.Block b -> {
                    charge(run.store.copyCost(), b.position()); // the snapshot is a copy of the variable map
                    yield new BlockHandle(b, run.s, run.store.copy(), run.depth);
                }
                case Spread sp -> throw new ScriptError(sp.position(), "a spread must be a whole word", false);
            };
        } finally {
            if (nests) {
                run.up();
            }
        }
    }

    private <T> T bounded(T v, Position pos) {
        check(v, pos);
        return v;
    }

    private Object braced(BracedVariable b) {
        String e = b.expression().strip();
        if (!BRACED.matcher(e).matches() && !e.equals("?")) {
            throw new ScriptError(b.position(), "unsupported expansion", false);
        }
        String[] p = e.split("\\.");
        return lookup(p[0], Arrays.asList(p).subList(1, p.length), b.position());
    }

    private Object lookup(String name, List<String> fields, Position pos) {
        Object cur;
        if (name.equals("?")) {
            cur = run.last;
        } else if (run.vars.containsKey(name)) {
            cur = run.vars.get(name);
        } else {
            cur = MISSING;
        }
        for (String f : fields) {
            if (cur == MISSING) {
                break;
            }
            cur = cur instanceof Record r ? r.fields().getOrDefault(f, MISSING)
                    : cur instanceof Map<?, ?> m && m.containsKey(f) ? m.get(f) : MISSING;
        }
        if (cur == MISSING) {
            if (run.s.flag("nounset")) {
                throw new ScriptError(pos, "unbound variable $" + name, true);
            }
            return "";
        }
        return cur;
    }

    /** Status of the last command substitution this expander ran (the status of an assignment). */
    int substStatus;

    private Object substitute(CommandSubstitution c) {
        Limits lim = run.s.cfg.limits;
        CaptureOutput cap = new CaptureOutput(run.out, lim.maxCaptureBytes(), run.s.budget, depthLimit(), run.s.cfg.peakCapture);
        long copy = run.store.copyCost();
        charge(copy, c.position()); // the child's copy of the variable map, held while it runs
        Store cs = run.store.copy();
        Run child = new Run(run.s, cs, cap, run.depth, run.last);
        try {
            substStatus = child.exec(c.body(), false);
        } finally {
            pending += cap.bytes(); // the captured records stay charged to this statement, which now holds them
            cs.close();
            pending -= copy; // the child is gone, so is its copy
            run.s.budget.release(copy);
        }
        if (cap.budgetOut) {
            throw tooBig(c.position());
        }
        if (child.refusals.get() > 0) {
            throw tooBig(c.position()); // any final refusal inside the capture: fatal, never a truncated value
        }
        if (cap.overflow) {
            throw new ScriptError(c.position(), "command substitution output exceeds the capture limit", true);
        }
        if (child.fatal) {
            throw new ScriptError(c.position(), null, true); // the child already said why: no second line
        }
        return cap.value();
    }

    private Record record(RecordLiteral r) {
        Map<String, Object> m = new LinkedHashMap<>();
        long total = 0, max = run.s.cfg.limits.maxVariableBytes();
        charge(CONTAINER, r.position());
        for (Entry e : r.entries()) {
            String k = text(single(e.key(), "a record key"), e.position());
            List<Object> vs = word(e.value(), true);
            if (vs.size() != 1) {
                throw new ScriptError(e.value().position(), "a record value must be a single value", false);
            }
            total += ELEMENT + k.length() + measure(vs.get(0), e.position()); // running, like words()
            if (total > max) {
                throw tooBig(e.position());
            }
            charge(2L * ELEMENT + k.length(), e.position()); // the map entry
            if (m.put(k, vs.get(0)) != null) {
                throw new ScriptError(e.position(), "duplicate record key", false);
            }
        }
        return new OrderedRecord(m, false);
    }

    private List<Object> list(ListLiteral l) {
        charge(CONTAINER, l.position());
        return java.util.Collections.unmodifiableList(words(l.items(), true));
    }

    /** Text of a value: strings as-is, anything else as compact JSON. */
    String text(Object v, Position pos) {
        if (v instanceof String s) {
            return s;
        }
        if (v instanceof Number || v instanceof Boolean) {
            return v.toString();
        }
        if (v == null) {
            return "null";
        }
        if (v instanceof BlockHandle) {
            return "{block}";
        }
        charge(measure(v, pos), pos); // serializing is linear in the logical size, so bound and charge it first
        try {
            String j = RecordJson.toJson(Record.of("v", v));
            return j.substring(5, j.length() - 1);
        } catch (IllegalArgumentException e) {
            throw new ScriptError(pos, "value is not JSON", false);
        }
    }
}
