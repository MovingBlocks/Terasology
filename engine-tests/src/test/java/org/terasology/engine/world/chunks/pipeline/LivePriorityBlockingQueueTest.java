// Copyright 2026 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.pipeline;

import org.joml.Vector3i;
import org.joml.Vector3ic;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class LivePriorityBlockingQueueTest {

    @Test
    public void testLiveBestAfterCenterMoves() throws InterruptedException {
        AtomicReference<Vector3i> center = new AtomicReference<>(new Vector3i(0, 0, 0));
        Comparator<PositionItem> dynamicComparator = (a, b) -> {
            int da = (int) a.position.gridDistance(center.get());
            int db = (int) b.position.gridDistance(center.get());
            return Integer.compare(da, db);
        };

        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, dynamicComparator);

        PositionItem nearInitial = new PositionItem("nearInitial", new Vector3i(1, 0, 0));
        PositionItem farInitial = new PositionItem("farInitial", new Vector3i(50, 0, 0));

        // Insert while center is at (0, 0, 0)
        queue.add(farInitial);
        queue.add(nearInitial);

        // Center moves to (50, 0, 0). Now farInitial (dist 0) is strictly closer than nearInitial (dist 49)!
        center.set(new Vector3i(50, 0, 0));

        // The live-best element must be farInitial
        PositionItem firstOut = queue.take();
        assertEquals(farInitial, firstOut, "Queue must return the element nearest to the NEW center at extraction time");
    }

    @Test
    public void testTiesAreFifo() throws InterruptedException {
        Vector3i center = new Vector3i(0, 0, 0);
        Comparator<PositionItem> comparator = Comparator.comparingInt(a -> (int) a.position.gridDistance(center));

        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, comparator);

        // All items have identical distance = 5
        PositionItem item1 = new PositionItem("first", new Vector3i(5, 0, 0));
        PositionItem item2 = new PositionItem("second", new Vector3i(-5, 0, 0));
        PositionItem item3 = new PositionItem("third", new Vector3i(0, 5, 0));

        queue.add(item1);
        queue.add(item2);
        queue.add(item3);

        assertEquals(item1, queue.take(), "Ties must be resolved in FIFO order (item1 first)");
        assertEquals(item2, queue.take(), "Ties must be resolved in FIFO order (item2 second)");
        assertEquals(item3, queue.take(), "Ties must be resolved in FIFO order (item3 third)");
    }

    @Test
    public void testRemoveObjectWorks() throws InterruptedException {
        Vector3i center = new Vector3i(0, 0, 0);
        Comparator<PositionItem> comparator = Comparator.comparingInt(a -> (int) a.position.gridDistance(center));

        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, comparator);

        PositionItem item1 = new PositionItem("item1", new Vector3i(1, 0, 0));
        PositionItem item2 = new PositionItem("item2", new Vector3i(2, 0, 0));
        PositionItem item3 = new PositionItem("item3", new Vector3i(3, 0, 0));

        queue.add(item1);
        queue.add(item2);
        queue.add(item3);

        assertTrue(queue.remove(item2), "remove(item2) should return true");
        assertFalse(queue.contains(item2), "queue should no longer contain item2");
        assertEquals(2, queue.size(), "size should be 2 after removal");

        assertEquals(item1, queue.take());
        assertEquals(item3, queue.take());
        assertTrue(queue.isEmpty());
    }

    @Test
    public void testConcurrentProducersAndConsumers() throws InterruptedException {
        Vector3i center = new Vector3i(0, 0, 0);
        Comparator<PositionItem> comparator = Comparator.comparingInt(a -> (int) a.position.gridDistance(center));

        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, comparator);

        int numProducers = 4;
        int itemsPerProducer = 500;
        int totalItems = numProducers * itemsPerProducer;

        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch startLatch = new CountDownLatch(1);
            CountDownLatch doneLatch = new CountDownLatch(numProducers + 4);

            Set<String> produced = ConcurrentHashMap.newKeySet();
            Set<String> consumed = ConcurrentHashMap.newKeySet();

            // 4 producers
            for (int p = 0; p < numProducers; p++) {
                final int producerId = p;
                executor.submit(() -> {
                    try {
                        startLatch.await();
                        for (int i = 0; i < itemsPerProducer; i++) {
                            String name = "p" + producerId + "_" + i;
                            produced.add(name);
                            queue.put(new PositionItem(name, new Vector3i(i, 0, 0)));
                        }
                    } catch (InterruptedException ignored) {
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }

            // 4 consumers
            for (int c = 0; c < 4; c++) {
                executor.submit(() -> {
                    try {
                        startLatch.await();
                        while (consumed.size() < totalItems) {
                            PositionItem item = queue.poll(50, TimeUnit.MILLISECONDS);
                            if (item != null) {
                                consumed.add(item.name);
                            }
                        }
                    } catch (InterruptedException ignored) {
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }

            startLatch.countDown();
            assertTrue(doneLatch.await(10, TimeUnit.SECONDS), "Concurrent test should finish within 10 seconds");

            assertEquals(totalItems, produced.size(), "All items must be produced");
            assertEquals(totalItems, consumed.size(), "All items must be consumed with no duplicates");
            assertEquals(produced, consumed, "Consumed items must match produced items");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void testTakeBlocksUntilElementArrives() throws InterruptedException {
        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, Comparator.comparing((PositionItem p) -> p.name));
        AtomicReference<PositionItem> taken = new AtomicReference<>();
        CountDownLatch threadStarted = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(1);

        Thread taker = new Thread(() -> {
            threadStarted.countDown();
            try {
                taken.set(queue.take());
            } catch (InterruptedException ignored) {
            } finally {
                doneLatch.countDown();
            }
        });
        taker.start();

        assertTrue(threadStarted.await(2, TimeUnit.SECONDS));
        Thread.sleep(100);
        assertTrue(taker.isAlive() && doneLatch.getCount() == 1, "take() must block when queue is empty");

        PositionItem item = new PositionItem("unblock", new Vector3i(0, 0, 0));
        queue.offer(item);

        assertTrue(doneLatch.await(2, TimeUnit.SECONDS), "take() must unblock upon offer()");
        assertEquals(item, taken.get(), "take() must return the offered item");
    }

    @Test
    public void testPollTimeoutReturnsNull() throws InterruptedException {
        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, Comparator.comparing((PositionItem p) -> p.name));
        long start = System.currentTimeMillis();
        PositionItem item = queue.poll(100, TimeUnit.MILLISECONDS);
        long elapsed = System.currentTimeMillis() - start;

        assertNull(item, "poll() with timeout on empty queue must return null");
        assertTrue(elapsed >= 90, "poll() must wait at least timeout duration");
    }

    @Test
    public void testInterruptDuringTakeThrowsInterruptedException() throws InterruptedException {
        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, Comparator.comparing((PositionItem p) -> p.name));
        AtomicReference<Throwable> caught = new AtomicReference<>();
        CountDownLatch threadStarted = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(1);

        Thread taker = new Thread(() -> {
            threadStarted.countDown();
            try {
                queue.take();
            } catch (Throwable t) {
                caught.set(t);
            } finally {
                doneLatch.countDown();
            }
        });
        taker.start();

        assertTrue(threadStarted.await(2, TimeUnit.SECONDS));
        Thread.sleep(100);
        taker.interrupt();

        assertTrue(doneLatch.await(2, TimeUnit.SECONDS), "Thread should terminate upon interruption");
        assertTrue(caught.get() instanceof InterruptedException, "take() must throw InterruptedException when interrupted");
    }

    @Test
    public void testOfferRacesWithTake() throws InterruptedException {
        AtomicReference<Vector3i> center = new AtomicReference<>(new Vector3i(0, 0, 0));
        Supplier<ToIntFunction<PositionItem>> scorerFactory = () -> {
            Vector3i c = center.get();
            return (PositionItem a) -> (int) a.position.gridDistance(c);
        };
        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, scorerFactory);

        int total = 1000;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(total);
            Set<String> consumed = ConcurrentHashMap.newKeySet();

            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        while (consumed.size() < total) {
                            PositionItem item = queue.take();
                            if (consumed.add(item.name)) {
                                done.countDown();
                            }
                        }
                    } catch (InterruptedException ignored) {
                    }
                });
            }

            for (int p = 0; p < 2; p++) {
                final int pid = p;
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < total / 2; i++) {
                            center.set(new Vector3i(i, 0, 0));
                            queue.offer(new PositionItem("p" + pid + "_" + i, new Vector3i(i, 0, 0)));
                        }
                    } catch (InterruptedException ignored) {
                    }
                });
            }

            start.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS), "Racing offers and takes must complete without deadlock");
            assertEquals(total, consumed.size(), "All items must be consumed");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void testZeroScorePreservesFifoAndPeekAgrees() throws InterruptedException {
        Supplier<ToIntFunction<PositionItem>> scorerFactory = () ->
                item -> (int) item.position.gridDistance(new Vector3i(0, 0, 0));
        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, scorerFactory);

        PositionItem a = new PositionItem("A", new Vector3i(0, 0, 0));
        PositionItem b = new PositionItem("B", new Vector3i(0, 0, 0));
        PositionItem c = new PositionItem("C", new Vector3i(0, 0, 0));
        PositionItem d = new PositionItem("D", new Vector3i(0, 0, 0));
        queue.offer(a);
        queue.offer(b);
        queue.offer(c);
        queue.offer(d);

        assertEquals(a, queue.peek());
        assertEquals(a, queue.take());
        assertEquals(b, queue.peek());
        assertEquals(b, queue.take());
        assertEquals(c, queue.peek());
        assertEquals(c, queue.take());
        assertEquals(d, queue.peek());
        assertEquals(d, queue.take());
    }

    @Test
    public void testSnapshotIteratorRemoveAllRetainAllAndDoubleRemove() throws InterruptedException {
        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16,
                () -> item -> (int) item.position.gridDistance(new Vector3i(0, 0, 0)));
        PositionItem a = new PositionItem("A", new Vector3i(1, 0, 0));
        PositionItem b = new PositionItem("B", new Vector3i(2, 0, 0));
        PositionItem c = new PositionItem("C", new Vector3i(3, 0, 0));
        queue.offer(a);
        queue.offer(b);
        queue.offer(c);

        assertTrue(queue.removeAll(List.of(a)), "removeAll should remove A from the backing queue");
        assertEquals(2, queue.size());
        assertFalse(queue.contains(a));

        assertTrue(queue.retainAll(List.of(b)), "retainAll should keep only B");
        assertEquals(1, queue.size());
        assertEquals(b, queue.peek());

        java.util.Iterator<PositionItem> it = queue.iterator();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, it::remove,
                "remove() before next() must throw");
        assertEquals(b, it.next());
        it.remove();
        assertTrue(queue.isEmpty(), "iterator.remove() should remove B from the backing queue");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, it::remove,
                "double remove() must throw");
    }

    @Test
    public void testDrainToUsesLiveOrderAndFifoTies() {
        AtomicReference<Vector3i> center = new AtomicReference<>(new Vector3i(0, 0, 0));
        Supplier<ToIntFunction<PositionItem>> scorerFactory = () -> {
            Vector3i c = center.get();
            return item -> (int) item.position.gridDistance(c);
        };
        LivePriorityBlockingQueue<PositionItem> queue = new LivePriorityBlockingQueue<>(16, scorerFactory);

        PositionItem tie1 = new PositionItem("tie1", new Vector3i(50, 1, 0));
        PositionItem tie2 = new PositionItem("tie2", new Vector3i(50, -1, 0));
        PositionItem origin = new PositionItem("origin", new Vector3i(0, 0, 0));
        PositionItem exactCenter = new PositionItem("center", new Vector3i(50, 0, 0));

        queue.offer(origin);
        queue.offer(tie1);
        queue.offer(tie2);
        queue.offer(exactCenter);

        center.set(new Vector3i(50, 0, 0));

        List<PositionItem> drained = new ArrayList<>();
        int count = queue.drainTo(drained, 3);
        assertEquals(3, count);
        assertEquals(List.of(exactCenter, tie1, tie2), drained);
        assertEquals(1, queue.size());
        assertEquals(origin, queue.poll());
    }

    private static class PositionItem {
        final String name;
        final Vector3ic position;

        PositionItem(String name, Vector3ic position) {
            this.name = name;
            this.position = position;
        }

        @Override
        public String toString() {
            return name + "@" + position;
        }
    }
}
