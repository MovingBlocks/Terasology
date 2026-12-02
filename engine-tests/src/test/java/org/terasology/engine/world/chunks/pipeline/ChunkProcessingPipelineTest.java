// Copyright 2021 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.pipeline;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import org.joml.Vector3i;
import org.joml.Vector3ic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.terasology.engine.TerasologyTestingEnvironment;
import org.terasology.engine.registry.CoreRegistry;
import org.terasology.engine.world.block.BlockManager;
import org.terasology.engine.world.block.internal.BlockManagerImpl;
import org.terasology.engine.world.block.tiles.NullWorldAtlas;
import org.terasology.engine.world.chunks.Chunk;
import org.terasology.engine.world.chunks.blockdata.ExtraBlockDataManager;
import org.terasology.engine.world.chunks.internal.ChunkImpl;
import org.terasology.engine.world.chunks.pipeline.stages.ChunkTaskProvider;
import org.terasology.gestalt.assets.management.AssetManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_METHOD)
@Tag("TteTest")
class ChunkProcessingPipelineTest extends TerasologyTestingEnvironment {

    private final BlockManager blockManager = new BlockManagerImpl(new NullWorldAtlas(),
            CoreRegistry.get(AssetManager.class));
    private final ExtraBlockDataManager extraDataManager = new ExtraBlockDataManager();
    private ChunkProcessingPipeline pipeline;

    @Test
    void simpleProcessingSuccess() throws ExecutionException, InterruptedException, TimeoutException {
        pipeline = new ChunkProcessingPipeline(0, (p) -> null, (o1, o2) -> 0);

        Vector3i chunkPos = new Vector3i(0, 0, 0);
        Chunk chunk = createChunkAt(chunkPos);

        pipeline.addStage(ChunkTaskProvider.create("dummy task", (c) -> c));

        Future<Chunk> chunkFuture = pipeline.invokeGeneratorTask(new Vector3i(0, 0, 0), () -> chunk);
        Chunk chunkAfterProcessing = chunkFuture.get(1, TimeUnit.SECONDS);

        Assertions.assertEquals(chunkAfterProcessing.getPosition(), chunk.getPosition(),
                "Chunk after processing must have equals position, probably pipeline lost you chunk");
    }

    @Test
    void simpleStopProcessingSuccess() {
        pipeline = new ChunkProcessingPipeline(0, (p) -> null, (o1, o2) -> 0);

        Vector3i position = new Vector3i(0, 0, 0);
        Chunk chunk = createChunkAt(position);


        pipeline.addStage(ChunkTaskProvider.create("dummy long executing task", (c) -> {
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
            }
            return c;
        }));

