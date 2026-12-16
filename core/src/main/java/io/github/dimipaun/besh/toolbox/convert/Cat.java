package io.github.dimipaun.besh.toolbox.convert;

import io.github.dimipaun.besh.api.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/**
 * Emits the lines of staged objects. It never touches the server filesystem (D22). A line longer than
 * {@code maxVariableBytes} is refused (status 1) before it is read whole.
 */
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
                out.err("cat: argument is not a staged object name");
                return 1;
            }
            java.io.InputStream is;
            try {
                is = ctx.staged().open(name);
            } catch (IOException e) {
                out.err("cat: " + name + ": no such staged object");
                return 1;
            }
            try (var r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                long max = ctx.limits().maxVariableBytes();
                var sb = new StringBuilder();
                boolean skipLf = false; // a line ends at \n, \r or \r\n, as BufferedReader.readLine does
                for (int c = r.read(); c != -1; c = r.read()) {
                    if (skipLf && c == '\n') {
                        skipLf = false;
                        continue;
                    }
                    skipLf = false;
                    if (c != '\n' && c != '\r') {
                        if (sb.length() >= max) {
                            out.err("cat: line exceeds the size limit");
                            return 1;
                        }
                        sb.append((char) c);
                        continue;
                    }
                    skipLf = c == '\r';
                    if (ctx.isCancelled()) return ConvertCommands.CANCELLED;
                    if (!out.print(sb.toString())) return 0;
                    sb.setLength(0);
                }
                if (sb.length() > 0 && !out.print(sb.toString())) return 0;
            } catch (IOException e) {
                out.err("cat: read error");
                return 1;
            }
        }
        return 0;
    }
}
