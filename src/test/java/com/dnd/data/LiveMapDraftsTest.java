package com.dnd.data;

import com.dnd.model.world.map.GameMap;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.application.Platform;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class LiveMapDraftsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @BeforeClass public static void toolkit() throws Exception {
        var ready = new java.util.concurrent.CountDownLatch(1);
        try { Platform.startup(ready::countDown); }
        catch (IllegalStateException running) { ready.countDown(); }
        assertTrue(ready.await(20, java.util.concurrent.TimeUnit.SECONDS));
        Platform.setImplicitExit(false);
    }

    private static void onFx(Runnable action) throws Exception {
        var result = new java.util.concurrent.CompletableFuture<Void>();
        Platform.runLater(() -> {
            try { action.run(); result.complete(null); }
            catch (Throwable failure) { result.completeExceptionally(failure); }
        });
        result.get(20, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Test public void windowsShareAndSaveOneDraftAndRetainItAcrossNavigation() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Map", 2, 2));
        var editor = LiveMapDrafts.acquire(repos, "map");
        var battle = LiveMapDrafts.acquire(new CampaignRepositories(root), "map");
        assertSame(editor, battle);
        AtomicInteger updates = new AtomicInteger();
        Object owner = new Object();
        battle.listen(owner, updates::incrementAndGet);
        onFx(() -> editor.mutateVisibility(() -> editor.map().getCell(0, 0).setPassable(false)));
        onFx(() -> editor.changed(this));
        assertEquals(1, updates.get());
        assertFalse(battle.map().getCell(0, 0).isPassable());
        assertTrue(editor.dirty());
        battle.save();
        assertFalse(editor.dirty());
        assertFalse(repos.maps().getById("map").getCell(0, 0).isPassable());
        battle.unlisten(owner);
        onFx(() -> editor.mutateVisibility(() -> editor.map().getCell(1, 0).setPassable(false)));
        editor.release();
        battle.release();
        assertTrue(LiveMapDrafts.hasDirty(root));
        var reopened = LiveMapDrafts.acquire(repos, "map");
        assertFalse(reopened.map().getCell(1, 0).isPassable());
        reopened.save();
        reopened.release();
        assertFalse(LiveMapDrafts.hasOpen(root));
    }

    @Test public void changeNotificationsRejectTheWrongThread() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var map = new GameMap("map", "Map", 1, 1);
        map.getCell(0, 0).setSightBlocking(false);
        var player = new com.dnd.model.world.map.PlayerToken();
        player.setInstanceId("hero");
        player.setSightSettings(new com.dnd.model.world.map.CharacterSightSettings(2, java.util.Set.of(), java.util.Set.of()));
        map.placeObject(player, 0, 0);
        repos.maps().add(map);
        var draft = LiveMapDrafts.acquire(repos, "map");
        AtomicInteger updates = new AtomicInteger();
        draft.listen(this, updates::incrementAndGet);
        var invalidated = new java.util.concurrent.CountDownLatch(1);
        var invalidatedOnFx = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            onFx(() -> {
                draft.listenVisibilityInvalidation(this, () -> {
                    invalidatedOnFx.set(Platform.isFxApplicationThread());
                    invalidated.countDown();
                });
                var viewer = (com.dnd.model.world.map.PlayerToken) draft.map().getCell(0, 0).getOccupants().getFirst();
                assertTrue(draft.previewVisibility("scene", viewer)
                    instanceof com.dnd.model.world.map.CharacterVisibilityLifecycle.Change);
            });
            assertThrows(IllegalStateException.class, () -> draft.changed(new Object()));
            assertEquals(0, updates.get());
            assertTrue(invalidated.await(20, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(invalidatedOnFx.get());
        } finally {
            draft.unlisten(this);
            draft.release();
        }
    }

    @Test public void mapApiGuardSurvivesRetentionAndDoesNotLoseDroppedItems() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        var initial = new GameMap("map", "Map", 2, 1);
        var player = new com.dnd.model.world.map.PlayerToken();
        player.getInventory().add(new com.dnd.model.world.map.MapItemToken());
        initial.placeObject(player, 0, 0);
        repos.maps().add(initial);
        var draft = LiveMapDrafts.acquire(repos, "map");
        var map = draft.map();
        var viewer = (com.dnd.model.world.map.PlayerToken) map.getCell(0, 0).getOccupants().getFirst();
        var item = viewer.getInventory().getFirst();
        onFx(() -> {
            assertThrows(IllegalStateException.class, () -> viewer.drop(map, item));
            assertEquals(1, viewer.getInventory().size());
            assertFalse(map.getCell(0, 0).getOccupants().contains(item));
            draft.mutateVisibility(() -> map.moveObject(viewer, 1, 0));
        });
        draft.release();
        assertTrue(LiveMapDrafts.hasDirty(root));
        assertThrows(IllegalStateException.class, () -> map.moveObject(viewer, 0, 0));
        assertEquals(1, viewer.getPosition().getX());
        var reopened = LiveMapDrafts.acquire(repos, "map");
        assertSame(map, reopened.map());
        onFx(() -> reopened.mutateVisibility(() -> viewer.drop(map, item)));
        assertTrue(map.getCell(1, 0).getOccupants().contains(item));
        reopened.save();
        reopened.release();
        assertFalse(LiveMapDrafts.hasOpen(root));
        map.moveObject(viewer, 0, 0);
        assertEquals(0, viewer.getPosition().getX());
    }

    @Test public void mapApiRejectsWrongThreadAndConflictingBoundaryMutation() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        var map = new GameMap("map", "Map", 2, 1);
        map.getCell(0, 0).setSightBlocking(false);
        var player = new com.dnd.model.world.map.PlayerToken();
        player.setSightSettings(new com.dnd.model.world.map.CharacterSightSettings(1, java.util.Set.of(), java.util.Set.of()));
        map.placeObject(player, 0, 0);
        repos.maps().add(map);
        var draft = LiveMapDrafts.acquire(repos, "map");
        var liveMap = draft.map();
        var viewer = (com.dnd.model.world.map.PlayerToken) liveMap.getCell(0, 0).getOccupants().getFirst();
        var invalidated = new java.util.concurrent.CountDownLatch(1);
        Path file = new CampaignPaths(root).mapsFile();
        byte[] original = Files.readAllBytes(file);
        try {
            onFx(() -> {
                draft.listenVisibilityInvalidation(this, invalidated::countDown);
                assertTrue(draft.previewVisibility("scene", viewer)
                    instanceof com.dnd.model.world.map.CharacterVisibilityLifecycle.Change);
            });
            assertThrows(IllegalStateException.class, () -> liveMap.moveObject(viewer, 1, 0));
            assertTrue(invalidated.await(20, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, viewer.getPosition().getX());

            var mapper = JsonMappers.create();
            var external = mapper.readTree(original);
            ((ObjectNode) external.path("maps").get(0)).put("external", true);
            Files.write(file, mapper.writeValueAsBytes(external));
            onFx(() -> assertThrows(IllegalStateException.class,
                () -> draft.mutateVisibility(() -> liveMap.moveObject(viewer, 1, 0))));
            assertEquals(0, viewer.getPosition().getX());
            assertTrue(liveMap.getCell(0, 0).getOccupants().contains(viewer));
        } finally {
            Files.write(file, original);
            draft.unlisten(this);
            draft.release();
        }
    }

    @Test public void gridCellOwnershipTracksReplacementRepairAndRelease() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        repos.maps().add(new GameMap("first", "First", 2, 1));
        repos.maps().add(new GameMap("second", "Second", 2, 1));
        var first = LiveMapDrafts.acquire(repos, "first");
        var second = LiveMapDrafts.acquire(repos, "second");
        var map = first.map();
        var removed = map.getCell(0, 0);
        var kept = map.getCell(1, 0);
        var added = new com.dnd.model.world.map.GridCell();
        var foreign = second.map().getCell(0, 0);
        var unused = new com.dnd.model.world.map.GridCell();
        try {
            onFx(() -> {
                assertThrows(IllegalStateException.class, () -> first.mutateVisibility(
                    () -> map.setGrid(java.util.List.of(java.util.List.of(unused, foreign)))));
                assertSame(removed, map.getCell(0, 0));
                unused.setSightBlocking(false);
                first.mutateVisibility(() -> map.setGrid(java.util.List.of(java.util.List.of(added, kept))));
                removed.setSightBlocking(true);
                assertThrows(IllegalStateException.class, () -> added.setSightBlocking(true));
                assertThrows(IllegalStateException.class, () -> kept.setSightBlocking(true));
                first.mutateVisibility(() -> {
                    map.setWidth(3);
                    map.ensureGridSize();
                    added.setSightBlocking(false);
                    map.getCell(2, 0).setSightBlocking(true);
                });
                assertThrows(IllegalStateException.class, () -> map.getCell(2, 0).setSightBlocking(false));
            });
            first.save();
            assertEquals(Boolean.FALSE, repos.maps().getById("first").getCell(0, 0).getSightBlocking());
            assertEquals(Boolean.TRUE, repos.maps().getById("first").getCell(2, 0).getSightBlocking());
            first.release();
            added.setSightBlocking(true);
        } finally {
            if (LiveMapDrafts.hasOpen(temp.getRoot().toPath())) second.release();
        }
    }

    @Test public void playerAndCollectionOwnershipFollowsLiveMembership() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var initial = new GameMap("first", "First", 2, 1);
        initial.placeObject(new com.dnd.model.world.map.PlayerToken(), 0, 0);
        var other = new GameMap("second", "Second", 1, 1);
        other.placeObject(new com.dnd.model.world.map.PlayerToken(), 0, 0);
        repos.maps().add(initial);
        repos.maps().add(other);
        var draft = LiveMapDrafts.acquire(repos, "first");
        var foreignDraft = LiveMapDrafts.acquire(repos, "second");
        var map = draft.map();
        var player = (com.dnd.model.world.map.PlayerToken) map.getCell(0, 0).getOccupants().getFirst();
        var foreign = (com.dnd.model.world.map.PlayerToken) foreignDraft.map().getCell(0, 0).getOccupants().getFirst();
        try {
            onFx(() -> {
                var cell = map.getCell(0, 0);
                assertThrows(IllegalStateException.class, () -> player.setInstanceId("different"));
                assertThrows(IllegalStateException.class, () -> player.setPosition(new com.dnd.model.world.map.Position(1, 0)));
                assertThrows(IllegalStateException.class, () -> player.getPosition().setX(1));
                assertThrows(IllegalStateException.class, () -> map.getGrid().clear());
                assertThrows(IllegalStateException.class, () -> map.getGrid().get(0).set(0, new com.dnd.model.world.map.GridCell()));
                assertThrows(IllegalStateException.class, () -> cell.getOccupants().clear());
                assertThrows(UnsupportedOperationException.class, () -> draft.mutateVisibility(
                    () -> cell.getOccupants().add(new com.dnd.model.world.map.PlayerToken())));
                assertThrows(IllegalStateException.class, () -> draft.mutateVisibility(() -> cell.addOccupant(foreign)));
                assertThrows(IllegalStateException.class, () -> draft.mutateVisibility(
                    () -> player.setPosition(foreign.getPosition())));
                assertEquals(1, cell.getOccupants().size());

                draft.mutateVisibility(() -> cell.setOccupants(java.util.List.of(player, player)));
                draft.mutateVisibility(() -> cell.removeOccupant(player));
                assertThrows(IllegalStateException.class, () -> player.setSightSettings(null));
                draft.mutateVisibility(() -> cell.removeOccupant(player));
                player.setSightSettings(null);
                draft.mutateVisibility(() -> cell.addOccupant(player));
                assertThrows(IllegalStateException.class, () -> player.getPosition().setY(0));
                var alias = new com.dnd.model.world.map.PlayerToken();
                var sharedPosition = player.getPosition();
                draft.mutateVisibility(() -> {
                    alias.setPosition(sharedPosition);
                    cell.addOccupant(alias);
                });
                draft.mutateVisibility(() -> cell.removeOccupant(player));
                assertThrows(IllegalStateException.class, () -> sharedPosition.setX(1));
                draft.mutateVisibility(() -> cell.removeOccupant(alias));
                sharedPosition.setX(0);
                draft.mutateVisibility(() -> cell.addOccupant(player));
            });
        } finally {
            draft.release();
            foreignDraft.release();
        }
    }

    @Test public void attachedCollectionsDoNotRetainMutableInputAliases() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        repos.maps().add(new GameMap("map", "Map", 1, 1));
        var draft = LiveMapDrafts.acquire(repos, "map");
        var map = draft.map();
        var cell = new com.dnd.model.world.map.GridCell();
        var occupants = new java.util.ArrayList<com.dnd.model.world.map.MapObject>();
        cell.setOccupants(occupants);
        var row = new java.util.ArrayList<com.dnd.model.world.map.GridCell>();
        row.add(cell);
        var rows = new java.util.ArrayList<java.util.List<com.dnd.model.world.map.GridCell>>();
        rows.add(row);
        try {
            onFx(() -> draft.mutateVisibility(() -> map.setGrid(rows)));
            row.clear();
            rows.clear();
            occupants.add(new com.dnd.model.world.map.PlayerToken());
            assertSame(cell, map.getCell(0, 0));
            assertTrue(cell.getOccupants().isEmpty());
            onFx(() -> draft.mutateVisibility(() -> cell.setOccupants(occupants)));
            occupants.clear();
            assertEquals(1, cell.getOccupants().size());
        } finally {
            draft.save();
            draft.release();
        }
    }

    @Test public void temporarilyRemovedPlayerStaysGuardedUntilMutationFinishes() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var initial = new GameMap("map", "Map", 2, 1);
        initial.placeObject(new com.dnd.model.world.map.PlayerToken(), 0, 0);
        repos.maps().add(initial);
        var draft = LiveMapDrafts.acquire(repos, "map");
        var map = draft.map();
        var player = (com.dnd.model.world.map.PlayerToken) map.getCell(0, 0).getOccupants().getFirst();
        var failure = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread worker = new Thread(() -> {
            try {
                player.setSightSettings(null);
                failure.set(new AssertionError("Off-thread mutation was not rejected"));
            } catch (IllegalStateException expected) {
                // The token is still owned while the move is in progress.
            } catch (Throwable error) {
                failure.set(error);
            }
        });
        try {
            onFx(() -> draft.mutateVisibility(() -> {
                map.removeObject(player);
                worker.start();
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                while (worker.isAlive() && worker.getState() != Thread.State.BLOCKED
                        && System.nanoTime() < deadline) Thread.yield();
                assertEquals(Thread.State.BLOCKED, worker.getState());
                map.getCell(1, 0).addOccupant(player);
                player.setPosition(new com.dnd.model.world.map.Position(1, 0));
            }));
            worker.join(5000);
            assertFalse(worker.isAlive());
            if (failure.get() != null) throw new AssertionError(failure.get());
            assertEquals(1, player.getPosition().getX());
        } finally {
            draft.save();
            draft.release();
        }
    }

    @Test public void allBuiltInMapObjectsGuardPositionAndIdentityAndRoundTrip() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var initial = new GameMap("map", "Map", 6, 1);
        var objects = java.util.List.of(
            new com.dnd.model.world.map.PlayerToken(), new com.dnd.model.world.map.NpcToken(),
            new com.dnd.model.world.map.MonsterToken(), new com.dnd.model.world.map.BeastToken(),
            new com.dnd.model.world.map.MapEntity("entity", "Entity", "npc", "npc", "N", null),
            new com.dnd.model.world.map.MapItemToken());
        for (int i = 0; i < objects.size(); i++) initial.placeObject(objects.get(i), i, 0);
        repos.maps().add(initial);
        var draft = LiveMapDrafts.acquire(repos, "map");
        var map = draft.map();
        try {
            onFx(() -> {
                for (int i = 0; i < objects.size(); i++) {
                    var token = map.getCell(i, 0).getOccupants().getFirst();
                    assertThrows(IllegalStateException.class,
                        () -> token.setPosition(new com.dnd.model.world.map.Position(0, 0)));
                    assertThrows(IllegalStateException.class, () -> token.getPosition().setX(0));
                    if (token instanceof com.dnd.model.world.map.MapActor actor)
                        assertThrows(IllegalStateException.class, () -> actor.setInstanceId("different"));
                    if (token instanceof com.dnd.model.world.map.MapEntity entity)
                        assertThrows(IllegalStateException.class, () -> entity.setId("different"));
                }
                var monster = map.getCell(2, 0).getOccupants().getFirst();
                draft.mutateVisibility(() -> map.moveObject(monster, 1, 0));
                assertEquals(1, monster.getPosition().getX());
            });
            draft.save();
            var reloaded = repos.maps().getById("map");
            assertEquals(2, reloaded.getCell(1, 0).getOccupants().size());
            assertTrue(reloaded.getCell(1, 0).getOccupants().get(1) instanceof com.dnd.model.world.map.MonsterToken);
            assertEquals(1, reloaded.getCell(1, 0).getOccupants().get(1).getPosition().getX());
        } finally {
            draft.release();
        }
    }

    @Test public void inventoryOwnershipSurvivesPickupDropAndActorRemoval() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var map = new GameMap("map", "Map", 2, 1);
        var actor = new com.dnd.model.world.map.PlayerToken();
        actor.getInventory().add(new com.dnd.model.world.map.MapItemToken());
        var book = new com.dnd.model.item.books.Book();
        book.setId("book");
        var ground = new com.dnd.model.world.map.MapItemToken(book);
        map.placeObject(actor, 0, 0);
        map.placeObject(ground, 0, 0);
        repos.maps().add(map);
        var draft = LiveMapDrafts.acquire(repos, "map");
        var shared = draft.map();
        var player = (com.dnd.model.world.map.PlayerToken) shared.getCell(0, 0).getOccupants().getFirst();
        var item = (com.dnd.model.world.map.MapItemToken) shared.getCell(0, 0).getOccupants().get(1);
        var carried = player.getInventory().getFirst();
        try {
            onFx(() -> {
                assertThrows(IllegalStateException.class, () -> player.getInventory().clear());
                assertThrows(IllegalStateException.class, () -> carried.setPosition(new com.dnd.model.world.map.Position(1, 0)));
                assertThrows(IllegalStateException.class, () -> player.pickUp(shared, item));
                assertTrue(shared.getCell(0, 0).getOccupants().contains(item));
                var previousInventory = player.getInventory();
                draft.mutateVisibility(() -> {
                    player.setInventory(java.util.List.of(carried));
                    assertThrows(IllegalStateException.class, previousInventory::clear);
                });
                draft.mutateVisibility(() -> player.pickUp(shared, item));
                assertTrue(player.getInventory().contains(item));
                assertNull(item.getPosition());
                assertThrows(IllegalStateException.class, () -> item.setPosition(new com.dnd.model.world.map.Position(1, 0)));
                draft.mutateVisibility(() -> player.drop(shared, item));
                assertTrue(shared.getCell(0, 0).getOccupants().contains(item));
                assertFalse(player.getInventory().contains(item));
                draft.mutateVisibility(() -> shared.removeObject(player));
                player.getInventory().clear();
                carried.setPosition(new com.dnd.model.world.map.Position(1, 0));
            });
            draft.save();
            var reloaded = repos.maps().getById("map");
            assertTrue(reloaded.getCell(0, 0).getOccupants().getFirst() instanceof com.dnd.model.world.map.MapItemToken);
        } finally {
            draft.release();
        }
    }

    @Test public void failedGridAttachmentRestoresIndependentInventoryAlias() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        repos.maps().add(new GameMap("first", "First", 2, 1));
        repos.maps().add(new GameMap("second", "Second", 1, 1));
        var first = LiveMapDrafts.acquire(repos, "first");
        var second = LiveMapDrafts.acquire(repos, "second");
        var independent = new com.dnd.model.world.map.PlayerToken();
        var inventory = independent.getInventory();
        var cell = new com.dnd.model.world.map.GridCell();
        cell.addOccupant(independent);
        try {
            onFx(() -> assertThrows(IllegalStateException.class, () -> first.mutateVisibility(
                () -> first.map().setGrid(java.util.List.of(java.util.List.of(cell, second.map().getCell(0, 0)))))));
            var item = new com.dnd.model.world.map.MapItemToken();
            inventory.add(item);
            assertTrue(independent.getInventory().contains(item));
        } finally {
            first.release();
            second.release();
        }
    }

    @Test public void layerOwnershipFollowsMembershipAndSurvivesSave() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var initial = new GameMap("first", "First", 1, 1);
        initial.getLayers().add(new com.dnd.model.world.map.MapLayer("layer", "Layer", null, 0, 0, 2, 2, 0));
        repos.maps().add(initial);
        repos.maps().add(new GameMap("second", "Second", 1, 1));
        var first = LiveMapDrafts.acquire(repos, "first");
        var second = LiveMapDrafts.acquire(repos, "second");
        var layer = first.map().getLayers().getFirst();
        var detached = new com.dnd.model.world.map.MapLayer();
        var attempted = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread worker = new Thread(() -> {
            try { layer.setX(9); } catch (Throwable failure) { attempted.set(failure); }
        });
        try {
            onFx(() -> {
                assertThrows(IllegalStateException.class, () -> layer.setOpacity(.4));
                assertThrows(IllegalStateException.class, () -> first.map().getLayers().clear());
                assertThrows(IllegalStateException.class, () -> second.mutateVisibility(
                    () -> second.map().setLayers(java.util.List.of(detached, layer))));
                detached.setX(4);
                assertTrue(second.map().getLayers().isEmpty());
                var input = new java.util.ArrayList<com.dnd.model.world.map.MapLayer>();
                input.add(layer);
                var previousLayers = first.map().getLayers();
                first.mutateVisibility(() -> {
                    first.map().setLayers(input);
                    assertThrows(IllegalStateException.class, previousLayers::clear);
                });
                input.clear();
                assertEquals(1, first.map().getLayers().size());
                first.mutateVisibility(() -> {
                    first.map().getLayers().add(layer);
                    first.map().getLayers().remove(layer);
                });
                assertThrows(IllegalStateException.class, () -> layer.setX(3));
                first.mutateVisibility(() -> {
                    first.map().getLayers().remove(layer);
                    worker.start();
                    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                    while (worker.isAlive() && worker.getState() != Thread.State.BLOCKED
                            && System.nanoTime() < deadline) Thread.yield();
                    assertEquals(Thread.State.BLOCKED, worker.getState());
                    first.map().getLayers().add(layer);
                    layer.setOpacity(.4);
                    layer.setX(3);
                });
            });
            worker.join(5000);
            assertFalse(worker.isAlive());
            assertTrue(attempted.get() instanceof IllegalStateException);
            first.save();
            var saved = repos.maps().getById("first").getLayers().getFirst();
            assertEquals(3, saved.getX(), 0);
            assertEquals(.4, saved.getOpacity(), 0);
        } finally {
            first.release();
            second.release();
        }
        layer.setX(5);
        assertEquals(5, layer.getX(), 0);
    }

    @Test public void drawingOwnershipProtectsPointsAndSurvivesFailedAttachment() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var initial = new GameMap("first", "First", 1, 1);
        initial.getCell(0, 0).setSightBlocking(false);
        var player = new com.dnd.model.world.map.PlayerToken();
        player.setSightSettings(new com.dnd.model.world.map.CharacterSightSettings(0, java.util.Set.of(), java.util.Set.of()));
        initial.placeObject(player, 0, 0);
        initial.getDrawings().add(new com.dnd.model.world.map.Drawing("shape",
            com.dnd.model.world.map.Drawing.Type.LINE, "#ffffff", 1, false,
            new java.util.ArrayList<>(java.util.List.of(0.0, 0.0, 1.0, 1.0))));
        repos.maps().add(initial);
        repos.maps().add(new GameMap("second", "Second", 1, 1));
        var first = LiveMapDrafts.acquire(repos, "first");
        var second = LiveMapDrafts.acquire(repos, "second");
        var shape = first.map().getDrawings().getFirst();
        var independent = new com.dnd.model.world.map.Drawing();
        var alias = independent.getPoints();
        try {
            onFx(() -> {
                assertThrows(IllegalStateException.class, () -> shape.setColor("#000000"));
                assertThrows(IllegalStateException.class, () -> shape.getPoints().set(0, 9.0));
                assertThrows(IllegalStateException.class, () -> first.map().getDrawings().clear());
                assertThrows(IllegalStateException.class, () -> second.mutateVisibility(
                    () -> second.map().setDrawings(java.util.List.of(independent, shape))));
                alias.add(7.0);
                assertEquals(java.util.List.of(7.0), independent.getPoints());
                var input = new java.util.ArrayList<>(java.util.List.of(2.0, 3.0));
                var invalidations = new AtomicInteger();
                first.listenVisibilityInvalidation(this, () -> {
                    assertEquals(java.util.List.of(0.0, 0.0, 1.0, 1.0), shape.getPoints());
                    invalidations.incrementAndGet();
                });
                var viewer = (com.dnd.model.world.map.PlayerToken) first.map().getCell(0, 0).getOccupants().getFirst();
                assertTrue(first.previewVisibility("scene", viewer)
                    instanceof com.dnd.model.world.map.CharacterVisibilityLifecycle.Change);
                var previousPoints = shape.getPoints();
                var previousDrawings = first.map().getDrawings();
                first.mutateVisibility(() -> {
                    shape.setPoints(input);
                    shape.setOpacity(.4);
                    first.map().setDrawings(java.util.List.of(shape, shape));
                    assertThrows(IllegalStateException.class, () -> previousPoints.set(0, 9.0));
                    assertThrows(IllegalStateException.class, () -> previousDrawings.clear());
                    first.map().getDrawings().remove(shape);
                });
                assertEquals(1, invalidations.get());
                first.unlisten(this);
                input.clear();
                assertEquals(java.util.List.of(2.0, 3.0), shape.getPoints());
                assertThrows(IllegalStateException.class, () -> shape.getPoints().clear());
            });
            first.save();
            var reloaded = repos.maps().getById("first").getDrawings().getFirst();
            assertEquals(java.util.List.of(2.0, 3.0), reloaded.getPoints());
            assertEquals(.4, reloaded.getOpacity(), 0);
        } finally {
            first.release();
            second.release();
        }
        shape.setColor("#000000");
        shape.getPoints().add(4.0);
    }

    @Test public void groupOwnershipProtectsMembershipAndRestoresAliasesOnFailure() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        var initial = new GameMap("first", "First", 1, 1);
        initial.getGroups().add(new com.dnd.model.world.map.MapObjectGroup("group", "Group",
            new java.util.ArrayList<>(java.util.List.of("drawing:a"))));
        repos.maps().add(initial);
        repos.maps().add(new GameMap("second", "Second", 1, 1));
        var first = LiveMapDrafts.acquire(repos, "first");
        var second = LiveMapDrafts.acquire(repos, "second");
        var group = first.map().getGroups().getFirst();
        var independent = new com.dnd.model.world.map.MapObjectGroup();
        var independentAlias = independent.getMemberKeys();
        try {
            onFx(() -> {
                assertThrows(IllegalStateException.class, () -> group.setLabel("Changed"));
                assertThrows(IllegalStateException.class, () -> group.getMemberKeys().clear());
                assertThrows(IllegalStateException.class, () -> first.map().getGroups().clear());
                assertThrows(IllegalStateException.class, () -> second.mutateVisibility(
                    () -> second.map().setGroups(java.util.List.of(independent, group))));
                independentAlias.add("layer:x");
                assertEquals(java.util.List.of("layer:x"), independent.getMemberKeys());
                var previousMembers = group.getMemberKeys();
                var previousGroups = first.map().getGroups();
                var members = new java.util.ArrayList<>(java.util.List.of("drawing:b"));
                first.mutateVisibility(() -> {
                    group.setMemberKeys(members);
                    first.map().setGroups(java.util.List.of(group, group));
                    assertThrows(IllegalStateException.class, previousMembers::clear);
                    assertThrows(IllegalStateException.class, previousGroups::clear);
                    first.map().getGroups().remove(group);
                });
                members.clear();
                assertEquals(java.util.List.of("drawing:b"), group.getMemberKeys());
                assertThrows(IllegalStateException.class, () -> group.setZOrder(1));
            });
            first.save();
            assertEquals(java.util.List.of("drawing:b"), repos.maps().getById("first")
                .getGroups().getFirst().getMemberKeys());
        } finally {
            first.release();
            second.release();
        }
        group.setLabel("Detached");
        group.getMemberKeys().clear();
    }

    @Test public void pinOwnershipAndSavePreparationAreFailClosed() throws Exception {
        var repos = new CampaignRepositories(temp.getRoot().toPath());
        repos.maps().add(new GameMap("target", "Target", 1, 1));
        var initial = new GameMap("world", "World", 2, 1);
        initial.setWorldMap(true);
        initial.linkMap("target", "Old", 0, 0);
        repos.maps().add(initial);
        repos.maps().add(new GameMap("other", "Other", 1, 1));
        var draft = LiveMapDrafts.acquire(repos, "world");
        var other = LiveMapDrafts.acquire(repos, "other");
        var map = draft.map();
        var pin = map.linkAt(0, 0);
        var owner = new Object();
        try {
            var revision = repos.maps().loadForEditing("world").revision();
            assertThrows(IllegalStateException.class, () -> repos.maps().saveDraft(map, revision));
            assertEquals("Old", repos.maps().getById("world").linkAt(0, 0).getName());
            assertThrows(IllegalStateException.class, draft::save);
            assertEquals("Old", pin.getName());
            onFx(() -> {
                assertThrows(IllegalStateException.class, () -> pin.setName("bypass"));
                assertThrows(IllegalStateException.class, () -> map.unlinkAt(0, 0));
                assertThrows(IllegalStateException.class, () -> map.setInitiativePosition(
                    new GameMap.InitiativePosition("hero", 2)));
                assertThrows(IllegalStateException.class, () -> draft.mutateDuringSave(() -> pin.setX(1)));
                assertThrows(IllegalStateException.class,
                    () -> other.mutateVisibility(() -> other.map().getMapLinks().add(pin)));
                var previous = map.getMapLinks();
                draft.mutateVisibility(() -> {
                    map.setMapLinks(java.util.List.of(pin, pin));
                    assertThrows(IllegalStateException.class, previous::clear);
                    map.getMapLinks().remove(pin);
                });
                draft.beforeSave(owner, () -> {
                    draft.mutateDuringSave(() -> map.setInitiativePosition(new GameMap.InitiativePosition("hero", 2)));
                    assertThrows(IllegalStateException.class, () -> draft.mutateVisibility(() -> pin.setX(1)));
                });
                draft.save();
                assertEquals("Target", pin.getName());
                assertEquals(2, map.getInitiativePosition().round());
            });
            var stored = repos.maps().getById("world");
            assertEquals("Target", stored.linkAt(0, 0).getName());
            assertEquals(2, stored.getInitiativePosition().round());
        } finally {
            draft.unlisten(owner);
            draft.release();
            other.release();
        }
        pin.setName("Detached");
    }

    @Test public void conflictingExternalWriteDoesNotReplaceDraftOrDisk() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        var initial = new GameMap("map", "Map", 2, 2);
        initial.getLayers().add(new com.dnd.model.world.map.MapLayer("layer", "Layer", null, 0, 0, 1, 1, 0));
        initial.getDrawings().add(new com.dnd.model.world.map.Drawing());
        initial.getGroups().add(new com.dnd.model.world.map.MapObjectGroup("group", "Group", new java.util.ArrayList<>()));
        repos.maps().add(initial);
        var draft = LiveMapDrafts.acquire(repos, "map");
        onFx(() -> draft.mutateVisibility(() -> draft.map().getCell(0, 0).setPassable(false)));
        Path file = new CampaignPaths(root).mapsFile();
        byte[] original = Files.readAllBytes(file);
        var mapper = JsonMappers.create();
        var json = mapper.readTree(original);
        ((ObjectNode) json.path("maps").get(0)).put("name", "External");
        Files.write(file, mapper.writeValueAsBytes(json));
        onFx(() -> assertThrows(IllegalStateException.class,
            () -> draft.mutateVisibility(() -> draft.map().getLayers().getFirst().setX(3))));
        onFx(() -> assertThrows(IllegalStateException.class,
            () -> draft.mutateVisibility(() -> draft.map().getDrawings().getFirst().setColor("#000000"))));
        onFx(() -> assertThrows(IllegalStateException.class,
            () -> draft.mutateVisibility(() -> draft.map().getGroups().getFirst().getMemberKeys().add("layer:layer"))));
        assertEquals(0, draft.map().getLayers().getFirst().getX(), 0);
        assertEquals("#c9a84c", draft.map().getDrawings().getFirst().getColor());
        assertTrue(draft.map().getGroups().getFirst().getMemberKeys().isEmpty());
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

    @Test public void rawRevisionAndRecoveryCopyPreserveUnknownExternalFields() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Map", 2, 2));
        var draft = LiveMapDrafts.acquire(repos, "map");
        onFx(() -> draft.mutateVisibility(() -> draft.map().getCell(0, 0).setSightBlocking(true)));
        Path file = new CampaignPaths(root).mapsFile();
        var mapper = JsonMappers.create();
        var external = mapper.readTree(Files.readAllBytes(file));
        ((ObjectNode) external.path("maps").get(0)).put("futureField", "external");
        Files.write(file, mapper.writeValueAsBytes(external));
        assertThrows(IllegalStateException.class, draft::save);
        GameMap copy = draft.saveCopy("Recovery");
        var after = mapper.readTree(Files.readAllBytes(file));
        assertEquals("external", after.path("maps").get(0).path("futureField").asText());
        assertEquals(Boolean.TRUE, repos.maps().getById(copy.getId()).getCell(0, 0).getSightBlocking());
        assertThrows(IllegalStateException.class, draft::save);
        ((ObjectNode) after.path("maps").get(0)).remove("futureField");
        Files.write(file, mapper.writeValueAsBytes(after));
        draft.save();
        draft.release();
    }

    @Test public void savingOneDraftPreservesOtherDraftsRawRevision() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("first", "First", 2, 2));
        repos.maps().add(new GameMap("second", "Second", 2, 2));
        Path file = new CampaignPaths(root).mapsFile();
        var mapper = JsonMappers.create();
        var catalogue = mapper.readTree(Files.readAllBytes(file));
        ((ObjectNode) catalogue.path("maps").get(1)).put("futureField", "preserved");
        Files.write(file, mapper.writeValueAsBytes(catalogue));
        var first = LiveMapDrafts.acquire(repos, "first");
        var second = LiveMapDrafts.acquire(repos, "second");
        try {
            onFx(() -> first.mutateVisibility(() -> first.map().getCell(0, 0).setSightBlocking(true)));
            first.save();
            assertEquals("preserved", mapper.readTree(Files.readAllBytes(file))
                .path("maps").get(1).path("futureField").asText());
            second.requireCurrent();
            onFx(() -> second.mutateVisibility(() -> second.map().getCell(1, 0).setSightBlocking(true)));
            second.save();
        } finally {
            first.release();
            second.release();
        }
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

    @Test public void openMapMessagesNameTheMapAndClosedChangesCanBeDiscarded() throws Exception {
        Path root = temp.getRoot().toPath();
        var repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Harbor", 2, 2));
        var draft = LiveMapDrafts.acquire(repos, "map", "the Map Editor");
        var open = assertThrows(LiveMapDrafts.MapsOpenException.class, () -> LiveMapDrafts.beginWrite(root));
        assertTrue(open.getMessage(), open.getMessage().contains("\"Harbor\" — open in the Map Editor"));
        onFx(() -> draft.mutateVisibility(() -> draft.map().getCell(0, 0).setPassable(false)));
        draft.release("the Map Editor");
        assertEquals(java.util.List.of("• \"Harbor\" — closed with unsaved changes"), LiveMapDrafts.describe(root));
        assertEquals(java.util.List.of("Harbor"), LiveMapDrafts.discardClosed(root));
        assertFalse(LiveMapDrafts.hasOpen(root));
        assertTrue(repos.maps().getById("map").getCell(0, 0).isPassable());
        try (var writer = LiveMapDrafts.beginWrite(root)) { assertNotNull(writer); }

        var leaving = LiveMapDrafts.acquire(repos, "map", "the Map Editor");
        onFx(() -> leaving.mutateVisibility(() -> leaving.map().getCell(0, 0).setPassable(false)));
        leaving.discardOnRelease();
        leaving.release("the Map Editor");
        assertFalse("a discarded draft is not kept after its window closes", LiveMapDrafts.hasOpen(root));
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