        Future<Chunk> chunkFuture = pipeline.invokeGeneratorTask(position, () -> chunk);
        pipeline.stopProcessingAt(position);
        Assertions.assertThrows(
                CancellationException.class,
                () -> chunkFuture.get(1, TimeUnit.SECONDS),
                "chunkFuture must be cancelled, when processing stopped"
        );
    }

    /**
     * Imagine that we have task, which requires neighbors with same Z level. neighbors chunk already in chunk cache.
     */
    @Test
    void multiRequirementsChunksExistsSuccess() throws ExecutionException, InterruptedException, TimeoutException {
        Vector3i positionToGenerate = new Vector3i(0, 0, 0);
        Map<Vector3ic, Chunk> chunkCache =
                getNearChunkPositions(positionToGenerate)
                        .stream()
                        .filter((p) -> !p.equals(positionToGenerate)) //remove central chunk.
                        .map(this::createChunkAt)
                        .collect(Collectors.toMap(
                                ChunkImpl::getPosition,
                                Function.identity()
                        ));

        pipeline = new ChunkProcessingPipeline(0, chunkCache::get, (o1, o2) -> 0);
        pipeline.addStage(ChunkTaskProvider.createMulti(
                "flat merging task",
                (chunks) -> chunks.stream()
                        .filter((c) -> c.getPosition().equals(positionToGenerate))
                        .findFirst() // return central chunk.
                        .get(),
                this::getNearChunkPositions));

        Chunk chunk = createChunkAt(positionToGenerate);
        Future<Chunk> chunkFuture = pipeline.invokeGeneratorTask(new Vector3i(0, 0, 0), () -> chunk);
        Chunk chunkAfterProcessing = chunkFuture.get(1, TimeUnit.SECONDS);

        Assertions.assertEquals(chunkAfterProcessing.getPosition(), chunk.getPosition(),
                "Chunk after processing must have equals position, probably pipeline lost you chunk");
    }

    /**
     * Imagine that we have task, which requires neighbors with same Z level. neighbor will generated.
     */
    @Test
    void multiRequirementsChunksWillGeneratedSuccess() throws ExecutionException, InterruptedException,
            TimeoutException {
        Vector3i positionToGenerate = new Vector3i(0, 0, 0);
        Map<Vector3ic, Chunk> chunkToGenerate =
                getNearChunkPositions(positionToGenerate)
                        .stream()
                        .filter((p) -> !p.equals(positionToGenerate)) //remove central chunk.
                        .map(this::createChunkAt)
                        .collect(Collectors.toMap(
                                ChunkImpl::getPosition,
                                Function.identity()
                        ));

        pipeline = new ChunkProcessingPipeline(0, (p) -> null, (o1, o2) -> 0);
        pipeline.addStage(ChunkTaskProvider.createMulti(
                "flat merging task",
                (chunks) -> chunks.stream()
                        .filter((c) -> c.getPosition().equals(positionToGenerate)).findFirst() // return central chunk.
                        .get(),
                this::getNearChunkPositions));

        Chunk chunk = createChunkAt(positionToGenerate);
        Future<Chunk> chunkFuture = pipeline.invokeGeneratorTask(new Vector3i(0, 0, 0), () -> chunk);

        Thread.sleep(1_000); // sleep 1 second. and check future.
        Assertions.assertFalse(chunkFuture.isDone(), "Chunk must be not generated, because ChunkTask have not exists " +
                "neighbors in requirements");

        chunkToGenerate.forEach((position, neighborChunk) -> pipeline.invokeGeneratorTask(position,
                () -> neighborChunk));

        Chunk chunkAfterProcessing = chunkFuture.get(1, TimeUnit.SECONDS);

        Assertions.assertEquals(chunkAfterProcessing.getPosition(), chunk.getPosition(),
                "Chunk after processing must have equals position, probably pipeline lost you chunk");
    }

    @Test
    void emulateEntityMoving() throws InterruptedException {
        final AtomicReference<Vector3ic> position = new AtomicReference<>();
        Map<Vector3ic, Future<Chunk>> futures = Maps.newHashMap();
        Map<Vector3ic, Chunk> chunkCache = Maps.newConcurrentMap();
        pipeline = new ChunkProcessingPipeline(0, chunkCache::get, (o1, o2) -> {
            if (position.get() != null) {
                Vector3ic entityPos = position.get();
                return (int) (entityPos.distance(((PositionFuture<?>) o1).getPosition())
                            - entityPos.distance(((PositionFuture<?>) o2).getPosition()));
            }
            return 0;
        });
        pipeline.addStage(ChunkTaskProvider.createMulti(
                "flat merging task",
                (chunks) -> chunks.stream()
                        .sorted((o1, o2) -> {
                            Function<Chunk, Vector3ic> pos = Chunk::getPosition;
                            return Comparator.comparing(pos.andThen(Vector3ic::x))
                                    .thenComparing(pos.andThen(Vector3ic::y))
                                    .thenComparing(pos.andThen(Vector3ic::z))
                                    .compare(o1, o2);
                        }).toArray(Chunk[]::new)[5],
                this::getNearChunkPositions));
        pipeline.addStage(ChunkTaskProvider.create("finish chunk", (c) -> {
            c.markReady();
            chunkCache.put(c.getPosition(), c);
        }));


        Set<Vector3ic> relativeRegion = Collections.emptySet();
        for (int i = 0; i < 10; i++) {
            position.set(new Vector3i(i, 0, 0));
            Set<Vector3ic> newRegion = Sets.newHashSet(getNearChunkPositions(position.get(), 10));
            Sets.difference(newRegion, relativeRegion).forEach(// load new chunks.
                    (pos) -> {
                        Future<Chunk> future = pipeline.invokeGeneratorTask(new Vector3i(pos),
                                () -> createChunkAt(pos));
                        futures.put(pos, future);
                    }
            );

            Sets.difference(relativeRegion, newRegion).forEach(// remove old chunks
                    (pos) -> {
                        chunkCache.remove(pos);
                        if (pipeline.isPositionProcessing(pos)) {
                            pipeline.stopProcessingAt(new Vector3i(pos));
                        }
                    }
            );
            relativeRegion = newRegion;

            Assertions.assertTrue(Sets.difference(chunkCache.keySet(), relativeRegion).isEmpty(), "We must haven't " +
                    "chunks not related to relativeRegion");
            Assertions.assertTrue(Sets.difference(Sets.newHashSet(pipeline.getProcessingPosition()), relativeRegion).isEmpty(),
                    "We must haven't chunks in processing not related to relativeRegion");

            Stream<Future<Chunk>> relativeFutures = relativeRegion.stream().map(futures::get);
            Assertions.assertTrue(
                    relativeFutures.noneMatch(Future::isCancelled),
                    "Relative futures must be not cancelled");

            Stream<Future<Chunk>> nonRelativeFutures =
                    Sets.difference(futures.keySet(), relativeRegion).stream().map(futures::get);
            Assertions.assertTrue(
                    nonRelativeFutures.allMatch((f) -> f.isCancelled() || f.isDone()),
                    "Non relative futures must be cancelled or done");

            Thread.sleep(new Random().nextInt(500)); //think time
        }
    }

    /**
     * Only {@link ChunkProcessingPipeline#shutdown()} is meant to stop the reactor. An interrupt from anywhere else
     * must not end chunk processing for the rest of the pipeline's life.
     */
    @Test
    void strayInterruptDoesNotStopProcessing() throws ExecutionException, InterruptedException, TimeoutException {
        Thread reactor = createPipelineAndFindReactor();
        pipeline.addStage(ChunkTaskProvider.create("dummy task", (c) -> c));

        reactor.interrupt();

        Chunk chunk = createChunkAt(new Vector3i(0, 0, 0));
        Future<Chunk> chunkFuture = pipeline.invokeGeneratorTask(new Vector3i(0, 0, 0), () -> chunk);
        Chunk chunkAfterProcessing = chunkFuture.get(2, TimeUnit.SECONDS);

        Assertions.assertEquals(chunk.getPosition(), chunkAfterProcessing.getPosition(),
                "A chunk submitted after a stray interrupt must still be processed");
    }

    @Test
    void shutdownStopsReactor() throws InterruptedException {
        Thread reactor = createPipelineAndFindReactor();

        pipeline.shutdown();
        reactor.join(2_000);

        Assertions.assertFalse(reactor.isAlive(), "The reactor thread must exit on shutdown");
    }

    /**
     * The reactor is private to the pipeline, so it is identified as the one reactor thread that did not exist before
     * the pipeline was constructed. Other pipelines in this JVM have reactors with the same name.
     */
    private Thread createPipelineAndFindReactor() {
        Set<Thread> before = reactorThreads();
        pipeline = new ChunkProcessingPipeline(0, (p) -> null, (o1, o2) -> 0);
        return Iterables.getOnlyElement(Sets.difference(reactorThreads(), before));
    }

    private static Set<Thread> reactorThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter((t) -> "Chunk-Processing-Reactor".equals(t.getName()))
                .collect(Collectors.toSet());
    }

    @Test
    void testLivePriorityPipelineDispatchOnCenterMovement() throws InterruptedException {
        AtomicReference<Vector3i> center = new AtomicReference<>(new Vector3i(0, 0, 0));
        Comparator<Future<Chunk>> dynamicComparator = (f1, f2) -> {
            PositionFuture<?> p1 = (PositionFuture<?>) f1;
            PositionFuture<?> p2 = (PositionFuture<?>) f2;
            int d1 = (int) p1.getPosition().gridDistance(center.get());
            int d2 = (int) p2.getPosition().gridDistance(center.get());
            return Integer.compare(d1, d2);
        };

        // 1 worker thread
        pipeline = new ChunkProcessingPipeline(1, (p) -> null, dynamicComparator);
        pipeline.addStage(ChunkTaskProvider.create("pass-through", (c) -> c));

        CountDownLatch workerBlocker = new CountDownLatch(1);
        CountDownLatch workerStarted = new CountDownLatch(1);

        // First task occupies the single worker thread
        Vector3i blockingPos = new Vector3i(999, 999, 999);
        pipeline.invokeGeneratorTask(blockingPos, () -> {
            workerStarted.countDown();
            try {
                workerBlocker.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            return createChunkAt(blockingPos);
        });

        assertTrue(workerStarted.await(5, TimeUnit.SECONDS), "Worker thread should start executing blocking task");

        // Now queue tasks while worker is occupied and center is at (0, 0, 0)
        // posNear is dist 1 from (0,0,0)
        Vector3i posNearInitial = new Vector3i(1, 0, 0);
        // posFar is dist 50 from (0,0,0)
        Vector3i posFarInitial = new Vector3i(50, 0, 0);

        List<Vector3ic> pickupOrder = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch nextPicked = new CountDownLatch(1);

        pipeline.invokeGeneratorTask(posFarInitial, () -> {
            pickupOrder.add(posFarInitial);
            nextPicked.countDown();
            return createChunkAt(posFarInitial);
        });

        pipeline.invokeGeneratorTask(posNearInitial, () -> {
            pickupOrder.add(posNearInitial);
            nextPicked.countDown();
            return createChunkAt(posNearInitial);
        });

        // Center moves to (50, 0, 0).
        // Now posFarInitial (50, 0, 0) is distance 0 (closest), and posNearInitial is distance 49!
        center.set(new Vector3i(50, 0, 0));

        // Release the worker
        workerBlocker.countDown();

        assertTrue(nextPicked.await(5, TimeUnit.SECONDS), "Next task should be picked up");

        assertEquals(posFarInitial, pickupOrder.get(0),
                "The first task dispatched after moving center must be posFarInitial (nearest to new center)");
    }

    @Test
    void testCancelRemovesTaskFromQueue() {
        Comparator<Future<Chunk>> comparator = (f1, f2) -> 0;

        pipeline = new ChunkProcessingPipeline(1, (p) -> null, comparator);
        pipeline.addStage(ChunkTaskProvider.create("pass-through", (c) -> c));

        CountDownLatch workerBlocker = new CountDownLatch(1);
        Vector3i blockingPos = new Vector3i(999, 999, 999);
        pipeline.invokeGeneratorTask(blockingPos, () -> {
            try {
                workerBlocker.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            return createChunkAt(blockingPos);
        });

        Vector3i queuedPos = new Vector3i(1, 0, 0);
        Future<Chunk> queuedFuture = pipeline.invokeGeneratorTask(queuedPos, () -> createChunkAt(queuedPos));

        assertTrue(pipeline.isPositionProcessing(queuedPos), "Position should be processing");

        // Stop processing at queuedPos (cancels and removes)
        pipeline.stopProcessingAt(queuedPos);

        assertFalse(pipeline.isPositionProcessing(queuedPos), "Position should no longer be processing");
        assertTrue(queuedFuture.isCancelled(), "Future must be cancelled");

        workerBlocker.countDown();
    }

    @Test
    void testStageCompletionPriorityWithinEqualDistance() throws InterruptedException, ExecutionException, TimeoutException {
        Vector3i origin = new Vector3i(0, 0, 0);
        ScorerComparator comparator = new ScorerComparator(origin);

        List<String> executionOrder = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch stageADone = new CountDownLatch(1);

        pipeline = new ChunkProcessingPipeline(1, (p) -> null, comparator);
        pipeline.addStage(ChunkTaskProvider.create("post-gen", chunk -> {
            executionOrder.add(chunk.getPosition().toString() + ":post-gen");
            if (chunk.getPosition().equals(5, 0, 0)) {
                stageADone.countDown();
            }
            return chunk;
        }));

        Vector3i posA = new Vector3i(5, 0, 0);
        Vector3i posB = new Vector3i(-5, 0, 0);
        Vector3i posC = new Vector3i(0, 5, 0);

        CountDownLatch aRelease = new CountDownLatch(1);
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch bStarted = new CountDownLatch(1);
        CountDownLatch bRelease = new CountDownLatch(1);

        // Submit A (dist 5); blocks worker until B and C are queued
        Future<Chunk> futA = pipeline.invokeGeneratorTask(posA, () -> {
            aStarted.countDown();
            try {
                aRelease.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            executionOrder.add(posA + ":gen");
            return createChunkAt(posA);
        });
        assertTrue(aStarted.await(5, TimeUnit.SECONDS));

        // Submit B and C while A is running (both also dist 5)
        Future<Chunk> futB = pipeline.invokeGeneratorTask(posB, () -> {
            bStarted.countDown();
            try {
                bRelease.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            executionOrder.add(posB + ":gen");
            return createChunkAt(posB);
        });
        Future<Chunk> futC = pipeline.invokeGeneratorTask(posC, () -> {
            executionOrder.add(posC + ":gen");
            return createChunkAt(posC);
        });

        // Release A so A:gen finishes; single worker then picks B:gen and blocks
        aRelease.countDown();
        assertTrue(bStarted.await(5, TimeUnit.SECONDS));

        // Two schedules are valid, so wait for either one before releasing B:
        //  - the reactor enqueues A:post-gen after the worker picked B:gen: C:gen + A:post-gen = 2 queued
        //  - the reactor enqueues A:post-gen before the worker picks: A:post-gen (higher stage priority) already ran
        //    and only C:gen is left, so stageADone is already counted down
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (stageADone.getCount() > 0 && pipeline.getQueuedTaskCount() < 2) {
            if (System.nanoTime() >= deadlineNanos) {
                org.junit.jupiter.api.Assertions.fail(
                        "Timed out waiting for A:post-gen to be queued while B blocks the worker (queued="
                                + pipeline.getQueuedTaskCount() + ")");
            }
            Thread.sleep(5);
        }
        bRelease.countDown();

        assertTrue(stageADone.await(5, TimeUnit.SECONDS));
        futA.get(5, TimeUnit.SECONDS);
        futB.get(5, TimeUnit.SECONDS);
        futC.get(5, TimeUnit.SECONDS);

        int idxAPost = executionOrder.indexOf(posA + ":post-gen");
        int idxCGen = executionOrder.indexOf(posC + ":gen");
        assertTrue(idxAPost >= 0 && idxCGen >= 0, "Both A:post-gen and C:gen must have executed");
        assertTrue(idxAPost < idxCGen,
                "Post-gen stage of A must run before unstarted generator C at equal distance: " + executionOrder);
    }

    @Test
    void testMaxDistanceDoesNotOverflowEncodedScore() throws InterruptedException, ExecutionException, TimeoutException {
        Vector3i nearPos = new Vector3i(5, 0, 0);
        Vector3i maxDistPos = new Vector3i(9999, 0, 0);
        OverflowTestComparator comparator = new OverflowTestComparator(maxDistPos);

        pipeline = new ChunkProcessingPipeline(1, (p) -> null, comparator);
        pipeline.addStage(ChunkTaskProvider.create("pass-through", c -> c));

        CountDownLatch blockerStarted = new CountDownLatch(1);
        CountDownLatch blockerRelease = new CountDownLatch(1);
        Vector3i blockerPos = new Vector3i(0, 0, 0);
        Future<Chunk> blocker = pipeline.invokeGeneratorTask(blockerPos, () -> {
            blockerStarted.countDown();
            try {
                blockerRelease.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            return createChunkAt(blockerPos);
        });
        assertTrue(blockerStarted.await(5, TimeUnit.SECONDS));

        List<Vector3ic> pickupOrder = Collections.synchronizedList(new ArrayList<>());
        // Queue Integer.MAX_VALUE distance task BEFORE nearPos task
        Future<Chunk> futMax = pipeline.invokeGeneratorTask(maxDistPos, () -> {
            pickupOrder.add(maxDistPos);
            return createChunkAt(maxDistPos);
        });
        Future<Chunk> futNear = pipeline.invokeGeneratorTask(nearPos, () -> {
            pickupOrder.add(nearPos);
            return createChunkAt(nearPos);
        });

        blockerRelease.countDown();
        blocker.get(5, TimeUnit.SECONDS);
        futNear.get(5, TimeUnit.SECONDS);
        futMax.get(5, TimeUnit.SECONDS);

        assertEquals(List.of(nearPos, maxDistPos), pickupOrder,
                "Integer.MAX_VALUE score must clamp without overflowing negative ahead of nearby tasks");
    }

    @Test
    void testAddStageEnforcesMaxStageLimit() {
        pipeline = new ChunkProcessingPipeline(1, (p) -> null, (f1, f2) -> 0);
        for (int i = 0; i < 15; i++) {
            pipeline.addStage(ChunkTaskProvider.create("stage-" + i, c -> c));
        }
        assertThrows(IllegalStateException.class,
                () -> pipeline.addStage(ChunkTaskProvider.create("stage-15", c -> c)),
                "Adding more than 15 stages must be rejected rather than silently truncating 4-bit stagePenalty");
    }

    @AfterEach
    void cleanup() {
        if (pipeline != null) {
            pipeline.shutdown();
        }
    }

    private List<Vector3ic> getNearChunkPositions(Vector3ic p) {
        return getNearChunkPositions(p, 1);
    }

    private List<Vector3ic> getNearChunkPositions(Vector3ic p, int distance) {
        List<Vector3ic> requirements = Lists.newArrayListWithCapacity((distance + distance + 1) * (distance + distance + 1));
        for (int x = -distance; x <= distance; x++) {
            for (int y = -distance; y <= distance; y++) {
                requirements.add(new Vector3i(p.x() + x, p.y() + y, p.z()));
            }
        }
        return requirements;
    }

    private ChunkImpl createChunkAt(Vector3ic chunkPos) {
        return new ChunkImpl(chunkPos, blockManager, extraDataManager);
    }

    private static final class ScorerComparator implements Comparator<Future<Chunk>>, TaskDistanceScorer {
        private final Vector3ic origin;

        private ScorerComparator(Vector3ic origin) {
            this.origin = origin;
        }

        @Override
        public int getDistance(Vector3ic position) {
            return (int) position.gridDistance(origin);
        }

        @Override
        public int compare(Future<Chunk> o1, Future<Chunk> o2) {
            return Integer.compare(
                    getDistance(((PositionFuture<?>) o1).getPosition()),
                    getDistance(((PositionFuture<?>) o2).getPosition()));
        }
    }

    private static final class OverflowTestComparator implements Comparator<Future<Chunk>>, TaskDistanceScorer {
        private final Vector3ic maxPos;

        private OverflowTestComparator(Vector3ic maxPos) {
            this.maxPos = maxPos;
        }

        @Override
        public int getDistance(Vector3ic position) {
            return position.equals(maxPos) ? Integer.MAX_VALUE : (int) position.gridDistance(new Vector3i(0, 0, 0));
        }

        @Override
        public int compare(Future<Chunk> o1, Future<Chunk> o2) {
            return Integer.compare(
                    getDistance(((PositionFuture<?>) o1).getPosition()),
                    getDistance(((PositionFuture<?>) o2).getPosition()));
        }
    }
}
