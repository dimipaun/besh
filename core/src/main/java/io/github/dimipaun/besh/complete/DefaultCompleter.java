package io.github.dimipaun.besh.complete;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandInfo.OptionInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.Completer;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.Token.Type;
import io.github.dimipaun.besh.lang.lex.Lexer;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.Limits;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Context-aware completion (spec "Completion"). The text before the cursor is split into the word being typed and
 * what precedes it; the preceding text is lexed to find the context. Commands are offered only when the authorizer
 * allows them, and options and values only for such commands, so nothing reveals a hidden command: names are
 * filtered before they are sorted, capped or counted, and an unknown command is treated exactly like a denied one
 * (F50). A line the lexer rejects (an open quote, say) degrades to no candidates; the method never throws.
 * Offsets are UTF-16 units; a cursor inside a surrogate pair moves back to the pair's start.
 * Shortcut: {@code --opt=value} and {@code ${name}} are not completed; add them if clients ask.
 */
public final class DefaultCompleter implements Completer {
    /** Most candidates returned; the lists are sorted, so the cap is deterministic. */
    static final int MAX_CANDIDATES = 200;
    /** Deepest {@code $a.b.c} field path followed. */
    private static final int MAX_FIELD_DEPTH = 32;
    private static final Set<String> KEYWORDS = Set.of("if", "then", "else", "elif", "do", "while", "for");
    private static final Set<Type> SEPARATORS =
            Set.of(Type.PIPE, Type.SEMICOLON, Type.AND_IF, Type.OR_IF, Type.NEWLINE, Type.BLOCK_OPEN);
    private static final Completion NONE = new Completion(List.of(), false);

    private final CommandRegistry registry;
    private final Authorizer authorizer;
    private final Lexer lexer;

    public DefaultCompleter(CommandRegistry registry, Authorizer authorizer, Limits limits) {
        this.registry = registry;
        this.authorizer = authorizer;
        this.lexer = new Lexer(limits);
    }

    @Override
    public Completion complete(String user, String line, int cursor, Map<String, Object> vars) {
        try {
            return doComplete(user, line, cursor, vars == null ? Map.of() : vars);
        } catch (RuntimeException e) { // completion is best effort; a hostile line or a faulty plug-in must not fail it
            return NONE;
        }
    }

    private Completion doComplete(String user, String line, int cursor, Map<String, Object> vars) {
        if (line == null) return NONE;
        int end = Math.max(0, Math.min(cursor, line.length()));
        if (end > 0 && end < line.length() && Character.isLowSurrogate(line.charAt(end))
                && Character.isHighSurrogate(line.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0 && !isBreak(line.charAt(start - 1))) start--;
        String word = line.substring(start, end);

        List<Token> head;
        try {
            head = new ArrayList<>(lexer.lex(line.substring(0, start)));
        } catch (ParseException e) {
            return NONE; // unterminated quote or bracket before the word: no sensible context
        }
        head.removeIf(t -> t.type() == Type.EOF || t.type() == Type.COMMENT);
        if (!word.isEmpty() && "\"'".indexOf(word.charAt(0)) >= 0) return NONE; // inside a quote
        boolean afterRedirect = !head.isEmpty() && switch (head.get(head.size() - 1).type()) {
            case REDIRECT_OUT, REDIRECT_IN, REDIRECT_APPEND -> true;
            default -> false;
        };
        if (word.startsWith("@")) return new Completion(List.of(), true);
        if (afterRedirect) return NONE; // a target is a literal name or @path; $x is refused by the parser
        if (word.startsWith("$")) return new Completion(variables(word, vars), false);
        return new Completion(inContext(user, head, word), false);
    }

    private List<Candidate> inContext(String user, List<Token> head, String word) {
        // find the command of the current segment
        int segment = head.size();
        while (segment > 0 && !SEPARATORS.contains(head.get(segment - 1).type())) segment--;
        List<Token> args = new ArrayList<>(head.subList(segment, head.size()));
        while (!args.isEmpty() && args.get(0).type() == Type.WORD && KEYWORDS.contains(args.get(0).text())) {
            args.remove(0);
        }
        if (args.isEmpty()) return commands(user, word);
        if (args.get(0).type() != Type.WORD) return List.of();
        CommandInfo info = visible(user, args.get(0).text());
        if (info == null) return List.of();

        Token prev = args.size() > 1 ? args.get(args.size() - 1) : null;
        if (prev != null && (prev.type() == Type.REDIRECT_OUT || prev.type() == Type.REDIRECT_IN
                || prev.type() == Type.REDIRECT_APPEND)) {
            return List.of(); // a redirect target is a literal name or @path, never completed here
        }
        if (prev != null) {
            for (OptionInfo o : info.options()) {
                if (o.names().contains(prev.text()) && !o.values().isEmpty()) {
                    return filter(o.values().stream().map(v -> new Candidate(v, "")).toList(), word);
                }
            }
        }
        if (!word.startsWith("-")) return List.of();
        List<Candidate> out = new ArrayList<>();
        for (OptionInfo o : info.options()) {
            for (String n : o.names()) out.add(new Candidate(n, o.description()));
        }
        return filter(out, word);
    }

    private List<Candidate> commands(String user, String word) {
        List<Candidate> out = new ArrayList<>();
        for (CommandInfo c : registry.commands()) {
            if (authorizer.mayRun(user, c.name())) out.add(new Candidate(c.name(), ""));
        }
        return filter(out, word);
    }

    /** The command's info only if it exists and the caller may run it; unknown and denied look the same. */
    private CommandInfo visible(String user, String name) {
        boolean may = authorizer.mayRun(user, name);
        return registry.find(name).filter(i -> may).orElse(null);
    }

    private static List<Candidate> variables(String word, Map<String, Object> vars) {
        String[] parts = word.substring(1).split("\\.", -1); // fixed pattern, not built from user text
        Object cur = null;
        Map<String, Object> level = vars;
        for (int i = 0; i < parts.length - 1 && i < MAX_FIELD_DEPTH; i++) {
            cur = level.get(parts[i]);
            level = fields(cur);
            if (level == null) return List.of();
        }
        if (parts.length > MAX_FIELD_DEPTH) return List.of();
        String prefix = word.substring(0, word.length() - parts[parts.length - 1].length());
        List<Candidate> out = new ArrayList<>();
        for (String k : new TreeMap<>(level).keySet()) {
            if (k.startsWith(parts[parts.length - 1])) out.add(new Candidate(prefix + k, ""));
        }
        return out.size() > MAX_CANDIDATES ? List.copyOf(out.subList(0, MAX_CANDIDATES)) : out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> fields(Object o) {
        if (o instanceof Record r) return r.fields();
        if (o instanceof Map<?, ?> m && m.keySet().stream().allMatch(String.class::isInstance)) {
            return (Map<String, Object>) m;
        }
        return null;
    }

    private static List<Candidate> filter(List<Candidate> all, String word) {
        List<Candidate> out = new ArrayList<>();
        for (Candidate c : all) {
            if (c.text().startsWith(word)) out.add(c);
        }
        out.sort(java.util.Comparator.comparing(Candidate::text));
        return out.size() > MAX_CANDIDATES ? List.copyOf(out.subList(0, MAX_CANDIDATES)) : out;
    }

    private static boolean isBreak(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '|' || c == ';' || c == '&' || c == '<' || c == '>';
    }
}
