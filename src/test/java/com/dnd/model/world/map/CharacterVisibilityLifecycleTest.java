package com.dnd.model.world.map;

import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.dnd.model.world.map.CharacterVisibility.Cell;
import static com.dnd.model.world.map.CharacterVisibilityLifecycle.*;
import static org.junit.Assert.*;

public class CharacterVisibilityLifecycleTest {
    private GameMap openMap() {
        GameMap map = new GameMap("map", "Dungeon", 5, 1);
        for (var row : map.getGrid()) for (var cell : row) cell.setSightBlocking(false);
        return map;
    }

    private PlayerToken place(GameMap map, String id, int x, int radius) {
        PlayerToken token = new PlayerToken();
        token.setInstanceId(id);
        token.setSightSettings(new CharacterSightSettings(radius, Set.of(), Set.of()));
        map.placeObject(token, x, 0);
        return token;
    }

    private Change change(Event event) {
        assertTrue(event instanceof Change);
        return (Change) event;
    }

    @Test public void notificationsProduceOnlyScopedChangedCoordinates() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken first = place(map, "one", 0, 1);
        PlayerToken second = place(map, "two", 4, 1);
        CharacterVisibilityLifecycle one = new CharacterVisibilityLifecycle(lock);
        CharacterVisibilityLifecycle two = new CharacterVisibilityLifecycle(lock);
        Change initial = change(one.activate("scene", map, first));
        assertEquals(new Scope("scene", "map", "one"), initial.scope());
        assertTrue(initial.delta().reset());
        assertEquals(Set.of(new Cell(0, 0), new Cell(1, 0)), initial.delta().revealed());
        assertEquals(Set.of(new Cell(3, 0), new Cell(4, 0)),
            change(two.activate("scene", map, second)).delta().revealed());
        assertTrue(one.refresh().isEmpty());
        synchronized (lock) {
            map.moveObject(first, 1, 0);
            Change moved = change(one.refresh().orElseThrow());
            assertEquals(2, moved.sequence());
            assertFalse(moved.delta().reset());
            assertEquals(Set.of(new Cell(2, 0)), moved.delta().revealed());
            assertTrue(moved.delta().hidden().isEmpty());
            assertTrue(two.refresh().isEmpty());
            map.getCell(2, 0).setSightBlocking(true);
            first.setSightSettings(new CharacterSightSettings(3,
                Set.of(new Cell(4, 0)), Set.of(new Cell(0, 0))));
            Change overridden = change(one.refresh().orElseThrow());
            assertEquals(Set.of(new Cell(4, 0)), overridden.delta().revealed());
            assertEquals(Set.of(new Cell(0, 0)), overridden.delta().hidden());
            assertTrue(two.refresh().isEmpty());
        }
    }

    @Test public void sceneViewAndSameIdentityReplacementAlwaysReset() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken first = place(map, "one", 0, 1);
        PlayerToken second = place(map, "two", 4, 0);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        lifecycle.activate("scene", map, first);
        Change changedViewer = change(lifecycle.activate("scene", map, second));
        assertTrue(changedViewer.delta().reset());
        assertEquals("two", changedViewer.scope().tokenId());
        assertEquals(Set.of(new Cell(4, 0)), changedViewer.delta().revealed());
        Change reopened = change(lifecycle.activate("next-scene", map, second));
        assertTrue(reopened.delta().reset());
        assertTrue(change(lifecycle.activate("next-scene", map, second)).delta().reset());
        GameMap replacement = openMap();
        PlayerToken newToken = place(replacement, "two", 0, 0);
        Change replaced = change(lifecycle.activate("next-scene", replacement, newToken));
        assertTrue(replaced.delta().reset());
        assertEquals(Set.of(new Cell(0, 0)), replaced.delta().revealed());
    }

    @Test public void failuresInvalidateAndRepairAlwaysStartsWithReset() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 2);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        Change initial = change(lifecycle.activate("scene", map, token));
        synchronized (lock) {
            token.setSightSettings(null);
            Invalidated failed = (Invalidated) lifecycle.refresh().orElseThrow();
            assertEquals(initial.scope(), failed.scope());
            assertTrue(failed.reason().contains("not configured"));
            token.setSightSettings(new CharacterSightSettings(0, Set.of(new Cell(9, 0)), Set.of()));
            assertTrue(lifecycle.refresh().orElseThrow() instanceof Invalidated);
            token.setSightSettings(CharacterSightSettings.initial());
            Change repaired = change(lifecycle.refresh().orElseThrow());
            assertTrue(repaired.delta().reset());
            assertEquals(Set.of(new Cell(0, 0)), repaired.delta().revealed());
            map.removeObject(token);
            assertTrue(lifecycle.refresh().orElseThrow() instanceof Invalidated);
            map.placeObject(token, 0, 0);
            assertTrue(change(lifecycle.refresh().orElseThrow()).delta().reset());
            token.setInstanceId("different");
            assertTrue(lifecycle.refresh().orElseThrow() instanceof Invalidated);
        }

        Invalidated closed = (Invalidated) lifecycle.invalidate("Scene closed");
        assertEquals("Scene closed", closed.reason());
        assertTrue(lifecycle.refresh().orElseThrow() instanceof Invalidated);
    }

    @Test public void notifiedBlockerAndRangeChangesRevokeAndRestoreCells() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 4);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        lifecycle.activate("scene", map, token);
        synchronized (lock) {
            map.getCell(2, 0).setSightBlocking(true);
            assertEquals(Set.of(new Cell(3, 0), new Cell(4, 0)),
                change(lifecycle.refresh().orElseThrow()).delta().hidden());
            map.getCell(2, 0).setSightBlocking(false);
            token.setSightSettings(new CharacterSightSettings(2, Set.of(), Set.of()));
            assertTrue(lifecycle.refresh().isEmpty());
            token.setSightSettings(new CharacterSightSettings(4, Set.of(), Set.of()));
            assertEquals(Set.of(new Cell(3, 0), new Cell(4, 0)),
                change(lifecycle.refresh().orElseThrow()).delta().revealed());
            map.getCell(0, 0).setSightBlocking(null);
            assertTrue(lifecycle.refresh().orElseThrow() instanceof Invalidated);
        }
    }

    @Test public void failedViewSwitchInvalidatesPreviousScope() {
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 1);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(new Object());
        Change initial = change(lifecycle.activate("scene", map, token));
        PlayerToken unconfigured = new PlayerToken();
        unconfigured.setInstanceId("two");
        map.placeObject(unconfigured, 4, 0);
        Invalidated failed = (Invalidated) lifecycle.activate("new-scene", map, unconfigured);
        assertEquals(initial.scope(), failed.scope());
        unconfigured.setSightSettings(CharacterSightSettings.initial());
        Change repaired = change(lifecycle.refresh().orElseThrow());
        assertTrue(repaired.delta().reset());
        assertEquals(new Scope("new-scene", "map", "two"), repaired.scope());
        assertEquals(Set.of(new Cell(4, 0)), repaired.delta().revealed());
    }

    @Test public void initialFailureCanRecoverButInvalidSelectionClosesTheView() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 1);
        token.setSightSettings(null);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        Invalidated failure = (Invalidated) lifecycle.activate("scene", map, token);
        assertEquals(new Scope("scene", "map", "one"), failure.scope());
        synchronized (lock) {
            token.setSightSettings(CharacterSightSettings.initial());
            assertTrue(change(lifecycle.refresh().orElseThrow()).delta().reset());
        }
        Invalidated missing = (Invalidated) lifecycle.activate("", map, token);
        assertEquals(failure.scope(), missing.scope());
        assertTrue(missing.reason().contains("Scene ID"));
        assertTrue(lifecycle.refresh().orElseThrow() instanceof Invalidated);
    }

    @Test public void calculationsHoldTheSharedMutationLock() {
        Object lock = new Object();
        GameMap map = new GameMap("map", "Dungeon", 2, 1) {
            @Override public List<List<GridCell>> getGrid() {
                assertTrue(Thread.holdsLock(lock));
                return super.getGrid();
            }
        };
        PlayerToken token;
        synchronized (lock) {
            for (var row : map.getGrid()) for (var cell : row) cell.setSightBlocking(false);
            token = place(map, "one", 0, 1);
        }
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        assertTrue(change(lifecycle.activate("scene", map, token)).delta().reset());
        synchronized (lock) {
            map.getCell(1, 0).setSightBlocking(null);
            assertEquals(Set.of(new Cell(1, 0)), change(lifecycle.refresh().orElseThrow()).delta().hidden());
        }

    }

    @Test public void refreshWaitsForMutationAndSeesTheCompletedState() throws Exception {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 1);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        lifecycle.activate("scene", map, token);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var started = new CountDownLatch(1);
            java.util.concurrent.Future<java.util.Optional<Event>> result;
            synchronized (lock) {
                result = executor.submit(() -> { started.countDown(); return lifecycle.refresh(); });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> result.get(100, TimeUnit.MILLISECONDS));
                map.moveObject(token, 1, 0);
            }
            Change moved = change(result.get(5, TimeUnit.SECONDS).orElseThrow());
            assertEquals(Set.of(new Cell(2, 0)), moved.delta().revealed());
        } finally {
            executor.shutdownNow();
        }
    }
}
