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
import io.github.dimipaun.besh.expr.ExpressionEvaluationException;
import io.github.dimipaun.besh.util.RegexBudgetExceeded;
import io.github.dimipaun.besh.util.RegexGuard;
import io.github.dimipaun.besh.util.RegexSyntaxException;
import io.github.dimipaun.besh.util.SafeRegex;
import java.time.Instant;
import java.util.function.Predicate;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * {@code grep PATTERN} matches each record's compact JSON; {@code grep --where EXPR} evaluates a field expression.
 *
 * <p>Status: 0 if anything matched, 1 if nothing did, 2 for a bad pattern, a record longer than the regex input limit
 * (fail closed: the run stops, no line is silently skipped) or a pattern too complex for the engine, and 124 when the
 * execution deadline passed or the run was cancelled. T8 defines 124 for the time limit only, so cancel shares it, as
 * in the filter commands; the error message tells them apart.
 */
@Command(name = "grep", description = "Pass records that match a pattern or a --where expression; status 1 if none did")
@Accepts(InputKind.ANY)
@Emits(OutputKind.ANY)
public class Grep implements ShellCommand {
    @Option(names = {"-q", "--quiet"}, description = "Print nothing; report through the status only")
    boolean quiet;

    @Option(names = "--where", description = "A filter expression over fields, such as 'role == $owner.role'")
    String where;

    @Parameters(arity = "0..1", paramLabel = "PATTERN", description = "A regular expression (RE2 syntax: no backreferences, lookaround or possessive quantifiers; repeat counts up to 1000; named groups as (?P<name>...)) matched against the record text")
    String pattern;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public int run(Input in, Output out, Context ctx) {
        if ((where == null) == (pattern == null)) {
            out.err("grep: give either a PATTERN or --where EXPR");
            return 2;
        }
        return guarded("grep", out, () -> where != null ? filter(in, out, ctx, where, quiet) : search(in, out, ctx));
    }

    /** Status for a deadline or a cancel; one value, as in the filter commands (T8 defines no separate cancel status). */
    static final int STOPPED = 124;

    /** Runs a command body and maps its failures to a status and a fixed-text error that never echoes the pattern. */
    static int guarded(String name, Output out, java.util.function.IntSupplier body) {
        try {
            return body.getAsInt();
        } catch (RegexSyntaxException e) {
            out.err(name + ": invalid regular expression (RE2 syntax: no backreferences, lookaround or possessive quantifiers; at most 4096 characters)");
            return 2;
        } catch (RegexBudgetExceeded e) {
            return budget(name, out, e.reason());
        } catch (ExpressionEvaluationException e) {
            // Fixed text only: the engine's message may carry regex detail. Only the budget cause or its two
            // fixed messages tell the reasons apart; anything else is a bad field-valued pattern.
            if (e.getCause() instanceof RegexBudgetExceeded b) {
                return budget(name, out, b.reason());
            }
            if ("cancelled".equals(e.getMessage())) {
                return budget(name, out, RegexBudgetExceeded.Reason.CANCELLED);
            }
            if ("deadline exceeded".equals(e.getMessage())) {
                return budget(name, out, RegexBudgetExceeded.Reason.DEADLINE);
            }
            out.err(name + ": invalid pattern in expression");
            return 2;
        } catch (IllegalStateException | IllegalArgumentException e) {
            out.err(name + ": " + e.getMessage());
            return 2;
        }
    }

    private static int budget(String name, Output out, RegexBudgetExceeded.Reason reason) {
        switch (reason) {
            case DEADLINE -> {
                out.err(name + ": deadline exceeded");
                return STOPPED;
            }
            case CANCELLED -> {
                out.err(name + ": cancelled");
                return STOPPED;
            }
            case TOO_LONG -> out.err(name + ": record too long to match");
            default -> out.err(name + ": regular expression too complex for this input");
        }
        return 2;
    }

    /** The expression commands compare against the deadline; a context without one is a host bug, not an NPE. */
    static void requireDeadline(Context ctx) {
        if (ctx.deadline() == null) {
            throw new IllegalStateException("no execution deadline in the context");
        }
    }

    /** Passes the records the expression accepts; shared with {@link Where}. */
    static int filter(Input in, Output out, Context ctx, String expr, boolean quiet) {
        requireDeadline(ctx);
        Predicate<Record> p = ctx.expressions().compile(expr, ctx.variables());
        return scan(in, out, ctx, quiet, p::test);
    }

    private int search(Input in, Output out, Context ctx) {
        SafeRegex p = SafeRegex.compile(pattern, 0); // once per run, before any record is read
        int max = ctx.limits().maxRegexInputLength();
        return scan(in, out, ctx, quiet, r -> RegexGuard.find(p, text(r), ctx.deadline(), ctx::isCancelled, max));
    }

    private static int scan(Input in, Output out, Context ctx, boolean quiet, Predicate<Record> match) {
        boolean any = false;
        for (Record r = in.read(); r != null && !ctx.isCancelled(); r = in.read()) {
            if (Instant.now().isAfter(ctx.deadline())) {
                out.err("deadline exceeded");
                return STOPPED;
            }
            if (match.test(r)) {
                any = true;
                if (quiet || !out.emit(r)) {
                    break; // -q needs only the first match; do not drain upstream
                }
            }
        }
        if (!any && ctx.isCancelled()) {
            out.err("cancelled");
            return STOPPED;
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
