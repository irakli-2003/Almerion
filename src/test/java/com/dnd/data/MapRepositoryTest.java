package com.dnd.data;

import com.dnd.data.dto.MapCatalog;
import com.dnd.model.world.map.GameMap;
import com.dnd.model.world.map.Position;
import com.dnd.model.world.map.PlayerToken;
import com.dnd.model.world.map.CharacterVisibility;
import com.dnd.model.world.map.CharacterSightSettings;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;

import static org.junit.Assert.*;

public class MapRepositoryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private MapRepository repo() {
        return new CampaignRepositories(temp.getRoot().toPath()).maps();
    }

    @Test
    public void sightClassificationRoundTripsAndLegacyCellsStayUnknown() throws Exception {
        MapRepository maps = repo();
        GameMap map = new GameMap("visibility", "Visibility", 3, 1);
        map.getCell(0, 0).setSightBlocking(false);
        map.getCell(1, 0).setSightBlocking(true);
        PlayerToken player = new PlayerToken();
        player.setInstanceId("player");
        map.placeObject(player, 0, 0);
        maps.add(map);
        GameMap loaded = maps.getById("visibility");
        PlayerToken loadedPlayer = (PlayerToken) loaded.getCell(0, 0).getOccupants().get(0);
        assertEquals(Boolean.FALSE, loaded.getCell(0, 0).getSightBlocking());
        assertEquals(Boolean.TRUE, loaded.getCell(1, 0).getSightBlocking());
        assertNull(loaded.getCell(2, 0).getSightBlocking());
        assertEquals(java.util.Set.of(new CharacterVisibility.Cell(0, 0), new CharacterVisibility.Cell(1, 0)),
            CharacterVisibility.calculate("scene", loaded, loadedPlayer, 2, CharacterVisibility.Overrides.none()).visible());

        var old = JsonMappers.create().readTree("{\"passable\":true}");
        assertNull(JsonMappers.create().treeToValue(old, com.dnd.model.world.map.GridCell.class).getSightBlocking());
    }

    @Test
    public void characterSightSettingsPersistWithTheirTokenAndLegacyTokensAreDisabled() throws Exception {
        MapRepository maps = repo();
        GameMap map = new GameMap("sight", "Sight", 3, 1);
        for (var cell : map.getGrid().get(0)) cell.setSightBlocking(false);
        PlayerToken first = new PlayerToken();
        first.setInstanceId("first");
        first.setSightSettings(new CharacterSightSettings(1,
            java.util.Set.of(new CharacterVisibility.Cell(2, 0)),
            java.util.Set.of(new CharacterVisibility.Cell(1, 0))));
        PlayerToken second = new PlayerToken();
        second.setInstanceId("second");
        map.placeObject(first, 0, 0);
        map.placeObject(second, 2, 0);
        maps.add(map);
        GameMap loaded = maps.getById("sight");
        PlayerToken one = (PlayerToken) loaded.getCell(0, 0).getOccupants().get(0);
        PlayerToken two = (PlayerToken) loaded.getCell(2, 0).getOccupants().get(0);
        assertEquals(first.getSightSettings(), one.getSightSettings());
        assertNull(two.getSightSettings());
        assertEquals(java.util.Set.of(new CharacterVisibility.Cell(0, 0), new CharacterVisibility.Cell(2, 0)),
            CharacterVisibility.calculateConfigured("scene", loaded, one).visible());
        assertThrows(IllegalStateException.class, () -> CharacterVisibility.calculateConfigured("scene", loaded, two));
        one.setSightSettings(null);
        maps.save(loaded);
        assertNull(((PlayerToken) maps.getById("sight").getCell(0, 0).getOccupants().get(0)).getSightSettings());
        assertThrows(Exception.class, () -> JsonMappers.create().readValue(
            "{\"reveal\":[],\"hide\":[]}", CharacterSightSettings.class));
    }

    @Test
    public void allWritesRequireAUniqueNonBlankLocationName() {
        MapRepository maps = repo();
        maps.add(new GameMap("castle", "Queen's Castle", 2, 2));
        assertThrows(IllegalArgumentException.class, () -> maps.add(new GameMap("x", "", 2, 2)));
        assertThrows(IllegalArgumentException.class, () -> maps.save(new GameMap("x", " \t ", 2, 2)));
        assertThrows(IllegalArgumentException.class, () -> maps.save(new GameMap("x", "\u00a0", 2, 2)));
        assertThrows(IllegalArgumentException.class, () -> maps.add(new GameMap("x", "QUEEN'S  CASTLE ", 2, 2)));
        assertThrows(IllegalArgumentException.class, () -> maps.save(new GameMap("x", "Queen's Castle", 2, 2)));
        maps.save(new GameMap("chapel", "Chapel", 2, 2));
        GameMap chapel = maps.getById("chapel");
        chapel.setName("Queen's Castle");
        assertThrows(IllegalArgumentException.class, () -> maps.update(chapel));
        assertEquals("Chapel", maps.getById("chapel").getName());
        chapel.setName("Royal Chapel");
        maps.update(chapel);
        assertEquals("chapel", maps.getById("chapel").getId());
        assertEquals("Royal Chapel", maps.getById("chapel").getName());
    }

    @Test
    public void legacyDuplicateNamesDoNotBlockBattleSavesOrChangeIds() {
        GameMap first = new GameMap("old1", "Temple", 2, 2);
        GameMap second = new GameMap("old2", "Temple", 2, 2);
        MapCatalog old = new MapCatalog();
        old.setMaps(List.of(first, second));
        try {
            var path = new CampaignPaths(temp.getRoot().toPath()).mapsFile();
            java.nio.file.Files.createDirectories(path.getParent());
            JsonMappers.create().writeValue(path.toFile(), old);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        MapRepository maps = repo();
        GameMap battle = maps.getById("old1");
        battle.getCell(1, 1).setPassable(false);
        maps.save(battle);
        assertFalse(maps.getById("old1").getCell(1, 1).isPassable());
        assertEquals(2, maps.list().size());
        assertThrows(IllegalArgumentException.class, () -> maps.add(new GameMap("new", "Temple", 2, 2)));
    }

    @Test
    public void renamedMapUsesItsNewNameInWorldPins() {
        MapRepository maps = repo();
        maps.add(new GameMap("castle", "Queen's Castle", 2, 2));
        GameMap world = new GameMap("world", "Kingdom", 2, 2);
        world.linkMap("castle", "Temple", 0, 0);
        maps.refreshPinNames(world);
        assertEquals("Queen's Castle", world.linkAt(0, 0).getName());
        assertEquals("castle", world.linkAt(0, 0).getMapId());
    }
}
