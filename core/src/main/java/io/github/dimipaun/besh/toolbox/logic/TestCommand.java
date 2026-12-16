package io.github.dimipaun.besh.toolbox.logic;

import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import java.util.List;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/** {@code test EXPR}: evaluates a grep-style expression over the variables and reports through its status alone. */
@Command(name = "test", description = "Status 0 if the expression is true, 1 if false, 2 if it is malformed")
@Accepts(InputKind.NONE)
@Emits(OutputKind.NONE)
public class TestCommand implements ShellCommand {
    @Parameters(arity = "1..*", paramLabel = "EXPR", description = "An expression such as '$n > 3'; regex operators use the RE2 dialect (no backreferences, lookaround or possessive quantifiers)")
    List<String> expr;

    @Override
    public int run(Input in, Output out, Context ctx) {
        // An empty record: only $variables can carry values here.
        return Grep.guarded("test", out, () -> {
            Grep.requireDeadline(ctx);
            return ctx.expressions().compile(String.join(" ", expr), ctx.variables()).test(Record.of()) ? 0 : 1;
        });
    }
}
