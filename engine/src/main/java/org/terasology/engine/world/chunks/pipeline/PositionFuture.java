// Copyright 2021 The Terasology Foundation
// SPDX-License-Identifier: Apache-2.0

package org.terasology.engine.world.chunks.pipeline;

import org.joml.Vector3ic;

import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

public class PositionFuture<T> extends FutureTask<T> {
    private final Vector3ic position;
    private final int stagePenalty;

    public PositionFuture(Callable callable, Vector3ic position) {
        this(callable, position, 0);
    }

    public PositionFuture(Callable callable, Vector3ic position, int stagePenalty) {
        super(callable);
        this.position = position;
        this.stagePenalty = stagePenalty;
    }

    public PositionFuture(Runnable runnable, T result, Vector3ic position) {
        super(runnable, result);
        this.position = position;
        this.stagePenalty = 0;
    }

    public Vector3ic getPosition() {
        return position;
    }

    /**
     * Tie-breaker penalty within equal distance scores so later pipeline stages complete
     * before starting new chunks at the same distance (0 = final stage, higher = earlier).
     */
    public int getStagePenalty() {
        return stagePenalty;
    }
}
