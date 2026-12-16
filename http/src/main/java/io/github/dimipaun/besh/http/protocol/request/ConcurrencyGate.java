package io.github.dimipaun.besh.http.protocol.request;

import java.util.HashMap;
import java.util.Map;

/** Bounds concurrent requests per user and in total (F45). */
final class ConcurrencyGate {
    private final int perUser;
    private final int total;
    private final Map<String, Integer> byUser = new HashMap<>();
    private int running;

    ConcurrencyGate(int perUser, int total) {
        this.perUser = perUser;
        this.total = total;
    }

    synchronized boolean tryAcquire(String user) {
        int mine = byUser.getOrDefault(user, 0);
        if (mine >= perUser || running >= total) {
            return false;
        }
        byUser.put(user, mine + 1);
        running++;
        return true;
    }

    synchronized void release(String user) {
        byUser.merge(user, -1, (a, b) -> a + b == 0 ? null : a + b);
        running--;
    }
}
