package io.github.dimipaun.besh.http.protocol.response;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.record.RecordJson;
import io.github.dimipaun.besh.render.JsonRenderer;
import io.github.dimipaun.besh.render.TableRenderer;
import io.github.dimipaun.besh.spi.Limits;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Writes the events of one 200 response as NDJSON (docs/protocol.md, "Events"): one JSON object per line, each
 * flushed at once. Every line comes from the {@link RecordJson} codec, which escapes every control character,
 * so no output text can end a line early or forge an event. U+2028, U+2029 and U+0085 are escaped too, for
 * clients that split lines on them. Thread-safe: writes are serialized under one lock, so events from several
 * stage threads keep their send order and never interleave inside a line.
 *
 * <p><b>End.</b> {@code end} is written exactly once, last, except when its vars cannot be serialized or do
 * not fit the output limit (the reserve included): then one {@code err} notice ("end variables exceed the output
 * limit") is written and the stream closes without an {@code end}, so a client treats it as cut off and keeps its
 * previous variables (docs/protocol.md). {@link #send} returns false for that end, the writer is ended but not
 * {@link #cancelled}, and {@link #close} stays idempotent. After the end (or after {@link #close}) every
 * {@link #send} returns false and writes nothing. A failed write marks the writer cancelled: {@link #cancelled}
 * turns true, {@link #onCancel} listeners run once, and later sends return false.
 *
 * <p><b>Bounds (F25, F27).</b> Events other than {@code end} and {@code ping} count against
 * {@link Limits#maxOutputBytes()} minus a reserve kept for the notice and the end line. The first event that
 * does not fit is dropped, one {@code err} notice is written, the writer cancels and returns false. The producer
 * then stops and sends no {@code end}, so the stream is cut off and the client reports it as such (as for oversize
 * end vars). Should an {@code end} still be sent after truncation, its status is forced non-zero.
 * A record that cannot be serialized (NaN, too deep) becomes an {@code err} notice that never echoes it.
 *
 * <p><b>Render: text (D20).</b> Out and err events are held until {@code end} (or another event type), then
 * each run of records is rendered by {@link TableRenderer} into text records, in order with the errs. Beyond
 * {@link Limits#maxBufferedRows()} rows the writer writes the held events as raw JSON lines after one
 * {@code err} notice, and stays raw. A record the codec refuses is never held: the held run is rendered and
 * the record becomes the "could not be serialized" notice, in order.
 *
 * <p>The table is sized before it is built. {@link #tableBytes} bounds the peak heap of the table render: an
 * upper bound on the chars {@link TableRenderer} produces (rows plus one header per table, each as wide as the
 * widest cell of every field, with a 3/2 allowance for surrogate-pair padding) times
 * {@link #BYTES_PER_TABLE_CHAR}, plus {@link #BYTES_PER_CELL} for each cell (a String and its array slots, which
 * dominate tables of many small cells). It must fit the remaining output budget; otherwise the writer falls back
 * to raw lines, as it does for more than {@link #MAX_COLUMNS} distinct fields or a value the table's serializer
 * refuses. The bound is checked by a seeded fuzz test and boundary tests, not proved; measured peak was at most
 * 0.76 of it. It over-estimates, so a fallback may happen for a table that would have fitted. It does not cover
 * the held records themselves: those take about 6x their JSON size in heap and are bounded only by
 * {@link Limits#maxBufferedRows()} and the held-bytes budget (their JSON size against the output budget), by
 * design. Nor does it cover wide characters shown in a terminal.
 *
 * <p><b>Value size.</b> Before any value is serialized (event lines, held-record checks, table cells) a counting
 * walk with a stop at the output budget bounds its logical size, so a value that shares subtrees (the same list
 * reused many times) is refused cheaply instead of being expanded in memory. The interpreter's
 * maxVariableBytes check is the primary defence; this is the writer's own backstop. (An {@code end} event deep-copies
 * its vars once, when it is built, keeping shared subtrees shared and refusing nesting past
 * {@link io.github.dimipaun.besh.http.wire.ScriptRequest#MAX_DEPTH}; the writer does not copy them again, it only
 * walks them, and a walk that overflows the stack takes the same notice path as oversize vars.)
 *
 * <p><b>Pings (F21).</b> {@link #tick} writes {@code {"type":"ping"}} when nothing was written for the ping
 * interval; {@link #schedule} calls it periodically. It is best effort: if a sender holds the lock (for instance
 * blocked writing to a stalled client) the tick is skipped; {@link #schedule} runs each tick on its own virtual
 * thread, so a client whose write blocks cannot stall the shared scheduler and the pings of other responses.
 * A ping that cannot be written also turns {@link #abandoned} true, which is how a silent run learns of it.
 * The clock is injectable, so tests never sleep.
 *
 * <p><b>Minimum limit.</b> {@link Limits#maxOutputBytes()} must be at least {@link #MIN_OUTPUT_BYTES}: twice the
 * size of the longer notice (the 65-byte refused-end notice), because half the limit (up to 64 KiB) is the reserve kept for the notice
 * and the end line. A refused end always yields exactly one notice; for tiny limits a valid end may not fit, and the
 * stream then ends with the limit notice and no end, which a client treats as cut off. Smaller limits are refused with {@link IllegalArgumentException}.
 */
public final class NdjsonEventWriter implements EventSink, AutoCloseable {
    /** The name of the threads that run ticks. */
    public static final String PING_THREAD = "besh-ping";

    /** Silence before a ping (F21). */
    public static final Duration PING_AFTER = Duration.ofSeconds(5);
    private static final long MAX_RESERVE = 64 * 1024;
    private static final String LIMIT_NOTICE = "{\"type\":\"err\",\"message\":\"output limit exceeded\"}";
    private static final String END_NOTICE = "{\"type\":\"err\",\"message\":\"end variables exceed the output limit\"}";
    /** Smallest accepted {@link Limits#maxOutputBytes()}: the reserve (half of it) must hold the longer notice. */
    public static final long MIN_OUTPUT_BYTES = 2 * (Math.max(LIMIT_NOTICE.length(), END_NOTICE.length()) + 1);
    /** Most distinct fields a rendered table may have. */
    static final int MAX_COLUMNS = 256;
    /**
     * Peak live bytes per char of table text. Measured at 6-8: UTF-16 StringBuilder growth, its toString, the
     * cells array, the split lines and their JSON lines coexist during the render.
     */
    static final long BYTES_PER_TABLE_CHAR = 8;
    /** Heap bytes per table cell: its String and array slot, plus the row's list and array slots. */
    static final long BYTES_PER_CELL = 64;
    private static final JsonRenderer JSON = new JsonRenderer(); // what TableRenderer uses for nested cells

    private final ReentrantLock lock = new ReentrantLock();
    private final OutputStream out;
    private final long budget;
    private final long hardMax;
    private final RecordJson codec;
    private final int maxRows;
    private final int maxDepth;
    private final LongSupplier nanos;
    private final long pingAfterNanos;
    private final TableRenderer table = new TableRenderer();
    private final List<Runnable> listeners = new ArrayList<>(); // guarded by lock; never run under it
    private final List<Event> held = new ArrayList<>();
    private boolean render;
    private long tables; // header rows: one per table the held run will split into
    private boolean newTable = true;
    private int heldRows;
    private long heldBytes;
    private final java.util.Map<String, Long> colWidth = new java.util.HashMap<>(); // escaped width bound per field
    private long widthSum;
    private long tableRows;
    private long textChars;
    private ScheduledFuture<?> ticks;
    private boolean ended;
    private boolean truncated;
    private boolean failed;
    private volatile boolean abandoned; // read without the lock, which a stalled sender may hold
    private long total;
    private long lastWrite;

    /**
     * Creates a writer with the real clock and the 5 s ping interval.
     *
     * @param out the response body; closing it is the caller's job
     * @param limits the bounds
     * @param renderText whether the request carried {@code Render: text}
     */
    public NdjsonEventWriter(OutputStream out, Limits limits, boolean renderText) {
        this(out, limits, renderText, System::nanoTime, PING_AFTER);
    }

    /**
     * Creates a writer with an injected clock.
     *
     * @param out the response body
     * @param limits the bounds
     * @param renderText whether to render records as text
     * @param nanos a monotonic clock in nanoseconds
     * @param pingAfter the silence that earns a ping
     */
    public NdjsonEventWriter(OutputStream out, Limits limits, boolean renderText, LongSupplier nanos,
            Duration pingAfter) {
        this.out = out;
        this.hardMax = limits.maxOutputBytes();
        if (hardMax < MIN_OUTPUT_BYTES) {
            throw new IllegalArgumentException("maxOutputBytes must be at least " + MIN_OUTPUT_BYTES);
        }
        this.budget = hardMax - Math.min(hardMax / 2, MAX_RESERVE);
        this.render = renderText;
        this.maxRows = limits.maxBufferedRows();
        this.maxDepth = Math.max(limits.maxVarNestingDepth(), limits.maxLiteralNestingDepth()) + 4;
        this.codec = RecordJson.bounded(maxDepth, Integer.MAX_VALUE, Integer.MAX_VALUE);
        this.nanos = nanos;
        this.pingAfterNanos = pingAfter.toNanos();
        this.lastWrite = nanos.getAsLong();
    }

    @Override
    public boolean send(Event event) {
        boolean ok;
        List<Runnable> fire;
        lock.lock();
        try {
            ok = sendLocked(event);
            fire = takeListeners();
        } finally {
            lock.unlock();
        }
        run(fire);
        return ok;
    }

    /**
     * The end vars could not be built: delivers the held output, then one notice, and no {@code end}. Unlike
     * {@link #close}, which drops held output, this is a run that finished; only its variables are lost.
     */
    @Override
    public boolean endRefused() {
        boolean ok;
        List<Runnable> fire;
        lock.lock();
        try {
            ok = false;
            if (!ended && !failed) {
                flushHeld();
                refuseEnd();
            }
            fire = takeListeners();
        } finally {
            lock.unlock();
        }
        run(fire);
        return ok;
    }

    /** After a failed write nothing can be written; after truncation only end still can. */
    private boolean sendLocked(Event event) {
        return !ended && !failed && (!truncated || event instanceof Event.End) && dispatch(event);
    }

    private List<Runnable> takeListeners() {
        if (!cancelled() || listeners.isEmpty()) {
            return List.of();
        }
        List<Runnable> fire = new ArrayList<>(listeners);
        listeners.clear();
        return fire;
    }

    private static void run(List<Runnable> fire) { // never under the lock
        for (Runnable r : fire) {
            try {
                r.run();
            } catch (Throwable ignored) { // one failing listener must not stop the others
            }
        }
    }

    /** Writes a ping if nothing was written for the ping interval; a no-op once ended or cancelled, or if the lock is busy. */
    public void tick() {
        if (!lock.tryLock()) {
            return; // a sender holds it, maybe stalled in the stream: ping is best effort
        }
        List<Runnable> fire = List.of();
        try {
            if (!ended && !failed && !truncated && nanos.getAsLong() - lastWrite >= pingAfterNanos) {
                abandoned = !sendLocked(new Event.Ping());
                fire = takeListeners();
            }
        } finally {
            lock.unlock();
        }
        run(fire);
    }

    /**
     * Calls {@link #tick} every second on the given scheduler.
     *
     * @param scheduler the scheduler
     * @return the task; cancel it when the response is over
     */
    public ScheduledFuture<?> schedule(ScheduledExecutorService scheduler) {
        ScheduledFuture<?> f = scheduler.scheduleWithFixedDelay(
                () -> Thread.ofVirtual().name(PING_THREAD).start(this::tick), 1, 1, TimeUnit.SECONDS);
        lock.lock();
        try {
            if (ticks != null) {
                ticks.cancel(false);
            }
            ticks = f;
            if (ended || failed || truncated) {
                f.cancel(false);
            }
        } finally {
            lock.unlock();
        }
        return f;
    }

    /** Test hook: whether held records are still headed for the table render. */
    boolean rendering() {
        lock.lock();
        try {
            return render && !failed && !truncated;
        } finally {
            lock.unlock();
        }
    }

    /** Test hook: the bound, in bytes, on the memory the table render of the held records would need. */
    long estimateBytes() {
        lock.lock();
        try {
            return tableBytes();
        } finally {
            lock.unlock();
        }
    }

    /** Peak-heap bound of the table render: padded chars plus a fixed cost per cell (rows and headers x columns). */
    private long tableBytes() {
        long cells = satMul(satAdd(tableRows, tables), colWidth.size() + 1L);
        return satAdd(satMul(estimateChars(), BYTES_PER_TABLE_CHAR), satMul(cells, BYTES_PER_CELL));
    }

    /** {@return true once a write failed or the output limit was hit: the pipeline must stop} */
    public boolean cancelled() {
        lock.lock();
        try {
            return failed || truncated;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns true once a ping's own write failed. A failed {@link #send} and the output limit do not count: their
     * producer was already told by the false it got. Never waits for a stalled sender.
     */
    @Override
    public boolean abandoned() {
        return abandoned;
    }

    /**
     * Registers a cancellation listener; it runs once, on the thread whose send failed. If the writer is
     * already cancelled it runs at once.
     *
     * @param listener the listener
     */
    public void onCancel(Runnable listener) {
        lock.lock();
        try {
            if (!cancelled()) {
                listeners.add(listener);
                return;
            }
        } finally {
            lock.unlock();
        }
        listener.run();
    }

    /** Stops accepting events without writing {@code end}; the response is then a cut-off one. */
    @Override
    public void close() {
        lock.lock();
        try {
            markEnded();
        } finally {
            lock.unlock();
        }
    }

    private void markEnded() {
        ended = true;
        cancelTicks();
    }

    private void cancelTicks() {
        if (ticks != null) {
            ticks.cancel(false);
        }
    }

    private boolean dispatch(Event e) {
        if (e instanceof Event.End end) {
            return finish(end);
        }
        if (e instanceof Event.Ping) {
            return emit(line(e), false);
        }
        if (render && (e instanceof Event.Out || e instanceof Event.Err) && serializable(e)) {
            held.add(e);
            heldBytes += size(line(e));
            // errs are held too, so rows and bytes both bound the buffer; the raw flush trips the limit
            if (++heldRows > maxRows || total + heldBytes > budget || !fitsTable(e)) {
                render = false;
                return emit(line(new Event.Err("output exceeds the render buffer; falling back to JSON lines")), true)
                        && flushHeld();
            }
            return true;
        }
        return flushHeld() && emit(line(e), true);
    }

    /** Whether the codec accepts the event; a refused record is never held, it gets the notice in order. */
    private boolean serializable(Event e) {
        try {
            codec.write(checked(e));
            return true;
        } catch (IllegalArgumentException | StackOverflowError bad) {
            return false;
        }
    }

    /**
     * Adds an out event to the render-size bound and says whether the padded table still fits the remaining
     * budget. Over-estimates: widths count chars (not code points), a nested value counts as its compact JSON
     * wrapped in a record, and the widest cell of each field is padded onto every row.
     */
    private boolean fitsTable(Event e) {
        if (!(e instanceof Event.Out o)) {
            newTable = true; // an err splits the run: the next structured record gets its own header
            return true;
        }
        if (o.record().isText()) {
            textChars = satAdd(textChars, escapedLength(o.record().line()) + 1);
            newTable = true;
        } else {
            if (newTable) {
                tables++;
                newTable = false;
            }
            tableRows++;
            for (var f : o.record().fields().entrySet()) {
                long w = cellLength(f.getValue());
                if (w < 0) {
                    return false; // the table render would refuse it
                }
                w = Math.max(escapedLength(f.getKey()), w);
                Long old = colWidth.get(f.getKey());
                if (old == null || w > old) {
                    colWidth.put(f.getKey(), w);
                    widthSum = satAdd(widthSum, w - (old == null ? 0 : old));
                    if (colWidth.size() > MAX_COLUMNS) {
                        return false;
                    }
                }
            }
        }
        return tableBytes() <= budget - total;
    }

    /**
     * Upper bound on the chars TableRenderer produces for the held records: (data rows + one header per table)
     * x one padded row, plus text lines. A padded row is at most 1.5 x the sum of the per-field widest cells
     * (a cell of c UTF-16 chars and p pairs is padded to the widest code-point count m, so it takes m + p chars,
     * and m, p <= max chars), plus two gap chars per column and the newline. Per-field maxima span all tables,
     * so each table's rows fit under them too.
     */
    private long estimateChars() {
        long padded = satAdd(widthSum, widthSum / 2 + 1);
        long perRow = satAdd(satAdd(padded, 2L * Math.max(0, colWidth.size() - 1)), 1);
        return satAdd(satMul(satAdd(tableRows, tables), perRow), textChars);
    }

    /** Escaped width of a cell as TableRenderer renders it, or -1 if its JSON serializer refuses the value. */
    private long cellLength(Object v) {
        boolean plain = v == null || v instanceof String || v instanceof Number || v instanceof Boolean;
        if (plain) {
            return escapedLength(String.valueOf(v));
        }
        try { // the same mapper the table uses; the wrapper adds a few chars, which only over-estimates
            if (weight(v, 0, hardMax) > hardMax) {
                return -1;
            }
            return escapedLength(JSON.render(List.of(Record.of("v", v))));
        } catch (IllegalArgumentException | StackOverflowError bad) {
            return -1;
        }
    }

    /** The length TableRenderer's escaping gives a string (\n, \r, \t take two chars, other controls six). */
    private static long escapedLength(String s) {
        long n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            n += c == '\n' || c == '\r' || c == '\t' ? 2 : c < 0x20 || (c >= 0x7f && c <= 0x9f) ? 6 : 1;
        }
        return n;
    }

    private static long satAdd(long a, long b) {
        long r = a + b;
        return r < 0 ? Long.MAX_VALUE : r;
    }

    private static long satMul(long a, long b) {
        return a != 0 && b > Long.MAX_VALUE / a ? Long.MAX_VALUE : a * b;
    }

    private boolean flushHeld() {
        List<Event> events = new ArrayList<>(held);
        held.clear();
        heldRows = 0;
        heldBytes = 0;
        colWidth.clear();
        widthSum = 0;
        tables = 0;
        newTable = true;
        tableRows = 0;
        textChars = 0;
        if (!render) { // fell back: the held events go out raw
            for (Event e : events) {
                if (!emit(line(e), true)) {
                    return false;
                }
            }
            return true;
        }
        List<Record> run = new ArrayList<>();
        for (Event e : events) {
            if (e instanceof Event.Out o) {
                run.add(o.record());
            } else if (!emitRun(run) || !emit(line(e), true)) {
                return false;
            }
        }
        return emitRun(run);
    }

    private boolean emitRun(List<Record> run) {
        if (run.isEmpty()) {
            return true;
        }
        String text;
        try {
            text = table.render(run);
        } catch (IllegalArgumentException | StackOverflowError bad) {
            run.clear();
            return emit(line(new Event.Err("a record could not be serialized")), true);
        }
        run.clear();
        if (text.isEmpty()) {
            return true;
        }
        String[] lines = text.split("\n", -1); // the last element is the empty tail after the final newline
        for (int i = 0; i < lines.length - 1; i++) {
            if (!emit(line(new Event.Out(Record.text(lines[i]))), true)) {
                return false;
            }
        }
        return true;
    }

    private boolean finish(Event.End end) {
        boolean flushed = flushHeld();
        if (failed) { // a torn line is on the wire: nothing may follow it
            markEnded();
            return false;
        }
        int status = end.status() == 0 && (!flushed || truncated) ? 1 : end.status();
        String l = endLine(status, end.vars());
        if (l == null || total + size(l) > hardMax) {
            return refuseEnd();
        }
        markEnded();
        return write(l, true);
    }

    /** Vars cannot be delivered: a notice and no end, so the client keeps its previous vars (it sees a cut-off stream). */
    private boolean refuseEnd() {
        markEnded();
        if (failed) { // a torn line is on the wire
            return false;
        }
        String notice = END_NOTICE;
        if (!truncated && total + size(notice) <= hardMax) { // a truncation notice was already written
            write(notice, true);
        }
        return false;
    }

    /** The end line, or null if the vars are unserializable, too large to count, or too deep for this thread's stack. */
    private String endLine(int status, java.util.Map<String, Object> vars) {
        try { // vars were copied once when the End was built; copying again here could overflow the stack
            return escapeSeparators(codec.write(checked(Record.of("type", "end", "status", status, "vars", vars))));
        } catch (IllegalArgumentException | StackOverflowError bad) {
            return null;
        }
    }

    /** Writes one line, counted against the budget unless {@code counted} is false. */
    private boolean emit(String l, boolean counted) {
        if (truncated) {
            return false;
        }
        if (counted && total + size(l) > budget) {
            truncated = true;
            cancelTicks();
            write(line(new Event.Err("output limit exceeded")), true);
            return false;
        }
        return write(l, counted);
    }

    private boolean write(String l, boolean counted) {
        byte[] b = (l + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            out.write(b);
            out.flush();
        } catch (IOException | RuntimeException e) { // never echo the cause: it may carry client data
            failed = true;
            cancelTicks();
            return false;
        }
        if (counted) {
            total += b.length;
        }
        lastWrite = nanos.getAsLong();
        return true;
    }

    private static int size(String l) {
        return l.getBytes(StandardCharsets.UTF_8).length + 1;
    }

    /** Serializes an event to one line; a record the codec refuses becomes a fixed err notice. */
    private String line(Event e) {
        try {
            return escapeSeparators(codec.write(checked(e)));
        } catch (IllegalArgumentException | StackOverflowError bad) {
            if (e instanceof Event.End) {
                throw new IllegalArgumentException("end is not serializable");
            }
            return escapeSeparators(codec.write(toRecord(new Event.Err("a record could not be serialized"))));
        }
    }

    /** The event as a record, refused (like the codec does) if its logical size already exceeds the output limit. */
    private Record checked(Event e) {
        return checked(toRecord(e));
    }

    private Record checked(Record r) {
        if (weight(r, 0, hardMax) > hardMax) {
            throw new IllegalArgumentException("value too large");
        }
        return r;
    }

    /**
     * Counts a value's logical size (one per node plus string chars, so at most its JSON size) and stops once it
     * passes {@code limit}, so shared subtrees are never expanded in full. Too deep counts as over the limit.
     */
    private long weight(Object v, int depth, long limit) {
        if (depth > maxDepth) {
            return limit + 1;
        }
        long n = 1;
        if (v instanceof CharSequence cs) {
            return n + cs.length();
        }
        Iterable<?> items = v instanceof Iterable<?> it ? it : v instanceof Object[] a ? java.util.Arrays.asList(a) : null;
        if (items != null) {
            for (Object x : items) {
                n += weight(x, depth + 1, limit - n);
                if (n > limit) {
                    return n;
                }
            }
        } else if (v instanceof Record || v instanceof java.util.Map<?, ?>) {
            var m = v instanceof Record r ? r.fields() : (java.util.Map<?, ?>) v;
            for (var e : m.entrySet()) {
                n += 1 + String.valueOf(e.getKey()).length();
                n += weight(e.getValue(), depth + 1, limit - n);
                if (n > limit) {
                    return n;
                }
            }
        }
        return n;
    }

    private static Record toRecord(Event e) {
        return switch (e) {
            case Event.Out o -> Record.of("type", "out", "record", o.record());
            case Event.Err r -> Record.of("type", "err", "message", r.message());
            case Event.File f -> Record.of("type", "file", "name", f.name(), "download", f.download());
            case Event.Candidate c -> Record.of("type", "candidate", "text", c.text(), "description", c.description());
            case Event.Detached d -> Record.of("type", "detached", "id", d.id());
            case Event.End n -> Record.of("type", "end", "status", n.status(), "vars", n.vars());
            case Event.LocalFile l -> Record.of("type", "localFile");
            case Event.Ping p -> Record.of("type", "ping");
        };
    }

    private static String escapeSeparators(String s) {
        return s.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("\u0085", "\\u0085");
    }
}
