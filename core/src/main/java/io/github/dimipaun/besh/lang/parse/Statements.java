package io.github.dimipaun.besh.lang.parse;

import io.github.dimipaun.besh.lang.ParseException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.Token;
import io.github.dimipaun.besh.lang.Token.Type;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Statements over one token stream: lists, pipelines, commands, redirections and control flow. Words are built by
 * {@link Words}; command and {@code @} words must be literal (F43). {@code base} is the script offset of the text the
 * tokens came from, which is non-zero inside {@code $(...)}.
 */
final class Statements extends TokenCursor {
    private static final Set<String> RESERVED = Set.of("then", "elif", "else", "fi", "do", "done", "in");
    private static final Set<String> UNSUPPORTED = Set.of("case", "esac", "function", "declare", "typeset");
    private static final Pattern ASSIGN = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)=");
    private static final Pattern ARRAY_ASSIGN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\[.*\\]=.*", Pattern.DOTALL);
    /** {@code name[} cut off by a newline or carriage return: the lexer ends the word, so ARRAY_ASSIGN cannot see the rest. */
    private static final Pattern ARRAY_OPEN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*\\[");
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern JSON_SCALAR = Pattern.compile("-?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?|true|false|null");

    Statements(Ctx ctx, List<Token> raw, int base) {
        super(ctx, raw, base);
    }

    Script script() {
        for (Token t : toks) { // up front: an assigned literal skips the tokens it covers
            if (t.type() == Type.AMPERSAND) {
                throw err(t, "'&' is not allowed here; it can only end a script that a client sends");
            }
        }
        return statements(Set.of(), false);
    }

    // ---- statement lists

    /** Statements up to EOF, a closing '}' (when {@code inBlock}) or a keyword in {@code stops}. */
    private Script statements(Set<String> stops, boolean inBlock) {
        Position start = at(peek());
        List<Node> out = new ArrayList<>();
        while (true) {
            skipNewlines();
            Token t = peek();
            if (t.type() == Type.EOF || (t.type() == Type.BLOCK_CLOSE && inBlock)
                    || (t.type() == Type.WORD && stops.contains(t.text()) && isWord(t.text()))) {
                break;
            }
            out.add(andOr());
            t = peek();
            if (t.type() == Type.SEMICOLON) {
                next();
            } else if (t.type() != Type.NEWLINE && t.type() != Type.EOF && !(t.type() == Type.BLOCK_CLOSE && inBlock)) {
                throw err(t, "unexpected " + describe(t));
            }
        }
        return new Script(out, start);
    }

    private Script body(Set<String> stops) {
        Script s = statements(stops, false);
        if (s.statements().isEmpty()) {
            throw err(peek(), "expected a command, found " + describe(peek()));
        }
        return s;
    }

    private Node andOr() {
        Node left = pipeline();
        int chain = 0;
        while (peek().type() == Type.AND_IF || peek().type() == Type.OR_IF) {
            Token op = next();
            if (++chain >= Ctx.MAX_CHAIN) {
                throw err(op, "more than " + Ctx.MAX_CHAIN + " && / || operators in one list");
            }
            skipNewlines();
            Node right = pipeline();
            left = new ListNode(left, op.type() == Type.AND_IF ? ListOp.AND : ListOp.OR, right, left.position());
        }
        return left;
    }

    private Node pipeline() {
        if (!isWord("time")) {
            return untimed();
        }
        Token kw = next();
        if (!WORDY.contains(peek().type())) {
            throw err(kw, "expected a command after 'time'");
        }
        return new Time(untimed(), at(kw));
    }

    private Node untimed() {
        Token first = peek();
        Node head = element(true);
        boolean source = head instanceof RecordLiteral || head instanceof ListLiteral;
        if (peek().type() != Type.PIPE) {
            if (source) {
                throw err(first, "a record or list literal must be piped into a command");
            }
            return head;
        }
        if (head instanceof If || head instanceof For || head instanceof While || head instanceof Assignment) {
            throw err(peek(), "a compound command or assignment cannot be piped in v1");
        }
        if (head instanceof ListLiteral l) {
            for (Word w : l.items()) {
                WordPart part = w.parts().get(0);
                if (!(part instanceof RecordLiteral || part instanceof Variable || part instanceof BracedVariable
                        || part instanceof CommandSubstitution || part instanceof Spread)) {
                    throw new ParseException(w.position(), "pipe elements must be records, not a bare list item");
                }
            }
        }
        List<Node> elements = new ArrayList<>(List.of(head));
        while (peek().type() == Type.PIPE) {
            next();
            skipNewlines();
            elements.add(element(false));
        }
        return new Pipeline(elements, head.position());
    }

    // ---- elements

    private Node element(boolean head) {
        Token t = peek();
        if (t.type() == Type.WORD) {
            String w = t.text();
            if (isWord(w)) {
                if (w.equals("if") || w.equals("for") || w.equals("while")) {
                    if (!head) {
                        throw err(t, "'" + w + "' cannot be piped in v1");
                    }
                    return compound(w);
                }
                if (w.equals("time")) {
                    throw err(t, head ? "'time' cannot be repeated" : "'time' goes before the whole pipeline");
                }
                if (UNSUPPORTED.contains(w)) {
                    throw err(t, "'" + w + "' is not supported in v1");
                }
                if (RESERVED.contains(w)) {
                    throw err(t, "unexpected '" + w + "'");
                }
            }
            if (w.startsWith("(")) {
                throw err(t, "subshells are not supported in v1");
            }
            if (w.endsWith("()")) {
                throw err(t, "functions are not supported in v1");
            }
            if (ARRAY_ASSIGN.matcher(w).matches() || ARRAY_OPEN.matcher(w).matches()) {
                throw err(t, "bash arrays are not supported in v1; use a list literal");
            }
            if (ASSIGN.matcher(w).lookingAt()) {
                if (!head) {
                    throw err(t, "an assignment cannot be piped in v1");
                }
                return assignment();
            }
        }
        if (!WORDY.contains(t.type())) {
            throw err(t, "expected a command, found " + describe(t));
        }
        Word w = word();
        if (w.parts().size() == 1 && (w.parts().get(0) instanceof RecordLiteral || w.parts().get(0) instanceof ListLiteral)) {
            if (!head) {
                throw err(t, "a literal can only start a pipeline");
            }
            return w.parts().get(0);
        }
        return command(w, head);
    }

    private Node assignment() {
        Token t = next();
        Matcher m = ASSIGN.matcher(t.text());
        m.lookingAt();
        String rest = t.text().substring(m.end());
        if (rest.startsWith("(")) {
            throw err(t, "bash arrays are not supported in v1; use a list literal");
        }
        int valueAbs = abs(t) + m.end();
        List<WordPart> parts = new ArrayList<>();
        if (rest.startsWith("{") || rest.startsWith("[")) {
            literalValue(valueAbs, parts);
        } else if (!rest.isEmpty()) {
            parts.add(ctx.words.part(new Token(Type.WORD, rest, new Position(valueAbs - base, 0, 0)), base));
        }
        glue(parts);
        if (parts.stream().anyMatch(x -> x instanceof Spread)) {
            throw err(t, "a '...' spread cannot be part of an assignment value");
        }
        return new Assignment(m.group(1), new Word(parts, ctx.at(valueAbs)), at(t));
    }

    /**
     * The lexer only starts a literal at a word start, so in {@code x={"a": 1}} it sees the word {@code x={}. Find
     * the literal's end, lex just that text, and skip the tokens that covered it. Cost is the literal's own length.
     */
    private void literalValue(int valueAbs, List<WordPart> parts) {
        String src = ctx.source();
        if (!startsLiteral(src, valueAbs)) {
            Token w = toks.get(p - 1);
            parts.add(ctx.words.part(new Token(Type.WORD, w.text().substring(valueAbs - abs(w)),
                    new Position(valueAbs - base, 0, 0)), base));
            return;
        }
        int end = Ctx.groupEnd(src, valueAbs);
        if (end < 0) {
            throw ctx.error(valueAbs, "unterminated literal");
        }
        Token lit = ctx.lex(src.substring(valueAbs, end), valueAbs).get(0);
        if (lit.type() != Type.RECORD_LITERAL && lit.type() != Type.LIST_LITERAL) {
            throw ctx.error(valueAbs, "cannot parse literal");
        }
        parts.add(ctx.words.part(new Token(lit.type(), lit.text(), new Position(valueAbs - base, 0, 0)), base));
        while (peek().type() != Type.EOF && abs(peek()) + peek().text().length() <= end) {
            p++;
        }
        Token last = toks.get(p - 1);
        if (abs(last) + last.text().length() > end || abs(peek()) < end
                || (abs(peek()) == end && WORDY.contains(peek().type()))) {
            throw ctx.error(end, "a literal in an assignment must be followed by a space or separator");
        }
    }

    /** The lexer's own literal-start rule: '[', or '{' then optional whitespace then a quote. */
    private static boolean startsLiteral(String s, int at) {
        if (s.charAt(at) == '[') {
            return true;
        }
        int j = at + 1;
        while (j < s.length() && " \t\r\n".indexOf(s.charAt(j)) >= 0) {
            j++;
        }
        return j < s.length() && (s.charAt(j) == '"' || s.charAt(j) == '\'');
    }

    private Command command(Word nameWord, boolean head) {
        String name = literalText(nameWord, "command word");
        if (name.isEmpty()) {
            throw new ParseException(nameWord.position(), "empty command name");
        }
        if (head && peek().type() == Type.PIPE && nameWord.parts().stream()
                .noneMatch(x -> x instanceof Literal l && !JSON_SCALAR.matcher(l.text()).matches())) {
            throw new ParseException(nameWord.position(),
                    "pipe elements must be records: a bare string, number, boolean or null cannot start a pipeline");
        }
        List<Word> args = new ArrayList<>();
        List<Redirect> redirects = new ArrayList<>();
        while (true) {
            Token t = peek();
            if (WORDY.contains(t.type())) {
                if (t.type() == Type.WORD && t.text().equals("()") && args.isEmpty()) {
                    throw err(t, "functions are not supported in v1");
                }
                args.add(word());
            } else if (t.type() == Type.BLOCK_OPEN) {
                if (!name.equals("each")) {
                    throw err(t, "a '{ ... }' block is only allowed after 'each'");
                }
                args.add(block());
            } else if (t.type() == Type.REDIRECT_OUT || t.type() == Type.REDIRECT_IN) {
                redirects.add(redirect());
            } else if (t.type() == Type.REDIRECT_APPEND) {
                throw err(t, "'>>' (append) is not supported in v1");
            } else {
                return new Command(name, args, redirects, nameWord.position());
            }
        }
    }

    /** The text of an all-literal word, else the F43 error; {@code what} names the word in the message. */
    private String literalText(Word w, String what) {
        StringBuilder sb = new StringBuilder();
        for (WordPart part : w.parts()) {
            switch (part) {
                case Literal l -> sb.append(l.text());
                case SingleQuoted q -> sb.append(q.text());
                case DoubleQuoted d when d.parts().stream().allMatch(x -> x instanceof Literal) ->
                        d.parts().forEach(x -> sb.append(((Literal) x).text()));
                default -> throw new ParseException(w.position(), "the " + what
                        + " must be a literal; expansions, paths and literals are not allowed there");
            }
        }
        return sb.toString();
    }

    private Redirect redirect() {
        Token op = next();
        boolean in = op.type() == Type.REDIRECT_IN;
        // The spec parks file descriptors (spec.md: out of scope), so bash's 'N>' must not parse as argument N plus '>'.
        // A digit glued to the end of a word (${x}2>) is part of that word, as in bash.
        Token before = p >= 2 ? toks.get(p - 2) : null;
        if (before != null && before.type() == Type.WORD && before.text().chars().allMatch(c -> c >= '0' && c <= '9')
                && adjacent(before, op)
                && !(p >= 3 && WORDY.contains(toks.get(p - 3).type()) && adjacent(toks.get(p - 3), before))) {
            throw err(before, "file descriptor redirects are not supported");
        }
        if (in && peek().type() == Type.REDIRECT_IN && adjacent(op, peek())) {
            throw err(op, "here documents are not supported in v1");
        }
        if (!WORDY.contains(peek().type())) {
            throw err(peek(), "expected a target after '" + op.text() + "', found " + describe(peek()));
        }
        Word target = word();
        boolean local = target.parts().size() == 1 && target.parts().get(0) instanceof PathRef;
        if (!local) {
            String text = literalText(target, "redirect target (a literal server-object name, or @path)");
            if (!text.isEmpty() && "(<>".indexOf(text.charAt(0)) >= 0 && target.parts().get(0) instanceof Literal) {
                throw new ParseException(target.position(), "redirect target must be an object name, not '" + text.charAt(0) + "...'");
            }
        }
        return new Redirect(in ? RedirectKind.IN : RedirectKind.OUT, local, target, at(op));
    }

    // ---- words

    private Word word() {
        Token first = next();
        List<WordPart> parts = new ArrayList<>();
        parts.add(part(first));
        glue(parts);
        if (parts.size() > 1 && parts.stream().anyMatch(x -> x instanceof Spread)) {
            throw err(first, "a '...' spread must be a whole argument");
        }
        return new Word(parts, at(first));
    }

    /** Adds the tokens that touch {@code last} (no space between) as further parts of the same word. */
    private void glue(List<WordPart> parts) {
        while (WORDY.contains(peek().type()) && adjacent(toks.get(p - 1), peek())) {
            if (peek().type() == Type.PATH) {
                throw err(peek(), "'@' must start a word; a path cannot be glued to other text");
            }
            parts.add(part(next()));
        }
    }

    private WordPart part(Token t) {
        if (t.type() != Type.SPREAD) {
            return ctx.words.part(t, base);
        }
        Token o = peek();
        boolean ok = adjacent(t, o) && (o.type() == Type.VARIABLE || o.type() == Type.BRACED_VARIABLE
                || o.type() == Type.COMMAND_SUBSTITUTION || o.type() == Type.LIST_LITERAL);
        if (!ok) {
            throw err(t, "expected a variable, substitution or list right after '...'");
        }
        next();
        return new Spread(ctx.words.part(o, base), at(t));
    }

    private Word block() {
        Token open = next();
        ctx.enter(abs(open));
        try {
            Script body = statements(Set.of(), true);
            if (peek().type() != Type.BLOCK_CLOSE) {
                throw err(peek(), "expected '}', found " + describe(peek()));
            }
            if (body.statements().isEmpty()) {
                throw err(peek(), "expected a command, found '}'");
            }
            Token close = next();
            if (WORDY.contains(peek().type()) && adjacent(close, peek())) {
                throw err(peek(), "'}' must stand alone; put a space or separator after it");
            }
            return new Word(List.of(new Block(body, at(open))), at(open));
        } finally {
            ctx.exit();
        }
    }

    // ---- control flow

    private Node compound(String kind) {
        Token kw = next();
        ctx.enter(abs(kw));
        try {
            return switch (kind) {
                case "if" -> ifStatement(kw);
                case "for" -> forStatement(kw);
                default -> whileStatement(kw);
            };
        } finally {
            ctx.exit();
        }
    }

    private Node condition(String stop) {
        Script s = body(Set.of(stop));
        return s.statements().size() == 1 ? s.statements().get(0) : s;
    }

    /** {@code if}/{@code elif} branches are read in a loop, then folded into nested Ifs, so a long chain never recurses. */
    private Node ifStatement(Token kw) {
        List<Node> conds = new ArrayList<>();
        List<Script> thens = new ArrayList<>();
        List<Position> starts = new ArrayList<>(List.of(at(kw)));
        while (true) {
            conds.add(condition("then"));
            expectKeyword("then");
            thens.add(body(Set.of("elif", "else", "fi")));
            if (!isWord("elif")) {
                break;
            }
            Token elif = next();
            if (starts.size() >= Ctx.MAX_CHAIN) {
                throw err(elif, "more than " + Ctx.MAX_CHAIN + " elif branches");
            }
            starts.add(at(elif));
        }
        Script orElse = null;
        if (isWord("else")) {
            next();
            orElse = body(Set.of("fi"));
        }
        expectKeyword("fi");
        Node n = null;
        for (int k = conds.size() - 1; k >= 0; k--) {
            n = new If(conds.get(k), thens.get(k), orElse, starts.get(k));
            orElse = new Script(List.of(n), starts.get(k));
        }
        return n;
    }

    private Node forStatement(Token kw) {
        Token name = next();
        if (name.type() != Type.WORD || !IDENT.matcher(name.text()).matches() || RESERVED.contains(name.text())) {
            throw err(name, "expected a variable name after 'for', found " + describe(name));
        }
        if (!isWord("in")) {
            throw err(peek(), "expected 'in', found " + describe(peek()));
        }
        next();
        List<Word> items = new ArrayList<>();
        while (WORDY.contains(peek().type())) {
            items.add(word());
        }
        if (peek().type() == Type.SEMICOLON) {
            next();
        } else if (peek().type() != Type.NEWLINE) {
            throw err(peek(), "expected ';' or a newline before 'do', found " + describe(peek()));
        }
        skipNewlines();
        expectKeyword("do");
        Script body = body(Set.of("done"));
        expectKeyword("done");
        return new For(name.text(), items, body, at(kw));
    }

    private Node whileStatement(Token kw) {
        Node cond = condition("do");
        expectKeyword("do");
        Script body = body(Set.of("done"));
        expectKeyword("done");
        return new While(cond, body, at(kw));
    }
}
