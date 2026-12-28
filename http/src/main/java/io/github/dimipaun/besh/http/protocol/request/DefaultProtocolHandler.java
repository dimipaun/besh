package io.github.dimipaun.besh.http.protocol.request;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimipaun.besh.api.Candidate;
import io.github.dimipaun.besh.api.Completion;
import io.github.dimipaun.besh.api.ShellService;
import io.github.dimipaun.besh.api.ShellService.Item;
import io.github.dimipaun.besh.api.ShellService.Prepared;
import io.github.dimipaun.besh.http.protocol.response.NdjsonEventWriter;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.http.wire.Missing;
import io.github.dimipaun.besh.http.wire.ProtocolHandler;
import io.github.dimipaun.besh.http.wire.ScriptRequest;
import io.github.dimipaun.besh.lang.parse.Background;
import io.github.dimipaun.besh.spi.Authenticator;
import io.github.dimipaun.besh.spi.Detacher;
import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.FileStager.Direction;
import io.github.dimipaun.besh.spi.Limits;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The request side of the Besh protocol (docs/protocol.md). It is the authentication, SSRF and CSRF boundary:
 * Origin and Content-Type first, then 401, a bad request id (400), 409, 429, 413, header and parse errors, denial (403), then 428.
 * It never dereferences a {@code File} value and never trusts a {@code Confirm} token it did not mint.
 */
