package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.api.Context;
import io.github.dimipaun.besh.api.Record;
import io.github.dimipaun.besh.record.RecordSize;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A bounded hand-off between two stages. {@link #put} blocks while the pipe is full (back-pressure) and
 * returns false once the consumer is done or the pipe was aborted; {@link #take} blocks while it is empty
 * and returns null at the end. An interrupt makes a blocked call give up (put false, take null) and keeps
 * the interrupt flag set.
 * <p>
 * A queued record is charged to the budget behind {@code charger} while it waits: reserved at {@link #put},
 * given back at {@link #take}, or when the pipe is closed by the consumer or aborted. If the budget is full
 * a put waits while this pipe or one DOWNSTREAM of it ({@link #downstream}) still has records queued (their
 * takes will release; an upstream pipe is drained by this very stage, so it proves nothing) and gives up with
 * {@link #OVER_BUDGET} only when nothing is queued from here on, so a full budget never leaves two sides
 * waiting on each other: the last stage never waits, so the pipes drain from the end. Waiting producers do
 * not count as something that will drain, and a consumer that needs a charge is refused, never made to wait.
 */
final class BoundedPipe {
    static final int DEFAULT_CAPACITY = 64;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notFull = lock.newCondition();
    private final Condition notEmpty = lock.newCondition();
    private record Item(Record record, long cost) {
    }

    /** What {@link #put} returns when the budget refused with nothing queued to wait for. */
    static final int OVER_BUDGET = 2;
    private static final long BUDGET_POLL_MS = 5;

    private final ArrayDeque<Item> queue = new ArrayDeque<>();
    private final Context charger;
    /** Records queued here, or being charged to be queued (counted first, so no charge goes unaccounted). */
    private final AtomicInteger count = new AtomicInteger();
    private volatile BoundedPipe downstream;
    private final int capacity;
    /** The most this pipe queues in bytes (a record is always admitted into an empty pipe), so one pipe cannot starve the rest of the budget. */
    private final long byteCap;
    private long queuedBytes;
    private boolean producerDone;
    private boolean consumerDone;
    private boolean aborted;

    BoundedPipe(int capacity, Context charger, long byteCap) {
        if (capacity < 1) {
            throw new IllegalArgumentException("pipe capacity must be at least 1");
        }
        this.capacity = capacity;
        this.charger = charger;
        this.byteCap = byteCap;
    }

    /** Declares the pipe that the consumer of this one writes into. */
    void downstream(BoundedPipe next) {
        this.downstream = next;
    }

    private int pendingFromHere() {
        int n = 0;
        for (BoundedPipe p = this; p != null; p = p.downstream) {
            n += p.count.get();
        }
        return n;
    }

    /** 0: queued; 1: refused (the pipe is closed or aborted); {@link #OVER_BUDGET}: the budget is full. */
    int put(Record r) {
        long cost = RecordSize.cost(r, charger.limits());
        lock.lock();
        try {
            while ((queue.size() >= capacity || queuedBytes > 0 && queuedBytes + cost > byteCap) && !consumerDone && !aborted) {
                notFull.await();
            }
            // the charge is taken under the lock, so a close or abort cannot slip in between and miss it;
            // the run counter goes up first, so another producer never sees a charge it cannot account for
            while (!consumerDone && !aborted) {
                count.incrementAndGet();
                if (charger.charge(cost)) {
                    queue.add(new Item(r, cost));
                    queuedBytes += cost;
                    notEmpty.signal();
                    return 0;
                }
                count.decrementAndGet();
                if (pendingFromHere() == 0) {
                    charger.refused(); // nothing will drain: the refusal is final
                    return OVER_BUDGET;
                }
                notFull.await(BUDGET_POLL_MS, TimeUnit.MILLISECONDS);
            }
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 1;
        } finally {
            lock.unlock();
        }
    }

    Record take() {
        lock.lock();
        try {
            while (queue.isEmpty() && !producerDone && !aborted) {
                notEmpty.await();
            }
            if (aborted || queue.isEmpty()) {
                return null;
            }
            Item it = queue.poll();
            queuedBytes -= it.cost();
            charger.release(it.cost());
            count.decrementAndGet();
            notFull.signal();
            return it.record();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            lock.unlock();
        }
    }

    /** The producer has finished; the consumer drains what is queued, then sees the end. */
    void closeProducer() {
        lock.lock();
        try {
            producerDone = true;
            notEmpty.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** The consumer has finished; queued items are dropped and the producer's next put returns false. */
    void closeConsumer() {
        lock.lock();
        try {
            consumerDone = true;
            drain();
            notFull.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private void drain() {
        long held = 0;
        for (Item it : queue) {
            held += it.cost();
        }
        int n = queue.size();
        queue.clear();
        charger.release(held);
        queuedBytes = 0;
        count.addAndGet(-n);
    }

    /** Cancellation: unwinds both sides at once. */
    void abort() {
        lock.lock();
        try {
            aborted = true;
            drain();
            notFull.signalAll();
            notEmpty.signalAll();
        } finally {
            lock.unlock();
        }
    }
}
