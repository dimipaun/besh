package io.github.dimipaun.besh.lang.ast;

import io.github.dimipaun.besh.lang.Position;
import java.util.List;

/** The script AST. Every node carries its start {@link Position} (F37). */
public sealed interface Node {

    Position position();

    record Script(List<Node> statements, Position position) implements Node {
        public Script { statements = List.copyOf(statements); }
    }

    enum ListOp { SEQUENCE, AND, OR }

    /** {@code left op right}: {@code ;} or newline, {@code &&}, {@code ||}. Left-associative: {@code a && b || c} is
     * {@code (a && b) || c}, a contract T7 must meet. */
    record ListNode(Node left, ListOp op, Node right, Position position) implements Node {}

    /**
     * Elements are {@link Command}s, or a {@link RecordLiteral}/{@link ListLiteral} as the head (a data
     * source). T7, not this type, rejects a bare scalar source as a parse error.
     */
    record Pipeline(List<Node> elements, Position position) implements Node {
        public Pipeline { elements = List.copyOf(elements); }
    }

    /** The name is a literal (F43); arguments are words. */
    record Command(String name, List<Word> args, List<Redirect> redirects, Position position) implements Node {
        public Command { args = List.copyOf(args); redirects = List.copyOf(redirects); }
    }

    enum RedirectKind { IN, OUT }

    /**
     * {@code local} is true for {@code > @path} / {@code < @path} (D11); a plain {@code > name} is a server
     * object. For a local redirect the target Word is exactly one {@link PathRef} part; for a server object
     * it is a literal Word with no expansion parts. T7 enforces both; the literal server-object target is a v1 rule of T7, not an F43 requirement.
     */
    record Redirect(RedirectKind kind, boolean local, Word target, Position position) implements Node {}

    record Assignment(String name, Word value, Position position) implements Node {}

    /** {@code elif} nests an If in {@code orElse}. {@code orElse} is nullable: null means no else branch. */
    record If(Node condition, Script then, Script orElse, Position position) implements Node {}

    record For(String variable, List<Word> items, Script body, Position position) implements Node {
        public For { items = List.copyOf(items); }
    }

    record While(Node condition, Script body, Position position) implements Node {}

    /** The {@code time} keyword in front of {@code body}: a pipeline, or whatever else may stand in its place. */
    record Time(Node body, Position position) implements Node {}

    /** A word is a sequence of parts that concatenate. */
    record Word(List<WordPart> parts, Position position) implements Node {
        public Word { parts = List.copyOf(parts); }
    }

    sealed interface WordPart extends Node {}

    record Literal(String text, Position position) implements WordPart {}

    record SingleQuoted(String text, Position position) implements WordPart {}

    record DoubleQuoted(List<WordPart> parts, Position position) implements WordPart {
        public DoubleQuoted { parts = List.copyOf(parts); }
    }

    /** {@code $name} or {@code $name.field.sub}; {@code fields} is empty for a plain variable. */
    record Variable(String name, List<String> fields, Position position) implements WordPart {
        public Variable { fields = List.copyOf(fields); }
    }

    /**
     * {@code ${...}}; {@code expression} is the raw text between the braces. T7 validates it and rejects
     * bash array forms (F5); consumers must not re-lex it.
     * T7 rejects {@code $(}, backticks and any nested expansion inside {@code ${...}}; the planner treats it as a
     * leaf, so anything else would bypass plan-time authorization and @Confirm detection.
     */
    record BracedVariable(String expression, Position position) implements WordPart {}

    record CommandSubstitution(Script body, Position position) implements WordPart {}

    /** {@code ...operand}. */
    record Spread(WordPart operand, Position position) implements WordPart {}

    /** {@code @path}; the path is literal (F43). */
    record PathRef(String path, Position position) implements WordPart {}

    record RecordLiteral(List<Entry> entries, Position position) implements WordPart {
        public RecordLiteral { entries = List.copyOf(entries); }
    }

    /** Keys are quoted or literal words with no expansion (T7 enforces). */
    record Entry(Word key, Word value, Position position) implements Node {}

    record ListLiteral(List<Word> items, Position position) implements WordPart {
        public ListLiteral { items = List.copyOf(items); }
    }

    /** A {@code { ... }} block, as taken by {@code each} (F41). */
    record Block(Script body, Position position) implements WordPart {}
}
