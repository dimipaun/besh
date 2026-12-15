package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/** Chops a string on whitespace, or on a literal delimiter, emitting one text line per piece. */
@Command(name = "split", description = "split [DELIMITER] STRING: chop STRING on whitespace or on DELIMITER")
@Accepts(InputKind.NONE)
@Emits(OutputKind.TEXT)
public class Split implements ShellCommand {
    @Parameters(arity = "1..2", paramLabel = "[DELIMITER] STRING")
    String[] args;

    @Override
    public int run(Input in, Output out, Context ctx) {
        String[] parts;
        if (args.length == 1) {
            String s = args[0].strip();
            parts = s.isEmpty() ? new String[0] : s.split("\\s+");
        } else {
            if (args[0].isEmpty()) {
                out.err("split: the delimiter must not be empty");
                return 2;
            }
            parts = args[1].split(java.util.regex.Pattern.quote(args[0]), -1);
        }
        for (String p : parts) {
            if (!out.print(p)) break;
        }
        return 0;
    }
}
