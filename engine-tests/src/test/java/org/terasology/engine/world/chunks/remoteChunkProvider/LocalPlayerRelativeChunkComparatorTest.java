// Copyright 2026 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.remoteChunkProvider;

import org.joml.Vector3f;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;
import org.terasology.engine.logic.players.LocalPlayer;
import org.terasology.engine.world.chunks.Chunks;
import org.terasology.engine.world.chunks.pipeline.PositionFuture;
import org.terasology.engine.world.chunks.pipeline.TaskDistanceScorer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class LocalPlayerRelativeChunkComparatorTest {

    @Test
    public void testInvalidPlayerReturnsOne() {
        LocalPlayer localPlayer = mock(LocalPlayer.class);
        when(localPlayer.isValid()).thenReturn(false);

        RemoteChunkProvider.LocalPlayerRelativeChunkComparator comparator =
                new RemoteChunkProvider.LocalPlayerRelativeChunkComparator(localPlayer);

        assertEquals(1, comparator.getDistance(new Vector3i(50, 0, 0)));
        TaskDistanceScorer snapshot = comparator.snapshot();
        assertEquals(1, snapshot.getDistance(new Vector3i(0, 0, 0)));
        assertEquals(1, snapshot.getDistance(new Vector3i(50, 0, 0)));
    }

    @Test
    public void testValidPlayerUsesChunkCoordinatesAndEuclideanIntDistance() {
        LocalPlayer localPlayer = mock(LocalPlayer.class);
        when(localPlayer.isValid()).thenReturn(true);
        // Block (2 * SIZE_X + 5, 0, -SIZE_Z + 1) -> chunk (2, 0, -1)
        Vector3f worldPos = new Vector3f(2 * Chunks.SIZE_X + 5, 0, -Chunks.SIZE_Z + 1);
        when(localPlayer.getPosition(any(Vector3f.class))).thenAnswer(inv -> {
            Vector3f dest = inv.getArgument(0);
            return dest.set(worldPos);
        });

        RemoteChunkProvider.LocalPlayerRelativeChunkComparator comparator =
                new RemoteChunkProvider.LocalPlayerRelativeChunkComparator(localPlayer);

        TaskDistanceScorer snapshot = comparator.snapshot();
        assertEquals(0, snapshot.getDistance(new Vector3i(2, 0, -1)), "Player's own chunk must have distance 0");
        // Diagonal (5, 4, -1) -> dx=3, dy=4 -> Euclidean distance = 5.0 -> 5
        assertEquals(5, snapshot.getDistance(new Vector3i(5, 4, -1)));
        // Matches comparator.getDistance and comparator.compare
        assertEquals(comparator.getDistance(new Vector3i(5, 4, -1)), snapshot.getDistance(new Vector3i(5, 4, -1)));

        PositionFuture<org.terasology.engine.world.chunks.Chunk> near =
                new PositionFuture<>(() -> null, new Vector3i(3, 0, -1));
        PositionFuture<org.terasology.engine.world.chunks.Chunk> far =
                new PositionFuture<>(() -> null, new Vector3i(10, 0, -1));
        assertTrue(comparator.compare(near, far) < 0);
    }
}
