package io.github.dimipaun.besh.engine.exec;

import io.github.dimipaun.besh.api.Record;
import java.util.ArrayDeque;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A bounded hand-off between two stages. {@link #put} blocks while the pipe is full (back-pressure) and
 * returns false once the consumer is done or the pipe was aborted; {@link #take} blocks while it is empty
 * and returns null at the end. An interrupt makes a blocked call give up (put false, take null) and keeps
 * the interrupt flag set.
 */
final class BoundedPipe {
    static final int DEFAULT_CAPACITY = 64;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notFull = lock.newCondition();
    private final Condition notEmpty = lock.newCondition();
    private final ArrayDeque<Record> queue = new ArrayDeque<>();
    private final int capacity;
    private boolean producerDone;
    private boolean consumerDone;
    private boolean aborted;

    BoundedPipe(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("pipe capacity must be at least 1");
        }
        this.capacity = capacity;
    }

    boolean put(Record r) {
        lock.lock();
        try {
            while (queue.size() >= capacity && !consumerDone && !aborted) {
                notFull.await();
            }
            if (consumerDone || aborted) {
                return false;
            }
            queue.add(r);
            notEmpty.signal();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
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
            Record r = queue.poll();
            notFull.signal();
            return r;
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
            queue.clear();
            notFull.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** Cancellation: unwinds both sides at once. */
    void abort() {
        lock.lock();
        try {
            aborted = true;
            queue.clear();
            notFull.signalAll();
            notEmpty.signalAll();
        } finally {
            lock.unlock();
        }
    }
}
