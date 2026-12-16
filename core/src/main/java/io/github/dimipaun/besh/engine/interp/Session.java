package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.lang.Position;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** State shared by every run of one request: staged inputs and downloads, cancellation. */
final class Session {
    static final String DEV_NULL = "/dev/null";

    final Interpreter cfg;
    final Interpreter.Request req;
    final Staged staged;
    /** The request's one memory budget ({@code maxVariableBytes}). */
    final Budget budget;
    /** Set once a block run died of a fatal error, so the rest of the run (each's remaining records) stops silently. */
    volatile boolean dead;
    private final Map<String, String> downloads = new LinkedHashMap<>();
    private final Map<String, FutureTask<String>> inputs = new HashMap<>();
    /** Every {@code in-} name this request reserved, including copies that failed part-way. */
    private final java.util.Set<String> copies = new java.util.LinkedHashSet<>();
    /** Set under the lock by {@link #deleteCopies}: a copy that completes after it deletes itself, and none starts. */
    private boolean ended;

    Session(Interpreter cfg, Interpreter.Request req) {
        this.cfg = cfg;
        this.req = req;
        this.staged = new Staged(cfg.stager, req.user());
        this.budget = new Budget(cfg.limits.maxVariableBytes());
        if (cfg.budgetHook != null) {
            cfg.budgetHook.accept(budget);
        }
        if (cfg.sessionHook != null) {
            cfg.sessionHook.accept(this);
        }
    }

    synchronized Map<String, String> downloads() {
        return new LinkedHashMap<>(downloads);
    }

    synchronized void dropDownload(String path) {
        downloads.remove(path);
    }

    boolean timedOut() {
        return Instant.now().isAfter(req.deadline());
    }

    boolean cancelled() {
        return req.cancelled().getAsBoolean() || timedOut();
    }

    private final java.util.concurrent.atomic.AtomicLong steps = new java.util.concurrent.atomic.AtomicLong();

    /**
     * One loop iteration or {@code each} element. {@code maxLoopIterations} is a budget for the whole run, shared
     * by every loop, nested loop, substitution, block and {@code each}, so nesting cannot multiply it (10k^k).
     */
    void step(Position pos) {
        if (steps.incrementAndGet() > cfg.limits.maxLoopIterations()) {
            throw new ScriptError(pos, "loop exceeds the iteration limit", true);
        }
    }

    boolean flag(String name) {
        return req.flags().contains(name);
    }

    /**
     * Copies the upload behind {@code @path} to a fresh staged object and returns that name (commands never see the
     * path). The name is reserved under the lock and the copy runs outside it, so a slow stager blocks only the
     * callers of the same path, which wait for the one copy.
     */
    String stageInput(String path, Position pos) {
        FutureTask<String> task;
        boolean mine;
        synchronized (this) {
            task = inputs.get(path);
            mine = task == null;
            if (mine) {
                if (ended) { // the request is over (an abandoned stage or a host thread got here late): create nothing
                    throw new ScriptError(pos, "cancelled", true);
                }
                String handle = req.files().get(path);
                if (handle == null) {
                    throw new ScriptError(pos, "no file supplied for @" + path, false);
                }
                if (DEV_NULL.equals(handle)) {
                    throw new ScriptError(pos, "@" + path + " is an unreadable object", false);
                }
                String name = "in-" + id();
                copies.add(name);
                task = new FutureTask<>(() -> {
                    try (InputStream in = cfg.stager.openForReading(req.user(), handle); OutputStream o = staged.create(name)) {
                        in.transferTo(o);
                    } finally {
                        boolean late;
                        synchronized (Session.this) {
                            late = ended;
                        }
                        if (late) { // deleteCopies ran before this copy was stored, so it is ours to delete
                            deleteQuietly(name);
                        }
                    }
                    return name;
                });
                inputs.put(path, task);
            }
        }
        if (mine) {
            task.run();
        }
        try {
            while (true) { // bounded wait: re-check the deadline and cancellation, never block for good
                try {
                    return task.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    if (cancelled()) {
                        throw new ScriptError(pos, "cancelled", true);
                    }
                }
            }
        } catch (ExecutionException e) {
            synchronized (this) {
                inputs.remove(path, task); // a failed copy may be retried
            }
            throw new ScriptError(pos, "cannot read the upload for @" + path, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ScriptError(pos, "cancelled", true);
        }
    }

    /** Opens the target of {@code > @path}: null discards (the {@code /dev/null} File value), else a staged object listed as a download once created. */
    synchronized OutputStream outputTarget(String path, Position pos) {
        if (DEV_NULL.equals(req.files().get(path))) {
            return null;
        }
        String name = downloads.getOrDefault(path, "out-" + id());
        OutputStream o = create(name, pos);
        downloads.put(path, name);
        return o;
    }

    OutputStream create(String name, Position pos) {
        try {
            return staged.create(name);
        } catch (IllegalArgumentException e) {
            throw new ScriptError(pos, "invalid staged object name", false);
        } catch (IOException | RuntimeException e) {
            throw new ScriptError(pos, "cannot create the staged object", false);
        }
    }

    /**
     * Ends the request's copies: deletes the {@code in-} names reserved so far and makes any copy still running
     * delete itself when it finishes. Every name is tried even if one delete throws an Error (the first is rethrown
     * after); a RuntimeException is logged and swallowed, so it cannot mask the request's result.
     */
    void deleteCopies() {
        List<String> names;
        synchronized (this) {
            ended = true;
            names = List.copyOf(copies);
            copies.clear();
        }
        Error first = null;
        for (String name : names) {
            try {
                deleteQuietly(name);
            } catch (Error e) {
                if (first == null) {
                    first = e;
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    private void deleteQuietly(String name) {
        try {
            cfg.stager.delete(req.user(), name);
        } catch (RuntimeException e) {
            try {
                System.getLogger("besh.staging").log(System.Logger.Level.WARNING,
                        "cannot delete staged input copy " + name + ": " + e.getClass().getName());
            } catch (RuntimeException ignored) { // a broken logging setup must not skip the other deletes
            }
        }
    }

    private static String id() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
