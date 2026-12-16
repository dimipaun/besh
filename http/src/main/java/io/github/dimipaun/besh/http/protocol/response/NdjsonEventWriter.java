package io.github.dimipaun.besh.http.protocol.response;

import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.http.wire.Event;
import io.github.dimipaun.besh.http.wire.EventSink;
import io.github.dimipaun.besh.record.RecordJson;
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
import java.util.function.LongSupplier;

/**
 * Writes the events of one 200 response as NDJSON (docs/protocol.md, "Events"): one JSON object per line, each
 * flushed at once. Every line comes from the {@link RecordJson} codec, which escapes every control character,
 * so no output text can end a line early or forge an event. U+2028, U+2029 and U+0085 are escaped too, for
 * clients that split lines on them. Thread-safe: writes are serialized under one lock, so events from several
 * stage threads keep their send order and never interleave inside a line.
 *
 * <p><b>End.</b> {@code end} is written exactly once, last. After it (or after {@link #close}) every
 * {@link #send} returns false and writes nothing. A failed write marks the writer cancelled: {@link #cancelled}
 * turns true, {@link #onCancel} listeners run once, and later sends return false.
 *
 * <p><b>Bounds (F25, F27).</b> Events other than {@code end} and {@code ping} count against
 * {@link Limits#maxOutputBytes()} minus a reserve kept for the notice and the end line. The first event that
 * does not fit is dropped, one {@code err} notice is written, the writer cancels and returns false, and the end
 * status is forced non-zero so truncated output never looks successful. If the end line itself does not fit,
 * or its vars cannot be serialized, it is written with {@code vars} {@code {}} and a non-zero status.
 * A record that cannot be serialized (NaN, too deep) becomes an {@code err} notice that never echoes it.
 *
 * <p><b>Render: text (D20).</b> Out and err events are held until {@code end} (or another event type), then
 * each run of records is rendered by {@link TableRenderer} into text records, in order with the errs. Beyond
 * {@link Limits#maxBufferedRows()} rows the writer writes the held events as raw JSON lines after one
 * {@code err} notice, and stays raw.
 *
 * <p><b>Pings (F21).</b> {@link #tick} writes {@code {"type":"ping"}} when nothing was written for the ping
 * interval; {@link #schedule} calls it periodically. The clock is injectable, so tests never sleep.
 */
public final class NdjsonEventWriter implements EventSink, AutoCloseable {
    /** Silence before a ping (F21). */
    public static final Duration PING_AFTER = Duration.ofSeconds(5);
    private static final long MAX_RESERVE = 64 * 1024;

