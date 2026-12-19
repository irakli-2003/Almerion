package com.dnd.model.world.map;

import com.dnd.model.character.PlayerCharacter;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.dnd.model.world.map.CharacterVisibility.*;
import static org.junit.Assert.*;

public class CharacterVisibilityTest {
    private PlayerToken place(GameMap map, String id, int x, int y, int range) {
        PlayerToken token = new PlayerToken();
        token.setInstanceId(id);
        PlayerCharacter character = new PlayerCharacter();
        character.setSightRange(range);
        token.setCharacter(character);
        map.placeObject(token, x, y);
        return token;
    }

    private Set<Cell> row(int... xs) {
        Set<Cell> cells = new HashSet<>();
        for (int x : xs) cells.add(new Cell(x, 0));
        return cells;
    }

    @Test
    public void openRoomShowsEverythingWithinRange() {
        GameMap map = new GameMap("map", "Map", 7, 7);
        PlayerToken token = place(map, "one", 3, 3, 8);
        View view = calculate("scene", map, token);
        assertEquals(8, view.range());
        assertEquals(49, view.visible().size());
        for (int dim : view.dim().values()) assertEquals(0, dim);
    }

    @Test
    public void impassableCellsBlockTheCellsBehindThem() {
        GameMap map = new GameMap("map", "Map", 8, 1);
        PlayerToken token = place(map, "one", 0, 0, 8);
        map.getCell(2, 0).setPassable(false);
        assertEquals(row(0, 1, 2), calculate("scene", map, token).visible());
        map.getCell(2, 0).setPassable(true);
        assertEquals(8, calculate("scene", map, token).visible().size());
    }

    @Test
    public void explicitOverrideBeatsPassabilityInBothDirections() {
        GameMap map = new GameMap("map", "Map", 6, 1);
        PlayerToken token = place(map, "one", 0, 0, 8);
        map.getCell(2, 0).setPassable(false);
        map.getCell(2, 0).setSightBlocking(false);
        assertEquals(6, calculate("scene", map, token).visible().size());
        map.getCell(2, 0).setPassable(true);
        map.getCell(2, 0).setSightBlocking(true);
        assertEquals(row(0, 1, 2), calculate("scene", map, token).visible());
        map.getCell(2, 0).setSightBlocking(null);
        assertEquals(6, calculate("scene", map, token).visible().size());
    }

    @Test
    public void aTokenOnlyDimsWhatIsBehindItAndNeverCastsAShadow() {
        GameMap map = new GameMap("map", "Map", 7, 2);
        PlayerToken viewer = place(map, "one", 0, 0, 8);
        MonsterToken blocker = new MonsterToken();
        blocker.setInstanceId("blocker");
        map.placeObject(blocker, 2, 0);
        View view = calculate("scene", map, viewer);
        assertEquals(0, (int) view.dim().get(new Cell(2, 0)));
        assertEquals(1, (int) view.dim().get(new Cell(3, 0)));
        assertEquals(3, (int) view.dim().get(new Cell(5, 0)));
        assertTrue(view.shadows().isEmpty());
        map.moveObject(blocker, 2, 1);
        assertEquals(0, (int) calculate("scene", map, viewer).dim().get(new Cell(5, 0)));
        map.removeObject(blocker);
        assertEquals(14, calculate("scene", map, viewer).visible().size());
    }

    @Test
    public void theViewersOwnSquareNeverBlocks() {
        GameMap map = new GameMap("map", "Map", 4, 1);
        PlayerToken token = place(map, "one", 0, 0, 8);
        map.getCell(0, 0).setSightBlocking(true);
        assertEquals(4, calculate("scene", map, token).visible().size());
    }

    @Test
    public void aCellBesideAWallEdgeIsOnlyPartlyHidden() {
        GameMap map = new GameMap("map", "Map", 6, 5);
        PlayerToken token = place(map, "one", 0, 2, 8);
        map.getCell(2, 2).setPassable(false);
        View view = calculate("scene", map, token);
        assertFalse("straight behind the wall", view.visible().contains(new Cell(3, 2)));
        assertFalse(view.visible().contains(new Cell(4, 2)));
        assertTrue("clipped by the wall edge but still reachable", view.visible().contains(new Cell(3, 3)));
        assertTrue(view.visible().contains(new Cell(2, 2)));
        Shadow shadow = view.shadows().stream().filter(s -> s.x() == 2 && s.y() == 2).findFirst().orElseThrow();
        assertTrue(shadow.points().size() >= 4);
        assertTrue("the shadow reaches well past the wall",
            shadow.points().stream().anyMatch(p -> p.x() > 5));
    }

