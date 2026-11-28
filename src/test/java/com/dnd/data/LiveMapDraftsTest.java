package com.dnd.data;

import com.dnd.model.world.map.GameMap;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class LiveMapDraftsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void windowsShareAndSaveOneDraftAndRetainItAcrossNavigation() {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Map", 2, 2));
        var editor = LiveMapDrafts.acquire(repos, "map");
        var battle = LiveMapDrafts.acquire(new CampaignRepositories(root), "map");
        assertSame(editor, battle);
        AtomicInteger updates = new AtomicInteger();
        Object owner = new Object();
        battle.listen(owner, updates::incrementAndGet);
        editor.map().getCell(0, 0).setPassable(false);
        editor.changed(this);
        assertEquals(1, updates.get());
        assertFalse(battle.map().getCell(0, 0).isPassable());
        assertTrue(editor.dirty());
        battle.save();
        assertFalse(editor.dirty());
        assertFalse(repos.maps().getById("map").getCell(0, 0).isPassable());
        battle.unlisten(owner);
        editor.map().getCell(1, 0).setPassable(false);
        editor.release();
        battle.release();
        assertTrue(LiveMapDrafts.hasDirty(root));
        var reopened = LiveMapDrafts.acquire(repos, "map");
        assertFalse(reopened.map().getCell(1, 0).isPassable());
        reopened.save();
        reopened.release();
        assertFalse(LiveMapDrafts.hasOpen(root));
    }

    @Test public void conflictingExternalWriteDoesNotReplaceDraftOrDisk() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Map", 2, 2));
        var draft = LiveMapDrafts.acquire(repos, "map");
        draft.map().getCell(0, 0).setPassable(false);
        Path file = new CampaignPaths(root).mapsFile();
        byte[] original = Files.readAllBytes(file);
        var mapper = JsonMappers.create();
        var json = mapper.readTree(original);
        ((ObjectNode) json.path("maps").get(0)).put("name", "External");
        Files.write(file, mapper.writeValueAsBytes(json));
        assertThrows(IllegalStateException.class, draft::save);
        assertEquals("External", repos.maps().getById("map").getName());
        assertFalse(draft.map().getCell(0, 0).isPassable());
        Path recovery = temp.getRoot().toPath().resolve("recovery.json");
        draft.export(recovery);
        assertFalse(mapper.readTree(recovery.toFile()).path("grid").get(0).get(0).path("passable").asBoolean());
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> draft.export(recovery));
        assertThrows(IllegalStateException.class, () -> LiveMapDrafts.acquire(repos, "map"));
        Files.delete(file);
        assertThrows(IllegalStateException.class, draft::save);
        assertFalse(Files.exists(file));
        Files.write(file, original);
        draft.save();
        draft.release();
    }

    @Test public void mapWritersAndDraftsExcludeEachOther() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Map", 2, 2));
        try (var writer = LiveMapDrafts.beginWrite(root)) {
            assertThrows(IllegalStateException.class, () -> LiveMapDrafts.acquire(repos, "map"));
        }
        var draft = LiveMapDrafts.acquire(repos, "map");
        assertThrows(IllegalStateException.class, () -> repos.maps().save(new GameMap("other", "Other", 2, 2)));
        assertThrows(IllegalStateException.class, () -> LiveMapDrafts.beginWrite(root));
        Path catalogue = new CampaignPaths(root).mapsFile();
        byte[] before = Files.readAllBytes(catalogue);
        assertThrows(IllegalStateException.class, () -> OperationHistory.writeCatalogue(catalogue, "{}".getBytes()));
        assertArrayEquals(before, Files.readAllBytes(catalogue));
        draft.release();
        repos.maps().add(new GameMap("other", "Other", 2, 2));
    }

    @Test public void sharedSaveDoesNotAuthorizeReentrantCatalogueWrites() throws Exception {
        Path root = temp.getRoot().toPath();
        com.dnd.cloud.CampaignMeta.ensureId(root);
        var repos = new CampaignRepositories(root);
        GameMap map = new GameMap("map", "Map", 2, 2);
        var token = new com.dnd.model.world.map.MonsterToken();
        var combat = new com.dnd.model.world.map.CombatState();
        combat.setCurrentHitPoints(10);
        token.setCombat(combat);
        map.placeObject(token, 0, 0);
        repos.maps().add(map);
        var draft = LiveMapDrafts.acquire(repos, "map");
        var liveToken = (com.dnd.model.world.map.MonsterToken) draft.map().getCell(0, 0).getOccupants().getFirst();
        liveToken.getCombat().setCurrentHitPoints(5);
        AtomicInteger rejected = new AtomicInteger();
        Path catalogue = new CampaignPaths(root).mapsFile();
        try (var listener = OperationHistory.listen(changed -> {
            try {
                OperationHistory.writeCatalogue(catalogue, "{}".getBytes());
                fail("A history listener must not inherit the draft's write permission");
            } catch (IllegalStateException expected) {
                rejected.incrementAndGet();
            } catch (java.io.IOException error) {
                throw new AssertionError(error);
            }
        })) {
            draft.save();
        }
        assertEquals(1, rejected.get());
        var savedToken = (com.dnd.model.world.map.MonsterToken) repos.maps().getById("map")
            .getCell(0, 0).getOccupants().getFirst();
        assertEquals(5, savedToken.getCombat().getCurrentHitPoints());
        draft.release();
    }
}
