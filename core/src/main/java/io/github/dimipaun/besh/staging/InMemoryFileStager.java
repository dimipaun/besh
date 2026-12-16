package io.github.dimipaun.besh.staging;

import io.github.dimipaun.besh.spi.FileStager;
import io.github.dimipaun.besh.spi.Limits;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * An in-memory {@link FileStager}. <b>For tests and demos only:</b> it keeps everything on the heap,
 * loses it on restart and cannot be shared between nodes. A production host supplies its own stager.
 *
 * <p>A handle is {@code b64(user).direction.expiryMillis.b64(ref).b64(hmac)}, signed with the
 * instance key. The only way to use a handle is {@link #parse}, which checks the signature, so a URL
 * or any string this instance did not mint is refused with a {@link SecurityException} (SSRF guard).
 * The maps are guarded by this instance's lock: mint, validate, open and the bookkeeping steps of
 * {@code storeUpload} and of a writer's {@code close} take it. Streaming IO (reading an upload body,
 * buffering a write) happens outside the lock.
 *
 * <p>Known test-grade limits: an upload body is buffered before the per-user bytes check, so concurrent
 * uploads can hold N x {@code maxStagedObjectBytes} on the heap. No handle length bound is enforced here;
 * the HTTP layer must cap URL length. Eviction uses the injected wall clock, so a clock stepping backwards
 * can make an evicted burned handle usable again.
 */
public final class InMemoryFileStager implements FileStager {
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Handle(String user, Direction direction, Instant expires, String ref) { }

    private record Obj(byte[] data, Instant expires) { }

    private final byte[] key;
    private final Limits limits;
    private final String baseUrl;
    private final Duration ttl;
    private final Clock clock;
    private final Map<String, Map<String, Obj>> named = new HashMap<>();   // user -> name -> object
    private final Map<String, Map<String, Obj>> uploads = new HashMap<>(); // user -> upload id -> object
    private final Map<String, Instant> burned = new HashMap<>();           // upload id -> handle expiry

    /**
     * Creates a stager.
     *
     * @param key the HMAC key, per instance; a host on several nodes would share one
     * @param limits the staged-object bounds
     * @param baseUrl the URL prefix of the staging endpoint, without a trailing slash
     * @param ttl how long handles and staged objects live
     * @param clock the time source
     */
    public InMemoryFileStager(byte[] key, Limits limits, String baseUrl, Duration ttl, Clock clock) {
        Objects.requireNonNull(key, "key");
        if (key.length < 32) {
            throw new IllegalArgumentException("key must be at least 32 bytes");
        }
        this.key = key.clone();
        this.limits = Objects.requireNonNull(limits, "limits");
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl");
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public synchronized Target mintUpload(String user) {
        byte[] id = new byte[16];
        RANDOM.nextBytes(id);
        return mint(user, Direction.UPLOAD, B64.encodeToString(id));
    }

    @Override
    public synchronized Target mintDownload(String user, String name) {
        return mint(user, Direction.DOWNLOAD, checkName(name));
    }

    @Override
    public synchronized boolean validate(String user, Direction direction, String handle) {
        try {
            Handle h = parse(handle);
            return h.user.equals(user) && h.direction == direction;
        } catch (SecurityException e) {
            return false;
        }
    }

    @Override
    public synchronized InputStream openForReading(String user, String handle) throws IOException {
        Handle h = parse(handle);
        if (!h.user.equals(user) || h.direction != Direction.UPLOAD) {
            throw new SecurityException("handle not valid for this user and direction");
        }
        evict();
        Obj o = uploads.getOrDefault(user, Map.of()).get(h.ref);
        if (o == null) {
            throw new IOException("nothing uploaded for this handle");
        }
        return new ByteArrayInputStream(o.data);
    }

    @Override
    public OutputStream createForWriting(String user, String name) throws IOException {
        checkName(name);
        long max = limits.maxStagedObjectBytes();
        return new OutputStream() {
            private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
            private boolean failed;
            private boolean closed;

            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (failed || buf.size() + (long) len > max) {
                    failed = true;
                    throw new IOException("staged object exceeds " + max + " bytes");
                }
                buf.write(b, off, len);
            }

            @Override
            public void close() throws IOException {
                if (closed) {
                    return;
                }
                closed = true;
                if (!failed) {
                    commit(named, user, name, buf.toByteArray(), clock.instant().plus(ttl));
                }
            }
        };
    }

    @Override
    public synchronized InputStream open(String user, String name) throws IOException {
        checkName(name);
        evict();
        Obj o = named.getOrDefault(user, Map.of()).get(name);
        if (o == null) {
            throw new IOException("no such staged object: " + name);
        }
        return new ByteArrayInputStream(o.data);
    }