    @Test
    public void shadowsAreListedNearestFirst() {
        GameMap map = new GameMap("map", "Map", 8, 3);
        PlayerToken token = place(map, "one", 0, 1, 8);
        map.getCell(5, 0).setPassable(false);
        map.getCell(2, 0).setPassable(false);
        View view = calculate("scene", map, token);
        assertEquals(2, view.shadows().size());
        assertEquals(2, view.shadows().get(0).x());
        assertEquals(5, view.shadows().get(1).x());
    }

    @Test
    public void rangeAndDimLevels() {
        GameMap map = new GameMap("map", "Map", 9, 1);
        PlayerToken token = place(map, "one", 0, 0, 2);
        View view = calculate("scene", map, token);
        assertEquals(row(0, 1, 2, 3, 4), view.visible());
        assertEquals(0, (int) view.dim().get(new Cell(0, 0)));
        assertEquals(0, (int) view.dim().get(new Cell(1, 0)));
        assertEquals(0, (int) view.dim().get(new Cell(2, 0)));
        assertEquals(4, (int) view.dim().get(new Cell(3, 0)));
        assertEquals(DIM_LEVELS, (int) view.dim().get(new Cell(4, 0)));
        assertEquals(view.visible(), view.dim().keySet());
        assertEquals(1, calculate("scene", map, token, 1).range());
        assertEquals(row(0, 1, 2), calculate("scene", map, token, 1).visible());
        assertEquals(0, dimOf(5, 5));
        assertEquals(DIM_LEVELS, dimOf(10, 5));
        assertEquals(1, dimOf(5.1, 5));
    }

    @Test
    public void rejectsInvalidOrAmbiguousStateInsteadOfReturningAView() {
        GameMap map = new GameMap("map", "Map", 2, 2);
        PlayerToken token = place(map, "one", 0, 0, 3);
        assertThrows(IllegalArgumentException.class, () -> calculate("scene", map, token, 0));
        assertThrows(IllegalArgumentException.class, () -> calculate("scene", map, token, MAX_RADIUS + 1));
        assertThrows(IllegalArgumentException.class, () -> calculate("", map, token));
        PlayerToken duplicate = place(map, "one", 1, 1, 3);
        assertThrows(IllegalArgumentException.class, () -> calculate("scene", map, token));
        map.removeObject(duplicate);
        map.removeObject(token);
        assertThrows(IllegalArgumentException.class, () -> calculate("scene", map, token));
        map.placeObject(token, 0, 0);
        map.getGrid().get(1).remove(1);
        assertThrows(IllegalArgumentException.class, () -> calculate("scene", map, token));
    }

    @Test
    public void movementAndSceneOrCharacterChangesProduceScopedDeltas() {
        GameMap map = new GameMap("map", "Map", 8, 1);
        PlayerToken first = place(map, "one", 0, 0, 1);
        PlayerToken second = place(map, "two", 7, 0, 1);
        View before = calculate("scene", map, first);
        assertEquals(row(0, 1, 2), before.visible());
        map.moveObject(first, 1, 0);
        View after = calculate("scene", map, first);
        Delta delta = difference(before, after);
        assertFalse(delta.reset());
        assertEquals(row(3), delta.revealed());
        assertTrue(delta.hidden().isEmpty());
        map.moveObject(first, 3, 0);
        delta = difference(after, calculate("scene", map, first));
        assertEquals(row(4, 5), delta.revealed());
        assertEquals(row(0), delta.hidden());
        assertTrue(difference(before, calculate("scene", map, second)).reset());
        assertTrue(difference(before, calculate("new-scene", map, first)).reset());
        assertTrue(difference(null, before).reset());
        assertTrue(difference(before,
            new View("scene", "other-map", "one", Set.of(), Map.of(), List.of(), 1)).reset());
    }

    @Test
    public void nightHalvesTheRangeAndALightRestoresPartOfIt() {
        GameMap map = new GameMap("map", "Map", 20, 1);
        PlayerToken token = place(map, "one", 0, 0, 4);
        assertEquals(4, calculate("scene", map, token).range());
        map.setNight(true);
        View night = calculate("scene", map, token);
        assertEquals(2, night.range());
        assertEquals(row(0, 1, 2, 3, 4), night.visible());
        ActiveEffect torch = new ActiveEffect();
        torch.setLightSource(true);
        token.getCharacter().addEffect(torch);
        assertEquals(3, calculate("scene", map, token).range());
    }

    @Test
    public void viewsAreImmutableSnapshots() {
        GameMap map = new GameMap("map", "Map", 3, 1);
        map.getCell(1, 0).setPassable(false);
        PlayerToken token = place(map, "one", 0, 0, 3);
        View view = calculate("scene", map, token);
        assertThrows(UnsupportedOperationException.class, () -> view.visible().clear());
        assertThrows(UnsupportedOperationException.class, () -> view.dim().clear());
        assertThrows(UnsupportedOperationException.class, () -> view.shadows().clear());
    }
}
