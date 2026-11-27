package com.dnd.model.world.map;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static com.dnd.model.world.map.CharacterVisibility.*;
import static org.junit.Assert.*;

public class CharacterVisibilityTest {
    private GameMap openMap(int width, int height) {
        GameMap map = new GameMap("map", "Map", width, height);
        for (var row : map.getGrid()) for (var cell : row) cell.setSightBlocking(false);
        return map;
    }

    private PlayerToken place(GameMap map, String id, int x, int y) {
        PlayerToken token = new PlayerToken();
        token.setInstanceId(id);
        map.placeObject(token, x, y);
        return token;
    }

    private View view(GameMap map, PlayerToken token, int radius) {
        return calculate("scene", map, token, radius, Overrides.none());
    }

    @Test
    public void wallsAreVisibleButBlockSightAndPassabilityIsIndependent() {
        GameMap map = openMap(5, 1);
        PlayerToken token = place(map, "one", 0, 0);
        map.getCell(1, 0).setPassable(false);
        map.getCell(2, 0).setSightBlocking(true);
        assertEquals(Set.of(new Cell(0, 0), new Cell(1, 0), new Cell(2, 0)),
            view(map, token, 4).visible());
        map.getCell(2, 0).setSightBlocking(false);
        assertTrue(view(map, token, 4).visible().contains(new Cell(4, 0)));
    }

    @Test
    public void cornersAndUnclassifiedCellsBlockWithoutRevealingUnknownCells() {
        GameMap map = openMap(4, 4);
        PlayerToken token = place(map, "one", 0, 0);
        map.getCell(1, 0).setSightBlocking(true);
        assertFalse(view(map, token, 4).visible().contains(new Cell(1, 1)));
        map.getCell(1, 0).setSightBlocking(null);
        View unknown = view(map, token, 4);
        assertFalse(unknown.visible().contains(new Cell(1, 0)));
        assertFalse(unknown.visible().contains(new Cell(2, 0)));
        assertFalse(unknown.visible().contains(new Cell(1, 1)));
        map.getCell(1, 0).setSightBlocking(false);
        assertTrue(view(map, token, 4).visible().contains(new Cell(1, 1)));
    }

    @Test
    public void radiusEdgesAndPerCharacterOverrides() {
        GameMap map = openMap(5, 5);
        PlayerToken first = place(map, "one", 0, 0);
        PlayerToken second = place(map, "two", 4, 4);
        Overrides overrides = new Overrides(Set.of(new Cell(4, 0)), Set.of(new Cell(0, 0)));
        View one = calculate("scene", map, first, 1, overrides);
        assertEquals(Set.of(new Cell(1, 0), new Cell(0, 1), new Cell(1, 1), new Cell(4, 0)), one.visible());
        assertEquals(Set.of(new Cell(3, 3), new Cell(3, 4), new Cell(4, 3), new Cell(4, 4)),
            view(map, second, 1).visible());
        assertThrows(IllegalArgumentException.class,
            () -> new Overrides(Set.of(new Cell(0, 0)), Set.of(new Cell(0, 0))));
        assertThrows(IllegalArgumentException.class,
            () -> calculate("scene", map, first, 1, new Overrides(Set.of(new Cell(5, 0)), Set.of())));
    }

    @Test
    public void rejectsInvalidOrAmbiguousStateInsteadOfReturningAView() {
        GameMap map = openMap(2, 2);
        PlayerToken token = place(map, "one", 0, 0);
        assertThrows(IllegalArgumentException.class, () -> view(map, token, -1));
        assertThrows(IllegalArgumentException.class, () -> view(map, token, MAX_RADIUS + 1));
        assertThrows(IllegalArgumentException.class, () -> calculate("", map, token, 1, Overrides.none()));
        map.getCell(0, 0).setSightBlocking(null);
        assertThrows(IllegalArgumentException.class, () -> view(map, token, 1));
        map.getCell(0, 0).setSightBlocking(true);
        assertThrows(IllegalArgumentException.class, () -> view(map, token, 1));
        map.getCell(0, 0).setSightBlocking(false);
        PlayerToken duplicate = place(map, "one", 1, 1);
        assertThrows(IllegalArgumentException.class, () -> view(map, token, 1));
        map.removeObject(duplicate);
        map.removeObject(token);
        assertThrows(IllegalArgumentException.class, () -> view(map, token, 1));
        map.placeObject(token, 0, 0);
        map.getGrid().get(1).remove(1);
        assertThrows(IllegalArgumentException.class, () -> view(map, token, 1));
    }

