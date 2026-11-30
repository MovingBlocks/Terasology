// Copyright 2026 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.localChunkProvider;

import com.google.common.collect.Sets;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.joml.Vector3ic;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.terasology.engine.entitySystem.entity.EntityRef;
import org.terasology.engine.logic.location.LocationComponent;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class RelevanceSystemTest {

    @Test
    public void testAddRelevanceEntityRequestsUniquePositionsInNearestFirstOrder() {
        LocalChunkProvider chunkProvider = mock(LocalChunkProvider.class);
        when(chunkProvider.getChunk(any())).thenReturn(null);

        RelevanceSystem relevanceSystem = new RelevanceSystem(chunkProvider);

        EntityRef entity = mock(EntityRef.class);
        when(entity.exists()).thenReturn(true);
        when(entity.hasComponent(LocationComponent.class)).thenReturn(true);
        LocationComponent locationComponent = new LocationComponent(new Vector3f(0, 0, 0));
        when(entity.getComponent(LocationComponent.class)).thenReturn(locationComponent);

        // A chunk distance of (3, 3, 3) creates extents (1, 1, 1), which is a 3x3x3 = 27 chunk region centered at (0,0,0)
        Vector3i distance = new Vector3i(3, 3, 3);
        relevanceSystem.addRelevanceEntity(entity, distance, null);

        ArgumentCaptor<Vector3ic> captor = ArgumentCaptor.forClass(Vector3ic.class);
        verify(chunkProvider, times(27)).createOrLoadChunk(captor.capture());

        List<Vector3ic> requestedPositions = captor.getAllValues();
        assertEquals(27, requestedPositions.size());

        // Check that every position is an independent instance with unique coordinates
        Set<Vector3ic> uniquePositions = Sets.newHashSet(requestedPositions);
        assertEquals(27, uniquePositions.size(),
                "All 27 requested chunk positions must be distinct (no mutable Vector3i aliasing)");

        // Check nearest-first ordering: distances from (0,0,0) should be non-decreasing
        Vector3i center = new Vector3i(0, 0, 0);
        long lastDistance = -1;
        for (Vector3ic pos : requestedPositions) {
            long dist = pos.gridDistance(center);
            assertTrue(dist >= lastDistance,
                    "Expected nearest-first ordering, but distance decreased: previous=" + lastDistance + ", current=" + dist + " at " + pos);
            lastDistance = dist;
        }
    }
}
