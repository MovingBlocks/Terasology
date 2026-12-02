// Copyright 2026 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.pipeline;

import org.joml.Vector3ic;

/**
 * Functional interface for calculating distance or priority score for a chunk position.
 * Smaller scores represent higher priority (closer to player or relevance centers).
 */
@FunctionalInterface
public interface TaskDistanceScorer {
    int getDistance(Vector3ic position);

    /**
     * Returns a lightweight, lock-free scorer snapshot for a single queue scan, avoiding repeated
     * locking across all queued entries. Defaults to {@code this}.
     */
    default TaskDistanceScorer snapshot() {
        return this;
    }
}