    @Test
    public void movementAndSceneOrCharacterChangesProduceScopedDeltas() {
        GameMap map = openMap(4, 1);
        PlayerToken first = place(map, "one", 0, 0);
        PlayerToken second = place(map, "two", 3, 0);
        View before = view(map, first, 1);
        map.moveObject(first, 1, 0);
        View after = view(map, first, 1);
        Delta delta = difference(before, after);
        assertFalse(delta.reset());
        assertEquals(Set.of(new Cell(2, 0)), delta.revealed());
        assertTrue(delta.hidden().isEmpty());
        map.moveObject(first, 2, 0);
        delta = difference(after, view(map, first, 1));
        assertEquals(Set.of(new Cell(3, 0)), delta.revealed());
        assertEquals(Set.of(new Cell(0, 0)), delta.hidden());
        assertTrue(difference(before, view(map, second, 1)).reset());
        assertTrue(difference(before, calculate("new-scene", map, first, 1, Overrides.none())).reset());
        assertTrue(difference(null, before).reset());
        assertTrue(difference(before, new View("scene", "other-map", "one", Set.of())).reset());
    }

    @Test
    public void blockerAndOverrideChangesRevokeAndRestoreVisibility() {
        GameMap map = openMap(4, 1);
        PlayerToken token = place(map, "one", 0, 0);
        View open = view(map, token, 3);
        map.getCell(1, 0).setSightBlocking(true);
        View blocked = view(map, token, 3);
        assertEquals(Set.of(new Cell(2, 0), new Cell(3, 0)), difference(open, blocked).hidden());
        View forced = calculate("scene", map, token, 3,
            new Overrides(Set.of(new Cell(3, 0)), Set.of(new Cell(1, 0))));
        assertEquals(Set.of(new Cell(3, 0)), difference(blocked, forced).revealed());
        assertEquals(Set.of(new Cell(1, 0)), difference(blocked, forced).hidden());
        map.getCell(1, 0).setSightBlocking(false);
        assertEquals(Set.of(new Cell(2, 0), new Cell(3, 0)), difference(blocked, view(map, token, 3)).revealed());
    }

    @Test
    public void shallowRaysDoNotPassThroughTouchedBlockers() {
        GameMap map = openMap(5, 3);
        PlayerToken token = place(map, "one", 0, 0);
        map.getCell(1, 0).setSightBlocking(true);
        assertFalse(view(map, token, 4).visible().contains(new Cell(4, 1)));
        map.getCell(1, 0).setSightBlocking(false);
        assertTrue(view(map, token, 4).visible().contains(new Cell(4, 1)));
        map.getCell(2, 1).setSightBlocking(true);
        assertFalse(view(map, token, 4).visible().contains(new Cell(4, 1)));
    }

    @Test
    public void snapshotAndOverridesCannotBeMutatedAfterCreation() {
        Set<Cell> reveal = new HashSet<>(Set.of(new Cell(1, 0)));
        Overrides overrides = new Overrides(reveal, Set.of());
        reveal.clear();
        GameMap map = openMap(2, 1);
        PlayerToken token = place(map, "one", 0, 0);
        View snapshot = calculate("scene", map, token, 0, overrides);
        assertTrue(snapshot.visible().contains(new Cell(1, 0)));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.visible().clear());
    }

    @Test
    public void configuredSightIsPerTokenAndDisableRequiresFreshConfiguration() {
        GameMap map = openMap(5, 1);
        PlayerToken first = place(map, "one", 0, 0);
        PlayerToken second = place(map, "two", 4, 0);
        assertThrows(IllegalStateException.class, () -> calculateConfigured("scene", map, first));
        first.setSightSettings(new CharacterSightSettings(2, Set.of(new Cell(4, 0)), Set.of(new Cell(1, 0))));
        second.setSightSettings(CharacterSightSettings.initial());
        View one = calculateConfigured("scene", map, first);
        assertEquals(Set.of(new Cell(0, 0), new Cell(2, 0), new Cell(4, 0)), one.visible());
        assertEquals(Set.of(new Cell(4, 0)), calculateConfigured("scene", map, second).visible());
        first.setSightSettings(null);
        assertThrows(IllegalStateException.class, () -> calculateConfigured("scene", map, first));
        first.setSightSettings(CharacterSightSettings.initial());
        assertEquals(Set.of(new Cell(0, 0)), calculateConfigured("new-scene", map, first).visible());
        assertTrue(difference(one, calculateConfigured("new-scene", map, first)).reset());
        map.removeObject(first);
        assertThrows(IllegalArgumentException.class, () -> calculateConfigured("scene", map, first));
        PlayerToken replacement = place(map, "replacement", 0, 0);
        assertThrows(IllegalStateException.class, () -> calculateConfigured("scene", map, replacement));
    }

    @Test
    public void settingsRejectInvalidRangesAndConflictingOrOutOfBoundsOverrides() {
        assertThrows(IllegalArgumentException.class, () -> new CharacterSightSettings(null, Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CharacterSightSettings(-1, Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CharacterSightSettings(MAX_RADIUS + 1, Set.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new CharacterSightSettings(1, Set.of(new Cell(0, 0)), Set.of(new Cell(0, 0))));
        assertThrows(IllegalArgumentException.class, () -> new CharacterSightSettings(1, Set.of(new Cell(-1, 0)), Set.of()));
        GameMap map = openMap(2, 1);
        PlayerToken token = place(map, "one", 0, 0);
        token.setSightSettings(new CharacterSightSettings(1, Set.of(new Cell(2, 0)), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> calculateConfigured("scene", map, token));
    }
}
