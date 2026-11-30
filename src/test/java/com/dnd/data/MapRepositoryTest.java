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

    @Test
    public void staleEditsRefuseToOverwriteAndCanBeSavedAsACopy() {
        MapRepository editor = repo();
        editor.add(new GameMap("map", "Dungeon", 3, 1));
        MapRepository battle = repo();
        var editorLoad = editor.loadForEditing("map");
        var battleLoad = battle.loadForEditing("map");
        editorLoad.map().getCell(1, 0).setSightBlocking(true);
        var next = editor.saveIfUnchanged(editorLoad.map(), editorLoad.revision(), false);
        battleLoad.map().getCell(2, 0).setPassable(false);
        assertThrows(MapRepository.MapConflictException.class,
            () -> battle.saveIfUnchanged(battleLoad.map(), battleLoad.revision(), false));
        assertEquals(Boolean.TRUE, editor.getById("map").getCell(1, 0).getSightBlocking());
        assertTrue(editor.getById("map").getCell(2, 0).isPassable());
        assertFalse(battleLoad.map().getCell(2, 0).isPassable());
        GameMap copy = battle.saveCopy(battleLoad.map(), "Recovered dungeon");
        assertFalse(battle.getById(copy.getId()).getCell(2, 0).isPassable());
        assertNotEquals("map", copy.getId());
        editorLoad.map().getCell(0, 0).setSightBlocking(false);
        editor.saveIfUnchanged(editorLoad.map(), next, false);
        assertEquals(Boolean.FALSE, editor.getById("map").getCell(0, 0).getSightBlocking());
    }

    @Test
    public void checkedSaveDetectsDeletionAndIgnoresUnrelatedMapChanges() {
        MapRepository maps = repo();
        maps.add(new GameMap("a", "First", 2, 1));
        maps.add(new GameMap("b", "Second", 2, 1));
        var loaded = maps.loadForEditing("a");
        GameMap other = maps.getById("b");
        other.getCell(0, 0).setPassable(false);
        maps.save(other);
        maps.saveIfUnchanged(loaded.map(), loaded.revision(), false);
        var stale = maps.loadForEditing("a");
        assertTrue(maps.delete("a"));
        assertThrows(MapRepository.MapConflictException.class,
            () -> maps.saveIfUnchanged(stale.map(), stale.revision(), false));
        assertNull(maps.getById("a"));
    }

    @Test
    public void worldLayoutDetectsNewerPartyPositionAndPreservesIt() {
        MapRepository maps = repo();
        GameMap world = new GameMap("world", "World", 2, 2);
        world.setWorldMap(true);
        maps.add(world);
        var editor = maps.loadForEditing("world");
        new WorldMaps(new CampaignRepositories(temp.getRoot().toPath())).moveParty("world", 1, 1);
        editor.map().getCell(0, 0).setSightBlocking(true);
        assertThrows(MapRepository.MapConflictException.class,
            () -> maps.saveIfUnchanged(editor.map(), editor.revision(), true));
        assertEquals(new Position(1, 1), maps.getById("world").getPartyPosition());
        assertNull(maps.getById("world").getCell(0, 0).getSightBlocking());
        GameMap copy = maps.saveCopy(editor.map(), "Recovered world");
        assertNull(copy.getPartyPosition());
        assertEquals(Boolean.TRUE, maps.getById(copy.getId()).getCell(0, 0).getSightBlocking());
    }

    @Test
    public void concurrentCheckedWritesAllowOnlyOneAndPreserveVisibilitySettings() throws Exception {
        MapRepository maps = repo();
        GameMap map = new GameMap("map", "Dungeon", 2, 1);
        PlayerToken token = new PlayerToken();
        token.setInstanceId("hero");
        map.placeObject(token, 0, 0);
        maps.add(map);
        var first = maps.loadForEditing("map");
        var second = repo().loadForEditing("map");
        var player = (PlayerToken) first.map().getCell(0, 0).getOccupants().get(0);
        player.setSightSettings(new CharacterSightSettings(3, java.util.Set.of(new CharacterVisibility.Cell(1, 0)), java.util.Set.of()));
        second.map().getCell(1, 0).setSightBlocking(true);
        var gate = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> { gate.await(); try { maps.saveIfUnchanged(first.map(), first.revision(), false); return true; }
                catch (MapRepository.MapConflictException e) { return false; } });
            var b = pool.submit(() -> { gate.await(); try { repo().saveIfUnchanged(second.map(), second.revision(), false); return true; }
                catch (MapRepository.MapConflictException e) { return false; } });
            gate.countDown();
            boolean firstWon = a.get(), secondWon = b.get();
            assertNotEquals(firstWon, secondWon);
            GameMap saved = maps.getById("map");
            PlayerToken savedPlayer = (PlayerToken) saved.getCell(0, 0).getOccupants().get(0);
            assertEquals(firstWon, savedPlayer.getSightSettings() != null);
            assertEquals(secondWon, Boolean.TRUE.equals(saved.getCell(1, 0).getSightBlocking()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void newerUnknownMapFieldsAlsoCauseConflict() throws Exception {
        MapRepository maps = repo();
        maps.add(new GameMap("map", "Map", 1, 1));
        var loaded = maps.loadForEditing("map");
        var path = new CampaignPaths(temp.getRoot().toPath()).mapsFile();
        var mapper = JsonMappers.create();
        var root = mapper.readTree(path.toFile());
        ((com.fasterxml.jackson.databind.node.ObjectNode) root.path("maps").get(0)).put("futureField", "changed");
        mapper.writeValue(path.toFile(), root);
        assertThrows(MapRepository.MapConflictException.class,
            () -> maps.saveIfUnchanged(loaded.map(), loaded.revision(), false));
        assertEquals("changed", mapper.readTree(path.toFile()).path("maps").get(0).path("futureField").asText());
    }

    @Test
    public void rawRevisionUsesLastMapsAndIdFieldsAndPreservesNestedUnicode() throws Exception {
        MapRepository maps = repo();
        var path = new CampaignPaths(temp.getRoot().toPath()).mapsFile();
        java.nio.file.Files.createDirectories(path.getParent());
        var mapper = JsonMappers.create();
        String json = """
            {"maps":[{"id":"target"},{"id":"target"}],
             "extra":{"nested":[1,{"text":"\u03bb"}]},
             "maps":[null, 42, ["target"], {"id":"other","value":{"id":"target"}},
                     {"id":"other","id":"target","unknown":{"text":"\u4e16\u754c","array":[1,{"x":true}]}}]}
            """;
        java.nio.file.Files.writeString(path, json);
        var expected = mapper.readTree(json).path("maps").get(4);
        assertTrue(maps.isCurrent("target", expected));
        assertFalse(maps.isCurrent("other", expected));
        java.nio.file.Files.writeString(path, "{\"maps\":[{\"id\":\"target\"},{\"id\":\"target\"}]}");
        assertThrows(IllegalStateException.class, () -> maps.isCurrent("target", expected));
        java.nio.file.Files.writeString(path, "{\"maps\":[{\"id\":\"target\"}],\"maps\":{}}");
        assertThrows(IllegalStateException.class, () -> maps.isCurrent("target", expected));
        java.nio.file.Files.writeString(path, "{\"maps\":[]}");
        assertThrows(MapRepository.MapConflictException.class, () -> maps.isCurrent("target", expected));
        java.nio.file.Files.writeString(path, "{\"maps\":[\"value\"]}");
        assertTrue(maps.isCurrent("", mapper.readTree("\"value\"")));
    }

    @Test
    public void rawRevisionSupportsNonUtf8CataloguesAndStrictDuplicateDetection() throws Exception {
        MapRepository maps = repo();
        var path = new CampaignPaths(temp.getRoot().toPath()).mapsFile();
        java.nio.file.Files.createDirectories(path.getParent());
        String json = "{\"maps\":[{\"id\":\"target\",\"text\":\"\u4e16\u754c\"}]}";
        var expected = JsonMappers.create().readTree(json).path("maps").get(0);
        java.nio.file.Files.write(path, json.getBytes(java.nio.charset.StandardCharsets.UTF_16));
        assertTrue(maps.isCurrent("target", expected));
        var strictMapper = JsonMappers.create()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        MapRepository strict = new MapRepository(path, strictMapper);
        java.nio.file.Files.writeString(path,
            "{\"duplicate\":1,\"duplicate\":2,\"maps\":[{\"id\":\"target\"}]}");
        assertThrows(DataAccessException.class, () -> strict.isCurrent("target", expected));
    }

    @Test
    public void rawRevisionDetectsSameSizeExternalChangesAndMalformedUnrelatedData() throws Exception {
        MapRepository maps = repo();
        var path = new CampaignPaths(temp.getRoot().toPath()).mapsFile();
        java.nio.file.Files.createDirectories(path.getParent());
        String json = "{\"maps\":[{\"id\":\"target\",\"future\":\"one\"},{\"id\":\"other\",\"value\":\"ok\"}]}";
        java.nio.file.Files.writeString(path, json);
        var revision = JsonMappers.create().readTree(json).path("maps").get(0);
        var timestamp = java.nio.file.Files.getLastModifiedTime(path);
        java.nio.file.Files.writeString(path, json.replace("one", "two"));
        java.nio.file.Files.setLastModifiedTime(path, timestamp);
        assertFalse(maps.isCurrent("target", revision));
        java.nio.file.Files.writeString(path, json.replace("\"ok\"", "\"\\q\""));
        assertThrows(DataAccessException.class, () -> maps.isCurrent("target", revision));
        byte[] invalidUtf8 = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int index = json.indexOf("ok");
        invalidUtf8[index] = (byte) 0xff;
        java.nio.file.Files.write(path, invalidUtf8);
        assertThrows(DataAccessException.class, () -> maps.isCurrent("target", revision));
    }
}
