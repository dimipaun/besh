package io.github.dimipaun.besh.http.protocol.request;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Remembers the requests that ran a script, so that a repeated one is refused (F120): a browser may send a request
 * again by itself when its connection breaks.
 *
 * <p>shortcut: in memory, for one process and all users together; a host with several nodes that needs more must share
 * the ids between them, which needs an interface for the host to implement.
 */
final class RequestIds {
    static final Duration KEEP = Duration.ofMinutes(10);
    static final int MAX = 100_000;

    private record Key(String user, String id) {
    }

    private final Clock clock;
    private final int max;
    private final Set<Key> open = new HashSet<>();
    private final Map<Key, Instant> ran = new LinkedHashMap<>(); // the oldest first

    RequestIds(Clock clock, int max) {
        this.clock = clock;
        this.max = max;
    }

    /**
     * Reserves an id while its request is served.
     *
     * @param user the caller
     * @param id the id, or null for a request without one
     * @return the claim to close after the request, or null when the id is taken
     */
    synchronized Claim claim(String user, String id) {
        if (id == null) {
            return new Claim(null);
        }
        Instant old = clock.instant().minus(KEEP);
        for (var ends = ran.values().iterator(); ends.hasNext() && !ends.next().isAfter(old); ) {
            ends.remove();
        }
        Key key = new Key(user, id);
        return !ran.containsKey(key) && open.add(key) ? new Claim(key) : null;
    }

    private synchronized void settle(Key key, boolean started) {
        open.remove(key);
        if (started) {
            ran.put(key, clock.instant());
            if (ran.size() > max) {
                ran.remove(ran.keySet().iterator().next());
            }
        }
    }

    /** One request's hold on its id. The id is free again after {@link #close}, unless the script may have run. */
    final class Claim implements AutoCloseable {
        private final Key key;
        private boolean started;

        private Claim(Key key) {
            this.key = key;
        }

        /** Call right before the script is run or handed over. */
        void ran() {
            started = true;
        }

        @Override
        public void close() {
            if (key != null) {
                settle(key, started);
            }
        }
    }
}
