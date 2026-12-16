package io.github.dimipaun.besh.engine.interp;

import io.github.dimipaun.besh.lang.Position;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** State shared by every run of one request: staged inputs and downloads, cancellation. */
final class Session {
    static final String DEV_NULL = "/dev/null";

    final Interpreter cfg;
    final Interpreter.Request req;
    final Staged staged;
    private final Map<String, String> downloads = new LinkedHashMap<>();
    private final Map<String, String> inputs = new HashMap<>();

    Session(Interpreter cfg, Interpreter.Request req) {
        this.cfg = cfg;
        this.req = req;
        this.staged = new Staged(cfg.stager, req.user());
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

    boolean flag(String name) {
        return req.flags().contains(name);
    }

    /** Copies the upload behind {@code @path} to a fresh staged object and returns that name (commands never see the path). */
    synchronized String stageInput(String path, Position pos) {
        String known = inputs.get(path);
        if (known != null) {
            return known;
        }
        String handle = req.files().get(path);
        if (handle == null) {
            throw new ScriptError(pos, "no file supplied for @" + path, false);
        }
        if (DEV_NULL.equals(handle)) {
            throw new ScriptError(pos, "@" + path + " is an unreadable object", false);
        }
        String name = "in-" + id();
        try (InputStream in = cfg.stager.openForReading(req.user(), handle); OutputStream o = staged.create(name)) {
            in.transferTo(o);
        } catch (IOException | RuntimeException e) {
            throw new ScriptError(pos, "cannot read the upload for @" + path, false);
        }
        inputs.put(path, name);
        return name;
    }

    /** Opens the target of {@code > @path}: null discards (the {@code /dev/null} File value), else a fresh staged object. */
    synchronized OutputStream outputTarget(String path, Position pos) {
        if (DEV_NULL.equals(req.files().get(path))) {
            return null;
        }
        String name = downloads.computeIfAbsent(path, p -> "out-" + id());
        return create(name, pos);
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

    private static String id() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
