package com.dnd.model.world.map;

import java.util.Objects;
import java.util.Optional;

/**
 * In-memory GM-side lifecycle for one selected token. All access to the supplied
 * mutable map and token, including mutations by callers, must use {@code mapLock}.
 * Callers must also consume results under that lock; returned events can become
 * stale once it is released. Events are not authorization or a player-safe projection.
 */
public final class CharacterVisibilityLifecycle {
    public record Scope(String sceneId, String mapId, String tokenId) {
        public Scope {
            requireId(sceneId, "Scene");
            requireId(mapId, "Map");
            requireId(tokenId, "Token");
        }
    }

    public sealed interface Event permits Change, Invalidated {
        long sequence();
    }

    /** A reset replaces the entire previous selected view, even when its scope differs. */
    public record Change(long sequence, Scope scope, CharacterVisibility.Delta delta) implements Event {}

    /** A null scope means that no previously valid scope was available to identify. */
    public record Invalidated(long sequence, Scope scope, String reason) implements Event {}

    private final Object mapLock;
    private GameMap map;
    private PlayerToken token;
    private Scope scope;
    private CharacterVisibility.View previous;
    private long sequence;

    public CharacterVisibilityLifecycle(Object mapLock) {
        this.mapLock = Objects.requireNonNull(mapLock, "mapLock");
    }

    /**
     * Selects a view, always emitting a full reset on success, even for the same
     * scene and token. On failure it invalidates the previously selected view.
     */
    public Event activate(String sceneId, GameMap map, PlayerToken token) {
        synchronized (mapLock) {
            Scope oldScope = scope;
            previous = null;
            this.map = null;
            this.token = null;
            scope = null;
            try {
                Objects.requireNonNull(map, "map");
                Objects.requireNonNull(token, "token");
                Scope selected = new Scope(sceneId, map.getId(), token.getInstanceId());
                this.map = map;
                this.token = token;
                scope = selected;
                CharacterVisibility.View current = calculate();
                previous = current;
                return new Change(++sequence, scope, CharacterVisibility.difference(null, current));
            } catch (RuntimeException e) {
                return failure(oldScope != null ? oldScope : scope, e);
            }
        }
    }

    /**
     * Explicit notification that this view's map, token, or settings changed.
     * A successful unchanged calculation produces no event. A calculation failure
     * revokes the prior view; after repair the next successful refresh is a reset.
     */
    public Optional<Event> refresh() {
        synchronized (mapLock) {
            try {
                if (scope == null) throw new IllegalStateException("No view is active.");
                CharacterVisibility.View current = calculate();
                CharacterVisibility.Delta delta = CharacterVisibility.difference(previous, current);
                previous = current;
                if (!delta.reset() && delta.revealed().isEmpty() && delta.hidden().isEmpty()) {
                    return Optional.empty();
                }
                return Optional.of(new Change(++sequence, scope, delta));
            } catch (RuntimeException e) {
                return Optional.of(failure(scope, e));
            }
        }
    }

    /** Revokes and closes the selected view, including after an external error. */
    public Event invalidate(String reason) {
        synchronized (mapLock) {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("An invalidation reason is required.");
            }
            Scope oldScope = scope;
            previous = null;
            scope = null;
            map = null;
            token = null;
            return new Invalidated(++sequence, oldScope, reason);
        }
    }

    private CharacterVisibility.View calculate() {
        if (!scope.mapId().equals(map.getId()) || !scope.tokenId().equals(token.getInstanceId())) {
            throw new IllegalStateException("The selected map or token identity changed; select a new view.");
        }
        return CharacterVisibility.calculateConfigured(scope.sceneId(), map, token);
    }

    private Invalidated failure(Scope invalidatedScope, RuntimeException error) {
        previous = null;
        String message = error.getMessage();
        return new Invalidated(++sequence, invalidatedScope, "Visibility unavailable: "
            + (message == null || message.isBlank() ? error.getClass().getSimpleName() : message));
    }

    private static void requireId(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " ID is required.");
    }
}
