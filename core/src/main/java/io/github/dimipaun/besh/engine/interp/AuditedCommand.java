package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.expr.ExpressionEvaluationException;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.util.RegexBudgetExceeded;
import io.github.dimipaun.besh.util.SizeBudgetExceeded;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Audits each command (D10) and turns unchecked failures into a failed status with fixed text, never the message. */
final class AuditedCommand implements ShellCommand {
    private final ShellCommand delegate;
    private final Auditor auditor;
    private final String user;
    private final String name;
    private final List<Object> args;
    private final Position pos;

    AuditedCommand(ShellCommand delegate, Auditor auditor, String user, String name, List<Object> args, Position pos) {
        this.delegate = delegate;
        this.auditor = auditor;
        this.user = user;
        this.name = name;
        this.args = args;
        this.pos = pos;
    }

    @Override
    public int run(Input in, Output out, Context ctx) {
        Instant start = null;
        long t0 = 0;
        int status = 1;
        try {
            start = Instant.now(); // inside the try: an overflow here is still the fixed refusal and still audited
            t0 = System.nanoTime();
            status = delegate.run(in, out, ctx);
        } catch (ExpressionEvaluationException e) {
            out.err(pos + ": " + name + ": expression limit, deadline or cancellation");
        } catch (RegexBudgetExceeded e) {
            out.err(pos + ": " + name + ": regex budget exceeded");
        } catch (SizeBudgetExceeded e) {
            throw e; // audited (status 1) in the finally; the executor fails the run with the fixed size text
        } catch (StackOverflowError e) { // a host command that recurses (runBlock) can overflow before the depth cap: same fixed refusal
            out.err(pos + ": " + name + ": nested too deeply");
        } catch (RuntimeException e) {
            out.err(pos + ": " + name + ": command failed");
        } finally {
            auditor.command(new Auditor.CommandEntry(start != null ? start : Instant.now(), user, name, args, status, start == null ? Duration.ZERO : Duration.ofNanos(System.nanoTime() - t0)));
        }
        return status;
    }
}
