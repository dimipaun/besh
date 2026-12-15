package io.github.dimipaun.besh.engine.plan;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.Limits;
import java.lang.reflect.Proxy;
import java.util.*;

/** Hand-built ASTs and fakes; the parser (T7) is not a dependency of this task. */
final class Fx {
    private Fx() {}

    private static int col = 1;

    /** Restarts positions; call from {@code @BeforeEach} so they never depend on test order. */
    static void reset() { col = 1; }

    static Position pos() { return new Position(col, 1, col++); }

    static Command cmd(String name, Word... args) {
        return new Command(name, List.of(args), List.of(), pos());
    }

    static Word word(WordPart... parts) { return new Word(List.of(parts), pos()); }

    static Word lit(String s) { return word(new Literal(s, pos())); }

    static Word sub(Node... statements) {
        return word(new CommandSubstitution(new Script(List.of(statements), pos()), pos()));
    }

    static Word block(Node... statements) {
        return word(new Block(new Script(List.of(statements), pos()), pos()));
    }

    static Pipeline pipe(Node... elements) { return new Pipeline(List.of(elements), pos()); }

    static Script script(Node... statements) { return new Script(List.of(statements), pos()); }

    static RecordLiteral recordLiteral() { return new RecordLiteral(List.of(), pos()); }

    static CommandInfo info(String name, InputKind in, OutputKind out, String confirm) {
        return new CommandInfo(name, List.of(), in, out, Optional.ofNullable(confirm));
    }

    static CommandRegistry registry(CommandInfo... infos) {
        Map<String, CommandInfo> m = new LinkedHashMap<>();
        for (CommandInfo i : infos) m.put(i.name(), i);
        return new CommandRegistry() {
            public Collection<CommandInfo> commands() { return m.values(); }
            public Optional<CommandInfo> find(String name) { return Optional.ofNullable(m.get(name)); }
            public ShellCommand instantiate(String name, List<Object> args) { throw new UnsupportedOperationException(); }
        };
    }

    /** Allows exactly the named commands, and records every name it was asked about. */
    static Authorizer allow(Set<String> allowed, List<String> asked) {
        return new Authorizer() {
            public boolean mayRun(String user, String command) { asked.add(command); return allowed.contains(command); }
            public boolean mayRun(String user, String command, List<Object> args) { return false; }
        };
    }

    static Limits limits(int maxPipelineDepth) {
        return (Limits) Proxy.newProxyInstance(Limits.class.getClassLoader(), new Class<?>[] {Limits.class},
                (p, m, a) -> {
                    if (m.getName().equals("maxPipelineDepth")) return maxPipelineDepth;
                    throw new UnsupportedOperationException(m.getName());
                });
    }

    static Planner planner(Set<String> allowed, CommandInfo... infos) {
        return new Planner(registry(infos), allow(allowed, new ArrayList<>()), limits(8));
    }
}
