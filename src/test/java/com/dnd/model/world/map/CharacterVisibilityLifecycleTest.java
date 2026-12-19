package com.dnd.model.world.map;

import com.dnd.model.character.PlayerCharacter;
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
        return new GameMap("map", "Dungeon", 5, 1);
    }

    private PlayerToken token(String id, int range) {
        PlayerToken token = new PlayerToken();
        token.setInstanceId(id);
        PlayerCharacter character = new PlayerCharacter();
        character.setSightRange(range);
        token.setCharacter(character);
        return token;
    }

    private PlayerToken place(GameMap map, String id, int x, int range) {
        PlayerToken token = token(id, range);
        map.placeObject(token, x, 0);
        return token;
    }

    private Set<Cell> cells(int... xs) {
        Set<Cell> result = new java.util.HashSet<>();
        for (int x : xs) result.add(new Cell(x, 0));
        return result;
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
        assertEquals(cells(0, 1, 2), initial.delta().revealed());
        assertEquals(cells(2, 3, 4), change(two.activate("scene", map, second)).delta().revealed());
        assertTrue(one.refresh().isEmpty());
        synchronized (lock) {
            map.moveObject(first, 1, 0);
            Change moved = change(one.refresh().orElseThrow());
            assertEquals(2, moved.sequence());
            assertFalse(moved.delta().reset());
            assertEquals(cells(3), moved.delta().revealed());
            assertTrue(moved.delta().hidden().isEmpty());
            assertTrue(two.refresh().isEmpty());
            map.getCell(2, 0).setSightBlocking(true);
            Change blocked = change(one.refresh().orElseThrow());
            assertEquals(cells(3), blocked.delta().hidden());
            assertTrue(blocked.delta().revealed().isEmpty());
            assertTrue(two.refresh().isEmpty());
        }
    }

    @Test public void sceneViewAndSameIdentityReplacementAlwaysReset() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken first = place(map, "one", 0, 1);
        PlayerToken second = place(map, "two", 4, 1);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        lifecycle.activate("scene", map, first);
        Change changedViewer = change(lifecycle.activate("scene", map, second));
        assertTrue(changedViewer.delta().reset());
        assertEquals("two", changedViewer.scope().tokenId());
        assertEquals(cells(2, 3, 4), changedViewer.delta().revealed());
        Change reopened = change(lifecycle.activate("next-scene", map, second));
        assertTrue(reopened.delta().reset());
        assertTrue(change(lifecycle.activate("next-scene", map, second)).delta().reset());
        GameMap replacement = openMap();
        PlayerToken newToken = place(replacement, "two", 0, 1);
        Change replaced = change(lifecycle.activate("next-scene", replacement, newToken));
        assertTrue(replaced.delta().reset());
        assertEquals(cells(0, 1, 2), replaced.delta().revealed());
    }

    @Test public void failuresInvalidateAndRepairAlwaysStartsWithReset() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 1);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        Change initial = change(lifecycle.activate("scene", map, token));
        synchronized (lock) {
            map.removeObject(token);
            Invalidated failed = (Invalidated) lifecycle.refresh().orElseThrow();
            assertEquals(initial.scope(), failed.scope());
            map.placeObject(token, 0, 0);
            Change repaired = change(lifecycle.refresh().orElseThrow());
            assertTrue(repaired.delta().reset());
            assertEquals(cells(0, 1, 2), repaired.delta().revealed());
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
            assertEquals(cells(3, 4), change(lifecycle.refresh().orElseThrow()).delta().hidden());
            map.getCell(2, 0).setSightBlocking(false);
            assertEquals(cells(3, 4), change(lifecycle.refresh().orElseThrow()).delta().revealed());
            token.getCharacter().setSightRange(1);
            assertEquals(cells(3, 4), change(lifecycle.refresh().orElseThrow()).delta().hidden());
            token.getCharacter().setSightRange(4);
            assertEquals(cells(3, 4), change(lifecycle.refresh().orElseThrow()).delta().revealed());
        }
    }

    @Test public void nightShrinksTheNotifiedView() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 3);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        lifecycle.activate("scene", map, token);
        synchronized (lock) {
            map.setNight(true);
            assertEquals(cells(3, 4), change(lifecycle.refresh().orElseThrow()).delta().hidden());
            map.setNight(false);
            assertEquals(cells(3, 4), change(lifecycle.refresh().orElseThrow()).delta().revealed());
        }
    }

    @Test public void failedViewSwitchInvalidatesPreviousScope() {
        GameMap map = openMap();
        PlayerToken token = place(map, "one", 0, 1);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(new Object());
        Change initial = change(lifecycle.activate("scene", map, token));
        PlayerToken unplaced = token("two", 1);
        Invalidated failed = (Invalidated) lifecycle.activate("new-scene", map, unplaced);
        assertEquals(initial.scope(), failed.scope());
        map.placeObject(unplaced, 4, 0);
        Change repaired = change(lifecycle.refresh().orElseThrow());
        assertTrue(repaired.delta().reset());
        assertEquals(new Scope("new-scene", "map", "two"), repaired.scope());
        assertEquals(cells(2, 3, 4), repaired.delta().revealed());
    }

    @Test public void initialFailureCanRecoverButInvalidSelectionClosesTheView() {
        Object lock = new Object();
        GameMap map = openMap();
        PlayerToken token = token("one", 1);
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        Invalidated failure = (Invalidated) lifecycle.activate("scene", map, token);
        assertEquals(new Scope("scene", "map", "one"), failure.scope());
        synchronized (lock) {
            map.placeObject(token, 0, 0);
            assertTrue(change(lifecycle.refresh().orElseThrow()).delta().reset());
        }
        Invalidated missing = (Invalidated) lifecycle.activate("", map, token);
        assertEquals(failure.scope(), missing.scope());
        assertTrue(missing.reason().contains("Scene ID"));
        assertTrue(lifecycle.refresh().orElseThrow() instanceof Invalidated);
    }

    @Test public void calculationsHoldTheSharedMutationLock() {
        Object lock = new Object();
        GameMap map = new GameMap("map", "Dungeon", 3, 1) {
            @Override public List<List<GridCell>> getGrid() {
                assertTrue(Thread.holdsLock(lock));
                return super.getGrid();
            }
        };
        PlayerToken token;
        synchronized (lock) {
            token = place(map, "one", 0, 1);
        }
        CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
        assertTrue(change(lifecycle.activate("scene", map, token)).delta().reset());
        synchronized (lock) {
            map.getCell(1, 0).setSightBlocking(true);
            assertEquals(cells(2), change(lifecycle.refresh().orElseThrow()).delta().hidden());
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
            assertEquals(cells(3), moved.delta().revealed());
        } finally {
            executor.shutdownNow();
        }
    }
}
