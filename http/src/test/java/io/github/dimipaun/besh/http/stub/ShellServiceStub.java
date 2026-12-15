package io.github.dimipaun.besh.http.stub;

import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ResultSink;
import io.github.dimipaun.besh.api.ShellService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Canned {@link ShellService} answering exactly the scripts of the protocol fixtures (docs/protocol/fixtures).
 * It matches script text, not grammar; only RequestFixturesTest may import it, and I1 deletes it.
 */
public class ShellServiceStub implements ShellService {

    private static final List<String> DENIED = List.of("drop-db", "frobnicate");
    private static final List<String> FILES = List.of("./users.csv", "./old.csv");

    @Override
    public Prepared prepare(String user, String script, Map<String, Object> vars, Map<String, String> files,
            Set<String> flags, boolean confirmed) {
        if (script.contains("'oops")) { // a parse error comes first: denial needs a parsed script (api.md, ShellService.prepare)
            return new Prepared.Invalid("unterminated single quote", 1, script.indexOf('\'') + 1);
        }
        List<String> denied = DENIED.stream().filter(script::contains).toList();
        if (!denied.isEmpty()) {
            return new Prepared.Denied(denied); // before any 428 (F50)
        }
        List<Item> items = new ArrayList<>();
        for (String f : FILES) {
            if (script.contains("@" + f) && !files.containsKey(f)) {
                items.add(new Item(Item.Kind.UPLOAD, f, null));
            }
        }
        if (script.contains("$limit") && flags.contains("nounset") && !vars.containsKey("limit")) {
            items.add(new Item(Item.Kind.VARIABLE, "limit", null));
        }
        if (items.isEmpty() && script.contains("purge") && !confirmed) { // confirm only once nothing else is missing (F38)
            items.add(new Item(Item.Kind.CONFIRM, "purge", "Delete every listed user?"));
        }
        return items.isEmpty() ? new Prepared.Ready() : new Prepared.Missing(items);
    }

    @Override
    public void run(String user, String script, Map<String, Object> vars, Map<String, String> files, Set<String> flags,
            boolean confirmed, ResultSink sink) {
        if (!(prepare(user, script, vars, files, flags, confirmed) instanceof Prepared.Ready)) {
            throw new IllegalStateException("run needs a Ready script: " + script);
        }
        if (script.contains("slow-count")) {
            for (int n = 1; sink.record(Record.of("n", n)) && !Thread.currentThread().isInterrupted(); n++) {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return; // cancelled: no end, as the client is gone
        }
        if (script.contains("purge")) {
            sink.record(Record.of("purged", 2));
        } else if (script.contains("> @./out.json")) {
            if (!"/dev/null".equals(files.get("./out.json"))) {
                sink.file("./out.json", "https://stub.example/download/abc123");
            }
        } else if (script.startsWith("cat @./users.csv") || script.startsWith("users")) {
            int limit = vars.get("limit") instanceof Number n ? n.intValue() : 2;
            List<Record> users = List.of(Record.of("name", "alice", "role", "admin"),
                    Record.of("name", "bob", "role", "viewer"));
            users.stream().limit(limit).forEach(sink::record);
            if (script.contains("$limit") && limit == 2) {
                sink.error("warning: carol has no role");
            }
        }
        sink.end(0, new LinkedHashMap<>(vars));
    }

    @Override
    public Completion complete(String user, String line, int cursor, Map<String, Object> vars) {
        if (cursor > 0 && line.charAt(cursor - 1) == '@') {
            return new Completion(List.of(), true);
        }
        return new Completion("ca".equals(line.substring(0, cursor)) ? List.of(new Candidate("cat", "Read a staged file"))
                : List.of(), false);
    }
}
