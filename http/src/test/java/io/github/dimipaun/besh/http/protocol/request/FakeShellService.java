package io.github.dimipaun.besh.http.protocol.request;

import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** A scriptable {@link ShellService} that records what the handler passed it. */
final class FakeShellService implements ShellService {
    record Call(String user, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            boolean confirmed) {
    }

    Function<Call, Prepared> prepare = c -> new Prepared.Ready();
    Completion completion = new Completion(List.of(), false);
    volatile Call lastPrepare;
    volatile Call lastRun;
    volatile String lastCompleteUser;
    volatile String lastCompleteLine;
    volatile int lastCompleteCursor = -1;
    volatile RuntimeException runFailure;
    volatile Throwable sneakyRun; // thrown without a throws clause, as the Shell's sneaky rethrow does
    volatile Throwable sneakyPrepare;
    volatile Throwable sneakyComplete;
    volatile Runnable onRun = () -> { };
    int prepareCalls;
    int completeCalls;

    @Override
    public Prepared prepare(String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags, boolean confirmed) {
        prepareCalls++;
        if (sneakyPrepare != null) {
            FakeShellService.<RuntimeException>sneaky(sneakyPrepare);
        }
        lastPrepare = new Call(user, script, vars, files, flags, confirmed);
        return prepare.apply(lastPrepare);
    }

    @Override
    public void run(String user, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            boolean confirmed, ResultSink sink) {
        lastRun = new Call(user, script, vars, files, flags, confirmed);
        onRun.run();
        if (sneakyRun != null) {
            FakeShellService.<RuntimeException>sneaky(sneakyRun);
        }
        if (runFailure != null) {
            throw runFailure;
        }
        sink.end(0, vars);
    }

    @Override
    public Completion complete(String user, String line, int cursor, Map<String, Object> vars) {
        completeCalls++;
        if (sneakyComplete != null) {
            FakeShellService.<RuntimeException>sneaky(sneakyComplete);
        }
        lastCompleteUser = user;
        lastCompleteLine = line;
        lastCompleteCursor = cursor;
        return completion;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void sneaky(Throwable t) throws T {
        throw (T) t;
    }
}
