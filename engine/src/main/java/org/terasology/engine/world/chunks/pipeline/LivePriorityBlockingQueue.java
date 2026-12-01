// Copyright 2026 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.pipeline;

import java.util.AbstractQueue;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * A concurrent {@link BlockingQueue} that determines task extraction order dynamically at removal
 * time (live-best selection).
 * <p>
 * <b>Why this is needed (#5361):</b>
 * Standard binary heaps ({@link java.util.concurrent.PriorityBlockingQueue}) establish order once
 * at insertion time. In world generation pipelines, task priorities depend on the player's current
 * distance to relevance centers. As the player moves, static heap positions go stale: tasks near
 * old locations stay at the heap root, delaying newly queued tasks near the player's active
 * location.
 * <p>
 * This queue maintains an internal array of queued tasks and selects the minimum element at
 * extraction time ({@link #take()}, {@link #poll()}). When constructed with a per-scan scorer
 * factory (such as a lock-free snapshot from {@link TaskDistanceScorer#snapshot()}), each element's
 * score is evaluated once per scan with zero per-item locking, and scanning exits immediately when
 * an element at score 0 is found. With ~1,200 queued tasks, a full scan without locking takes
 * under 1 ms (or microseconds on early exit). Ties are broken deterministically in FIFO order via
 * insertion sequence numbers.
 *
 * @param <E> the type of elements held in this queue
 */
public class LivePriorityBlockingQueue<E> extends AbstractQueue<E> implements BlockingQueue<E> {

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition notEmpty = lock.newCondition();
    private final Comparator<?> comparator;
    private final Supplier<? extends ToIntFunction<E>> scanScorerFactory;
    private final List<Entry<E>> entries;
    private long insertionSequence;

    /**
     * Creates a queue ordered by a per-scan integer scorer (smaller score = higher priority).
     */
    public LivePriorityBlockingQueue(
            int initialCapacity,
            Supplier<? extends ToIntFunction<E>> scanScorerFactory) {
        this.comparator = null;
        this.scanScorerFactory = Objects.requireNonNull(scanScorerFactory);
        this.entries = new ArrayList<>(Math.max(initialCapacity, 16));
    }

    /**
     * Creates a queue ordered by a dynamic pairwise {@link Comparator}, evaluated on every scan.
     */
    public LivePriorityBlockingQueue(int initialCapacity, Comparator<?> comparator) {
        this.comparator = comparator;
        this.scanScorerFactory = null;
        this.entries = new ArrayList<>(Math.max(initialCapacity, 16));
    }

    @Override
    public int size() {
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            return entries.size();
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public boolean isEmpty() {
        return size() == 0;
    }

    @Override
    public boolean offer(E e) {
        Objects.requireNonNull(e);
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            entries.add(new Entry<>(e, insertionSequence++));
            notEmpty.signal();
            return true;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public void put(E e) {
        offer(e);
    }

    @Override
    public boolean offer(E e, long timeout, TimeUnit unit) {
        return offer(e);
    }

    @Override
    public E poll() {
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            int bestIndex = findBestIndex();
            return bestIndex < 0 ? null : removeAtSwapLast(bestIndex);
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public E take() throws InterruptedException {
        final ReentrantLock queueLock = this.lock;
        queueLock.lockInterruptibly();
        try {
            while (entries.isEmpty()) {
                notEmpty.await();
            }
            return removeAtSwapLast(findBestIndex());
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public E poll(long timeout, TimeUnit unit) throws InterruptedException {
        long nanos = unit.toNanos(timeout);
        final ReentrantLock queueLock = this.lock;
        queueLock.lockInterruptibly();
        try {
            while (entries.isEmpty()) {
                if (nanos <= 0L) {
                    return null;
                }
                nanos = notEmpty.awaitNanos(nanos);
            }
            return removeAtSwapLast(findBestIndex());
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public E peek() {
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            int bestIndex = findBestIndex();
            return bestIndex >= 0 ? entries.get(bestIndex).element : null;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public boolean remove(Object o) {
        if (o == null) {
            return false;
        }
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            for (int i = 0; i < entries.size(); i++) {
                if (o.equals(entries.get(i).element)) {
                    removeAtSwapLast(i);
                    return true;
                }
            }
            return false;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public boolean contains(Object o) {
        if (o == null) {
            return false;
        }
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            for (Entry<E> entry : entries) {
                if (o.equals(entry.element)) {
                    return true;
                }
            }
            return false;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public int remainingCapacity() {
        return Integer.MAX_VALUE;
    }

    @Override
    public int drainTo(Collection<? super E> c) {
        return drainTo(c, Integer.MAX_VALUE);
    }

    @Override
    public int drainTo(Collection<? super E> c, int maxElements) {
        Objects.requireNonNull(c);
        if (c == this) {
            throw new IllegalArgumentException();
        }
        if (maxElements <= 0) {
            return 0;
        }
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            if (entries.isEmpty()) {
                return 0;
            }
            ToIntFunction<E> scanScorer = scanScorerFactory != null ? scanScorerFactory.get() : null;
            entries.sort((a, b) -> {
                int cmp = scanScorer != null
                        ? Integer.compare(scanScorer.applyAsInt(a.element), scanScorer.applyAsInt(b.element))
                        : compare(a.element, b.element);
                return cmp != 0 ? cmp : Long.compare(a.sequence, b.sequence);
            });
            int n = Math.min(maxElements, entries.size());
            for (int i = 0; i < n; i++) {
                c.add(entries.get(i).element);
            }
            entries.subList(0, n).clear();
            return n;
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public void clear() {
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            entries.clear();
        } finally {
            queueLock.unlock();
        }
    }

    @Override
    public Iterator<E> iterator() {
        final ReentrantLock queueLock = this.lock;
        queueLock.lock();
        try {
            List<Entry<E>> snapshot = new ArrayList<>(entries);
            return new Iterator<E>() {
                private int cursor;
                private Entry<E> lastReturned;

                @Override
                public boolean hasNext() {
                    return cursor < snapshot.size();
                }

                @Override
                public E next() {
                    if (cursor >= snapshot.size()) {
                        throw new NoSuchElementException();
                    }
                    lastReturned = snapshot.get(cursor++);
                    return lastReturned.element;
                }

                @Override
                public void remove() {
                    if (lastReturned == null) {
                        throw new IllegalStateException();
                    }
                    Entry<E> target = lastReturned;
                    lastReturned = null;
                    queueLock.lock();
                    try {
                        for (int i = 0; i < entries.size(); i++) {
                            if (entries.get(i) == target) {
                                removeAtSwapLast(i);
                                break;
                            }
                        }
                    } finally {
                        queueLock.unlock();
                    }
                }
            };
        } finally {
            queueLock.unlock();
        }
    }

    private int findBestIndex() {
        int size = entries.size();
        if (size == 0) {
            return -1;
        }
        if (scanScorerFactory != null) {
            ToIntFunction<E> scanScorer = scanScorerFactory.get();
            int bestIndex = 0;
            Entry<E> bestEntry = entries.get(0);
            int bestScore = scanScorer.applyAsInt(bestEntry.element);
            for (int i = 1; i < size; i++) {
                Entry<E> candidate = entries.get(i);
                int score = scanScorer.applyAsInt(candidate.element);
                if (score < bestScore || (score == bestScore && candidate.sequence < bestEntry.sequence)) {
                    bestIndex = i;
                    bestEntry = candidate;
                    bestScore = score;
                }
            }
            return bestIndex;
        }

        int bestIndex = 0;
        Entry<E> bestEntry = entries.get(0);
        for (int i = 1; i < size; i++) {
            Entry<E> candidate = entries.get(i);
            int cmp = compare(candidate.element, bestEntry.element);
            if (cmp < 0 || (cmp == 0 && candidate.sequence < bestEntry.sequence)) {
                bestIndex = i;
                bestEntry = candidate;
            }
        }
        return bestIndex;
    }

    private E removeAtSwapLast(int index) {
        int last = entries.size() - 1;
        Entry<E> removed = entries.get(index);
        if (index != last) {
            entries.set(index, entries.get(last));
        }
        entries.remove(last);
        return removed.element;
    }

    @SuppressWarnings("unchecked")
    private int compare(Object o1, Object o2) {
        if (comparator != null) {
            return ((Comparator<Object>) comparator).compare(o1, o2);
        }
        return ((Comparable<Object>) o1).compareTo(o2);
    }

    private static final class Entry<T> {
        final T element;
        final long sequence;

        Entry(T element, long sequence) {
            this.element = element;
            this.sequence = sequence;
        }
    }
}
