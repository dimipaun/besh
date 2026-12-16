package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.api.CommandInfo;
import io.github.dimipaun.besh.api.CommandRegistry;
import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Executor;
import io.github.dimipaun.besh.api.Input;
import io.github.dimipaun.besh.api.InputKind;
import io.github.dimipaun.besh.api.Output;
import io.github.dimipaun.besh.api.OutputKind;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.api.ShellCommand;
import io.github.dimipaun.besh.lang.Position;
import io.github.dimipaun.besh.lang.ast.Node;
import io.github.dimipaun.besh.lang.ast.Node.*;
import io.github.dimipaun.besh.security.DefaultLimits;
import io.github.dimipaun.besh.spi.Auditor;
import io.github.dimipaun.besh.spi.Authorizer;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import io.github.dimipaun.besh.staging.InMemoryFileStager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Fake registry, executor, authorizer, auditor and stager, plus hand-built AST helpers (no parser, no T8). */
final class Kit {
    interface Body { int run(Input in, Output out, Context ctx, List<Object> args); }

    // the engine appends from several threads (concurrent blocks, each, pipeline stages): plain ArrayLists lose or throw
    final List<String> lines = Collections.synchronizedList(new ArrayList<>());
    final List<Record> records = Collections.synchronizedList(new ArrayList<>());
    final List<String> errs = Collections.synchronizedList(new ArrayList<>());
    final List<String> ran = Collections.synchronizedList(new ArrayList<>());          // "name args" per executed command
    final List<String> authChecks = Collections.synchronizedList(new ArrayList<>());   // "user:name args" per run-time check
    final Set<String> denied = new HashSet<>();
    final List<Auditor.CommandEntry> audit = Collections.synchronizedList(new ArrayList<>());
    final List<String> stagerCalls = Collections.synchronizedList(new ArrayList<>());
    final Map<String, Body> bodies = new HashMap<>();
    final Map<String, InputKind> accepts = new HashMap<>();
    volatile java.util.concurrent.CountDownLatch gate; // a test holds openForReading here
    Limits limits = DefaultLimits.defaults();
    InMemoryFileStager real = new InMemoryFileStager(new byte[32], limits, "http://x", Duration.ofMinutes(5), Clock.systemUTC());

    Kit() {
        def("echo", (in, out, ctx, a) -> { a.forEach(x -> out.print(String.valueOf(x))); return 0; });
        def("rec", (in, out, ctx, a) -> { out.emit(Record.of("args", a)); return 0; });
        def("cat", (in, out, ctx, a) -> { for (Record r = in.read(); r != null; r = in.read()) out.emit(r); return 0; });
        def("true", (in, out, ctx, a) -> 0);
        def("false", (in, out, ctx, a) -> 1);
        def("boom", (in, out, ctx, a) -> { throw new IllegalStateException("secret-detail"); });
    }

    Kit def(String name, Body b) { bodies.put(name, b); return this; }

    final CommandRegistry registry = new CommandRegistry() {
        public Collection<CommandInfo> commands() { return List.of(); }
        public Optional<CommandInfo> find(String n) {
            return bodies.containsKey(n) ? Optional.of(new CommandInfo(n, List.of(), accepts.getOrDefault(n, InputKind.ANY), OutputKind.ANY, Optional.empty())) : Optional.empty();
        }
        public ShellCommand instantiate(String n, List<Object> args) {
            return (in, out, ctx) -> { ran.add(n + " " + args); return bodies.get(n).run(in, out, ctx, args); };
        }
    };

    /** Runs stages one after another, each stage's records feeding the next. */
    final Executor executor = (stages, out, pipefail) -> {
        List<Record> feed = List.of();
        int status = 0, first = 0;
        for (int i = 0; i < stages.size(); i++) {
            boolean last = i == stages.size() - 1;
            List<Record> produced = new ArrayList<>();
            Output o = last ? out : new Output() {
                public boolean emit(Record r) { produced.add(r); return true; }
                public boolean print(String l) { produced.add(Record.text(l)); return true; }
                public void err(String m) { out.err(m); }
            };
            Iterator<Record> it = feed.iterator();
            Input in = new Input() {
                public Record read() { return it.hasNext() ? it.next() : null; }
                public String readLine() { Record r = read(); return r == null ? null : r.isText() ? r.line() : r.fields().toString(); }
            };
            status = stages.get(i).command().run(in, o, stages.get(i).context());
            if (first == 0) first = status;
            feed = produced;
        }
        return pipefail ? first : status;
    };

    final Authorizer authorizer = new Authorizer() {
        public boolean mayRun(String user, String c) { return !denied.contains(c); }
        public boolean mayRun(String user, String c, List<Object> args) {
            authChecks.add(user + ":" + c + " " + args);
            return !denied.contains(c);
        }
    };

