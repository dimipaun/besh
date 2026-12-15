package io.github.dimipaun.besh.lang.ast;

import io.github.dimipaun.besh.lang.Position;
import java.util.List;

/** The script AST. Every node carries its start {@link Position} (F37). */
public sealed interface Node {

    Position position();

    record Script(List<Node> statements, Position position) implements Node {}

    enum ListOp { SEQUENCE, AND, OR }

    /** {@code left op right}: {@code ;} or newline, {@code &&}, {@code ||}. Left-associative. */
    record ListNode(Node left, ListOp op, Node right, Position position) implements Node {}

    record Pipeline(List<Node> elements, Position position) implements Node {}

    /** The name is a literal (F43); arguments are words. */
    record Command(String name, List<Word> args, List<Redirect> redirects, Position position) implements Node {}

    enum RedirectKind { IN, OUT }

    /** {@code local} is true for {@code > @path} (D11); a plain {@code > name} is a server object. */
    record Redirect(RedirectKind kind, boolean local, Word target, Position position) implements Node {}

    record Assignment(String name, Word value, Position position) implements Node {}

    /** {@code elif} nests an If in {@code orElse}; {@code orElse} may be null. */
    record If(Node condition, Script then, Script orElse, Position position) implements Node {}

    record For(String variable, List<Word> items, Script body, Position position) implements Node {}

    record While(Node condition, Script body, Position position) implements Node {}

    /** A word is a sequence of parts that concatenate. */
    record Word(List<WordPart> parts, Position position) implements Node {}

    sealed interface WordPart extends Node {}

    record Literal(String text, Position position) implements WordPart {}

    record SingleQuoted(String text, Position position) implements WordPart {}

    record DoubleQuoted(List<WordPart> parts, Position position) implements WordPart {}

    /** {@code $name} or {@code $name.field.sub}; {@code fields} is empty for a plain variable. */
    record Variable(String name, List<String> fields, Position position) implements WordPart {}

    /** {@code ${...}}; {@code expression} is the raw text between the braces. */
    record BracedVariable(String expression, Position position) implements WordPart {}

    record CommandSubstitution(Script body, Position position) implements WordPart {}

    /** {@code ...operand}. */
    record Spread(WordPart operand, Position position) implements WordPart {}

    /** {@code @path}; the path is literal (F43). */
    record PathRef(String path, Position position) implements WordPart {}

    record RecordLiteral(List<Entry> entries, Position position) implements WordPart {}

    record Entry(Word key, Word value, Position position) implements Node {}

    record ListLiteral(List<Word> items, Position position) implements WordPart {}

    /** A {@code { ... }} block, as taken by {@code each} (F41). */
    record Block(Script body, Position position) implements WordPart {}
}
