package com.dnd.ui.scenes;

import com.dnd.data.CampaignRepositories;
import com.dnd.data.WorldMaps;
import com.dnd.model.world.map.GameMap;
import com.dnd.model.world.map.PlayerToken;
import com.dnd.model.world.map.CharacterVisibility;
import com.dnd.ui.UiSession;
import com.dnd.ui.EntityCategory;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Spinner;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class MapEditorSceneTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @BeforeClass public static void toolkit() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        try { Platform.startup(ready::countDown); }
        catch (IllegalStateException running) { ready.countDown(); }
        assertTrue(ready.await(20, TimeUnit.SECONDS));
    }

    @Test public void worldEditorOnlyPlacesLocationPinsAndBothEditorsZoom() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("castle", "Castle", 5, 5));
        WorldMaps worlds = new WorldMaps(repos);
        String worldId = worlds.ensure().getFirst().getId();
        worlds.unlink(worldId, 0, 0);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                for (String id : new String[] {worldId, "castle"}) {
                    session.setActiveMapId(id);
                    Scene scene = new MapEditorScene(session).build();
                    stage.setScene(scene);
                    stage.show();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    Canvas canvas = (Canvas) scene.lookup("#map-editor-canvas");
                    ScrollPane scroll = (ScrollPane) scene.lookup("#map-editor-scroll");
                    double initialWidth = scroll.getContent().getBoundsInLocal().getWidth();
                    ((Button) scene.lookup("#map-zoom-in")).fire();
                    assertEquals(1.25, canvas.getLocalToParentTransform().getMxx(), .001);
                    assertTrue(scroll.getContent().getBoundsInLocal().getWidth() > initialWidth);
                    for (int i = 0; i < 20; i++) ((Button) scene.lookup("#map-zoom-out")).fire();
                    assertEquals(.25, canvas.getLocalToParentTransform().getMxx(), .001);
                    for (int i = 0; i < 30; i++) ((Button) scene.lookup("#map-zoom-in")).fire();
                    assertEquals(3, canvas.getLocalToParentTransform().getMxx(), .001);
                    ((Button) scene.lookup("#map-zoom-reset")).fire();
                    assertEquals(1, canvas.getLocalToParentTransform().getMxx(), .001);
                    if (id.equals(worldId)) {
                        assertNotNull(scene.lookup("#world-map-tokens"));
                        assertFalse(scene.getRoot().lookupAll(".combo-box").stream()
                            .filter(n -> n instanceof ComboBox<?>)
                            .map(n -> (ComboBox<?>) n).anyMatch(c -> c.getItems().contains("NPC")));
                        ListView<?> locations = (ListView<?>) scene.lookup("#world-map-tokens .list-view");
                        assertEquals(1, locations.getItems().size());
                        locations.getSelectionModel().select(0);
                        canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, 72, 72));
                        canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 72, 72));
                        canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, 120, 120));
                        Button save = scene.getRoot().lookupAll(".button").stream()
                            .filter(n -> n instanceof Button b && b.getText().equals("Save Map"))
                            .map(n -> (Button) n).findFirst().orElseThrow();
                        // Dismiss the saved notification after the editor writes the map.
                        Platform.runLater(() -> new java.util.ArrayList<>(javafx.stage.Window.getWindows())
                            .stream().filter(w -> w != stage).forEach(javafx.stage.Window::hide));
                        save.fire();
                        GameMap saved = repos.maps().getById(worldId);
                        assertNull(saved.linkAt(1, 1));
                        assertEquals("castle", saved.linkAt(2, 2).getMapId());
                    } else {
                        assertNull(scene.lookup("#world-map-tokens"));
                        assertTrue(scene.getRoot().lookupAll(".combo-box").stream()
                            .filter(n -> n instanceof ComboBox<?>)
                            .map(n -> (ComboBox<?>) n).anyMatch(c -> c.getItems().contains("NPC")));
                    }

                }
            } catch (Throwable t) { failure.set(t); }
            finally { stage.close(); done.countDown(); }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void worldPinMoveAndSaveRefreshNamesThroughDraft() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("castle", "Castle", 2, 2));
        GameMap world = new GameMap("world", "World", 5, 5);
        world.setWorldMap(true);
        world.linkMap("castle", "Old name", 1, 1);
        repos.maps().add(world);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            com.dnd.data.LiveMapDrafts.Draft draft = null;
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setActiveMapId("world");
                Scene scene = new MapEditorScene(session).build();
                stage.setScene(scene);
                stage.show();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                draft = com.dnd.data.LiveMapDrafts.acquire(repos, "world");
                var shared = draft.map();
                var pin = shared.linkAt(1, 1);
                assertThrows(IllegalStateException.class, () -> pin.setX(4));
                assertThrows(IllegalStateException.class, () -> shared.getMapLinks().clear());
                Canvas canvas = (Canvas) scene.lookup("#map-editor-canvas");
                canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 72, 72));
                canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, 120, 120));
                assertSame(pin, shared.linkAt(2, 2));
                draft.save();
                var saved = repos.maps().getById("world").linkAt(2, 2);
                assertEquals("Castle", saved.getName());
                assertEquals("Castle", pin.getName());
                var activeDraft = draft;
                Platform.runLater(() -> {
                    activeDraft.mutateVisibility(() -> shared.linkMap("castle", "Replacement", 2, 2));
                    activeDraft.changed(new Object());
                    new java.util.ArrayList<>(javafx.stage.Window.getWindows()).stream()
                        .filter(w -> w != stage && w.isShowing())
                        .map(w -> w.getScene().getRoot()).filter(n -> n instanceof DialogPane)
                        .map(n -> (DialogPane) n).forEach(p -> ((Button) p.lookupButton(ButtonType.OK)).fire());
                });
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Remove Selected Token"))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                assertNotSame(pin, shared.linkAt(2, 2));
                assertEquals("Replacement", shared.linkAt(2, 2).getName());
                draft.save();
            } catch (Throwable error) { failure.set(error); }
            finally {
                if (draft != null) draft.release();
                stage.setScene(new Scene(new VBox()));
                stage.close();
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void battleOpenedAfterEditorSavesTheWholeSharedDraftOnClose() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("arena", "Arena", 5, 5));
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage primary = new Stage();
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, primary) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setDm(true);
                session.setActiveMapId("arena");
                MapEditorScene editor = new MapEditorScene(session);
                Scene scene = editor.build();
                primary.setScene(scene);
                primary.show();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                ToggleButton rect = scene.getRoot().lookupAll(".toggle-button").stream()
                    .filter(n -> n instanceof ToggleButton b && b.getText().equals("Rect"))
                    .map(n -> (ToggleButton) n).findFirst().orElseThrow();
                rect.fire();
                CheckBox filled = scene.getRoot().lookupAll(".check-box").stream()
                    .filter(n -> n instanceof CheckBox c && c.getText().equals("Filled shape (Rect/Oval)"))
                    .map(n -> (CheckBox) n).findFirst().orElseThrow();
                filled.setSelected(true);
                Canvas editorCanvas = (Canvas) scene.lookup("#map-editor-canvas");
                editorCanvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 48, 48));
                editorCanvas.getOnMouseDragged().handle(new MouseEvent(MouseEvent.MOUSE_DRAGGED,
                    144, 144, 144, 144, MouseButton.PRIMARY, 1, false, false, false, false,
                    true, false, false, false, false, true, null));
                editorCanvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, 144, 144));
                ((javafx.scene.control.TreeView<?>) scene.lookup(".tree-view")).getSelectionModel().select(0);
                scene.getRoot().lookupAll(".toggle-button").stream()
                    .filter(n -> n instanceof ToggleButton b && b.getText().equals("Select/Move"))
                    .map(n -> (ToggleButton) n).findFirst().orElseThrow().fire();
                editorCanvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 96, 96));
                editorCanvas.getOnMouseDragged().handle(new MouseEvent(MouseEvent.MOUSE_DRAGGED,
                    144, 96, 144, 96, MouseButton.PRIMARY, 1, false, false, false, false,
                    true, false, false, false, false, true, null));
                editorCanvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, 144, 96));
                assertTrue(repos.maps().getById("arena").getDrawings().isEmpty());
                BaseScene owner = new BaseScene(session) {
                    @Override public Scene build() { throw new UnsupportedOperationException(); }
                };
                BattleMapWindow battle = new BattleMapWindow(owner, session, "arena");
                battle.show();
                Stage battleStage = javafx.stage.Window.getWindows().stream()
                    .filter(w -> w instanceof Stage s && "Battle: Arena".equals(s.getTitle()))
                    .map(w -> (Stage) w).findFirst().orElseThrow();
                var mapField = BattleMapWindow.class.getDeclaredField("map");
                mapField.setAccessible(true);
                GameMap shared = (GameMap) mapField.get(battle);
                assertEquals(1, shared.getDrawings().size());
                assertTrue(shared.getDrawings().getFirst().isFilled());
                assertEquals(2.0, shared.getDrawings().getFirst().getPoints().getFirst(), .001);
                battleStage.close();
                assertEquals(1, repos.maps().getById("arena").getDrawings().size());
                primary.setScene(new Scene(new VBox()));
            } catch (Throwable t) { failure.set(t); }
            finally {
                new java.util.ArrayList<>(javafx.stage.Window.getWindows()).forEach(javafx.stage.Window::hide);
                primary.close();
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void editorLayerControlsMutateTheSharedDraft() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        GameMap initial = new GameMap("arena", "Arena", 8, 8);
        var layer = new com.dnd.model.world.map.MapLayer("layer", "Layer", null, 0, 0, 4, 4, 0);
        layer.setOpacity(.6);
        initial.getLayers().add(layer);
        repos.maps().add(initial);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            com.dnd.data.LiveMapDrafts.Draft draft = null;
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setActiveMapId("arena");
                Scene scene = new MapEditorScene(session).build();
                stage.setScene(scene);
                stage.show();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                draft = com.dnd.data.LiveMapDrafts.acquire(repos, "arena");
                var sharedLayer = draft.map().getLayers().getFirst();
                var tree = (javafx.scene.control.TreeView<?>) scene.lookup(".tree-view");
                tree.getSelectionModel().select(0);
                var slider = (javafx.scene.control.Slider) scene.lookup(".slider");
                assertEquals(.6, slider.getValue(), .001);
                slider.setValue(.3);
                assertEquals(.3, sharedLayer.getOpacity(), .001);
                Canvas canvas = (Canvas) scene.lookup("#map-editor-canvas");
                canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 96, 96));
                canvas.getOnMouseDragged().handle(new MouseEvent(MouseEvent.MOUSE_DRAGGED,
                    144, 96, 144, 96, MouseButton.PRIMARY, 1, false, false, false, false,
                    true, false, false, false, false, true, null));
                canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, 144, 96));
                assertEquals(1, sharedLayer.getX(), .001);
                draft.save();
                assertEquals(1, repos.maps().getById("arena").getLayers().getFirst().getX(), .001);
            } catch (Throwable error) { failure.set(error); }
            finally {
                if (draft != null) draft.release();
                stage.setScene(new Scene(new VBox()));
                stage.close();
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void editorGroupsAndUngroupsSharedLayers() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        GameMap initial = new GameMap("arena", "Arena", 5, 5);
        initial.getLayers().add(new com.dnd.model.world.map.MapLayer("a", "A", null, 0, 0, 1, 1, 0));
        initial.getLayers().add(new com.dnd.model.world.map.MapLayer("b", "B", null, 2, 0, 1, 1, 1));
        repos.maps().add(initial);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            com.dnd.data.LiveMapDrafts.Draft draft = null;
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setDm(true);
                session.setActiveMapId("arena");
                Scene scene = new MapEditorScene(session).build();
                stage.setScene(scene);
                stage.show();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                draft = com.dnd.data.LiveMapDrafts.acquire(repos, "arena");
                var tree = (javafx.scene.control.TreeView<?>) scene.lookup(".tree-view");
                tree.getSelectionModel().selectIndices(0, 1);
                confirmNext(stage);
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Group Selected"))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                assertEquals(1, draft.map().getGroups().size());
                assertEquals(java.util.Set.of("layer:a", "layer:b"),
                    new java.util.HashSet<>(draft.map().getGroups().getFirst().getMemberKeys()));
                BaseScene owner = new BaseScene(session) {
                    @Override public Scene build() { throw new UnsupportedOperationException(); }
                };
                new BattleMapWindow(owner, session, "arena").show();
                Stage battle = javafx.stage.Window.getWindows().stream()
                    .filter(w -> w instanceof Stage s && "Battle: Arena".equals(s.getTitle()))
                    .map(w -> (Stage) w).findFirst().orElseThrow();
                battle.close();
                assertEquals(1, repos.maps().getById("arena").getGroups().size());
                tree.getSelectionModel().select(0);
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Ungroup"))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                assertTrue(draft.map().getGroups().isEmpty());
                draft.save();
                assertTrue(repos.maps().getById("arena").getGroups().isEmpty());
            } catch (Throwable error) { failure.set(error); }
            finally {
                if (draft != null) draft.release();
                new java.util.ArrayList<>(javafx.stage.Window.getWindows()).forEach(javafx.stage.Window::hide);
                stage.setScene(new Scene(new VBox()));
                stage.close();
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void openingBattleInvalidatesBeforeReplacingTheSharedGrid() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        GameMap map = new GameMap("arena", "Arena", 3, 1);
        for (var cell : map.getGrid().get(0)) cell.setSightBlocking(false);
        PlayerToken player = new PlayerToken();
        player.setInstanceId("hero");
        map.placeObject(player, 0, 0);
        repos.maps().add(map);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            com.dnd.data.LiveMapDrafts.Draft draft = null;
            Object owner = new Object();
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setDm(true);
                session.setActiveMapId("arena");
                Scene scene = new MapEditorScene(session).build();
                stage.setScene(scene);
                stage.show();
                draft = com.dnd.data.LiveMapDrafts.acquire(repos, "arena");
                GameMap shared = draft.map();
                PlayerToken viewer = (PlayerToken) shared.getCell(0, 0).getOccupants().getFirst();
                var previous = shared.getGrid();
                var invalidated = new java.util.concurrent.atomic.AtomicInteger();
                draft.listenVisibilityInvalidation(owner, () -> {
                    assertSame(previous, shared.getGrid());
                    invalidated.incrementAndGet();
                });
                assertTrue(draft.previewVisibility("scene", viewer)
                    instanceof com.dnd.model.world.map.CharacterVisibilityLifecycle.Change);
                BaseScene base = new BaseScene(session) {
                    @Override public Scene build() { throw new UnsupportedOperationException(); }
                };
                new BattleMapWindow(base, session, "arena").show();
                assertEquals(1, invalidated.get());
                assertNotSame(previous, shared.getGrid());
            } catch (Throwable error) { failure.set(error); }
            finally {
                if (draft != null) { draft.unlisten(owner); draft.release(); }
                new java.util.ArrayList<>(javafx.stage.Window.getWindows()).forEach(javafx.stage.Window::hide);
                stage.close();
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void transparencyToolTogglesOpacityAndPersistsOnBattleAndWorldMaps() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        for (String id : new String[] {"battle", "world"}) {
            GameMap map = new GameMap(id, id, 4, 2);
            map.setWorldMap(id.equals("world"));
            map.getCell(1, 0).setPassable(false);
            map.getCell(2, 1).setSightBlocking(true);
            repos.maps().add(map);
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                for (String id : new String[] {"battle", "world"}) {
                    session.setActiveMapId(id);
                    Scene scene = new MapEditorScene(session).build();
                    stage.setScene(scene);
                    stage.show();
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    Canvas canvas = (Canvas) scene.lookup("#map-editor-canvas");
                    ((ToggleButton) scene.lookup("#transparency-tool")).fire();
                    canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 24, 24));
                    canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 72, 24));
                    canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 120, 72));
                    Button save = scene.getRoot().lookupAll(".button").stream()
                        .filter(n -> n instanceof Button b && b.getText().equals("Save Map"))
                        .map(n -> (Button) n).findFirst().orElseThrow();
                    Platform.runLater(() -> new java.util.ArrayList<>(javafx.stage.Window.getWindows())
                        .stream().filter(w -> w != stage).forEach(javafx.stage.Window::hide));
                    save.fire();
                    GameMap saved = repos.maps().getById(id);
                    assertEquals(Boolean.TRUE, saved.getCell(0, 0).getSightBlocking());
                    assertTrue(saved.getCell(0, 0).isOpaque());
                    assertEquals(Boolean.FALSE, saved.getCell(1, 0).getSightBlocking());
                    assertFalse(saved.getCell(1, 0).isPassable());
                    assertFalse(saved.getCell(1, 0).isOpaque());
                    assertNull(saved.getCell(2, 1).getSightBlocking());
                    assertFalse(saved.getCell(2, 1).isOpaque());
                    assertNull(saved.getCell(3, 1).getSightBlocking());
                }
            } catch (Throwable t) { failure.set(t); }
            finally { stage.close(); done.countDown(); }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void editorConflictKeepsDraftAndDoesNotOverwriteNewerMap() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Dungeon", 3, 1));
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setActiveMapId("map");
                Scene scene = new MapEditorScene(session).build();
                stage.setScene(scene);
                stage.show();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                ((ToggleButton) scene.lookup("#transparency-tool")).fire();
                Canvas canvas = (Canvas) scene.lookup("#map-editor-canvas");
                canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 24, 24));
                var file = new com.dnd.data.CampaignPaths(root).mapsFile();
                byte[] original = java.nio.file.Files.readAllBytes(file);
                var mapper = com.dnd.data.JsonMappers.create();
                var external = mapper.readTree(original);
                ((com.fasterxml.jackson.databind.node.ObjectNode) external.path("maps").get(0)
                    .path("grid").get(0).get(1)).put("sightBlocking", false);
                java.nio.file.Files.write(file, mapper.writeValueAsBytes(external));
                dismissNext(stage);
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Save Map"))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                assertNull(repos.maps().getById("map").getCell(0, 0).getSightBlocking());
                assertEquals(Boolean.FALSE, repos.maps().getById("map").getCell(1, 0).getSightBlocking());
                assertTrue(stage.isShowing());
                Platform.runLater(() -> {
                    DialogPane pane = new java.util.ArrayList<>(javafx.stage.Window.getWindows()).stream()
                        .filter(w -> w != stage && w.isShowing())
                        .map(w -> w.getScene().getRoot()).filter(n -> n instanceof DialogPane)
                        .map(n -> (DialogPane) n).findFirst().orElseThrow();
                    ((javafx.scene.control.TextField) pane.lookup(".text-field")).setText("Draft copy");
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                    dismissNext(stage);
                });
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Save Copy..."))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                GameMap copy = repos.maps().list().stream().filter(m -> "Draft copy".equals(m.getName())).findFirst().orElseThrow();
                assertEquals(Boolean.TRUE, copy.getCell(0, 0).getSightBlocking());
                assertEquals(Boolean.FALSE, repos.maps().getById("map").getCell(1, 0).getSightBlocking());
                java.nio.file.Files.write(file, original);
                dismissNext(stage);
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Save Map"))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
            } catch (Throwable t) { failure.set(t); }
            finally { stage.close(); done.countDown(); }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    @Test public void genericMapFormKeepsDraftWhenSightChangesElsewhere() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        repos.maps().add(new GameMap("map", "Dungeon", 3, 1));
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage stage = new Stage();
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, stage) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setDm(true);
                session.setActiveEntityCategory(EntityCategory.MAP);
                session.setActiveEntityId("map");
                Scene scene = new EntityDetailScene(session).build();
                stage.setScene(scene);
                stage.show();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                var name = scene.getRoot().lookupAll(".text-field").stream()
                    .filter(n -> n instanceof javafx.scene.control.TextField t && "Dungeon".equals(t.getText()))
                    .map(n -> (javafx.scene.control.TextField) n).findFirst().orElseThrow();
                name.setText("Draft name");
                GameMap newer = repos.maps().getById("map");
                newer.getCell(1, 0).setSightBlocking(true);
                repos.maps().save(newer);
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Save"))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                assertEquals("Draft name", name.getText());
                assertEquals("Dungeon", repos.maps().getById("map").getName());
                assertEquals(Boolean.TRUE, repos.maps().getById("map").getCell(1, 0).getSightBlocking());
                assertTrue(scene.getRoot().lookupAll(".label").stream()
                    .anyMatch(n -> n instanceof javafx.scene.control.Label l && l.getText().contains("Save failed")));
                respondNext(stage, ButtonType.CANCEL);
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().contains("Back"))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                assertSame(scene, stage.getScene());
                Platform.runLater(() -> {
                    DialogPane pane = new java.util.ArrayList<>(javafx.stage.Window.getWindows()).stream()
                        .filter(w -> w != stage && w.isShowing())
                        .map(w -> w.getScene().getRoot()).filter(n -> n instanceof DialogPane)
                        .map(n -> (DialogPane) n).findFirst().orElseThrow();
                    ((javafx.scene.control.TextField) pane.lookup(".text-field")).setText("Form recovery");
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                    dismissNext(stage);
                });
                scene.getRoot().lookupAll(".button").stream()
                    .filter(n -> n instanceof Button b && b.getText().equals("Save Copy..."))
                    .map(n -> (Button) n).findFirst().orElseThrow().fire();
                assertTrue(repos.maps().list().stream().anyMatch(m -> "Form recovery".equals(m.getName())));
                assertEquals(Boolean.TRUE, repos.maps().getById("map").getCell(1, 0).getSightBlocking());
            } catch (Throwable t) { failure.set(t); }
            finally { stage.close(); done.countDown(); }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    private static ToggleButton selectTool(Scene scene) {
        return scene.getRoot().lookupAll(".toggle-button").stream()
            .filter(n -> n instanceof ToggleButton b && b.getText().equals("Select/Move"))
            .map(n -> (ToggleButton) n).findFirst().orElseThrow();
    }

    private static void selectAt(Canvas canvas, double x, double y) {
        canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, x, y));
        canvas.getOnMouseReleased().handle(mouse(MouseEvent.MOUSE_RELEASED, x, y));
    }

    private static void dismissNext(Stage stage) {
        Platform.runLater(() -> new java.util.ArrayList<>(javafx.stage.Window.getWindows())
            .stream().filter(w -> w != stage).forEach(javafx.stage.Window::hide));
    }

    private static void confirmNext(Stage stage) {
        respondNext(stage, ButtonType.OK);
    }

    private static void respondNext(Stage stage, ButtonType buttonType) {
        Platform.runLater(() -> new java.util.ArrayList<>(javafx.stage.Window.getWindows()).stream()
            .filter(w -> w != stage && w.isShowing())
            .map(w -> w.getScene().getRoot()).filter(n -> n instanceof DialogPane)
            .map(n -> (DialogPane) n).forEach(p -> ((Button) p.lookupButton(buttonType)).fire()));
    }

    private static MouseEvent drag(double x, double y) {
        return new MouseEvent(MouseEvent.MOUSE_DRAGGED, x, y, x, y, MouseButton.PRIMARY, 1,
            false, false, false, false, true, false, false, false, false, true, null);
    }

    private static MouseEvent mouse(javafx.event.EventType<MouseEvent> type, double x, double y) {
        return new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, 1,
            false, false, false, false, false, false, false, false, false, true, null);
    }
}
