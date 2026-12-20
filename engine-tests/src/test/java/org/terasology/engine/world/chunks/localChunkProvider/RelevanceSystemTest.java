// Copyright 2026 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.localChunkProvider;

import org.joml.Vector3f;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;
import org.terasology.engine.entitySystem.entity.EntityRef;
import org.terasology.engine.logic.location.LocationComponent;
import org.terasology.engine.world.chunks.pipeline.TaskDistanceScorer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class RelevanceSystemTest {

    @Test
    public void testComparatorSnapshotZeroSingleAndMultiRegion() {
        LocalChunkProvider chunkProvider = mock(LocalChunkProvider.class);
        when(chunkProvider.getChunk(any())).thenReturn(null);

        RelevanceSystem relevanceSystem = new RelevanceSystem(chunkProvider);
        TaskDistanceScorer scorer = (TaskDistanceScorer) relevanceSystem.createChunkTaskComporator();

        // Zero regions -> Integer.MAX_VALUE
        TaskDistanceScorer emptySnapshot = scorer.snapshot();
        assertEquals(Integer.MAX_VALUE, emptySnapshot.getDistance(new Vector3i(0, 0, 0)));
        assertEquals(Integer.MAX_VALUE, emptySnapshot.getDistance(new Vector3i(10, 5, -3)));

        // Single-region fast path at chunk (0, 0, 0)
        EntityRef player1 = createRegionEntity(new Vector3f(0, 0, 0));
        relevanceSystem.addRelevanceEntity(player1, new Vector3i(3, 3, 3), null);

        TaskDistanceScorer singleSnapshot = scorer.snapshot();
        assertEquals(0, singleSnapshot.getDistance(new Vector3i(0, 0, 0)));
        assertEquals(6, singleSnapshot.getDistance(new Vector3i(3, 2, 1)));
        assertEquals(15, singleSnapshot.getDistance(new Vector3i(10, 5, 0)));

        // Add second player at block (320, 0, 0) -> chunk (10, 0, 0)
        EntityRef player2 = createRegionEntity(new Vector3f(320, 0, 0));
        relevanceSystem.addRelevanceEntity(player2, new Vector3i(3, 3, 3), null);

        // Existing snapshot remains isolated from subsequent mutations
        assertEquals(10, singleSnapshot.getDistance(new Vector3i(10, 0, 0)));

        // New multi-region snapshot picks nearest center
        TaskDistanceScorer multiSnapshot = scorer.snapshot();
        assertEquals(0, multiSnapshot.getDistance(new Vector3i(10, 0, 0)), "Player 2 center must score 0");
        assertEquals(0, multiSnapshot.getDistance(new Vector3i(0, 0, 0)), "Player 1 center must score 0");
        assertEquals(2, multiSnapshot.getDistance(new Vector3i(9, 1, 0)), "Nearest to player 2 (dist 2 vs 10)");
        assertEquals(3, multiSnapshot.getDistance(new Vector3i(1, 2, 0)), "Nearest to player 1 (dist 3 vs 11)");

        // Remove player 1 -> next snapshot uses player 2 only
        relevanceSystem.removeRelevanceEntity(player1);
        TaskDistanceScorer afterRemoveSnapshot = scorer.snapshot();
        assertEquals(10, afterRemoveSnapshot.getDistance(new Vector3i(0, 0, 0)));
        assertEquals(0, afterRemoveSnapshot.getDistance(new Vector3i(10, 0, 0)));
    }

    private EntityRef createRegionEntity(Vector3f worldPos) {
        EntityRef entity = mock(EntityRef.class);
        when(entity.exists()).thenReturn(true);
        when(entity.hasComponent(LocationComponent.class)).thenReturn(true);
        when(entity.getComponent(LocationComponent.class)).thenReturn(new LocationComponent(worldPos));
        return entity;
    }
}