    @Override
    public synchronized void delete(String user, String name) {
        checkName(name);
        Map<String, Obj> mine = named.get(user);
        if (mine != null) {
            mine.remove(name); // quota counts live objects, so removing releases it
        }
    }

    @Override
    public synchronized List<String> names(String user) {
        evict();
        return named.getOrDefault(user, Map.of()).keySet().stream().sorted().toList();
    }

    @Override
    public void storeUpload(String handle, InputStream body) throws IOException {
        Handle h;
        synchronized (this) {
            h = parse(handle);
            if (h.direction != Direction.UPLOAD) {
                throw new SecurityException("not an upload handle");
            }
            evict();
            // burn first: a failed or oversized attempt still spends the handle (F44)
            if (burned.putIfAbsent(h.ref, h.expires) != null) {
                throw new IOException("upload handle already used");
            }
        }
        long max = limits.maxStagedObjectBytes();
        long cap = Math.max(-1, Math.min(max, Integer.MAX_VALUE - 9)); // a negative limit refuses every body
        byte[] data = body.readNBytes((int) cap + 1);
        if (data.length > cap) {
            throw new IOException("upload exceeds " + max + " bytes");
        }
        commit(uploads, h.user, h.ref, data, h.expires);
    }

    @Override
    public synchronized InputStream openDownload(String handle) throws IOException {
        Handle h = parse(handle);
        if (h.direction != Direction.DOWNLOAD) {
            throw new SecurityException("not a download handle");
        }
        return open(h.user, h.ref);
    }

    private synchronized void commit(Map<String, Map<String, Obj>> store, String user, String key, byte[] data,
            Instant expires) throws IOException {
        evict();
        Map<String, Obj> mine = store.computeIfAbsent(user, u -> new HashMap<>());
        Obj old = mine.get(key);
        int count = size(named, user) + size(uploads, user) + (old == null ? 1 : 0);
        long bytes = bytes(named, user) + bytes(uploads, user) - (old == null ? 0 : old.data.length) + data.length;
        if (count > limits.maxStagedObjectsPerUser() || bytes > limits.maxStagedBytesPerUser()) {
            throw new IOException("staged object limit exceeded for user");
        }
        mine.put(key, new Obj(data, expires));
    }

    private static int size(Map<String, Map<String, Obj>> store, String user) {
        return store.getOrDefault(user, Map.of()).size();
    }

    private static long bytes(Map<String, Map<String, Obj>> store, String user) {
        return store.getOrDefault(user, Map.of()).values().stream().mapToLong(o -> o.data.length).sum();
    }

    private void evict() {
        Instant now = clock.instant();
        named.values().forEach(m -> m.values().removeIf(o -> !o.expires.isAfter(now)));
        uploads.values().forEach(m -> m.values().removeIf(o -> !o.expires.isAfter(now)));
        burned.values().removeIf(e -> !e.isAfter(now));
    }

    private static String checkName(String name) {
        if (name == null || !NAME.matcher(name).matches() || name.startsWith(".") || name.startsWith("-")) {
            throw new IllegalArgumentException("invalid staged object name");
        }
        return name;
    }

    private Target mint(String user, Direction direction, String ref) {
        Instant expires = clock.instant().plus(ttl);
        byte[] u = user.getBytes(StandardCharsets.UTF_8);
        if (!new String(u, StandardCharsets.UTF_8).equals(user)) { // a lone surrogate would become '?'
            throw new IllegalArgumentException("user is not valid UTF-16");
        }
        String body = B64.encodeToString(u) + "." + direction + "."
            + expires.toEpochMilli() + "." + B64.encodeToString(ref.getBytes(StandardCharsets.UTF_8));
        String handle = body + "." + B64.encodeToString(hmac(body));
        return new Target(handle, baseUrl + "/" + handle, expires);
    }

    /** Verifies signature, structure and expiry; the one gate every handle passes through. */
    private Handle parse(String handle) {
        try {
            String[] p = handle.split("\\.", -1);
            if (p.length != 5) {
                throw new SecurityException("not a staging handle");
            }
            // compare the encoded strings: decoding would accept non-canonical last characters and padding
            byte[] expected = B64.encodeToString(hmac(p[0] + "." + p[1] + "." + p[2] + "." + p[3]))
                .getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(p[4].getBytes(StandardCharsets.UTF_8), expected)) {
                throw new SecurityException("bad handle signature");
            }
            Instant expires = Instant.ofEpochMilli(Long.parseLong(p[2]));
            if (!expires.isAfter(clock.instant())) {
                throw new SecurityException("handle expired");
            }
            Base64.Decoder d = Base64.getUrlDecoder();
            return new Handle(new String(d.decode(p[0]), StandardCharsets.UTF_8), Direction.valueOf(p[1]), expires,
                new String(d.decode(p[3]), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new SecurityException("not a staging handle");
        }
    }

    private byte[] hmac(String s) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(s.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
