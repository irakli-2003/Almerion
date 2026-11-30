package com.dnd.model.world.map;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** Shared draft ownership for built-in map objects and their positions. */
public abstract class GuardedMapObject implements MapObject {
    private Position position;
    @JsonIgnore
    private transient volatile GameMap.VisibilityGuard visibilityGuard;

    @Override public final Position getPosition() { return position; }

    @Override public final void setPosition(Position position) {
        requireVisibilityMutation();
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null && guard.active()) guard.replacePosition(this.position, position);
        this.position = position;
    }

    final synchronized void attachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard != null && visibilityGuard != guard && visibilityGuard.active())
            throw new IllegalStateException("A map object already belongs to another live map draft.");
        guard.attachPosition(position);
        try {
            attachChildren(guard);
        } catch (RuntimeException | Error failure) {
            guard.detachPosition(position);
            throw failure;
        }
        visibilityGuard = guard;
    }

    final synchronized void detachVisibilityGuard(GameMap.VisibilityGuard guard, boolean rollback) {
        if (visibilityGuard == guard) {
            detachChildren(guard, rollback);
            guard.detachPosition(position);
            visibilityGuard = null;
        }
    }

    void attachChildren(GameMap.VisibilityGuard guard) { }
    void detachChildren(GameMap.VisibilityGuard guard, boolean rollback) { }
    void commitAttachment() { }

    protected final GameMap.VisibilityGuard activeVisibilityGuard() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        return guard != null && guard.active() ? guard : null;
    }

    protected final void requireVisibilityMutation() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null) guard.requireMutation();
    }
}
