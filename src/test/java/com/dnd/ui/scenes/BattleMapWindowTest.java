package com.dnd.ui.scenes;

import com.dnd.data.CampaignRepositories;
import com.dnd.model.combat.Ability;
import com.dnd.model.combat.Effect;
import com.dnd.model.combat.TurnHistory;
import com.dnd.model.character.PlayerCharacter;
import com.dnd.model.creature.Monster;
import com.dnd.model.world.map.*;
import com.dnd.ui.UiSession;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class BattleMapWindowTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void battleMovementImmediatelyClearsEditorSightPreview() throws Exception {
        runBattle((battle, map, battleStage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            Stage primary = session.primaryStage();
            classifyGrid(battle, map);
            PlayerToken player = (PlayerToken) map.getCell(2, 2).getOccupants().getFirst();
            configureSight(battle, player, 4);
            session.setActiveMapId(map.getId());
            Scene scene = new MapEditorScene(session).build();
            primary.setScene(scene);
            primary.show();
            Canvas editor = (Canvas) scene.lookup("#map-editor-canvas");
            editor.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 120, 120));
            editor.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 120, 120));
            Button preview = (Button) scene.lookup("#character-sight-preview");
            Label status = (Label) scene.lookup("#character-sight-preview-status");
            preview.fire();
            assertTrue(status.getText().contains("Dark cells"));
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 120, 120));
            canvas.getOnMouseDragged().handle(mouse(MouseButton.PRIMARY, 72, 120));
            assertEquals(1, player.getPosition().getX());
            assertFalse("The preview must clear before the next queued battle render",
                status.getText().contains("Dark cells"));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 72, 120));
            primary.setScene(new Scene(new VBox()));
        });
    }

    @Test public void battleWallPaintingUsesTheGuardedSharedCell() throws Exception {
        runBattle((battle, map, stage) -> {
            button(stage, "Walls: off").fire();
            Canvas canvas = (Canvas) field(battle, "canvas");
            GridCell cell = map.getCell(4, 0);
            assertThrows(IllegalStateException.class, () -> cell.setPassable(false));
            assertThrows(IllegalStateException.class, () -> cell.setTerrain(TerrainType.WATER));
            assertThrows(IllegalStateException.class, () -> cell.setEffect(null));
            javafx.event.Event.fireEvent(canvas, canvasPress(canvas, 4 * 48 + 12, 12));
            assertFalse(cell.isPassable());
        });
    }

    @Test public void openingEditorInvalidatesBeforeReplacingTheSharedGrid() throws Exception {
        runBattle((battle, map, stage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            classifyGrid(battle, map);
            PlayerToken player = (PlayerToken) map.getCell(2, 2).getOccupants().getFirst();
            configureSight(battle, player, 2);
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            var oldGrid = map.getGrid();
            var invalidated = new java.util.concurrent.atomic.AtomicInteger();
            Object owner = new Object();
            draft.listenVisibilityInvalidation(owner, () -> {
                assertSame(oldGrid, map.getGrid());
                invalidated.incrementAndGet();
            });
            try {
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                session.setActiveMapId(map.getId());
                Scene scene = new MapEditorScene(session).build();
                session.primaryStage().setScene(scene);
                assertEquals(1, invalidated.get());
                assertNotSame(oldGrid, map.getGrid());
                session.primaryStage().setScene(new Scene(new VBox()));
            } finally { draft.unlisten(owner); }
        });
    }

    @Test public void reentrantVisibilityOperationsAreRejectedBeforeMutation() throws Exception {
        runBattle((battle, map, stage) -> {
            classifyGrid(battle, map);
            PlayerToken player = (PlayerToken) map.getCell(2, 2).getOccupants().getFirst();
            configureSight(battle, player, 2);
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            Object owner = new Object();
            var invalidated = new java.util.concurrent.atomic.AtomicInteger();
            var recovery = temp.getRoot().toPath().resolve("reentrant-export.json");
            draft.listenVisibilityInvalidation(owner, () -> {
                assertThrows(IllegalStateException.class, () -> draft.previewVisibility("nested", player));
                assertThrows(IllegalStateException.class, () -> draft.mutateVisibility(() -> fail("nested mutation")));
                assertThrows(IllegalStateException.class, draft::save);
                assertThrows(IllegalStateException.class, () -> draft.saveCopy("Nested copy"));
                assertThrows(IllegalStateException.class, () -> draft.export(recovery));
                assertThrows(IllegalStateException.class, draft::release);
                invalidated.incrementAndGet();
            });
            try {
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                draft.mutateVisibility(() -> {
                    assertEquals(1, invalidated.get());
                    assertThrows(IllegalStateException.class, () -> draft.previewVisibility("nested", player));
                    map.getCell(3, 2).setSightBlocking(true);
                });
                assertFalse(java.nio.file.Files.exists(recovery));
                var next = (CharacterVisibilityLifecycle.Change) draft.previewVisibility("scene", player);
                assertFalse(next.delta().revealed().contains(new CharacterVisibility.Cell(4, 2)));
            } finally { draft.unlisten(owner); }
        });
    }

    @Test public void directMapMutationIsRejectedBeforeChangingTheSharedWindows() throws Exception {
        runBattle((battle, map, stage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            classifyGrid(battle, map);
            PlayerToken player = (PlayerToken) map.getCell(2, 2).getOccupants().getFirst();
            configureSight(battle, player, 4);
            session.setActiveMapId(map.getId());
            Scene scene = new MapEditorScene(session).build();
            session.primaryStage().setScene(scene);
            session.primaryStage().show();
            Canvas editor = (Canvas) scene.lookup("#map-editor-canvas");
            editor.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 120, 120));
            editor.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 120, 120));
            ((Button) scene.lookup("#character-sight-preview")).fire();
            Label status = (Label) scene.lookup("#character-sight-preview-status");
            assertTrue(status.getText().contains("Dark cells"));

            var cell = map.getCell(0, 0);
            assertThrows(IllegalStateException.class, () -> cell.setSightBlocking(true));
            assertEquals(Boolean.FALSE, cell.getSightBlocking());
            assertFalse(status.getText().contains("Dark cells"));
            ((Button) scene.lookup("#character-sight-preview")).fire();
            assertTrue(status.getText().contains("Dark cells"));
            assertThrows(IllegalStateException.class, () -> player.setSightSettings(null));
            assertNotNull(player.getSightSettings());
            assertFalse(status.getText().contains("Dark cells"));
            ((Button) scene.lookup("#character-sight-preview")).fire();
            assertThrows(IllegalStateException.class, () -> player.getPosition().setX(1));
            assertEquals(2, player.getPosition().getX());
            assertFalse(status.getText().contains("Dark cells"));
            ((Button) scene.lookup("#character-sight-preview")).fire();
            assertThrows(IllegalStateException.class, () -> map.moveObject(player, 1, 2));
            assertEquals(2, player.getPosition().getX());
            assertTrue(map.getCell(2, 2).getOccupants().contains(player));
            assertFalse(status.getText().contains("Dark cells"));
            assertThrows(IllegalStateException.class, () -> player.moveTo(map, 1, 2));
            assertThrows(IllegalStateException.class, () -> map.removeObject(player));
            assertThrows(IllegalStateException.class, () -> map.placeObject(new PlayerToken(), 0, 0));
            assertThrows(IllegalStateException.class, () -> map.setWidth(2));
            assertThrows(IllegalStateException.class, () -> map.setHeight(2));
            assertThrows(IllegalStateException.class, () -> map.setGrid(new ArrayList<>()));
            assertThrows(IllegalStateException.class, map::ensureGridSize);
            assertThrows(IllegalStateException.class, () -> cell.addOccupant(new PlayerToken()));
            assertThrows(IllegalStateException.class, () -> cell.removeOccupant(player));
            assertThrows(IllegalStateException.class, () -> cell.setOccupants(new ArrayList<>()));
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            assertThrows(IllegalStateException.class, () -> draft.mutateVisibility(() -> map.setId("other")));
            assertEquals("arena", map.getId());
            draft.mutateVisibility(() -> map.moveObject(player, 1, 2));
            draft.changed(this);
            assertEquals(1, player.getPosition().getX());
            session.primaryStage().setScene(new Scene(new VBox()));
        });
    }

    @Test public void visibilityBoundaryRevokesBeforeFailureConflictAndRelease() throws Exception {
        runBattle((battle, map, stage) -> {
            classifyGrid(battle, map);
            PlayerToken player = (PlayerToken) map.getCell(2, 2).getOccupants().getFirst();
            configureSight(battle, player, 4);
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            Object owner = new Object();
            var invalidations = new java.util.concurrent.atomic.AtomicInteger();
            draft.listenVisibilityInvalidation(owner, invalidations::incrementAndGet);
            try {
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                assertThrows(IllegalStateException.class,
                    () -> new com.dnd.data.OperationHistory(sessionRoot(battle)).undoLatest(null));
                assertEquals(0, invalidations.get());
                assertThrows(IllegalStateException.class, () -> draft.mutateVisibility(() -> {
                    assertEquals(1, invalidations.get());
                    map.getCell(0, 0).setSightBlocking(true);
                    throw new IllegalStateException("Mutation failed");
                }));
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                var file = new com.dnd.data.CampaignPaths(sessionRoot(battle)).mapsFile();
                byte[] original = java.nio.file.Files.readAllBytes(file);
                var mapper = com.dnd.data.JsonMappers.create();
                var external = mapper.readTree(original);
                ((com.fasterxml.jackson.databind.node.ObjectNode) external.path("maps").get(0)).put("external", true);
                java.nio.file.Files.write(file, mapper.writeValueAsBytes(external));
                assertThrows(IllegalStateException.class, draft::requireCurrent);
                assertEquals(2, invalidations.get());
                java.nio.file.Files.write(file, original);
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                var extra = com.dnd.data.LiveMapDrafts.acquire(new CampaignRepositories(sessionRoot(battle)), map.getId());
                extra.release();
                assertEquals(3, invalidations.get());
                Object failing = new Object();
                draft.listenVisibilityInvalidation(failing, () -> { throw new IllegalStateException("Invalidator failed"); });
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                assertThrows(IllegalStateException.class, () -> draft.mutateVisibility(
                    () -> map.getCell(1, 0).setSightBlocking(true)));
                assertEquals(4, invalidations.get());
                assertEquals(Boolean.FALSE, map.getCell(1, 0).getSightBlocking());
                draft.unlisten(failing);
                var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
                try {
                    assertTrue(executor.submit(() -> {
                        try { draft.previewVisibility("scene", player); return false; }
                        catch (IllegalStateException expected) { return true; }
                    }).get(5, TimeUnit.SECONDS));
                } finally { executor.shutdownNow(); }
                stage.close();
                assertThrows(IllegalStateException.class, () -> draft.previewVisibility("scene", player));
            } finally { draft.unlisten(owner); }
        });
    }

    @Test public void dispatchedSightStrokeRefusesAnExternalConflict() throws Exception {
        runBattle((battle, map, battleStage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            Stage primary = session.primaryStage();
            session.setActiveMapId(map.getId());
            Scene scene = new MapEditorScene(session).build();
            primary.setScene(scene);
            primary.show();
            ((ToggleButton) scene.lookup("#sight-classification-tool")).fire();
            ((ChoiceBox<?>) scene.lookup("#sight-classification-brush")).getSelectionModel().select(2);
            var file = new com.dnd.data.CampaignPaths(session.campaignRoot()).mapsFile();
            byte[] original = java.nio.file.Files.readAllBytes(file);
            var mapper = com.dnd.data.JsonMappers.create();
            var external = mapper.readTree(original);
            ((com.fasterxml.jackson.databind.node.ObjectNode) external.path("maps").get(0)).put("external", true);
            java.nio.file.Files.write(file, mapper.writeValueAsBytes(external));
            Platform.runLater(() -> ((Button) dialogPane(primary).lookupButton(ButtonType.OK)).fire());
            Canvas canvas = (Canvas) scene.lookup("#map-editor-canvas");
            AtomicReference<String> coordinates = new AtomicReference<>();
            canvas.addEventFilter(MouseEvent.MOUSE_PRESSED,
                event -> coordinates.set(event.getX() + "," + event.getY()));
            javafx.event.Event.fireEvent(canvas, canvasPress(canvas, 72, 72));
            assertTrue(map.getGrid().stream().flatMap(java.util.Collection::stream)
                .noneMatch(cell -> Boolean.TRUE.equals(cell.getSightBlocking())));
            assertTrue(mapper.readTree(file.toFile()).path("maps").get(0).path("external").asBoolean());
            java.nio.file.Files.write(file, original);
            javafx.event.Event.fireEvent(canvas, canvasPress(canvas, 72, 72));
            assertTrue("dispatched coordinates: " + coordinates.get(), map.getGrid().stream().flatMap(java.util.Collection::stream)
                .anyMatch(cell -> Boolean.TRUE.equals(cell.getSightBlocking())));
            primary.setScene(new Scene(new VBox()));
        });
    }

    @Test public void editorSightAndRemovalInvalidateBeforeTheMutation() throws Exception {
        runBattle((battle, map, battleStage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            Stage primary = session.primaryStage();
            classifyGrid(battle, map);
            PlayerToken player = (PlayerToken) map.getCell(2, 2).getOccupants().getFirst();
            configureSight(battle, player, 4);
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            session.setActiveMapId(map.getId());
            Scene scene = new MapEditorScene(session).build();
            primary.setScene(scene);
            primary.show();
            ((ToggleButton) scene.lookup("#sight-classification-tool")).fire();
            ((ChoiceBox<?>) scene.lookup("#sight-classification-brush")).getSelectionModel().select(2);
            Object owner = new Object();
            var before = new ArrayList<Boolean>();
            var present = new ArrayList<Boolean>();
            draft.listenVisibilityInvalidation(owner, () -> {
                before.add(map.getCell(3, 2).getSightBlocking());
                present.add(map.getCell(2, 2).getOccupants().contains(player));
            });
            try {
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                Canvas canvas = (Canvas) scene.lookup("#map-editor-canvas");
                canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 168, 120));
                assertEquals(java.util.List.of(false), before);
                assertEquals(Boolean.TRUE, map.getCell(3, 2).getSightBlocking());
                ((ToggleButton) scene.getRoot().lookupAll(".toggle-button").stream()
                    .filter(n -> n instanceof ToggleButton b && b.getText().equals("Select/Move"))
                    .findFirst().orElseThrow()).fire();
                canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 120, 120));
                canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 120, 120));
                assertTrue(draft.previewVisibility("scene", player) instanceof CharacterVisibilityLifecycle.Change);
                Platform.runLater(() -> ((Button) dialogPane(primary).lookupButton(ButtonType.OK)).fire());
                button(primary, "Remove Selected Token").fire();
                assertEquals(2, before.size());
                assertEquals(java.util.List.of(true, true), present);
                assertTrue(map.getCell(2, 2).getOccupants().isEmpty());
            } finally {
                draft.unlisten(owner);
                primary.setScene(new Scene(new VBox()));
            }
        });
    }

    private static Path sessionRoot(BattleMapWindow battle) throws Exception {
        return ((UiSession) field(battle, "uiSession")).campaignRoot();
    }

    private static void classifyGrid(BattleMapWindow battle, GameMap map) throws Exception {
        var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
        draft.mutateVisibility(() -> {
            for (var row : map.getGrid()) for (var cell : row) cell.setSightBlocking(false);
        });
    }

    private static void configureSight(BattleMapWindow battle, PlayerToken player, int radius) throws Exception {
        var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
        draft.mutateVisibility(() -> player.setSightSettings(
            new CharacterSightSettings(radius, java.util.Set.of(), java.util.Set.of())));
    }

    @Test public void editorAddedPlayerUsesLatestSheetBeforeBattleSave() throws Exception {
        runBattle((battle, map, battleStage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            var repos = new CampaignRepositories(session.campaignRoot());
            PlayerCharacter sheet = new PlayerCharacter();
            sheet.setId("new-player");
            sheet.setName("New player");
            sheet.setMaxHitPoints(20);
            sheet.setCurrentHitPoints(12);
            repos.players().add(sheet);
            PlayerCharacter stale = new PlayerCharacter();
            stale.setId("new-player");
            stale.setName("New player");
            stale.setMaxHitPoints(20);
            stale.setCurrentHitPoints(20);
            PlayerToken token = new PlayerToken(stale);
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            draft.mutateVisibility(() -> map.placeObject(token, 5, 0));
            draft.changed(this);
            assertEquals(12, TokenSupport.combatOf(token).getCurrentHitPoints());
            battleStage.close();
            assertEquals(12, repos.players().getById("new-player").getCurrentHitPoints());
        });
    }

    @Test public void editorMoveDuringBattleDragCommitsOnlyTheBattleMovementCost() throws Exception {
        runBattle((battle, map, battleStage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            Stage primary = session.primaryStage();
            session.setActiveMapId(map.getId());
            Scene scene = new MapEditorScene(session).build();
            primary.setScene(scene);
            primary.show();
            var token = map.getCell(2, 2).getOccupants().getFirst();
            Canvas battleCanvas = (Canvas) field(battle, "canvas");
            battleCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            battleCanvas.getOnMouseDragged().handle(mouse(MouseButton.PRIMARY, 168, 120));
            assertEquals(3, token.getPosition().getX());
            Canvas editorCanvas = (Canvas) scene.lookup("#map-editor-canvas");
            editorCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 168, 120));
            editorCanvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 216, 120));
            assertEquals(4, token.getPosition().getX());
            assertEquals(1, TokenSupport.combatOf(token).getMovementUsed());
            assertNull(field(battle, "dragging"));
            primary.setScene(new Scene(new VBox()));
        });
    }

    @Test public void battleRemovalClearsEditorCharacterSightSelection() throws Exception {
        runBattle((battle, map, battleStage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            Stage primary = session.primaryStage();
            session.setActiveMapId(map.getId());
            Scene scene = new MapEditorScene(session).build();
            primary.setScene(scene);
            primary.show();
            Canvas editorCanvas = (Canvas) scene.lookup("#map-editor-canvas");
            editorCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 120, 120));
            editorCanvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 120, 120));
            assertFalse(scene.lookup("#character-sight-enabled").isDisable());
            var token = map.getCell(2, 2).getOccupants().getFirst();
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            draft.mutateVisibility(() -> map.removeObject(token));
            draft.changed(battle);
            assertTrue(scene.lookup("#character-sight-enabled").isDisable());
            primary.setScene(new Scene(new VBox()));
        });
    }

    @Test public void conflictPreventsBattleCloseAndKeepsTheDraft() throws Exception {
        runBattle((battle, map, stage) -> {
            var file = new com.dnd.data.CampaignPaths(temp.getRoot().toPath()).mapsFile();
            byte[] original = java.nio.file.Files.readAllBytes(file);
            var mapper = com.dnd.data.JsonMappers.create();
            var external = mapper.readTree(original);
            ((com.fasterxml.jackson.databind.node.ObjectNode) external.path("maps").get(0)).put("name", "External");
            ((com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft"))
                .mutateVisibility(() -> map.getCell(1, 0).setPassable(false));
            java.nio.file.Files.write(file, mapper.writeValueAsBytes(external));
            Platform.runLater(() -> ((Button) dialogPane(stage).lookupButton(ButtonType.OK)).fire());
            var request = new javafx.stage.WindowEvent(stage, javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST);
            javafx.event.Event.fireEvent(stage, request);
            assertTrue(request.isConsumed());
            assertTrue(stage.isShowing());
            assertFalse(map.getCell(1, 0).isPassable());
            assertEquals("External", mapper.readTree(file.toFile()).path("maps").get(0).path("name").asText());
            java.nio.file.Files.write(file, original);
        });
    }

    @Test public void editorAndBattleShareEditsAndReconcileRemovedSelection() throws Exception {
        runBattle((battle, map, battleStage) -> {
            UiSession session = (UiSession) field(battle, "uiSession");
            Stage primary = session.primaryStage();
            session.setActiveMapId(map.getId());
            MapEditorScene editor = new MapEditorScene(session);
            Scene scene = editor.build();
            primary.setScene(scene);
            primary.show();
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            assertSame(map, field(editor, "map"));

            Canvas battleCanvas = (Canvas) field(battle, "canvas");
            battleCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
            battleCanvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
            assertNotNull(((com.dnd.ui.MapRenderer.Decorations) field(battle, "decorations")).selected);

            Canvas editorCanvas = (Canvas) scene.lookup("#map-editor-canvas");
            editorCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
            editorCanvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
            Platform.runLater(() -> ((Button) dialogPane(battleStage).lookupButton(ButtonType.OK)).fire());
            button(primary, "Remove Selected Token").fire();
            assertNull(((com.dnd.ui.MapRenderer.Decorations) field(battle, "decorations")).selected);
            var tracker = (com.dnd.model.combat.InitiativeTracker) field(battle, "initiative");
            assertTrue(tracker.order().stream().noneMatch(token -> TokenSupport.nameOf(token).equals("Rabbit")));

            ((ToggleButton) scene.getRoot().lookupAll(".toggle-button").stream()
                .filter(node -> node instanceof ToggleButton b && b.getText().equals("Rect"))
                .findFirst().orElseThrow()).fire();
            ((CheckBox) scene.getRoot().lookupAll(".check-box").stream()
                .filter(node -> node instanceof CheckBox c && c.getText().equals("Filled shape (Rect/Oval)"))
                .findFirst().orElseThrow()).setSelected(true);
            editorCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 192, 0));
            editorCanvas.getOnMouseDragged().handle(new MouseEvent(MouseEvent.MOUSE_DRAGGED,
                240, 48, 240, 48, MouseButton.PRIMARY, 1, false, false, false, false,
                true, false, false, false, false, true, null));
            editorCanvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 240, 48));
            var render = BattleMapWindow.class.getDeclaredMethod("renderNow");
            render.setAccessible(true);
            render.invoke(battle);
            var color = battleCanvas.snapshot(null, null).getPixelReader().getColor(216, 24);
            assertTrue("The editor's opaque drawing must be visible in the open battle", color.getRed() > .65);

            ((ToggleButton) scene.lookup("#sight-classification-tool")).fire();
            ((javafx.scene.control.ChoiceBox<?>) scene.lookup("#sight-classification-brush"))
                .getSelectionModel().select(2);
            editorCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 72, 72));
            assertEquals(Boolean.TRUE, map.getCell(1, 1).getSightBlocking());

            ((ToggleButton) scene.getRoot().lookupAll(".toggle-button").stream()
                .filter(node -> node instanceof ToggleButton b && b.getText().equals("Passable Toggle"))
                .findFirst().orElseThrow()).fire();
            editorCanvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 72, 24));
            assertFalse(map.getCell(1, 0).isPassable());
            Platform.runLater(() -> ((Button) dialogPane(battleStage).lookupButton(ButtonType.OK)).fire());
            button(primary, "Save Map").fire();
            GameMap saved = new CampaignRepositories(session.campaignRoot()).maps().getById(map.getId());
            assertEquals(1, saved.getDrawings().size());
            assertEquals(Boolean.TRUE, saved.getCell(1, 1).getSightBlocking());
            assertFalse(saved.getCell(1, 0).isPassable());
            assertTrue(saved.getCell(0, 0).getOccupants().isEmpty());
            primary.setScene(new Scene(new VBox()));
        });
    }

    @Test public void defeatXpPaysOnlyAtDeathAndDoesNotRepeatAfterRevival() throws Exception {
        runBattle((battle, map, stage) -> {
            var repos = new CampaignRepositories(temp.getRoot().toPath());
            var target = map.getCell(0, 0).getOccupants().getFirst();
            var state = TokenSupport.combatOf(target);
            state.setKillXp(40);
            state.setSharedXp(11);
            state.setCurrentHitPoints(0);
            state.setDownedByPlayerId("player-0");
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
            button(stage, "Failed Save").fire();
            button(stage, "Failed Save").fire();
            assertEquals(0, repos.players().getById("player-0").getXp());
            button(stage, "Failed Save").fire();
            assertEquals(45, repos.players().getById("player-0").getXp());
            assertEquals(5, repos.players().getById("player-1").getXp());
            var saved = TokenSupport.combatOf(repos.maps().getById(map.getId()).getCell(0, 0).getOccupants().getFirst());
            assertEquals(state.getXpRewardId(), saved.getXpRewardId());
            assertFalse(com.dnd.data.BattleXp.award(repos, map.getId() + "/" + saved.getXpRewardId(), 40, 11,
                "player-1", java.util.List.of("player-0", "player-1")).applied());
            state.revive();
            var panel = BattleMapWindow.class.getDeclaredMethod("showDetail", MapObject.class);
            panel.setAccessible(true);
            panel.invoke(battle, target);
            button(stage, "Kill").fire();
            assertEquals(45, repos.players().getById("player-0").getXp());
            assertEquals(5, repos.players().getById("player-1").getXp());
        });
    }

    @Test public void unattributedKillCanBeDeferredAndResolvedByChoosingAPlayer() throws Exception {
        runBattle((battle, map, stage) -> {
            var repos = new CampaignRepositories(temp.getRoot().toPath());
            var target = map.getCell(0, 0).getOccupants().getFirst();
            TokenSupport.combatOf(target).setKillXp(23);
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
            Platform.runLater(() -> ((Button) dialogPane(stage).lookupButton(ButtonType.CANCEL)).fire());
            button(stage, "Kill").fire();
            assertEquals(0, repos.players().getById("player-0").getXp());
            Platform.runLater(() -> {
                var pane = dialogPane(stage);
                var combo = (ComboBox<?>) pane.lookup(".combo-box");
                combo.getSelectionModel().select(0);
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
            });
            button(stage, "Resolve defeat XP").fire();
            assertEquals(0, repos.players().getById("player-0").getXp());
            assertEquals(23, repos.players().getById("player-1").getXp());
        });
    }

    @Test public void hpInputIsCompactAndRevivalUsesEnteredD4WithIndependentSaves() throws Exception {
        runBattle((battle, map, stage) -> {
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 108, 108));
            var player = map.getCell(2, 2).getOccupants().getFirst();
            var state = TokenSupport.combatOf(player);
            SplitPane split = (SplitPane) stage.getScene().lookup("#battle-panel-split");
            split.setDividerPositions(.21);
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            Spinner<?> amount = (Spinner<?>) stage.getScene().lookup("#hp-change-amount");
            assertEquals(1, amount.getValue());
            Button heal = button(stage, "Heal");
            assertTrue(heal.getWidth() + .5 >= heal.prefWidth(-1));
            var host = (javafx.scene.Node) field(battle, "panelHost");
            assertTrue(heal.localToScene(heal.getBoundsInLocal()).getMaxX()
                <= host.localToScene(host.getBoundsInLocal()).getMaxX());
            amount.getEditor().setText("7");
            button(stage, "Damage").fire();
            assertEquals(13, state.getCurrentHitPoints());
            amount.getEditor().setText("3");
            button(stage, "Heal").fire();
            assertEquals(16, state.getCurrentHitPoints());
            amount.getEditor().setText("invalid");
            button(stage, "Damage").fire();
            assertEquals(16, state.getCurrentHitPoints());
            amount.getEditor().setText("16");
            button(stage, "Damage").fire();
            button(stage, "Failed Save").fire();
            button(stage, "Made Save").fire();
            button(stage, "Made Save").fire();
            assertEquals(1, state.getDeathSaveFailures());
            assertEquals(2, state.getDeathSaveSuccesses());
            Platform.runLater(() -> ((Button) dialogPane(stage).lookupButton(ButtonType.CANCEL)).fire());
            button(stage, "Made Save").fire();
            assertEquals(0, state.getCurrentHitPoints());
            assertEquals(2, state.getDeathSaveSuccesses());
            Platform.runLater(() -> {
                var pane = dialogPane(stage);
                ((TextField) pane.lookup(".text-field")).setText("2");
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
            });
            button(stage, "Made Save").fire();
            assertEquals(2, state.getCurrentHitPoints());
            assertEquals(0, state.getDeathSaveSuccesses());
            assertEquals(0, state.getDeathSaveFailures());
            var repos = (CampaignRepositories) field(battle, "repos");
            assertEquals(2, repos.players().getById("player-0").getCurrentHitPoints());
            Platform.runLater(() -> {
                var pane = dialogPane(stage);
                ((TextField) pane.lookup(".text-field")).setText("4");
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
            });
            button(stage, "Revive").fire();
            assertEquals(4, state.getCurrentHitPoints());
        });
    }

    @Test public void abilityCastingUsesConfiguredRollsAndCancelSpendsNothing() throws Exception {
        runBattle((battle, map, stage) -> {
            var caster = map.getCell(0, 0).getOccupants().getFirst();
            var target = map.getCell(2, 2).getOccupants().getFirst();
            Ability ability = new Ability();
            ability.setId("flame");
            ability.setName("Flame");
            ability.setRange(60);
            ability.setManaCost(2);
            ability.getChecks().setAttackRoll(true);
            ability.getChecks().setSavingThrow("dexterity");
            ability.getChecks().setSaveDc(15);
            var damage = new com.dnd.model.combat.Damage();
            damage.setConstant(10);
            ability.setDamage(damage);
            TokenSupport.abilitiesOf(caster).add(ability);
            Canvas canvas = (Canvas) field(battle, "canvas");
            Runnable aim = () -> {
                canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
                canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                Label action = stage.getScene().getRoot().lookupAll(".hover-row").stream()
                    .filter(n -> n instanceof Label l && l.getText().startsWith("Flame"))
                    .map(n -> (Label) n).findFirst().orElseThrow();
                action.getOnMouseClicked().handle(mouse(MouseButton.PRIMARY, 0, 0));
            };
            aim.run();
            AtomicReference<Throwable> nested = new AtomicReference<>();
            Platform.runLater(() -> {
                try {
                    var pane = dialogPane(stage);
                    assertTrue(((CheckBox) pane.lookup(".check-box")).isSelected());
                    ((Spinner<?>) pane.lookup("#cast-attack-die-0")).getEditor().setText("20");
                    ((Spinner<?>) pane.lookup("#cast-save-die-0")).getEditor().setText("15");
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                } catch (Throwable t) { nested.set(t); closeDialogs(stage); }
            });
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            if (nested.get() != null) throw new AssertionError(nested.get());
            assertEquals(15, TokenSupport.combatOf(target).getCurrentHitPoints());
            assertEquals(18, TokenSupport.combatOf(caster).getCurrentMana());
            aim.run();
            Platform.runLater(() -> ((Button) dialogPane(stage).lookupButton(ButtonType.CANCEL)).fire());
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            assertEquals(15, TokenSupport.combatOf(target).getCurrentHitPoints());
            assertEquals(18, TokenSupport.combatOf(caster).getCurrentMana());
        });
    }

    @BeforeClass public static void toolkit() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        try { Platform.startup(ready::countDown); }
        catch (IllegalStateException running) { ready.countDown(); }
        assertTrue(ready.await(20, TimeUnit.SECONDS));
    }

    @Test public void gmCanManageEffectsResizePanelAndOverrideMovement() throws Exception {
        runBattle((battle, map, stage) -> {
            assertNotNull(stage.getScene().lookup("#battle-panel-split"));
            SplitPane split = (SplitPane) stage.getScene().lookup("#battle-panel-split");
            split.setDividerPositions(.45);
            stage.getScene().getRoot().layout();
            assertTrue(split.getDividerPositions()[0] > .4);
            assertFalse(stage.getScene().getRoot().lookupAll(".button").stream()
                .anyMatch(n -> n instanceof Button b && b.getText().contains("Rewind")));
            MapObject rabbit = map.getCell(0, 0).getOccupants().getFirst();
            CombatState state = TokenSupport.combatOf(rabbit);
            state.setWalkSpeed(1);
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
            int movement = state.movementRemaining();
            ((com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft"))
                .mutateVisibility(() -> map.getCell(4, 4).setPassable(false));
            canvas.getOnMousePressed().handle(mouse(MouseButton.SECONDARY, 4 * 48 + 12, 4 * 48 + 12));
            assertEquals(new Position(4, 4), rabbit.getPosition());
            assertEquals(movement, state.movementRemaining());
            canvas.getOnMousePressed().handle(mouse(MouseButton.SECONDARY, 2 * 48 + 12, 2 * 48 + 12));
            assertEquals("Occupied destinations must be rejected", new Position(4, 4), rabbit.getPosition());
            canvas.getOnMousePressed().handle(mouse(MouseButton.SECONDARY, -12, -12));
            assertEquals(new Position(4, 4), rabbit.getPosition());
            canvas.getOnMouseReleased().handle(mouse(MouseButton.SECONDARY, -12, -12));
            assertEquals(movement, state.movementRemaining());
            UiSession session = (UiSession) field(battle, "uiSession");
            session.setDm(false);
            canvas.getOnMousePressed().handle(mouse(MouseButton.SECONDARY, 12, 12));
            assertEquals(new Position(4, 4), rabbit.getPosition());
            session.setDm(true);
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 2 * 48 + 12, 2 * 48 + 12));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 2 * 48 + 12, 2 * 48 + 12));
            MapObject player = map.getCell(2, 2).getOccupants().getFirst();
            CombatState effectsState = TokenSupport.combatOf(player);
            CampaignRepositories repos = (CampaignRepositories) field(battle, "repos");
            AtomicReference<Throwable> nested = new AtomicReference<>();
            Platform.runLater(() -> {
                try {
                    DialogPane pane = dialogPane(stage);
                    assertEquals(1, ((ComboBox<?>) pane.lookup(".combo-box")).getItems().size());
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                } catch (Throwable t) { nested.set(t); closeDialogs(stage); }
            });
            button(stage, "Add Effect...").fire();
            if (nested.get() != null) throw new AssertionError(nested.get());
            assertEquals(1, effectsState.getActiveEffects().size());
            assertEquals("burn", effectsState.getActiveEffects().getFirst().getEffectId());
            assertEquals(3, effectsState.getActiveEffects().getFirst().getRemainingRounds());
            assertEquals(1, repos.players().getById("player-0").getActiveEffects().size());
            button(stage, "Remove").fire();
            assertTrue(effectsState.getActiveEffects().isEmpty());
            assertTrue(repos.players().getById("player-0").getActiveEffects().isEmpty());
            assertNotNull(button(stage, "Add Effect..."));
        });
    }

    @Test public void rabbitAbilityUsesEnteredDcAndPreservesOnlySuccessfulCharacters() throws Exception {
        runBattle((battle, map, stage) -> {
            MapObject rabbit = map.getCell(0, 0).getOccupants().getFirst();
            MapObject first = map.getCell(2, 2).getOccupants().getFirst();
            MapObject second = map.getCell(3, 3).getOccupants().getFirst();
            TurnHistory history = (TurnHistory) field(battle, "history");
            history.record(map, rabbit, 1);
            TokenSupport.combatOf(rabbit).applyDamage(5);
            TokenSupport.combatOf(rabbit).startCooldown("another-ability", 4);
            TokenSupport.combatOf(first).applyDamage(7);
            TokenSupport.combatOf(second).applyDamage(8);
            history.record(map, rabbit, 2);
            ((com.dnd.model.combat.InitiativeTracker) field(battle, "initiative")).restore(rabbit, 2);
            classifyGrid(battle, map);
            configureSight(battle, (PlayerToken) first, 2);
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            Object visibilityOwner = new Object();
            var invalidations = new java.util.concurrent.atomic.AtomicInteger();
            draft.listenVisibilityInvalidation(visibilityOwner, invalidations::incrementAndGet);
            AtomicReference<Throwable> nested = new AtomicReference<>();
            Platform.runLater(() -> {
                try {
                    DialogPane pane = dialogPane(stage);
                    ScrollPane scroll = (ScrollPane) pane.getContent();
                    VBox checks = (VBox) scroll.getContent();
                    @SuppressWarnings("unchecked")
                    Spinner<Integer> roll = (Spinner<Integer>) checks.getChildren().get(1);
                    roll.getEditor().setText("");
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                    assertTrue("Invalid input must keep the dialog open", pane.getScene().getWindow().isShowing());
                    assertEquals(15, TokenSupport.combatOf(rabbit).getCurrentHitPoints());
                    roll.getEditor().setText("12");
                    var totals = checks.lookupAll(".spinner").stream().filter(n -> n != roll).toList();
                    for (var node : totals) {
                        @SuppressWarnings("unchecked") Spinner<Integer> total = (Spinner<Integer>) node;
                        String name = ((Label) ((javafx.scene.layout.HBox) total.getParent())
                            .getChildren().getFirst()).getText();
                        total.getEditor().setText(name.equals("Success") ? "17" : "16");
                    }
                    assertTrue(draft.previewVisibility("rewind-test", (PlayerToken) first)
                        instanceof CharacterVisibilityLifecycle.Change);
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                } catch (Throwable t) { nested.set(t); closeDialogs(stage); }
            });
            useRabbitAbility(battle, stage);
            if (nested.get() != null) throw new AssertionError(nested.get());
            assertEquals(1, invalidations.get());
            draft.unlisten(visibilityOwner);
            assertEquals(19, TokenSupport.combatOf(rabbit).getCurrentHitPoints());
            assertEquals(18, TokenSupport.combatOf(rabbit).getCurrentMana());
            assertEquals(13, TokenSupport.combatOf(first).getCurrentHitPoints());
            assertEquals(20, TokenSupport.combatOf(second).getCurrentHitPoints());
            assertThrows(IllegalStateException.class, () -> ((PlayerToken) second).setSightSettings(null));
            assertThrows(IllegalStateException.class, () -> second.getPosition().setX(0));
            assertEquals(3, TokenSupport.combatOf(rabbit).cooldownFor("pocket_watch_rewind"));
            assertEquals(0, TokenSupport.combatOf(rabbit).cooldownFor("another-ability"));
        });
    }

    @Test public void cancellingRewindSpendsNothingAndMissingHistoryIsExplained() throws Exception {
        runBattle((battle, map, stage) -> {
            MapObject rabbit = map.getCell(0, 0).getOccupants().getFirst();
            ((TurnHistory) field(battle, "history")).clear();
            useRabbitAbility(battle, stage);
            assertTrue(((Label) field(battle, "statusLabel")).getText().contains("No earlier turn"));
            TurnHistory history = (TurnHistory) field(battle, "history");
            history.record(map, rabbit, 1);
            TokenSupport.combatOf(rabbit).applyDamage(5);
            history.record(map, rabbit, 2);
            ((com.dnd.model.combat.InitiativeTracker) field(battle, "initiative")).restore(rabbit, 2);
            AtomicReference<Throwable> nested = new AtomicReference<>();
            Platform.runLater(() -> {
                try { ((Button) dialogPane(stage).lookupButton(ButtonType.CANCEL)).fire(); }
                catch (Throwable t) { nested.set(t); closeDialogs(stage); }
            });
            useRabbitAbility(battle, stage);
            if (nested.get() != null) throw new AssertionError(nested.get());
            assertEquals(15, TokenSupport.combatOf(rabbit).getCurrentHitPoints());
            assertEquals(20, TokenSupport.combatOf(rabbit).getCurrentMana());
            assertEquals(0, TokenSupport.combatOf(rabbit).cooldownFor("pocket_watch_rewind"));
            assertEquals(2, history.previousTurnOf(rabbit, false).getRound());
        });
    }

    @Test public void sharedSaveHookPersistsBattleInitiativeAndRejectsConflict() throws Exception {
        runBattle((battle, map, stage) -> {
            button(stage, "Next Turn ▸").fire();
            var tracker = (com.dnd.model.combat.InitiativeTracker) field(battle, "initiative");
            var draft = (com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft");
            assertThrows(IllegalStateException.class,
                () -> map.setInitiativePosition(new GameMap.InitiativePosition("other", 9)));
            tracker.restore(tracker.current(), 7);
            var expected = tracker.position();
            draft.save();
            assertEquals(expected, map.getInitiativePosition());
            assertEquals(expected, new CampaignRepositories(temp.getRoot().toPath()).maps()
                .getById("arena").getInitiativePosition());
            var file = new com.dnd.data.CampaignPaths(temp.getRoot().toPath()).mapsFile();
            byte[] original = java.nio.file.Files.readAllBytes(file);
            var mapper = com.dnd.data.JsonMappers.create();
            var tree = mapper.readTree(original);
            ((com.fasterxml.jackson.databind.node.ObjectNode) tree.path("maps").get(0)).put("name", "External");
            java.nio.file.Files.write(file, mapper.writeValueAsBytes(tree));
            tracker.restore(tracker.current(), 8);
            try {
                assertThrows(IllegalStateException.class, draft::save);
                assertEquals(expected, map.getInitiativePosition());
            } finally {
                java.nio.file.Files.write(file, original);
            }
            draft.save();
            assertEquals(8, map.getInitiativePosition().round());
        });
    }

    @Test public void closingBattleResumesCurrentTurnWithoutStartingItAgain() throws Exception {
        runBattle((battle, map, stage) -> {
            var tracker = (com.dnd.model.combat.InitiativeTracker) field(battle, "initiative");
            button(stage, "Next Turn ▸").fire();
            button(stage, "Next Turn ▸").fire();
            button(stage, "Next Turn ▸").fire();
            button(stage, "Next Turn ▸").fire();
            var position = tracker.position();
            assertEquals(2, position.round());
            assertNotEquals(tracker.order().getFirst(), tracker.current());
            TokenSupport.combatOf(tracker.current()).setMovementUsed(10);
            stage.close();

            var base = (BaseScene) field(battle, "owner");
            var session = (UiSession) field(battle, "uiSession");
            var reopened = new BattleMapWindow(base, session, "arena");
            reopened.show();
            var reopenedStage = Window.getWindows().stream()
                .filter(w -> w instanceof Stage s && s.getTitle().equals("Battle: Arena"))
                .map(w -> (Stage) w).findFirst().orElseThrow();
            try {
                var resumed = (com.dnd.model.combat.InitiativeTracker) field(reopened, "initiative");
                assertEquals(position, resumed.position());
                assertEquals(10, TokenSupport.combatOf(resumed.current()).getMovementUsed());
                button(reopenedStage, "End initiative").fire();
            } finally {
                reopenedStage.close();
            }
            assertNull(new CampaignRepositories(session.campaignRoot()).maps().getById("arena").getInitiativePosition());
        });
    }

    @Test public void tokenDetailPresentsOnlyTheUncroppedImageInAnOwnedWindow() throws Exception {
        runBattle((battle, map, stage) -> {
            com.dnd.ui.ReportUi.install();
            var png = temp.getRoot().toPath().resolve("rabbit.png");
            javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(94, 60,
                java.awt.image.BufferedImage.TYPE_INT_RGB), "png", png.toFile());
            var token = (MonsterToken) map.getCell(0, 0).getOccupants().getFirst();
            token.getMonster().setImagePath("rabbit.png");
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            var button = (Button) stage.getScene().lookup("#battle-present-portrait");
            assertNotNull(button);
            button.fire();
            var presentation = Window.getWindows().stream()
                .filter(w -> w instanceof Stage child && child.getOwner() == stage && child.isFullScreen())
                .map(Stage.class::cast).findFirst().orElseThrow();
            try {
                assertTrue(stage.isShowing());
                var content = (javafx.scene.layout.StackPane) presentation.getScene().getRoot();
                assertEquals(1, content.getChildren().size());
                var image = (javafx.scene.image.ImageView) content.getChildren().getFirst();
                assertTrue(image.isPreserveRatio());
                assertNull(image.getClip());
                assertEquals(94, image.getImage().getWidth(), 0);
                presentation.getScene().getOnKeyPressed().handle(new javafx.scene.input.KeyEvent(
                    javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.ESCAPE,
                    false, false, false, false));
                assertFalse(presentation.isShowing());
                assertTrue(stage.isShowing());
            } finally {
                presentation.close();
            }
        });
    }

    @Test public void projectorMirrorsOnlyTheSelectedPlayerMovementGrid() throws Exception {
        runBattle((battle, map, stage) -> {
            var renderer = (com.dnd.ui.MapRenderer) field(battle, "renderer");
            var canvas = (Canvas) field(battle, "canvas");
            var player = map.getCell(2, 2).getOccupants().getFirst();
            TokenSupport.combatOf(player).setWalkSpeed(4 * CombatState.FEET_PER_SQUARE);
            TokenSupport.combatOf(player).setMovementUsed(2);
            double cell = renderer.getCellSize();
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 2.5 * cell, 2.5 * cell));

            var toggle = BattleMapWindow.class.getDeclaredMethod("toggleProjector");
            toggle.setAccessible(true);
            Platform.runLater(() -> ((Button) dialogPane(stage).lookupButton(ButtonType.OK)).fire());
            toggle.invoke(battle);
            var projected = (com.dnd.ui.MapRenderer.Decorations) field(field(battle, "projector"), "decorations");
            assertEquals(1, projected.reachable[2][1]);
            assertEquals(MovementCalculator.UNREACHABLE, projected.reachable[2][5]);
            assertNull(projected.selected);
            assertFalse(projected.showHealthBars);

            var render = BattleMapWindow.class.getDeclaredMethod("renderNow");
            render.setAccessible(true);
            var gm = (com.dnd.ui.MapRenderer.Decorations) field(battle, "decorations");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 0.5 * cell, 0.5 * cell));
            render.invoke(battle);
            assertNotNull(gm.reachable);
            assertNull(projected.reachable);

            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 2.5 * cell, 2.5 * cell));
            render.invoke(battle);
            assertNotNull(projected.reachable);
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 5.5 * cell, 5.5 * cell));
            render.invoke(battle);
            assertNull(projected.reachable);
        });
    }

    @Test public void projectorWarnsBeforeShowingTheFullMap() throws Exception {
        runBattle((battle, map, stage) -> {
            var toggle = BattleMapWindow.class.getDeclaredMethod("toggleProjector");
            toggle.setAccessible(true);
            AtomicReference<String> warning = new AtomicReference<>();
            Platform.runLater(() -> {
                var pane = dialogPane(stage);
                warning.set(pane.getContentText());
                ((Button) pane.lookupButton(ButtonType.CANCEL)).fire();
            });
            toggle.invoke(battle);
            assertTrue(warning.get().contains("entire map"));
            assertTrue(warning.get().contains("no fog of war"));
            assertFalse(((ProjectorWindow) field(battle, "projector")).isShowing());
        });
    }

    @Test public void restTakenElsewhereWhileTheMapIsOpenIsPulledInNotOverwritten() throws Exception {
        runBattle((battle, map, stage) -> {
            var repos = (CampaignRepositories) field(battle, "repos");
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 108, 108));
            var state = TokenSupport.combatOf(map.getCell(2, 2).getOccupants().getFirst());
            state.getFeatureUses().put("second-wind", 1);
            state.getCooldowns().put("flame", 2);
            Spinner<?> amount = hpAmount(stage);
            amount.getEditor().setText("12");
            button(stage, "Damage").fire();
            assertEquals(8, repos.players().getById("player-0").getCurrentHitPoints());
            assertEquals(1, (int) repos.players().getById("player-0").getFeatureUses().get("second-wind"));

            // The GM panel / character screen rests the stored sheet while the map stays open.
            PlayerCharacter sheet = repos.players().getById("player-0");
            com.dnd.model.character.Progression.longRest(sheet, repos.items()::getById);
            repos.players().save(sheet);

            button(stage, "Next Turn ▸").fire();
            PlayerCharacter stored = repos.players().getById("player-0");
            assertEquals(20, stored.getCurrentHitPoints());
            assertTrue(stored.getFeatureUses().isEmpty());
            assertTrue(stored.getCooldowns().isEmpty());
            assertEquals(20, state.getCurrentHitPoints());
            assertTrue(state.getFeatureUses().isEmpty());

            // A later edit on the map builds on the rested sheet.
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 108, 108));
            amount = hpAmount(stage);
            amount.getEditor().setText("3");
            button(stage, "Damage").fire();
            assertEquals(17, repos.players().getById("player-0").getCurrentHitPoints());

            // A short rest elsewhere, then the map window closes (saveMap pushes every token).
            sheet = repos.players().getById("player-0");
            com.dnd.model.character.Progression.shortRest(sheet, null, 2, repos.items()::getById);
            repos.players().save(sheet);
            stage.hide();
            assertEquals(19, repos.players().getById("player-0").getCurrentHitPoints());
        });
    }

    @Test public void partyRestUsesTypedHpAndKeepsShortAndLongRestsDistinct() throws Exception {
        runBattle((battle, map, stage) -> {
            var repos = (CampaignRepositories) field(battle, "repos");
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 108, 108));
            var state = TokenSupport.combatOf(map.getCell(2, 2).getOccupants().getFirst());
            state.getFeatureUses().put("second-wind", 1);
            state.getFeatureUses().put("feat-long:rage", 1);
            Spinner<?> amount = hpAmount(stage);
            amount.getEditor().setText("15");
            button(stage, "Damage").fire();

            Platform.runLater(() -> {
                var pane = dialogPane(stage);
                // Typed without pressing Enter: the value must still count.
                ((Spinner<?>) pane.lookup(".spinner")).getEditor().setText("6");
                ((Button) pane.lookupButton(pane.getButtonTypes().stream()
                    .filter(t -> t.getText().equals("Short Rest")).findFirst().orElseThrow())).fire();
            });
            button(stage, "Rest...").fire();
            PlayerCharacter stored = repos.players().getById("player-0");
            assertEquals(11, state.getCurrentHitPoints());
            assertEquals(11, stored.getCurrentHitPoints());
            assertFalse(stored.getFeatureUses().containsKey("second-wind"));
            assertEquals(1, (int) stored.getFeatureUses().get("feat-long:rage"));
            var bars = (javafx.scene.Parent) field(battle, "detailBars");
            assertNotNull("the token panel stays open", bars);
            assertTrue("the open token panel shows the rested HP", bars.lookupAll(".bar-label").stream()
                .anyMatch(n -> n instanceof Label l && l.getText().startsWith("11 / 20")));

            Platform.runLater(() -> {
                var pane = dialogPane(stage);
                ((Button) pane.lookupButton(pane.getButtonTypes().stream()
                    .filter(t -> t.getText().equals("Long Rest")).findFirst().orElseThrow())).fire();
            });
            button(stage, "Rest...").fire();
            stored = repos.players().getById("player-0");
            assertEquals(20, stored.getCurrentHitPoints());
            assertTrue(stored.getFeatureUses().isEmpty());
        });
    }

    @Test public void tokenRestButtonsHealAndRechargeTheSheet() throws Exception {
        runBattle((battle, map, stage) -> {
            var repos = (CampaignRepositories) field(battle, "repos");
            Canvas canvas = (Canvas) field(battle, "canvas");
            canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 108, 108));
            canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 108, 108));
            var state = TokenSupport.combatOf(map.getCell(2, 2).getOccupants().getFirst());
            state.getFeatureUses().put("action-surge", 1);
            state.getFeatureUses().put("feat-long:rage", 1);
            Spinner<?> amount = hpAmount(stage);
            amount.getEditor().setText("10");
            button(stage, "Damage").fire();

            Platform.runLater(() -> {
                var pane = dialogPane(stage);
                ((TextField) pane.lookup(".text-field")).setText("4");
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
            });
            button(stage, "Short Rest").fire();
            PlayerCharacter stored = repos.players().getById("player-0");
            assertEquals(14, stored.getCurrentHitPoints());
            assertEquals(java.util.Map.of("feat-long:rage", 1), stored.getFeatureUses());

            button(stage, "Long Rest").fire();
            stored = repos.players().getById("player-0");
            assertEquals(20, stored.getCurrentHitPoints());
            assertTrue(stored.getFeatureUses().isEmpty());
        });
    }

    @Test public void newerMapBlocksBattleCloseAndPreservesBattleDraft() throws Exception {
        runBattle((battle, map, stage) -> {
            CampaignRepositories repos = new CampaignRepositories(temp.getRoot().toPath());
            var file = new com.dnd.data.CampaignPaths(temp.getRoot().toPath()).mapsFile();
            byte[] original = java.nio.file.Files.readAllBytes(file);
            var mapper = com.dnd.data.JsonMappers.create();
            var external = mapper.readTree(original);
            ((com.fasterxml.jackson.databind.node.ObjectNode) external.path("maps").get(0)
                .path("grid").get(0).get(1)).put("sightBlocking", true);
            ((com.dnd.data.LiveMapDrafts.Draft) field(battle, "draft"))
                .mutateVisibility(() -> map.getCell(4, 0).setPassable(false));
            java.nio.file.Files.write(file, mapper.writeValueAsBytes(external));
            Field dirty = battle.getClass().getDeclaredField("dirty");
            dirty.setAccessible(true);
            dirty.setBoolean(battle, true);
            Platform.runLater(() -> ((Button) dialogPane(stage).lookupButton(ButtonType.OK)).fire());
            button(stage, "Close").fire();
            assertTrue(stage.isShowing());
            assertTrue(dirty.getBoolean(battle));
            assertFalse(map.getCell(4, 0).isPassable());
            assertTrue(repos.maps().getById("arena").getCell(4, 0).isPassable());
            assertEquals(Boolean.TRUE, repos.maps().getById("arena").getCell(1, 0).getSightBlocking());
            java.nio.file.Files.write(file, original);
        });
    }

    private interface Check { void run(BattleMapWindow battle, GameMap map, Stage stage) throws Exception; }

    private void runBattle(Check check) throws Exception {
        Path root = temp.getRoot().toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        GameMap map = new GameMap("arena", "Arena", 6, 6);
        Monster monster = new Monster();
        monster.setId("rabbit");
        monster.setName("Rabbit");
        Ability ability = new Ability();
        ability.setId("pocket_watch_rewind");
        ability.setName("Pocket Watch Rewind");
        ability.setRecharge(3);
        ability.setManaCost(2);
        ability.setHpCost(1);
        monster.setAbilities(java.util.List.of(ability));
        MonsterToken rabbit = new MonsterToken(monster);
        map.placeObject(rabbit, 0, 0);
        for (int i = 0; i < 2; i++) {
            PlayerCharacter pc = new PlayerCharacter();
            pc.setId("player-" + i);
            pc.setName(i == 0 ? "Success" : "Failure");
            pc.setStats(new com.dnd.model.character.stats.CoreStats(10, 10, 10, 10, 10, 10));
            pc.setMaxHitPoints(20);
            pc.setCurrentHitPoints(20);
            repos.players().add(pc);
            map.placeObject(new PlayerToken(pc), i + 2, i + 2);
        }
        for (int i = 0; i < 6; i++) for (int j = 0; j < 6; j++) {
            for (MapObject token : map.getCell(i, j).getOccupants()) {
                TokenSupport.combatOf(token).setMaxHitPoints(20);
                TokenSupport.combatOf(token).setCurrentHitPoints(20);
                TokenSupport.combatOf(token).setMaxMana(20);
                TokenSupport.combatOf(token).setCurrentMana(20);
            }
        }
        repos.maps().add(map);
        Effect burn = new Effect("burn", "Burn", "Burning", true, false, 2, 0);
        burn.setDurationRounds(3);
        repos.effects().add(burn);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            Stage owner = new Stage();
            try {
                Platform.setImplicitExit(false);
                UiSession session = new UiSession(null, null, owner) {
                    @Override public Path campaignRoot() { return root; }
                };
                session.setDm(true);
                BaseScene base = new BaseScene(session) {
                    @Override public Scene build() { throw new UnsupportedOperationException(); }
                };
                BattleMapWindow battle = new BattleMapWindow(base, session, "arena");
                battle.show();
                Stage stage = new ArrayList<>(Window.getWindows()).stream()
                    .filter(w -> w instanceof Stage s && s.getTitle().equals("Battle: Arena"))
                    .map(w -> (Stage) w).findFirst().orElseThrow();
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                check.run(battle, (GameMap) field(battle, "map"), stage);
            } catch (Throwable t) { failure.set(t); }
            finally {
                new ArrayList<>(Window.getWindows()).forEach(Window::hide);
                owner.close();
                done.countDown();
            }
        });
        assertTrue(done.await(40, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Spinner<?> hpAmount(Stage stage) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        return (Spinner<?>) stage.getScene().lookup("#hp-change-amount");
    }

    private static Button button(Stage stage, String text) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        return stage.getScene().getRoot().lookupAll(".button").stream()
            .filter(n -> n instanceof Button b && b.getText().equals(text))
            .map(n -> (Button) n).findFirst().orElseThrow();
    }

    private static void useRabbitAbility(BattleMapWindow battle, Stage stage) throws Exception {
        Canvas canvas = (Canvas) field(battle, "canvas");
        canvas.getOnMousePressed().handle(mouse(MouseButton.PRIMARY, 12, 12));
        canvas.getOnMouseReleased().handle(mouse(MouseButton.PRIMARY, 12, 12));
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        Label ability = stage.getScene().getRoot().lookupAll(".hover-row").stream()
            .filter(n -> n instanceof Label l && l.getText().equals("Pocket Watch Rewind"))
            .map(n -> (Label) n).findFirst().orElseThrow();
        ability.getOnMouseClicked().handle(mouse(MouseButton.PRIMARY, 0, 0));
    }

    private static DialogPane dialogPane(Stage owner) {
        return new ArrayList<>(Window.getWindows()).stream()
            .filter(w -> w != owner && w.isShowing() && w.getScene() != null && w.getScene().getRoot() instanceof DialogPane)
            .map(w -> (DialogPane) w.getScene().getRoot()).findFirst().orElseThrow();
    }

    private static void closeDialogs(Stage owner) {
        new ArrayList<>(Window.getWindows()).stream().filter(w -> w != owner).forEach(Window::hide);
    }

    private static MouseEvent mouse(MouseButton button, double x, double y) {
        return new MouseEvent(MouseEvent.MOUSE_PRESSED, x, y, x, y, button, 1,
            false, false, false, false, false, false, false, false, false, true, null);
    }

    private static MouseEvent canvasPress(Canvas canvas, double x, double y) {
        var screen = canvas.localToScreen(x, y);
        var scene = canvas.localToScene(x, y);
        return new MouseEvent(canvas, canvas, MouseEvent.MOUSE_PRESSED, scene.getX(), scene.getY(), screen.getX(), screen.getY(),
            MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, true,
            new javafx.scene.input.PickResult(canvas, scene.getX(), scene.getY()));
    }
}
