package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/** Emits the lines of staged objects. It never touches the server filesystem (D22). */
@Command(name = "cat", description = "Print the lines of staged objects")
@Accepts(InputKind.NONE)
@Emits(OutputKind.TEXT)
public class Cat implements ShellCommand {
    // The staged-object name allowlist; anything else (a path, "..", a leading dot) never reaches the stager.
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9._-]{0,127}");

    @Parameters(arity = "1..*", paramLabel = "OBJECT")
    String[] names;

    @Override
    public int run(Input in, Output out, Context ctx) {
        for (String name : names) {
            if (!NAME.matcher(name).matches()) {
                out.err("cat: '" + name + "' is not a staged object; only uploaded files can be read");
                return 1;
            }
            try (var r = new BufferedReader(new InputStreamReader(ctx.staged().open(name), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null;) {
                    if (ctx.isCancelled() || !out.print(line)) return 0;
                }
            } catch (IOException e) {
                out.err("cat: " + name + ": no such staged object");
                return 1;
            }
        }
        return 0;
    }
}