    private final Object lock = new Object();
    private final OutputStream out;
    private final long budget;
    private final long hardMax;
    private final RecordJson codec;
    private final int maxRows;
    private final LongSupplier nanos;
    private final long pingAfterNanos;
    private final TableRenderer table = new TableRenderer();
    private final List<Runnable> listeners = new ArrayList<>(); // guarded by lock; never run under it
    private final List<Event> held = new ArrayList<>();
    private boolean render;
    private int heldRows;
    private long heldBytes;
    private ScheduledFuture<?> ticks;
    private boolean ended;
    private boolean truncated;
    private boolean failed;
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
        this.budget = hardMax - Math.min(hardMax / 2, MAX_RESERVE);
        this.render = renderText;
        this.maxRows = limits.maxBufferedRows();
        this.codec = RecordJson.bounded(Math.max(limits.maxVarNestingDepth(), limits.maxLiteralNestingDepth()) + 4,
                Integer.MAX_VALUE, Integer.MAX_VALUE);
        this.nanos = nanos;
        this.pingAfterNanos = pingAfter.toNanos();
        this.lastWrite = nanos.getAsLong();
    }

    @Override
    public boolean send(Event event) {
        boolean ok;
        List<Runnable> fire = List.of();
        synchronized (lock) {
            // after a failed write nothing can be written; after truncation only end still can
            ok = !ended && !failed && (!truncated || event instanceof Event.End) && dispatch(event);
            if (cancelled() && !listeners.isEmpty()) {
                fire = new ArrayList<>(listeners);
                listeners.clear();
            }
        }
        fire.forEach(Runnable::run);
        return ok;
    }

    /** Writes a ping if nothing was written for the ping interval; a no-op once ended or cancelled. */
    public void tick() {
        boolean due;
        synchronized (lock) {
            due = !ended && !failed && !truncated && nanos.getAsLong() - lastWrite >= pingAfterNanos;
        }
        if (due) { // outside the lock: a failed write runs cancel listeners
            send(new Event.Ping());
        }
    }

    /**
     * Calls {@link #tick} every second on the given scheduler.
     *
     * @param scheduler the scheduler
     * @return the task; cancel it when the response is over
     */
    public ScheduledFuture<?> schedule(ScheduledExecutorService scheduler) {
        ScheduledFuture<?> f = scheduler.scheduleWithFixedDelay(this::tick, 1, 1, TimeUnit.SECONDS);
        synchronized (lock) {
            ticks = f;
            if (ended) {
                f.cancel(false);
            }
        }
        return f;
    }

    /** Returns true once a write failed or the output limit was hit: the pipeline must stop. */
    public boolean cancelled() {
        synchronized (lock) {
            return failed || truncated;
        }
    }

    /**
     * Registers a cancellation listener; it runs once, on the thread whose send failed. If the writer is
     * already cancelled it runs at once.
     *
     * @param listener the listener
     */
    public void onCancel(Runnable listener) {
        synchronized (lock) {
            if (!cancelled()) {
                listeners.add(listener);
                return;
            }
        }
        listener.run();
    }

    /** Stops accepting events without writing {@code end}; the response is then a cut-off one. */
    @Override
    public void close() {
        synchronized (lock) {
            markEnded();
        }
    }

    private void markEnded() {
        ended = true;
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
        if (render && (e instanceof Event.Out || e instanceof Event.Err)) {
            held.add(e);
            heldBytes += size(line(e));
            // errs are held too, so rows and bytes both bound the buffer; the raw flush trips the limit
            if (++heldRows > maxRows || total + heldBytes > budget) {
                render = false;
                return emit(line(new Event.Err("output exceeds the render buffer; falling back to JSON lines")), true)
                        && flushHeld();
            }
            return true;
        }
        return flushHeld() && emit(line(e), true);
    }

    private boolean flushHeld() {
        List<Event> events = new ArrayList<>(held);
        held.clear();
        heldRows = 0;
        heldBytes = 0;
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
        for (String l : text.substring(0, text.length() - 1).split("\n", -1)) {
            if (!emit(line(new Event.Out(Record.text(l))), true)) {
                return false;
            }
        }
        return true;
    }

    private boolean finish(Event.End end) {
        boolean flushed = flushHeld();
        int status = end.status() == 0 && (!flushed || truncated) ? 1 : end.status();
        String l = null;
        try {
            l = line(new Event.End(status, end.vars()));
        } catch (IllegalArgumentException tooBig) {
            // fall through to the empty-vars end below
        }
        if (l == null || total + size(l) > hardMax) {
            l = line(new Event.End(status == 0 ? 1 : status, java.util.Map.of()));
        }
        markEnded();
        return write(l, true);
    }

    /** Writes one line, counted against the budget unless {@code counted} is false. */
    private boolean emit(String l, boolean counted) {
        if (truncated) {
            return false;
        }
        if (counted && total + size(l) > budget) {
            truncated = true;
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
            return escapeSeparators(codec.write(toRecord(e)));
        } catch (IllegalArgumentException | StackOverflowError bad) {
            if (e instanceof Event.End) {
                throw new IllegalArgumentException("end is not serializable");
            }
            return escapeSeparators(codec.write(toRecord(new Event.Err("a record could not be serialized"))));
        }
    }

    private static Record toRecord(Event e) {
        return switch (e) {
            case Event.Out o -> Record.of("type", "out", "record", o.record());
            case Event.Err r -> Record.of("type", "err", "message", r.message());
            case Event.File f -> Record.of("type", "file", "name", f.name(), "download", f.download());
            case Event.Candidate c -> Record.of("type", "candidate", "text", c.text(), "description", c.description());
            case Event.End n -> Record.of("type", "end", "status", n.status(), "vars", n.vars());
            case Event.LocalFile l -> Record.of("type", "localFile");
            case Event.Ping p -> Record.of("type", "ping");
        };
    }

    private static String escapeSeparators(String s) {
        return s.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029").replace("\u0085", "\\u0085");
    }
}