public final class DefaultProtocolHandler implements ProtocolHandler {
    private static final String CONTENT_TYPE = "application/x-besh";
    private static final String REQUEST_ID = "Besh-Request-Id";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final ObjectMapper JSON = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);

    private final ShellService service;
    private final Authenticator authenticator;
    private final FileStager stager;
    private final Limits limits;
    private final EventSinkFactory sinks;
    private final RequestOptions options;
    private final OriginGuard origins;
    private final ConcurrencyGate gate;
    private final RequestIds ids;
    private final ConfirmToken tokens;
    private final HeaderParser parser;
    private final Consumer<String> log;
    private final Detacher detacher;

    /**
     * Creates the handler.
     *
     * @param service the engine
     * @param authenticator identifies the caller from transport credentials only
     * @param stager mints upload targets and validates handles
     * @param limits the request bounds
     * @param sinks builds the event writer of a 200 response
     * @param options the host settings
     */
    public DefaultProtocolHandler(ShellService service, Authenticator authenticator, FileStager stager, Limits limits,
            EventSinkFactory sinks, RequestOptions options) {
        this(service, authenticator, stager, limits, sinks, options, (Detacher) null);
    }

    /**
     * Creates the handler of a host that runs scripts in the background.
     *
     * @param service the engine
     * @param authenticator identifies the caller from transport credentials only
     * @param stager mints upload targets and validates handles
     * @param limits the request bounds
     * @param sinks builds the event writer of a 200 response
     * @param options the host settings
     * @param detacher takes the scripts sent with {@code Detach: true} or ending in {@code &}; null refuses both
     */
    public DefaultProtocolHandler(ShellService service, Authenticator authenticator, FileStager stager, Limits limits,
            EventSinkFactory sinks, RequestOptions options, Detacher detacher) {
        this(service, authenticator, stager, limits, sinks, options, detacher,
                m -> System.getLogger(DefaultProtocolHandler.class.getName()).log(System.Logger.Level.WARNING, m));
    }

    /**
     * Creates the handler with a diagnostic log.
     *
     * @param service the engine
     * @param authenticator identifies the caller from transport credentials only
     * @param stager mints upload targets and validates handles
     * @param limits the request bounds
     * @param sinks builds the event writer of a 200 response
     * @param options the host settings
     * @param log receives one line per swallowed engine failure: the exception class name only, never request data
     */
    public DefaultProtocolHandler(ShellService service, Authenticator authenticator, FileStager stager, Limits limits,
            EventSinkFactory sinks, RequestOptions options, Consumer<String> log) {
        this(service, authenticator, stager, limits, sinks, options, null, log);
    }

    DefaultProtocolHandler(ShellService service, Authenticator authenticator, FileStager stager, Limits limits,
            EventSinkFactory sinks, RequestOptions options, Detacher detacher, Consumer<String> log) {
        if (limits.maxOutputBytes() < NdjsonEventWriter.MIN_OUTPUT_BYTES) { // the writer would refuse it on every request
            throw new IllegalArgumentException("maxOutputBytes must be at least " + NdjsonEventWriter.MIN_OUTPUT_BYTES
                    + ", was " + limits.maxOutputBytes());
        }
        this.log = log;
        this.detacher = detacher;
        this.service = service;
        this.authenticator = authenticator;
        this.stager = stager;
        this.limits = limits;
        this.sinks = sinks;
        this.options = options;
        this.origins = new OriginGuard(options);
        this.gate = new ConcurrencyGate(limits.maxConcurrentRequestsPerUser(), limits.maxConcurrentRequests());
        this.ids = new RequestIds(options.clock(), RequestIds.MAX);
        this.tokens = new ConfirmToken(options.confirmKey(), options.clock());
        this.parser = new HeaderParser(limits);
    }

    @Override
    public void handle(String method, Map<String, List<String>> headers, InputStream body, Response response)
            throws IOException {
        Map<String, String> cors = Map.of();
        try {
            String origin = origins.check(headers);
            cors = origins.cors(origin);
            if ("OPTIONS".equals(method)) {
                if (origin == null) {
                    throw Refusal.of(403, "origin not allowed");
                }
                response.start(204, "application/json", origins.preflight(origin)).close();
                return;
            }
            if (!"POST".equals(method)) {
                throw Refusal.of(405, "method not allowed").with("Allow", "POST");
            }
            List<String> types = headers.get("Content-Type");
            if (types != null && types.size() > 1) {
                throw Refusal.header("duplicate Content-Type");
            }
            if (types == null || !CONTENT_TYPE.equals(types.getFirst())) {
                throw Refusal.header("Content-Type must be application/x-besh");
            }
            String user = authenticate(headers);
            // Before the 429: that says nothing ran, which is wrong for a repeat of a request that is still running.
            try (RequestIds.Claim claim = ids.claim(user, requestId(headers))) {
                if (claim == null) {
                    throw Refusal.of(409, "this request was already received");
                }
                if (!gate.tryAcquire(user)) {
                    throw Refusal.of(429, "too many concurrent requests").with("Retry-After", "1");
                }
                try {
                    serve(user, readBounded(body), response, cors, claim);
                } finally {
                    gate.release(user);
                }
            }
        } catch (Refusal r) {
            reply(response, r.status, r.body, merge(cors, r.headers));
        }
    }

    private String authenticate(Map<String, List<String>> headers) {
        Optional<String> user;
        try {
            user = authenticator.authenticate(headers);
        } catch (RuntimeException e) {
            user = Optional.empty(); // fail closed
        }
        return user.filter(u -> !u.isEmpty()).orElseThrow(
                () -> Refusal.of(401, "authentication required").with("WWW-Authenticate", options.wwwAuthenticate()));
    }

    private static String requestId(Map<String, List<String>> headers) {
        List<String> values = headers.get(REQUEST_ID);
        if (values == null || values.isEmpty()) {
            return null;
        }
        if (values.size() > 1 || !ID.matcher(values.getFirst()).matches()) {
            throw Refusal.header("invalid " + REQUEST_ID);
        }
        return values.getFirst();
    }

    /** Reads at most the body limit plus one byte, so an oversize body is refused before it is held. */
    private byte[] readBounded(InputStream in) throws IOException {
        return readBounded(in, limits.maxBodyBytes(), Integer.MAX_VALUE - 8);
    }

    static byte[] readBounded(InputStream in, long max, int arrayLimit) throws IOException {
        int cap = (int) Math.min(max == Long.MAX_VALUE ? max : max + 1, arrayLimit); // long math: max + 1 may not fit an int
        byte[] b = in.readNBytes(cap);
        if (b.length >= cap) { // max + 1 bytes, or no room left to tell: either way over what can be served
            throw Refusal.of(413, "request body too large");
        }
        return b;
    }

    private void serve(String user, byte[] bytes, Response response, Map<String, String> cors, RequestIds.Claim claim)
            throws IOException {
        ScriptRequest req = parser.parse(bytes);
        if (req.detach() && detacher == null) {
            throw Refusal.header("Detach is not supported");
        }
        if (req.completeOffset() != null) {
            complete(user, req, response, cors);
            return;
        }
        Map<String, String> handles = handles(user, req.files());
        req = background(req); // from here on, "cmd &" is the same request as "cmd" with Detach: true
        Map<String, String> landed = new LinkedHashMap<>();
        handles.forEach((path, h) -> {
            if (h.equals(Handles.DEV_NULL) || uploaded(user, h)) {
                landed.put(path, h);
            }
        });
        Set<String> flags = req.flags();
        if (req.detach()) { // under the token, so a confirmation is good only for the kind of run it was given for (F78)
            flags = new LinkedHashSet<>(flags);
            flags.add(ShellService.DETACH);
        }
        boolean confirmed = tokens.verify(req.confirmToken(), user, req.script(), req.vars(), handles, flags);
        Prepared p;
        try {
            p = service.prepare(user, req.script(), req.vars(), landed, flags, confirmed);
        } catch (Exception e) { // includes a checked throwable the shell rethrows
            throw Refusal.of(500, "internal error");
        }
        switch (p) {
            case Prepared.Invalid i -> throw Refusal.script(i.message(), i.line(), i.column());
            case Prepared.Denied d -> {
                throw Refusal.denied(d.commands());
            }
            case Prepared.Missing m -> reply(response, 428, Map.of("missing", missing(user, req, handles, flags, m.items())), headers(cors, Map.of()));
            case Prepared.Ready r -> {
                claim.ran();
                if (req.detach()) {
                    detach(user, req, response, cors);
                } else {
                    run(user, req, confirmed, landed, response, cors);
                }
            }
        }
    }

    /** Turns a script that ends in {@code &} into the script before it, with {@code Detach}; any other is unchanged. */
    private ScriptRequest background(ScriptRequest req) {
        Background.Split split = Background.of(req.script(), limits).orElse(null);
        if (split == null) {
            return req;
        }
        String error = !split.single() ? "'&' runs one command in the background; it cannot follow several"
                : detacher == null ? "background runs are not supported" : null;
        if (error != null) {
            throw Refusal.script(error, split.ampersand().line(), split.ampersand().column());
        }
        return new ScriptRequest(split.script(), req.vars(), req.files(), req.flags(), req.confirmToken(), false, null, true);
    }

    /**
     * Validates every {@code File} value and returns path to handle. A value the stager did not mint for this user
     * (or that is no http(s) URL) is a 400, and the URL is never fetched (F9).
     */
    private Map<String, String> handles(String user, Map<String, String> files) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            if (e.getValue().equals(Handles.DEV_NULL)) {
                out.put(e.getKey(), Handles.DEV_NULL); // reserved discard, never reaches the stager
                continue;
            }
            String handle = Handles.of(e.getValue()).orElseThrow(() -> Refusal.invalidHandle(e.getKey()));
            if (!valid(user, handle)) {
                throw Refusal.invalidHandle(e.getKey());
            }
            out.put(e.getKey(), handle);
        }
        return out;
    }

    private boolean valid(String user, String handle) {
        try {
            return stager.validate(user, Direction.UPLOAD, handle);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean uploaded(String user, String handle) {
        try (InputStream in = stager.openForReading(user, handle)) {
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private List<Missing> missing(String user, ScriptRequest req, Map<String, String> handles, Set<String> flags,
            List<Item> items) {
        List<Missing> out = new ArrayList<>();
        String token = null;
        for (Item i : items) {
            switch (i.kind()) {
                case UPLOAD -> out.add(Missing.file(i.name(), mintUpload(user)));
                case VARIABLE -> out.add(Missing.variable(i.name()));
                case CONFIRM -> {
                    if (token == null) {
                        token = tokens.mint(user, req.script(), req.vars(), handles, flags);
                    }
                    out.add(Missing.confirm(i.name(), i.prompt(), token));
                }
            }
        }
        return out;
    }

    private String mintUpload(String user) {
        try {
            return stager.mintUpload(user).url();
        } catch (Exception e) {
            throw Refusal.of(500, "internal error");
        }
    }

    private void run(String user, ScriptRequest req, boolean confirmed, Map<String, String> files, Response response,
            Map<String, String> cors) throws IOException {
        Lazy out = new Lazy(response, headers(cors, Map.of()));
        EventSink sink = open(out, req.renderText());
        if (sink == null) {
            return;
        }
        try {
            service.run(user, req.script(), req.vars(), files, req.flags(), confirmed, new SinkAdapter(sink));
        } catch (Exception e) {
            // the stream stops without an end event: the client reports it as cut off
            log.accept("engine run failed: " + e.getClass().getName());
        } finally {
            finish(sink, out);
        }
    }

    private void complete(String user, ScriptRequest req, Response response, Map<String, String> cors) throws IOException {
        Completion c;
        try {
            c = service.complete(user, req.script(), req.completeOffset(), req.vars());
        } catch (Exception e) {
            throw Refusal.of(500, "internal error");
        }
        answer("sink", req, response, cors, sink -> {
            boolean live = true;
            if (c.localFile()) {
                live = sink.send(new Event.LocalFile());
            } else {
                for (Candidate k : c.candidates()) {
                    live = live && sink.send(new Event.Candidate(k.text(), k.description()));
                }
            }
            if (live) {
                sink.send(new Event.End(0, Map.of()));
            }
        });
    }

    /** Hands a ready script to the host. The client's own flags go with it: {@code DETACH} is only for planning. */
    private void detach(String user, ScriptRequest req, Response response, Map<String, String> cors) throws IOException {
        answer("detach", req, response, cors, sink -> {
            if (sink.abandoned()) {
                return; // nobody would learn the id
            }
            String id = detacher.detach(user, req.script(), req.vars(), req.flags());
            if (id == null || id.isBlank()) {
                throw new IllegalStateException("no job id");
            }
            if (sink.send(new Event.Detached(id))) {
                sink.send(new Event.End(0, req.vars()));
            }
        });
    }

    /**
     * Opens the sink, then lets {@code events} send a short answer. A failure is a 500 if no byte is out yet; otherwise
     * the stream stops without an end event. Only the exception's class is logged, after {@code what}.
     */
    private void answer(String what, ScriptRequest req, Response response, Map<String, String> cors,
            Consumer<EventSink> events) throws IOException {
        Lazy out = new Lazy(response, headers(cors, Map.of()));
        EventSink sink = open(out, req.renderText());
        if (sink == null) {
            return;
        }
        boolean refuse = false;
        Throwable failure = null;
        try {
            events.accept(sink);
        } catch (Throwable e) { // an Error is rethrown after the response is finished
            failure = e;
            refuse = !out.started(); // else bytes are out: close, and the client sees a cut-off stream
            try { // refuse is set first and a throwing logger is kept as suppressed: either way the client gets its 500
                log.accept(what + " failed: " + e.getClass().getName());
            } catch (Throwable t) {
                e.addSuppressed(t);
            }
        } finally {
            try {
                if (refuse) {
                    try {
                        closeQuietly(sink); // not out: closing it would start the 200
                    } finally { // an Error from the close must not leave a started 200 open
                        if (out.started()) { // the sink's close wrote: the 200 is out, so no second response
                            refuse = false; // before the close, so a failed close never leads to a 500 after the 200
                            out.close();
                        }
                    }
                } else {
                    finish(sink, out);
                }
            } catch (Throwable t) {
                if (!(failure instanceof Error err)) {
                    throw t;
                }
                err.addSuppressed(t); // the original Error is the one that propagates
            }
        }
        if (failure instanceof Error err) { // the 500 is written here: the Error must propagate, not a Refusal
            if (refuse && !out.started()) { // a close that wrote then threw has started the 200
                Refusal r = Refusal.of(500, "internal error");
                try {
                    reply(response, r.status, r.body, merge(cors, r.headers));
                } catch (IOException | RuntimeException | Error x) {
                    err.addSuppressed(x); // the Error is the failure to report, not the failed 500
                }
            }
            throw err;
        }
        if (refuse) {
            throw Refusal.of(500, "internal error");
        }
    }

    /**
     * A throwing sink factory must still get a JSON 500, so the 200 starts only with the first byte or the close.
     * If it threw after writing, the 200 is out: the stream is closed (the client sees it cut off) and null returned.
     */
    private EventSink open(Lazy out, boolean render) throws IOException {
        try {
            return sinks.open(out, render);
        } catch (RuntimeException e) {
            log.accept("sink factory failed: " + e.getClass().getName());
            if (out.started()) {
                out.close();
                return null;
            }
            throw Refusal.of(500, "internal error");
        }
    }

    private static final class Lazy extends OutputStream {
        private final Response response;
        private final Map<String, String> headers;
        private OutputStream out;

        Lazy(Response response, Map<String, String> headers) {
            this.response = response;
            this.headers = headers;
        }

        boolean started() {
            return out != null;
        }

        private OutputStream out() throws IOException {
            if (out == null) {
                out = response.start(200, "application/x-ndjson", headers);
            }
            return out;
        }

        @Override public void write(int b) throws IOException {
            out().write(b);
        }

        @Override public void write(byte[] b, int off, int len) throws IOException {
            out().write(b, off, len);
        }

        @Override public void flush() throws IOException {
            out().flush();
        }

        @Override public void close() throws IOException {
            out().close();
        }
    }

    private static void closeQuietly(EventSink sink) {
        try {
            if (sink instanceof AutoCloseable c) {
                c.close();
            }
        } catch (Exception ignored) {
            // a sink that cannot close has nothing left to lose
        }
    }

    private static void finish(EventSink sink, OutputStream out) throws IOException {
        try {
            if (sink instanceof AutoCloseable c) {
                c.close();
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // closing a sink after a dropped client is not an error
        } finally {
            out.close();
        }
    }

    private static Map<String, String> merge(Map<String, String> a, Map<String, String> b) {
        Map<String, String> m = new LinkedHashMap<>(a);
        m.putAll(b);
        return m;
    }

    /** Headers of every response: the CORS ones plus the no-store and no-referrer pair, since a body may carry a capability URL. */
    private static Map<String, String> headers(Map<String, String> cors, Map<String, String> extra) {
        Map<String, String> m = merge(cors, extra);
        m.put("Cache-Control", "no-store");
        m.put("Referrer-Policy", "no-referrer");
        return m;
    }

    private void reply(Response response, int status, Map<String, ?> body, Map<String, String> extra) throws IOException {
        try (OutputStream out = response.start(status, "application/json", headers(Map.of(), extra))) {
            out.write(JSON.writeValueAsBytes(body));
        }
    }
}
