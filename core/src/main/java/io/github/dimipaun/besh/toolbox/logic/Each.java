package io.github.dimipaun.besh.toolbox.logic;

import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Block;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import java.util.Map;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code each { ... }}: runs the block once per record, bound to {@code $it}; the block's output continues down the pipe. */
@Command(name = "each", description = "Run a block once per record, with the record bound to $it")
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public class Each implements ShellCommand {
    @Option(names = {"-v", "--var"}, defaultValue = "it", description = "The variable name to bind (default: it)")
    String var;

    @Parameters(arity = "0..1", paramLabel = "BLOCK", description = "The block to run")
    String placeholder; // picocli sees the fixed string {block}; the typed Block comes from rawArgs

    @Override
    public int run(Input in, Output out, Context ctx) {
        Block block = ctx.rawArgs().stream().filter(Block.class::isInstance).map(Block.class::cast).findFirst().orElse(null);
        if (block == null) {
            out.err("each: needs a { ... } block");
            return 2;
        }
        boolean[] done = {false};
        Output guarded = new Output() {
            @Override public boolean emit(Record r) {
                return keep(out.emit(r));
            }

            @Override public boolean print(String line) {
                return keep(out.print(line));
            }

            @Override public void err(String message) {
                out.err(message);
            }

            private boolean keep(boolean downstreamWants) {
                done[0] |= !downstreamWants;
                return downstreamWants;
            }
        };
        int status = 0;
        for (Record r = in.read(); r != null && !done[0] && !ctx.isCancelled(); r = in.read()) {
            status = ctx.runBlock(block, Map.of(var, r.isText() ? r.line() : r.fields()), guarded);
        }
        return ctx.isCancelled() ? Grep.STOPPED : status; // 124 as for the time limit: T8 has no separate cancel status
    }
}
