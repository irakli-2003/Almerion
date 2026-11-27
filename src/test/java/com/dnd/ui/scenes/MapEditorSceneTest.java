package com.dnd.ui.scenes;

import com.dnd.data.CampaignRepositories;
import com.dnd.data.WorldMaps;
import com.dnd.model.world.map.GameMap;
import com.dnd.ui.UiSession;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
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

    @Test public void sightBrushIsGatedAndPersistsOnBattleAndWorldMaps() throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        for (String id : new String[] {"battle", "world"}) {
            GameMap map = new GameMap(id, id, 4, 2);
            map.setWorldMap(id.equals("world"));
            map.getCell(1, 0).setPassable(false);
            map.getCell(3, 0).setPassable(false);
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
                    ToggleButton sight = (ToggleButton) scene.lookup("#sight-classification-tool");
                    ChoiceBox<?> brush = (ChoiceBox<?>) scene.lookup("#sight-classification-brush");
                    assertTrue(brush.isDisabled());
                    int normal = canvas.snapshot(null, null).getPixelReader().getArgb(30, 30);
                    sight.fire();
                    assertFalse(brush.isDisabled());
                    int unknown = canvas.snapshot(null, null).getPixelReader().getArgb(30, 30);
                    int opaque = canvas.snapshot(null, null).getPixelReader().getArgb(126, 78);
                    assertNotEquals(normal, unknown);
                    assertNotEquals(unknown, opaque);
                    brush.getSelectionModel().select(1); // transparent
                    int unknownImpassable = canvas.snapshot(null, null).getPixelReader().getArgb(78, 30);
                    int unknownBelow = canvas.snapshot(null, null).getPixelReader().getArgb(30, 78);
                    canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 24, 24));
                    canvas.getOnMouseDragged().handle(drag(72, 72));
                    assertEquals(unknownImpassable, canvas.snapshot(null, null).getPixelReader().getArgb(78, 30));
                    assertEquals(unknownBelow, canvas.snapshot(null, null).getPixelReader().getArgb(30, 78));
                    canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 24, 24));
                    canvas.getOnMouseDragged().handle(drag(168, 24));
                    assertNotEquals(unknownImpassable, canvas.snapshot(null, null).getPixelReader().getArgb(78, 30));
                    brush.getSelectionModel().select(2); // opaque
                    canvas.getOnMouseDragged().handle(drag(-1, 24));
                    canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 24, 72));
                    int transparent = canvas.snapshot(null, null).getPixelReader().getArgb(30, 30);
                    assertNotEquals(unknown, transparent);
                    brush.getSelectionModel().select(0); // unclassified
                    canvas.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 72, 24));
                    int savedTransparent = canvas.snapshot(null, null).getPixelReader().getArgb(30, 30);
                    int savedOpaque = canvas.snapshot(null, null).getPixelReader().getArgb(30, 78);
                    ToggleButton select = scene.getRoot().lookupAll(".toggle-button").stream()
                        .filter(n -> n instanceof ToggleButton b && b.getText().equals("Select/Move"))
                        .map(n -> (ToggleButton) n).findFirst().orElseThrow();
                    select.fire();
                    assertTrue(brush.isDisabled());
                    assertEquals(normal, canvas.snapshot(null, null).getPixelReader().getArgb(30, 30));
                    Button save = scene.getRoot().lookupAll(".button").stream()
                        .filter(n -> n instanceof Button b && b.getText().equals("Save Map"))
                        .map(n -> (Button) n).findFirst().orElseThrow();
                    Platform.runLater(() -> new java.util.ArrayList<>(javafx.stage.Window.getWindows())
                        .stream().filter(w -> w != stage).forEach(javafx.stage.Window::hide));
                    save.fire();
                    GameMap saved = repos.maps().getById(id);
                    assertEquals(Boolean.FALSE, saved.getCell(0, 0).getSightBlocking());
                    assertNull(saved.getCell(1, 0).getSightBlocking());
                    assertFalse(saved.getCell(1, 0).isPassable());
                    assertEquals(Boolean.TRUE, saved.getCell(0, 1).getSightBlocking());
                    assertEquals(Boolean.TRUE, saved.getCell(2, 1).getSightBlocking());
                    assertEquals(Boolean.FALSE, saved.getCell(2, 0).getSightBlocking());
                    assertEquals(Boolean.FALSE, saved.getCell(3, 0).getSightBlocking());
                    assertFalse(saved.getCell(3, 0).isPassable());
                    assertNull(saved.getCell(3, 1).getSightBlocking());
                    Scene reopened = new MapEditorScene(session).build();
                    stage.setScene(reopened);
                    assertTrue(((ChoiceBox<?>) reopened.lookup("#sight-classification-brush")).isDisabled());
                    ((ToggleButton) reopened.lookup("#sight-classification-tool")).fire();
                    Canvas reopenedCanvas = (Canvas) reopened.lookup("#map-editor-canvas");
                    assertEquals(savedTransparent, reopenedCanvas.snapshot(null, null).getPixelReader().getArgb(30, 30));
                    assertEquals(savedOpaque, reopenedCanvas.snapshot(null, null).getPixelReader().getArgb(30, 78));
                }
            } catch (Throwable t) { failure.set(t); }
            finally { stage.close(); done.countDown(); }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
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
