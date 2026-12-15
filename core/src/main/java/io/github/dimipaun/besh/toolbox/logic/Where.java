package io.github.dimipaun.besh.toolbox.logic;

import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.ShellCommand;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** Alias for {@code grep --where EXPR}. */
@Command(name = "where", description = "Pass records for which a field expression is true; status 1 if none were")
@Accepts(InputKind.RECORDS)
@Emits(OutputKind.RECORDS)
public class Where implements ShellCommand {
    @Option(names = {"-q", "--quiet"}, description = "Print nothing; report through the status only")
    boolean quiet;

    @Parameters(arity = "1", paramLabel = "EXPR", description = "A filter expression, such as 'role == $owner.role'")
    String expr;

    @Override
    public int run(Input in, Output out, Context ctx) {
        try {
            return Grep.filter(in, out, ctx, expr, quiet);
        } catch (IllegalStateException | IllegalArgumentException e) {
            out.err("where: " + e.getMessage());
            return 2;
        }
    }
}