    final Auditor auditor = new Auditor() {
        public void request(RequestEntry e) { }
        public void command(CommandEntry e) { audit.add(e); }
    };

    final FileStager stager = new FileStager() {
        public Target mintUpload(String u) { return real.mintUpload(u); }
        public Target mintDownload(String u, String n) { return real.mintDownload(u, n); }
        public boolean validate(String u, Direction d, String h) { return real.validate(u, d, h); }
        public InputStream openForReading(String u, String h) throws IOException { stagerCalls.add("openForReading"); if (gate != null) { try { gate.await(); } catch (InterruptedException e) { throw new IOException(e); } } return real.openForReading(u, h); }
        public OutputStream createForWriting(String u, String n) throws IOException { stagerCalls.add("create:" + n); return real.createForWriting(u, n); }
        public InputStream open(String u, String n) throws IOException { stagerCalls.add("open:" + n); return real.open(u, n); }
        public List<String> names(String u) { return real.names(u); }
        public void delete(String u, String n) { real.delete(u, n); }
        public void storeUpload(String h, InputStream b) throws IOException { real.storeUpload(h, b); }
        public InputStream openDownload(String h) throws IOException { return real.openDownload(h); }
    };

    final Output out = new Output() {
        public boolean emit(Record r) { records.add(r); return true; }
        public boolean print(String l) { lines.add(l); return true; }
        public void err(String m) { errs.add(m); }
    };

    Interpreter interpreter() { return new Interpreter(registry, executor, stager, authorizer, auditor, limits); }

    Interpreter.Result run(Node... statements) { return run(Map.of(), Set.of(), statements); }

    Interpreter.Result run(Map<String, Object> vars, Set<String> flags, Node... statements) {
        return run(vars, Map.of(), flags, statements);
    }

    Interpreter.Result run(Map<String, Object> vars, Map<String, String> files, Set<String> flags, Node... statements) {
        return interpreter().run(new Script(List.of(statements), pos()),
                new Interpreter.Request("alice", vars, files, flags, Instant.now().plus(Duration.ofMinutes(1)), () -> false), out);
    }

    /** Uploads {@code content} and returns its handle, as the protocol layer would for a File header. */
    String upload(String content) throws IOException {
        FileStager.Target t = real.mintUpload("alice");
        real.storeUpload(t.handle(), new java.io.ByteArrayInputStream(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return t.handle();
    }

    // ---- AST helpers ----
    private static int col = 1;
    static Position pos() { return new Position(col, 1, col++); }
    static Word word(WordPart... p) { return new Word(List.of(p), pos()); }
    static Word lit(String s) { return word(new Literal(s, pos())); }
    static Word sq(String s) { return word(new SingleQuoted(s, pos())); }
    static Word var(String name, String... fields) { return word(new Variable(name, List.of(fields), pos())); }
    static Word spread(String name) { return word(new Spread(new Variable(name, List.of(), pos()), pos())); }
    static Word dq(WordPart... p) { return word(new DoubleQuoted(List.of(p), pos())); }
    static WordPart v(String name, String... fields) { return new Variable(name, List.of(fields), pos()); }
    static WordPart l(String s) { return new Literal(s, pos()); }
    static Word path(String p) { return word(new PathRef(p, pos())); }
    static Word subst(Node... st) { return word(new CommandSubstitution(new Script(List.of(st), pos()), pos())); }
    static Word block(Node... st) { return word(new Block(new Script(List.of(st), pos()), pos())); }
    static Command cmd(String name, Word... args) { return new Command(name, List.of(args), List.of(), pos()); }
    static Command cmd(String name, List<Redirect> r, Word... args) { return new Command(name, List.of(args), r, pos()); }
    static Redirect out(String target, boolean local) { return new Redirect(RedirectKind.OUT, local, local ? word(new PathRef(target, pos())) : lit(target), pos()); }
    static Redirect in(String target, boolean local) { return new Redirect(RedirectKind.IN, local, local ? word(new PathRef(target, pos())) : lit(target), pos()); }
    static Pipeline pipe(Node... els) { return new Pipeline(List.of(els), pos()); }
    static Pipeline p(String name, Word... args) { return pipe(cmd(name, args)); }
    static Assignment set(String n, Word v) { return new Assignment(n, v, pos()); }
    static Script script(Node... st) { return new Script(List.of(st), pos()); }
    static ListNode and(Node a, Node b) { return new ListNode(a, ListOp.AND, b, pos()); }
    static ListNode or(Node a, Node b) { return new ListNode(a, ListOp.OR, b, pos()); }
    static ListNode seq(Node a, Node b) { return new ListNode(a, ListOp.SEQUENCE, b, pos()); }
}
