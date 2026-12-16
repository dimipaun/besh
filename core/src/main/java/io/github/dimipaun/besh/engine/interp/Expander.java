package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.OrderedRecord;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.record.RecordJson;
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
    private static final Object MISSING = new Object();
    private static final Pattern BRACED = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    private final Run run;

    Expander(Run run) {
        this.run = run;
    }

    List<Object> words(List<Word> ws) {
        List<Object> out = new ArrayList<>();
        for (Word w : ws) {
            out.addAll(word(w));
        }
        return out;
    }

    /** The values of one word: one, or the elements of a spread. */
    List<Object> word(Word w) {
        run.down(w.position());
        try {
            List<WordPart> parts = w.parts();
            if (parts.isEmpty()) {
                return List.of("");
            }
            if (parts.size() == 1 && parts.get(0) instanceof Spread sp) {
                Object v = part(sp.operand());
                if (!(v instanceof List<?> l)) {
                    throw new ScriptError(sp.position(), "cannot spread a value that is not a list", false);
                }
                return new ArrayList<>(l);
            }
            if (parts.size() == 1) {
                return java.util.Collections.singletonList(part(parts.get(0)));
            }
            return List.of(concat(parts));
        } finally {
            run.up();
        }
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
            sb.append(text(part(p), p.position()));
        }
        return sb.toString();
    }

    private Object part(WordPart p) {
        run.down(p.position());
        try {
            return switch (p) {
                case Literal l -> l.text();
                case SingleQuoted q -> q.text();
                case DoubleQuoted d -> concat(d.parts());
                case Variable v -> lookup(v.name(), v.fields(), v.position());
                case BracedVariable b -> braced(b);
                case CommandSubstitution c -> substitute(c);
                case PathRef r -> run.s.stageInput(r.path(), r.position());
                case RecordLiteral r -> record(r);
                case ListLiteral l -> list(l);
                case Node.Block b -> new BlockHandle(b, run.s, new LinkedHashMap<>(run.vars), run.depth);
                case Spread sp -> throw new ScriptError(sp.position(), "a spread must be a whole word", false);
            };
        } finally {
            run.up();
        }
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

    private Object substitute(CommandSubstitution c) {
        CaptureOutput cap = new CaptureOutput(run.out, run.s.cfg.limits.maxCaptureBytes());
        Run child = new Run(run.s, new LinkedHashMap<>(run.vars), cap, run.depth + 1, run.last);
        child.exec(c.body(), false);
        if (cap.overflow) {
            throw new ScriptError(c.position(), "command substitution output exceeds the capture limit", true);
        }
        if (child.fatal) {
            throw new ScriptError(c.position(), "command substitution failed", true);
        }
        return cap.value();
    }

    private Record record(RecordLiteral r) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Entry e : r.entries()) {
            String k = text(single(e.key(), "a record key"), e.position());
            if (m.put(k, single(e.value(), "a record value")) != null) {
                throw new ScriptError(e.position(), "duplicate record key", false);
            }
        }
        return new OrderedRecord(m, false);
    }

    private List<Object> list(ListLiteral l) {
        return words(l.items());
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
        try {
            String j = RecordJson.toJson(Record.of("v", v));
            return j.substring(5, j.length() - 1);
        } catch (IllegalArgumentException e) {
            throw new ScriptError(pos, "value is not JSON", false);
        }
    }
}
