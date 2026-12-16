package io.github.dimipaun.besh.e2e;

import io.github.dimipaun.besh.Shell;
import io.github.dimipaun.besh.ShellBuilder;
import io.github.dimipaun.besh.api.Accepts;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Emits;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.security.AllowListAuthorizer;
import io.github.dimipaun.besh.spi.Auditor;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** Host commands, a recording sink and auditor, and a shell builder shared by the end-to-end tests. */
final class E2e {
    static final String USER = "alice";
    static final List<List<Object>> AUDIT_LOG_CALLS = new CopyOnWriteArrayList<>();

    private E2e() {
    }

    @Command(name = "list-users")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.RECORDS)
    public static class ListUsers implements ShellCommand {
        @Option(names = "--role") String role;

        @Override
        public int run(Input in, Output out, Context ctx) {
            for (Record r : List.of(Record.of("name", "alice", "role", "admin"), Record.of("name", "bob", "role", "viewer"))) {
                if (role != null && !role.equals(r.fields().get("role"))) continue;
                if (!out.emit(r)) break;
            }
            return 0;
        }
    }

    /** Records what it was called with, so a test sees the resolved arguments. */
    @Command(name = "audit-log")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.NONE)
    public static class AuditLog implements ShellCommand {
        @picocli.CommandLine.Parameters(arity = "0..*") List<String> ids;

        @Override
        public int run(Input in, Output out, Context ctx) {
            AUDIT_LOG_CALLS.add(ids == null ? List.of() : List.copyOf(ids));
            return 0;
        }
    }

    /** Stand-in for the host's {@code date}. */
    @Command(name = "date")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.TEXT)
    public static class Date implements ShellCommand {
        @Override
        public int run(Input in, Output out, Context ctx) {
            out.print("2026-01-01");
            return 0;
        }
    }

    /** Fails loudly if it ever runs. */
    @Command(name = "secret")
    @Accepts(InputKind.NONE)
    @Emits(OutputKind.NONE)
    public static class Secret implements ShellCommand {
        static final java.util.concurrent.atomic.AtomicInteger RUNS = new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public int run(Input in, Output out, Context ctx) {
            RUNS.incrementAndGet();
            return 0;
        }
    }

    static ShellBuilder builder() {
        return Shell.builder().command(ListUsers.class).command(AuditLog.class).command(Date.class).command(Secret.class)
                .authorizer(AllowListAuthorizer.of("list-users", "audit-log", "date", "echo", "cat", "t2r", "grep", "head",
                        "select", "split", "count", "each"));
    }

    static Shell shell() {
        return builder().build();
    }

    static Map<String, Object> vars() {
        return Map.of();
    }

    static ByteArrayInputStream bytes(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    static Sink run(Shell shell, String script) {
        return run(shell, script, Map.of(), Map.of(), Set.of());
    }

    static Sink run(Shell shell, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags) {
        Sink s = new Sink();
        shell.run(USER, script, vars, files, flags, false, s);
        return s;
    }

    static final class Sink implements ResultSink {
        final List<Record> records = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final List<String> files = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        int ends;
        int status = -1;
        Map<String, Object> vars;

        @Override public boolean record(Record r) { records.add(r); events.add("record"); return true; }
        @Override public void error(String m) { errors.add(m); events.add("error"); }
        @Override public void file(String n, String u) { files.add(n + "=" + u); events.add("file"); }
        @Override public void end(int st, Map<String, Object> v) { ends++; status = st; vars = v; events.add("end"); }

        List<Map<String, Object>> fields() {
            return records.stream().map(r -> r.isText() ? Map.<String, Object>of("line", r.line()) : r.fields()).toList();
        }
    }

    static final class Audit implements Auditor {
        final List<RequestEntry> requests = new CopyOnWriteArrayList<>();
        final List<CommandEntry> commands = new CopyOnWriteArrayList<>();

        @Override public void request(RequestEntry e) { requests.add(e); }
        @Override public void command(CommandEntry e) { commands.add(e); }
    }
}
