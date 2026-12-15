package io.github.dimipaun.besh.toolbox.logic;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import java.time.Instant;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code grep PATTERN} matches each record's compact JSON; {@code grep --where EXPR} evaluates a field expression. */
@Command(name = "grep", description = "Pass records that match a pattern or a --where expression; status 1 if none did")
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public class Grep implements ShellCommand {
    @Option(names = {"-q", "--quiet"}, description = "Print nothing; report through the status only")
    boolean quiet;

    @Option(names = "--where", description = "A filter expression over fields, such as 'role == $owner.role'")
    String where;

    @Parameters(arity = "0..1", paramLabel = "PATTERN", description = "A regular expression matched against the record text")
    String pattern;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public int run(Input in, Output out, Context ctx) {
        if ((where == null) == (pattern == null)) {
            out.err("grep: give either a PATTERN or --where EXPR");
            return 2;
        }
        try {
            return where != null ? filter(in, out, ctx, where, quiet) : search(in, out, ctx);
        } catch (IllegalStateException | IllegalArgumentException e) {
            out.err("grep: " + e.getMessage());
            return 2;
        }
    }

    /** Passes the records the expression accepts; shared with {@link Where}. */
    static int filter(Input in, Output out, Context ctx, String expr, boolean quiet) {
        Predicate<Record> p = ctx.expressions().compile(expr, ctx.variables());
        return scan(in, out, ctx, quiet, p::test);
    }

    private int search(Input in, Output out, Context ctx) {
        Pattern p = Pattern.compile(pattern);
        int max = ctx.limits().maxRegexInputLength();
        return scan(in, out, ctx, quiet, r -> {
            String line = text(r);
            if (line.length() > max) {
                throw new IllegalStateException("record too long to match (" + line.length() + " > " + max + " characters)");
            }
            return p.matcher(new DeadlineCharSequence(line, ctx)).find();
        });
    }

    private static int scan(Input in, Output out, Context ctx, boolean quiet, Predicate<Record> match) {
        boolean any = false;
        for (Record r = in.read(); r != null && !ctx.isCancelled(); r = in.read()) {
            if (Instant.now().isAfter(ctx.deadline())) {
                throw new IllegalStateException("deadline passed");
            }
            if (match.test(r)) {
                any = true;
                if (!quiet && !out.emit(r)) {
                    break;
                }
            }
        }
        return any ? 0 : 1;
    }

    // The same rendering Input.readLine gives: the line of a text record, else compact JSON.
    private static String text(Record r) {
        try {
            return r.isText() ? r.line() : JSON.writeValueAsString(r.fields());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot render record: " + e.getOriginalMessage(), e);
        }
    }
}
