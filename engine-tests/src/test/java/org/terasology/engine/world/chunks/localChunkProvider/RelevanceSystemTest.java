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
import org.terasology.engine.world.block.BlockRegionc;
import org.terasology.engine.world.chunks.Chunk;
import org.terasology.engine.world.chunks.ChunkRegionListener;
import org.terasology.engine.world.chunks.internal.ChunkRelevanceRegion;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class RelevanceSystemTest {

    private static EntityRef entityAt(Vector3f worldPosition) {
        EntityRef entity = mock(EntityRef.class);
        when(entity.exists()).thenReturn(true);
        when(entity.hasComponent(LocationComponent.class)).thenReturn(true);
        when(entity.getComponent(LocationComponent.class)).thenReturn(new LocationComponent(worldPosition));
        return entity;
    }

    @Test
    public void testAddRelevanceEntityRequestsRegionPositionsNearestFirst() {
        LocalChunkProvider chunkProvider = mock(LocalChunkProvider.class);
        when(chunkProvider.getChunk(any())).thenReturn(null);
        RelevanceSystem relevanceSystem = new RelevanceSystem(chunkProvider);

        // Deliberately far from the origin, so sorting by distance to (0, 0, 0) would give a different order.
        EntityRef entity = entityAt(new Vector3f(3200, 3200, -2240));

        // A chunk distance of (3, 3, 3) is a 3x3x3 = 27 chunk region around the entity.
        relevanceSystem.addRelevanceEntity(entity, new Vector3i(3, 3, 3), null);

        ChunkRelevanceRegion region = relevanceSystem.getRegions().iterator().next();
        Vector3ic center = region.getCenter();
        assertTrue(center.lengthSquared() > 100, "the region should not be centred near the origin");

        ArgumentCaptor<Vector3ic> captor = ArgumentCaptor.forClass(Vector3ic.class);
        verify(chunkProvider, times(27)).createOrLoadChunk(captor.capture());
        List<Vector3ic> requested = captor.getAllValues();

        // Every position is its own object with its own coordinates (no reused, mutated vector).
        assertEquals(27, Sets.newHashSet(requested).size(),
                "All 27 requested chunk positions must be distinct");

        // And they are the right 27: exactly the positions inside the region.
        Set<Vector3ic> expected = new HashSet<>();
        for (Vector3ic pos : region.getCurrentRegion()) {
            expected.add(new Vector3i(pos));
        }
        assertEquals(expected, new HashSet<>(requested));

        // Nearest first, measured from the region centre.
        long lastDistance = -1;
        for (Vector3ic pos : requested) {
            long dist = pos.gridDistance(center);
            assertTrue(dist >= lastDistance,
                    "Expected nearest-first ordering, but distance decreased: previous=" + lastDistance
                            + ", current=" + dist + " at " + pos);
            lastDistance = dist;
        }
        assertEquals(center, requested.get(0), "the centre chunk should be requested first");
    }

    @Test
    public void testAddRelevanceEntityNotifiesListenerForChunksThatAlreadyExist() {
        LocalChunkProvider chunkProvider = mock(LocalChunkProvider.class);
        when(chunkProvider.getChunk(any())).thenReturn(null);
        RelevanceSystem relevanceSystem = new RelevanceSystem(chunkProvider);
        ChunkRegionListener listener = mock(ChunkRegionListener.class);

        // The chunk at the origin is already loaded; the other 26 are not.
        Vector3i loadedPos = new Vector3i(0, 0, 0);
        Chunk loadedChunk = mock(Chunk.class);
        when(loadedChunk.getPosition()).thenReturn(loadedPos);
        when(chunkProvider.getChunk(eq(loadedPos))).thenReturn(loadedChunk);

        relevanceSystem.addRelevanceEntity(entityAt(new Vector3f(0, 0, 0)), new Vector3i(3, 3, 3), listener);

        verify(chunkProvider, times(26)).createOrLoadChunk(any());
        verify(chunkProvider, times(0)).createOrLoadChunk(eq(loadedPos));
        verify(listener).onChunkRelevant(eq(loadedPos), eq(loadedChunk));
    }

    @Test
    public void testAddRelevanceEntityLeavesRegionUpToDate() {
        LocalChunkProvider chunkProvider = mock(LocalChunkProvider.class);
        when(chunkProvider.getChunk(any())).thenReturn(null);
        RelevanceSystem relevanceSystem = new RelevanceSystem(chunkProvider);

        BlockRegionc result = relevanceSystem.addRelevanceEntity(
                entityAt(new Vector3f(0, 0, 0)), new Vector3i(3, 3, 3), null);

        assertEquals(27, result.volume());
        ChunkRelevanceRegion region = relevanceSystem.getRegions().iterator().next();
        assertFalse(region.isDirty(),
                "every needed chunk was just requested, so updateRelevance() must not request them again");
    }

    @Test
    public void testRegionResizedByListenerStaysDirty() {
        LocalChunkProvider chunkProvider = mock(LocalChunkProvider.class);
        when(chunkProvider.getChunk(any())).thenReturn(null);
        RelevanceSystem relevanceSystem = new RelevanceSystem(chunkProvider);
        EntityRef entity = entityAt(new Vector3f(0, 0, 0));

        // The chunk at the origin is already loaded, and its listener callback asks for a bigger region.
        Vector3i loadedPos = new Vector3i(0, 0, 0);
        Chunk loadedChunk = mock(Chunk.class);
        when(loadedChunk.getPosition()).thenReturn(loadedPos);
        when(chunkProvider.getChunk(eq(loadedPos))).thenReturn(loadedChunk);
        ChunkRegionListener listener = mock(ChunkRegionListener.class);
        doAnswer(invocation -> {
            relevanceSystem.updateRelevanceEntityDistance(entity, new Vector3i(5, 5, 5));
            return null;
        }).when(listener).onChunkRelevant(any(), any());

        relevanceSystem.addRelevanceEntity(entity, new Vector3i(3, 3, 3), listener);

        ChunkRelevanceRegion region = relevanceSystem.getRegions().iterator().next();
        assertEquals(125, region.getCurrentRegion().volume());
        assertTrue(region.isDirty(),
                "the region was resized during registration, so the next update must still request the new chunks");
    }
}
