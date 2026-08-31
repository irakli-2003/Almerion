package com.dnd.ui.scenes;

import com.dnd.data.CampaignRepositories;
import com.dnd.model.world.map.*;
import com.dnd.ui.*;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.*;
import javafx.scene.canvas.*;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.io.File;
import java.util.*;

public class MapEditorScene extends BaseScene {

    private static final double CELL_SIZE = 48.0;

    // ---- Tool modes ----
    private enum Tool { SELECT, RECTANGLE, CIRCLE, TRIANGLE, LINE, PENCIL }
    private enum DragMode { NONE, MOVE_ELEMENT, RESIZE_HANDLE, DRAWING, PENCIL }

    private GameMap map;
    private CampaignRepositories repos;
    private Canvas canvas;
    private Group canvasGroup;
    private double zoom = 1.0;

    private Tool activeTool = Tool.SELECT;
    private DragMode dragMode = DragMode.NONE;
    private int resizeHandleIndex = -1;

    private MapLayer selectedElement = null;
    private MapLayer draftElement = null;

    private double dragStartCanvasX, dragStartCanvasY;
    private double elemOrigPx, elemOrigPy, elemOrigPw, elemOrigPh;
    private double lastPencilX, lastPencilY;
    private final Map<String, double[]> childOrigData = new HashMap<>();

    // UI references
    private TreeView<MapLayer> elementTree;
    private Label activeElementLabel;
    private VBox activeElementSection;
    private ScrollPane canvasScroll;
    private Button finishBtn, editBtn, deleteBtn, colorBtn, imageBtn, upBtn, downBtn;
    private Slider opacitySlider;
    private Label opacityLabel;
    private ComboBox<String> toolComboBox;
    private ComboBox<String> tokenTypeBox;
    private ListView<String> tokenEntityList;
    private final List<MapLayer> multiSelection = new ArrayList<>();

    public MapEditorScene(UiSession uiSession) { super(uiSession); }

    // ==================== BUILD ====================

    @Override
    public Scene build() {
        repos = new CampaignRepositories(uiSession.campaignRoot());
        map = repos.maps().getById(uiSession.getActiveMapId());

        VBox root = new VBox(0);
        root.getStyleClass().add("root");
        root.getChildren().add(backBar(SceneType.ENTITY_LIST));

        if (map == null) {
            root.getChildren().add(body("Map not found."));
            return wrapInScene(root);
        }

        HBox header = new HBox(12);
        header.setPadding(new Insets(8, 20, 4, 20));
        header.setAlignment(Pos.CENTER_LEFT);
        header.getChildren().addAll(
            title("Map Editor: " + map.getName()),
            btn("Save Map", this::saveMap),
            btn("View Map", () -> uiSession.getRouter().goTo(SceneType.MAP_VIEW))
        );
        root.getChildren().add(header);

        SplitPane split = new SplitPane();
        split.setOrientation(javafx.geometry.Orientation.HORIZONTAL);
        split.setDividerPositions(0.22);
        VBox.setVgrow(split, Priority.ALWAYS);

        VBox leftPanel = buildLeftPanel();
        leftPanel.setMinWidth(220);
        leftPanel.setMaxWidth(280);

        double canvasW = map.getWidth() * CELL_SIZE;
        double canvasH = map.getHeight() * CELL_SIZE;
        canvas = new Canvas(canvasW, canvasH);
        canvasGroup = new Group(canvas);
        setupCanvasInteraction();

        ScrollPane canvasScroll = new ScrollPane(canvasGroup);
        canvasScroll.setPannable(false);   // toggled dynamically: pan only when no element is being dragged
        canvasScroll.setStyle("-fx-background-color: #1a1a2e;");
        canvasScroll.setFitToWidth(false);
        canvasScroll.setFitToHeight(false);
        this.canvasScroll = canvasScroll;

        split.getItems().addAll(leftPanel, canvasScroll);
        root.getChildren().add(split);

        renderCanvas();
        return wrapInScene(root);
    }

    // ==================== LEFT PANEL ====================

    private VBox buildLeftPanel() {
        VBox panel = new VBox(8);
        panel.setPadding(new Insets(10));
        panel.setStyle("-fx-background-color: #12122a;");

        panel.getChildren().add(sectionLabel("Tools"));
        panel.getChildren().add(buildToolPalette());

        Separator sep1 = new Separator();
        sep1.setPadding(new Insets(4, 0, 4, 0));
        panel.getChildren().add(sep1);

        // Active element section
        activeElementLabel = new Label("(none)");
        activeElementLabel.setStyle("-fx-text-fill: #c9a84c; -fx-font-size: 12px; -fx-wrap-text: true;");

        opacityLabel = new Label("Opacity: 100%");
        opacityLabel.setStyle("-fx-text-fill: #a89060; -fx-font-size: 11px;");
        opacitySlider = new Slider(0, 100, 100);
        opacitySlider.setMaxWidth(Double.MAX_VALUE);
        opacitySlider.setShowTickMarks(false);
        opacitySlider.valueProperty().addListener((obs, oldV, newV) -> {
            if (selectedElement != null) {
                selectedElement.setOpacity(newV.doubleValue() / 100.0);
                opacityLabel.setText(String.format("Opacity: %d%%", newV.intValue()));
                renderCanvas();
            }
        });

        finishBtn = btn("✔ Finish Element", () -> {
            if (selectedElement != null) {
                selectedElement.setFinalized(true);
            }
            refreshTree();
            renderCanvas();
        });
        finishBtn.setMaxWidth(Double.MAX_VALUE);

        editBtn = btn("✎ Edit Element", () -> {
            if (selectedElement != null) selectedElement.setFinalized(false);
            renderCanvas();
        });
        editBtn.setMaxWidth(Double.MAX_VALUE);

        deleteBtn = dangerBtn("✕ Delete Element", () -> {
            if (selectedElement != null) {
                map.getLayers().remove(selectedElement);
                selectedElement = null;
                refreshTree();
                renderCanvas();
                updateActiveElementUI();
            }
        });
        deleteBtn.setMaxWidth(Double.MAX_VALUE);

        colorBtn = btn("🎨 Change Color", () -> {
            if (selectedElement != null) openColorPicker(selectedElement);
        });
        colorBtn.setMaxWidth(Double.MAX_VALUE);

        imageBtn = btn("📁 Upload Image", () -> {
            if (selectedElement == null) return;
            FileChooser fc = new FileChooser();
            fc.setTitle("Select Image");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("Images", "*.png","*.jpg","*.jpeg","*.gif","*.webp"));
            File chosen = fc.showOpenDialog(null);
            if (chosen != null && uiSession.campaignRoot() != null) {
                try {
                    String rel = ImageStore.copyImage(uiSession.campaignRoot(),
                        "maps/" + map.getId(), selectedElement.getId(), chosen);
                    selectedElement.setImagePath(rel);
                    selectedElement.setFillColor(null);
                    renderCanvas();
                } catch (Exception ex) {
                    styledAlert(Alert.AlertType.ERROR, "Upload failed: " + ex.getMessage()).showAndWait();
                }
            }
        });
        imageBtn.setMaxWidth(Double.MAX_VALUE);

        upBtn = btn("↑ Bring Forward", () -> {
            if (selectedElement != null) { selectedElement.setZOrder(selectedElement.getZOrder() + 1); renderCanvas(); refreshTree(); }
        });
        upBtn.setMaxWidth(Double.MAX_VALUE);

        downBtn = btn("↓ Send Back", () -> {
            if (selectedElement != null) { selectedElement.setZOrder(Math.max(0, selectedElement.getZOrder() - 1)); renderCanvas(); refreshTree(); }
        });
        downBtn.setMaxWidth(Double.MAX_VALUE);

        activeElementSection = new VBox(5,
            sectionLabel("Active Element"),
            activeElementLabel,
            opacityLabel,
            opacitySlider,
            finishBtn,
            editBtn,
            colorBtn,
            imageBtn,
            upBtn,
            downBtn,
            deleteBtn
        );
        activeElementSection.setPadding(new Insets(6, 0, 6, 0));
        panel.getChildren().add(activeElementSection);

        Separator sep2 = new Separator();
        sep2.setPadding(new Insets(4, 0, 4, 0));
        panel.getChildren().add(sep2);

        panel.getChildren().add(sectionLabel("Elements"));
        elementTree = new TreeView<>();
        elementTree.setStyle("-fx-background-color: #0f0f1e;");
        elementTree.setPrefHeight(240);
        elementTree.setCellFactory(tv -> new TreeCell<>() {
            { // instance initializer — wire double-click
                setOnMouseClicked(ev -> {
                    if (ev.getClickCount() == 1 && ev.isControlDown() && getItem() != null) {
                        MapLayer it = getItem();
                        if (multiSelection.contains(it)) multiSelection.remove(it);
                        else multiSelection.add(it);
                        renderCanvas();
                        ev.consume();
                    } else if (ev.getClickCount() == 2 && getItem() != null) {
                        MapLayer it = getItem();
                        TextInputDialog dlg = new TextInputDialog(it.getLabel() != null ? it.getLabel() : "");
                        dlg.setTitle("Rename");
                        dlg.setHeaderText("Rename element:");
                        dlg.setContentText("Name:");
                        dlg.getDialogPane().getStylesheets().add(
                            getClass().getResource("/com/dnd/ui/styles/dnd-theme.css").toExternalForm());
                        dlg.showAndWait().ifPresent(name -> {
                            it.setLabel(name);
                            refreshTree();
                            updateActiveElementUI();
                        });
                    }
                });
            }
            @Override protected void updateItem(MapLayer item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) { setText(null); setGraphic(null); setStyle(""); return; }
                String type = item.getShapeType() != null ? item.getShapeType() : "RECT";
                String lbl  = item.getLabel() != null ? item.getLabel() : "Element";
                setText(lbl + " [" + type + "]");
                setStyle("-fx-text-fill: #d0c5a8;");
            }
        });
        elementTree.getSelectionModel().selectedItemProperty().addListener((obs, old, sel) -> {
            if (sel != null) {
                selectedElement = sel.getValue();
                updateActiveElementUI();
                renderCanvas();
            }
        });
        refreshTree();

        panel.getChildren().add(elementTree);

        Button groupBtn = btn("⛓ Group Selected", () -> {
            if (multiSelection.size() < 2) {
                styledAlert(Alert.AlertType.WARNING, "Select at least 2 elements with Ctrl+Click to group.").showAndWait();
                return;
            }
            MapLayer group = new MapLayer();
            group.setId("group_" + System.currentTimeMillis());
            group.setLabel("Group");
            group.setShapeType("GROUP");
            group.setFillColor(randomColor());
            group.setOpacity(1.0);
            group.setFinalized(true);
            group.setChildren(new ArrayList<>(multiSelection));
            computeGroupBounds(group);
            group.setZOrder(nextZOrder());
            map.getLayers().removeAll(multiSelection);
            map.getLayers().add(group);
            selectedElement = group;
            multiSelection.clear();
            refreshTree();
            updateActiveElementUI();
            renderCanvas();
        });
        groupBtn.setMaxWidth(Double.MAX_VALUE);
        panel.getChildren().add(groupBtn);

        // Token placement section
        Separator sep3 = new Separator();
        sep3.setPadding(new Insets(8, 0, 8, 0));
        panel.getChildren().add(sep3);
        panel.getChildren().add(sectionLabel("Place Tokens"));

        tokenTypeBox = new ComboBox<>();
        tokenTypeBox.getItems().addAll("Player", "NPC", "Monster", "Beast");
        tokenTypeBox.setValue("NPC");
        tokenTypeBox.setStyle("-fx-background-color: #0f0f1e; -fx-text-fill: #d0c5a8;");

        tokenEntityList = new ListView<>();
        tokenEntityList.getStyleClass().add("dnd-list-view");
        tokenEntityList.setPrefHeight(100);

        Runnable refreshEntities = () -> {
            tokenEntityList.getItems().clear();
            switch (tokenTypeBox.getValue()) {
                case "Player"  -> repos.players().list().forEach(p -> tokenEntityList.getItems().add(p.getId() + " | " + p.getName()));
                case "NPC"     -> repos.npcs().list().forEach(n -> tokenEntityList.getItems().add(n.getId() + " | " + n.getName()));
                case "Monster" -> repos.monsters().list().forEach(m -> tokenEntityList.getItems().add(m.getId() + " | " + m.getName()));
                case "Beast"   -> repos.beasts().list().forEach(b -> tokenEntityList.getItems().add(b.getId() + " | " + b.getName()));
            }
        };
        tokenTypeBox.setOnAction(e -> refreshEntities.run());
        refreshEntities.run();

        Label clickHint = body("Select entity, click cell to place");
        clickHint.setStyle("-fx-text-fill: #6a5a3a; -fx-font-size: 11px; -fx-wrap-text: true;");
        panel.getChildren().addAll(tokenTypeBox, tokenEntityList, clickHint);

        // Store references for canvas click
        panel.setUserData(new Object[]{tokenTypeBox, tokenEntityList});
        updateActiveElementUI();
        return panel;
    }

    private ComboBox<String> buildToolPalette() {
        toolComboBox = new ComboBox<>();
        toolComboBox.getItems().addAll(
            "↖  Select",
            "▭  Rectangle",
            "◯  Circle",
            "△  Triangle",
            "╱  Line",
            "✏  Pencil"
        );
        toolComboBox.setValue("↖  Select");
        toolComboBox.setMaxWidth(Double.MAX_VALUE);
        toolComboBox.setStyle("-fx-background-color: #1e1e3a; -fx-text-fill: #d0c5a8; -fx-border-color: #c9a84c;");
        toolComboBox.setOnAction(e -> {
            String v = toolComboBox.getValue();
            if (v == null) return;
            if      (v.contains("Select"))     { activeTool = Tool.SELECT;    canvas.setCursor(Cursor.DEFAULT); }
            else if (v.contains("Rectangle"))  { activeTool = Tool.RECTANGLE; canvas.setCursor(Cursor.CROSSHAIR); }
            else if (v.contains("Circle"))     { activeTool = Tool.CIRCLE;    canvas.setCursor(Cursor.CROSSHAIR); }
            else if (v.contains("Triangle"))   { activeTool = Tool.TRIANGLE;  canvas.setCursor(Cursor.CROSSHAIR); }
            else if (v.contains("Line"))       { activeTool = Tool.LINE;      canvas.setCursor(Cursor.CROSSHAIR); }
            else if (v.contains("Pencil"))     { activeTool = Tool.PENCIL;    canvas.setCursor(Cursor.CROSSHAIR); }
        });
        return toolComboBox;
    }

    private void refreshTree() {
        TreeItem<MapLayer> root = new TreeItem<>(null);
        root.setExpanded(true);
        List<MapLayer> sorted = new ArrayList<>(map.getLayers());
        sorted.sort(Comparator.comparingInt(MapLayer::getZOrder));
        for (MapLayer layer : sorted) {
            TreeItem<MapLayer> item = new TreeItem<>(layer);
            item.setExpanded(true);
            if (layer.getChildren() != null) {
                for (MapLayer child : layer.getChildren()) {
                    item.getChildren().add(new TreeItem<>(child));
                }
            }
            root.getChildren().add(item);
        }
        elementTree.setRoot(root);
        elementTree.setShowRoot(false);
    }

    private void updateActiveElementUI() {
        boolean has = selectedElement != null;
        if (!has) {
            activeElementLabel.setText("(none)");
        } else {
            String name = selectedElement.getLabel() != null ? selectedElement.getLabel() : "Element";
            String type = selectedElement.getShapeType() != null ? selectedElement.getShapeType() : "RECT";
            activeElementLabel.setText(name + " [" + type + "] z=" + selectedElement.getZOrder());
            opacitySlider.setValue(selectedElement.getOpacity() * 100);
            opacityLabel.setText(String.format("Opacity: %d%%", (int)(selectedElement.getOpacity() * 100)));
        }
        finishBtn.setDisable(selectedElement == null);
        editBtn.setDisable(!has);
        deleteBtn.setDisable(!has);
        colorBtn.setDisable(!has);
        imageBtn.setDisable(!has);
        upBtn.setDisable(!has);
        downBtn.setDisable(!has);
        opacitySlider.setDisable(!has);
    }

    // ==================== CANVAS INTERACTION ====================

    private void setupCanvasInteraction() {
        canvas.setOnMousePressed(e -> {
            double mx = e.getX(), my = e.getY();
            dragStartCanvasX = mx; dragStartCanvasY = my;

            switch (activeTool) {
                case SELECT -> handleSelectPress(mx, my, e);
                case RECTANGLE, CIRCLE, TRIANGLE, LINE -> handleShapePress(mx, my);
                case PENCIL -> handlePencilPress(mx, my);
            }
        });

        canvas.setOnMouseDragged(e -> {
            double mx = e.getX(), my = e.getY();
            switch (activeTool) {
                case SELECT -> handleSelectDrag(mx, my);
                case RECTANGLE, CIRCLE, TRIANGLE, LINE -> handleShapeDrag(mx, my);
                case PENCIL -> handlePencilDrag(mx, my);
            }
        });

        canvas.setOnMouseReleased(e -> {
            double mx = e.getX(), my = e.getY();
            switch (activeTool) {
                case SELECT -> { dragMode = DragMode.NONE; canvasScroll.setPannable(false); renderCanvas(); }
                case RECTANGLE, CIRCLE, TRIANGLE, LINE -> handleShapeRelease(mx, my);
                case PENCIL -> handlePencilRelease();
            }
        });

        canvas.setOnMouseClicked(e -> {
            if (Math.abs(e.getX() - dragStartCanvasX) > 5 || Math.abs(e.getY() - dragStartCanvasY) > 5) return;
            if (tokenEntityList == null) return;
            String sel = tokenEntityList.getSelectionModel().getSelectedItem();
            if (sel == null || sel.isBlank()) return;
            int cx = (int)(e.getX() / CELL_SIZE);
            int cy = (int)(e.getY() / CELL_SIZE);
            if (cx < 0 || cx >= map.getWidth() || cy < 0 || cy >= map.getHeight()) return;
            placeToken(cx, cy, sel);
            tokenEntityList.getSelectionModel().clearSelection();
            renderCanvas();
        });

        canvasGroup.setOnScroll(e -> {
            if (selectedElement != null && e.isControlDown()) {
                double delta = e.getDeltaY() > 0 ? 1.05 : 0.95;
                selectedElement.setPw(Math.max(10, selectedElement.getPw() * delta));
                selectedElement.setPh(Math.max(10, selectedElement.getPh() * delta));
                renderCanvas();
            } else if (!e.isControlDown()) {
                double delta = e.getDeltaY() > 0 ? 0.1 : -0.1;
                zoom = Math.max(0.3, Math.min(5.0, zoom + delta));
                canvasGroup.setScaleX(zoom);
                canvasGroup.setScaleY(zoom);
            }
            e.consume();
        });
    }

    // --- SELECT mode ---
    private void handleSelectPress(double mx, double my, javafx.scene.input.MouseEvent e) {
        if (selectedElement != null) {
            int handle = hitTestHandle(selectedElement, mx, my);
            if (handle >= 0) {
                dragMode = DragMode.RESIZE_HANDLE;
                resizeHandleIndex = handle;
                elemOrigPx = selectedElement.getPx(); elemOrigPy = selectedElement.getPy();
                elemOrigPw = selectedElement.getPw(); elemOrigPh = selectedElement.getPh();
                recordChildrenOrig(selectedElement);
                canvasScroll.setPannable(false);
                return;
            }
            if (hitTestElement(selectedElement, mx, my)) {
                dragMode = DragMode.MOVE_ELEMENT;
                dragStartCanvasX = mx; dragStartCanvasY = my;
                elemOrigPx = selectedElement.getPx(); elemOrigPy = selectedElement.getPy();
                elemOrigPw = selectedElement.getPw(); elemOrigPh = selectedElement.getPh();
                recordChildrenOrig(selectedElement);
                canvasScroll.setPannable(false);
                return;
            }
        }
        MapLayer hit = hitTest(mx, my);
        if (hit != null) {
            if (e.isControlDown()) {
                if (multiSelection.contains(hit)) {
                    multiSelection.remove(hit);
                } else {
                    multiSelection.add(hit);
                }
                selectedElement = hit;
                dragMode = DragMode.NONE;
                canvasScroll.setPannable(false);
            } else {
                multiSelection.clear();
                selectedElement = hit;
                dragMode = DragMode.MOVE_ELEMENT;
                dragStartCanvasX = mx; dragStartCanvasY = my;
                elemOrigPx = hit.getPx(); elemOrigPy = hit.getPy();
                elemOrigPw = hit.getPw(); elemOrigPh = hit.getPh();
                recordChildrenOrig(hit);
                canvasScroll.setPannable(false);
            }
        } else {
            if (!e.isControlDown()) multiSelection.clear();
            selectedElement = null;
            dragMode = DragMode.NONE;
            canvasScroll.setPannable(true);
        }
        updateActiveElementUI();
        renderCanvas();
    }

    private void handleSelectDrag(double mx, double my) {
        double dx = mx - dragStartCanvasX, dy = my - dragStartCanvasY;
        switch (dragMode) {
            case MOVE_ELEMENT -> {
                selectedElement.setPx(elemOrigPx + dx);
                selectedElement.setPy(elemOrigPy + dy);
                // Move all children by the same delta so composite stays together
                if (selectedElement.getChildren() != null) {
                    for (MapLayer c : selectedElement.getChildren()) {
                        double[] orig = childOrigData.get(c.getId());
                        if (orig != null) { c.setPx(orig[0] + dx); c.setPy(orig[1] + dy); }
                    }
                }
                renderCanvas();
            }
            case RESIZE_HANDLE -> {
                switch (resizeHandleIndex) {
                    case 0 -> { selectedElement.setPx(elemOrigPx + dx); selectedElement.setPy(elemOrigPy + dy); selectedElement.setPw(Math.max(10, elemOrigPw - dx)); selectedElement.setPh(Math.max(10, elemOrigPh - dy)); }
                    case 1 -> { selectedElement.setPy(elemOrigPy + dy); selectedElement.setPw(Math.max(10, elemOrigPw + dx)); selectedElement.setPh(Math.max(10, elemOrigPh - dy)); }
                    case 2 -> { selectedElement.setPx(elemOrigPx + dx); selectedElement.setPw(Math.max(10, elemOrigPw - dx)); selectedElement.setPh(Math.max(10, elemOrigPh + dy)); }
                    case 3 -> { selectedElement.setPw(Math.max(10, elemOrigPw + dx)); selectedElement.setPh(Math.max(10, elemOrigPh + dy)); }
                }
                scaleChildrenToGroup();
                renderCanvas();
            }
        }
    }

    // --- Shape drawing modes ---
    private void handleShapePress(double mx, double my) {
        draftElement = new MapLayer();
        draftElement.setId("el_" + System.currentTimeMillis());
        draftElement.setLabel(activeTool.name().charAt(0) + activeTool.name().substring(1).toLowerCase());
        draftElement.setFillColor(randomColor());
        draftElement.setOpacity(0.85);
        draftElement.setPx(mx); draftElement.setPy(my);
        draftElement.setPw(1); draftElement.setPh(1);
        switch (activeTool) {
            case RECTANGLE -> draftElement.setShapeType("RECT");
            case CIRCLE    -> draftElement.setShapeType("CIRCLE");
            case TRIANGLE  -> draftElement.setShapeType("TRIANGLE");
            case LINE      -> { draftElement.setShapeType("LINE"); draftElement.setPoints(new ArrayList<>(Arrays.asList(0.0,0.0,1.0,1.0))); }
        }
        dragMode = DragMode.DRAWING;
    }

    private void handleShapeDrag(double mx, double my) {
        if (draftElement == null) return;
        double startX = dragStartCanvasX, startY = dragStartCanvasY;
        double w = mx - startX, h = my - startY;
        switch (draftElement.getShapeType()) {
            case "RECT", "CIRCLE" -> {
                draftElement.setPx(Math.min(startX, mx));
                draftElement.setPy(Math.min(startY, my));
                draftElement.setPw(Math.abs(w));
                draftElement.setPh(Math.abs(h));
            }
            case "TRIANGLE" -> {
                draftElement.setPx(Math.min(startX, mx));
                draftElement.setPy(Math.min(startY, my));
                draftElement.setPw(Math.abs(w));
                draftElement.setPh(Math.abs(h));
                double pw = draftElement.getPw(), ph = draftElement.getPh();
                draftElement.setPoints(new ArrayList<>(Arrays.asList(0.0, ph, pw/2, 0.0, pw, ph)));
            }
            case "LINE" -> {
                draftElement.setPx(startX); draftElement.setPy(startY);
                draftElement.setPw(Math.abs(w) + 1); draftElement.setPh(Math.abs(h) + 1);
                draftElement.setPoints(new ArrayList<>(Arrays.asList(0.0, 0.0, mx - startX, my - startY)));
            }
        }
        renderCanvas();
    }

    private void handleShapeRelease(double mx, double my) {
        handleShapeDrag(mx, my);
        if (draftElement != null && (draftElement.getPw() > 4 || draftElement.getPh() > 4)) {
            draftElement.setZOrder(nextZOrder());
            map.getLayers().add(draftElement);
            selectedElement = draftElement;
            updateActiveElementUI();
            refreshTree();
        }
        draftElement = null;
        dragMode = DragMode.NONE;
        activeTool = Tool.SELECT;
        canvas.setCursor(Cursor.DEFAULT);
        if (toolComboBox != null) toolComboBox.setValue(null);
        renderCanvas();
    }

    // --- Pencil mode ---
    private void handlePencilPress(double mx, double my) {
        draftElement = new MapLayer();
        draftElement.setId("pencil_" + System.currentTimeMillis());
        draftElement.setLabel("Pencil");
        draftElement.setShapeType("PENCIL");
        draftElement.setFillColor(randomColor());
        draftElement.setOpacity(0.9);
        draftElement.setPx(mx); draftElement.setPy(my);
        draftElement.setPw(1); draftElement.setPh(1);
        draftElement.setStrokePoints(new ArrayList<>(Arrays.asList(0.0, 0.0)));
        lastPencilX = mx; lastPencilY = my;
        dragMode = DragMode.PENCIL;
    }

    private void handlePencilDrag(double mx, double my) {
        if (draftElement == null) return;
        double dist = Math.hypot(mx - lastPencilX, my - lastPencilY);
        if (dist >= 4) {
            draftElement.getStrokePoints().add(mx - draftElement.getPx());
            draftElement.getStrokePoints().add(my - draftElement.getPy());
            lastPencilX = mx; lastPencilY = my;
            double minX = draftElement.getStrokePoints().stream().filter((v) -> draftElement.getStrokePoints().indexOf(v) % 2 == 0).mapToDouble(Double::doubleValue).min().orElse(0);
            double minY = draftElement.getStrokePoints().stream().filter((v) -> draftElement.getStrokePoints().indexOf(v) % 2 != 0).mapToDouble(Double::doubleValue).min().orElse(0);
            double maxX = draftElement.getStrokePoints().stream().filter((v) -> draftElement.getStrokePoints().indexOf(v) % 2 == 0).mapToDouble(Double::doubleValue).max().orElse(1);
            double maxY = draftElement.getStrokePoints().stream().filter((v) -> draftElement.getStrokePoints().indexOf(v) % 2 != 0).mapToDouble(Double::doubleValue).max().orElse(1);
            draftElement.setPw(Math.max(1, maxX - minX));
            draftElement.setPh(Math.max(1, maxY - minY));
            renderCanvas();
        }
    }

    private void handlePencilRelease() {
        if (draftElement != null && draftElement.getStrokePoints().size() >= 4) {
            draftElement.setZOrder(nextZOrder());
            map.getLayers().add(draftElement);
            selectedElement = draftElement;
            updateActiveElementUI();
            refreshTree();
        }
        draftElement = null;
        dragMode = DragMode.NONE;
        activeTool = Tool.SELECT;
        canvas.setCursor(Cursor.DEFAULT);
        if (toolComboBox != null) toolComboBox.setValue(null);
        renderCanvas();
    }

    private void recordChildrenOrig(MapLayer el) {
        childOrigData.clear();
        if (el == null || el.getChildren() == null) return;
        for (MapLayer c : el.getChildren()) {
            childOrigData.put(c.getId(), new double[]{c.getPx(), c.getPy(), c.getPw(), c.getPh()});
        }
    }

    private void scaleChildrenToGroup() {
        if (selectedElement == null || selectedElement.getChildren() == null) return;
        if (elemOrigPw <= 0 || elemOrigPh <= 0) return;
        double scaleX = selectedElement.getPw() / elemOrigPw;
        double scaleY = selectedElement.getPh() / elemOrigPh;
        for (MapLayer c : selectedElement.getChildren()) {
            double[] orig = childOrigData.get(c.getId());
            if (orig == null) continue;
            double relX = (orig[0] - elemOrigPx) / elemOrigPw;
            double relY = (orig[1] - elemOrigPy) / elemOrigPh;
            c.setPx(selectedElement.getPx() + relX * selectedElement.getPw());
            c.setPy(selectedElement.getPy() + relY * selectedElement.getPh());
            c.setPw(Math.max(4, orig[2] * scaleX));
            c.setPh(Math.max(4, orig[3] * scaleY));
        }
    }

    // ==================== HIT TESTING ====================

    private MapLayer hitTest(double mx, double my) {
        List<MapLayer> sorted = new ArrayList<>(map.getLayers());
        sorted.sort((a, b) -> Integer.compare(b.getZOrder(), a.getZOrder()));
        for (MapLayer el : sorted) {
            if (hitTestElement(el, mx, my)) return el;
        }
        return null;
    }

    private boolean hitTestElement(MapLayer el, double mx, double my) {
        if (el.getChildren() != null) {
            for (MapLayer child : el.getChildren()) {
                if (hitTestElement(child, mx, my)) return true;
            }
        }
        double epx = effectivePx(el), epy = effectivePy(el), epw = effectivePw(el), eph = effectivePh(el);
        return mx >= epx && mx <= epx + epw && my >= epy && my <= epy + eph;
    }

    private int hitTestHandle(MapLayer el, double mx, double my) {
        double hs = 10;
        double epx = effectivePx(el), epy = effectivePy(el), epw = effectivePw(el), eph = effectivePh(el);
        double[][] corners = {
            {epx, epy}, {epx + epw, epy}, {epx, epy + eph}, {epx + epw, epy + eph}
        };
        for (int i = 0; i < 4; i++) {
            if (Math.abs(mx - corners[i][0]) <= hs && Math.abs(my - corners[i][1]) <= hs) return i;
        }
        return -1;
    }

    // ==================== RENDERING ====================

    private void renderCanvas() {
        GraphicsContext gc = canvas.getGraphicsContext2D();
        double cw = canvas.getWidth(), ch = canvas.getHeight();
        gc.clearRect(0, 0, cw, ch);

        // Background
        gc.setFill(Color.web("#1a1a1a"));
        gc.fillRect(0, 0, cw, ch);

        // Map layers
        if (map.getLayers() != null) {
            List<MapLayer> sorted = new ArrayList<>(map.getLayers());
            sorted.sort(Comparator.comparingInt(MapLayer::getZOrder));
            for (MapLayer layer : sorted) drawElement(gc, layer);
        }

        // Draft element being drawn
        if (draftElement != null) drawElement(gc, draftElement);

        // Grid
        gc.setStroke(Color.web("#ffffff15"));
        gc.setLineWidth(0.5);
        gc.setLineDashes();
        for (int x = 0; x <= map.getWidth(); x++)
            gc.strokeLine(x * CELL_SIZE, 0, x * CELL_SIZE, ch);
        for (int y = 0; y <= map.getHeight(); y++)
            gc.strokeLine(0, y * CELL_SIZE, cw, y * CELL_SIZE);

        // Selection handles for primary element
        if (selectedElement != null) drawSelectionHandles(gc, selectedElement);

        // Multi-selection highlight: filled overlay + solid border + corner dots on every selected element
        for (MapLayer ml : multiSelection) {
            double mx2 = effectivePx(ml), my2 = effectivePy(ml), mw = effectivePw(ml), mh = effectivePh(ml);
            // Semi-transparent blue fill
            gc.setFill(Color.web("#4488ff44"));
            gc.fillRect(mx2, my2, mw, mh);
            // Solid bright border
            gc.setStroke(Color.web("#55aaff"));
            gc.setLineWidth(2.5);
            gc.setLineDashes();
            gc.strokeRect(mx2 - 1, my2 - 1, mw + 2, mh + 2);
            // Corner selection dots
            double hs = 7;
            double[][] corners = {
                {mx2 - hs/2, my2 - hs/2}, {mx2 + mw - hs/2, my2 - hs/2},
                {mx2 - hs/2, my2 + mh - hs/2}, {mx2 + mw - hs/2, my2 + mh - hs/2}
            };
            gc.setFill(Color.web("#55aaff"));
            gc.setStroke(Color.WHITE);
            gc.setLineWidth(1);
            for (double[] c : corners) { gc.fillRect(c[0], c[1], hs, hs); gc.strokeRect(c[0], c[1], hs, hs); }
        }
        // Re-draw gold handles on top for the primary selected element if it's also in multi-selection
        if (selectedElement != null && multiSelection.contains(selectedElement)) {
            drawSelectionHandles(gc, selectedElement);
        }
    }

    private void drawElement(GraphicsContext gc, MapLayer el) {
        gc.save();
        double opacity = el.getOpacity();
        if (opacity <= 0) opacity = 1.0;
        gc.setGlobalAlpha(opacity);

        double epx = effectivePx(el), epy = effectivePy(el), epw = effectivePw(el), eph = effectivePh(el);
        String st = el.getShapeType() != null ? el.getShapeType() : "RECT";
        Image img = null;
        if (el.getImagePath() != null && uiSession.campaignRoot() != null) {
            img = ImageStore.load(uiSession.campaignRoot(), el.getImagePath());
        }

        if ("GROUP".equals(st)) {
            if (img != null) {
                List<MapLayer> kids = el.getChildren() != null ? el.getChildren() : List.of();
                if (kids.isEmpty()) {
                    gc.save();
                    gc.beginPath();
                    gc.rect(epx, epy, epw, eph);
                    gc.clip();
                    gc.drawImage(img, epx, epy, epw, eph);
                    gc.restore();
                } else {
                    for (MapLayer child : kids) {
                        double cx = effectivePx(child), cy = effectivePy(child);
                        double cw = effectivePw(child), ch = effectivePh(child);
                        String cst = child.getShapeType() != null ? child.getShapeType() : "RECT";
                        gc.save();
                        applyShapeClip(gc, cst, child, cx, cy, cw, ch);
                        gc.drawImage(img, epx, epy, epw, eph);
                        gc.restore();
                    }
                }
            } else {
                gc.setFill(Color.web("#ffffff11"));
                gc.setStroke(Color.web("#c9a84c66"));
                gc.setLineWidth(1);
                gc.setLineDashes(4, 4);
                gc.fillRect(epx, epy, epw, eph);
                gc.strokeRect(epx, epy, epw, eph);
                gc.setLineDashes();
            }
            if (el.getChildren() != null) {
                for (MapLayer child : el.getChildren()) drawElement(gc, child);
            }
        } else {
            if (img != null) {
                gc.save();
                applyShapeClip(gc, st, el, epx, epy, epw, eph);
                gc.drawImage(img, epx, epy, epw, eph);
                gc.restore();
            } else {
                Color fill = el.getFillColor() != null ? Color.web(el.getFillColor()) : Color.web("#888888");
                gc.setFill(fill);
                switch (st) {
                    case "RECT" -> gc.fillRect(epx, epy, epw, eph);
                    case "CIRCLE" -> gc.fillOval(epx, epy, epw, eph);
                    case "TRIANGLE" -> {
                        if (el.getPoints() != null && el.getPoints().size() >= 6) {
                            double[] xs = {epx + el.getPoints().get(0), epx + el.getPoints().get(2), epx + el.getPoints().get(4)};
                            double[] ys = {epy + el.getPoints().get(1), epy + el.getPoints().get(3), epy + el.getPoints().get(5)};
                            gc.fillPolygon(xs, ys, 3);
                        }
                    }
                    case "LINE" -> {
                        gc.setStroke(fill);
                        gc.setLineWidth(3);
                        if (el.getPoints() != null && el.getPoints().size() >= 4) {
                            gc.strokeLine(epx + el.getPoints().get(0), epy + el.getPoints().get(1),
                                          epx + el.getPoints().get(2), epy + el.getPoints().get(3));
                        }
                    }
                    case "PENCIL" -> {
                        if (el.getStrokePoints() != null && el.getStrokePoints().size() >= 4) {
                            gc.setStroke(fill);
                            gc.setLineWidth(2);
                            gc.beginPath();
                            gc.moveTo(epx + el.getStrokePoints().get(0), epy + el.getStrokePoints().get(1));
                            for (int i = 2; i < el.getStrokePoints().size() - 1; i += 2) {
                                gc.lineTo(epx + el.getStrokePoints().get(i), epy + el.getStrokePoints().get(i + 1));
                            }
                            gc.stroke();
                        }
                    }
                    case "TOKEN" -> {
                        gc.setFill(fill);
                        gc.fillOval(epx, epy, epw, eph);
                        gc.setStroke(fill.brighter());
                        gc.setLineWidth(2);
                        gc.strokeOval(epx, epy, epw, eph);
                        String lbl = el.getLabel() != null && !el.getLabel().isBlank()
                            ? el.getLabel().substring(0, Math.min(2, el.getLabel().length())).toUpperCase()
                            : "?";
                        gc.setFill(Color.WHITE);
                        gc.setFont(javafx.scene.text.Font.font("Georgia", javafx.scene.text.FontWeight.BOLD, Math.min(epw, eph) * 0.35));
                        gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
                        gc.setTextBaseline(javafx.geometry.VPos.CENTER);
                        gc.fillText(lbl, epx + epw / 2, epy + eph / 2);
                    }
                }
            }
            if (el.getChildren() != null) {
                for (MapLayer child : el.getChildren()) drawElement(gc, child);
            }
        }

        gc.restore();
    }

    private void applyShapeClip(GraphicsContext gc, String shapeType, MapLayer el,
                                 double epx, double epy, double epw, double eph) {
        switch (shapeType) {
            case "CIRCLE" -> {
                gc.beginPath();
                gc.arc(epx + epw / 2, epy + eph / 2, epw / 2, eph / 2, 0, 360);
                gc.closePath();
                gc.clip();
            }
            case "TRIANGLE" -> {
                if (el.getPoints() != null && el.getPoints().size() >= 6) {
                    gc.beginPath();
                    gc.moveTo(epx + el.getPoints().get(0), epy + el.getPoints().get(1));
                    gc.lineTo(epx + el.getPoints().get(2), epy + el.getPoints().get(3));
                    gc.lineTo(epx + el.getPoints().get(4), epy + el.getPoints().get(5));
                    gc.closePath();
                    gc.clip();
                }
            }
            case "TOKEN" -> {
                gc.beginPath();
                gc.arc(epx + epw / 2, epy + eph / 2, epw / 2, eph / 2, 0, 360);
                gc.closePath();
                gc.clip();
            }
            default -> {
                gc.beginPath();
                gc.rect(epx, epy, epw, eph);
                gc.closePath();
                gc.clip();
            }
        }
    }

    private void drawSelectionHandles(GraphicsContext gc, MapLayer el) {
        double epx = effectivePx(el), epy = effectivePy(el), epw = effectivePw(el), eph = effectivePh(el);
        gc.setStroke(Color.web("#c9a84c"));
        gc.setLineWidth(1.5);
        gc.setLineDashes(5, 3);
        gc.strokeRect(epx - 1, epy - 1, epw + 2, eph + 2);
        gc.setLineDashes();

        double hs = 8;
        double[][] corners = {
            {epx - hs/2, epy - hs/2},
            {epx + epw - hs/2, epy - hs/2},
            {epx - hs/2, epy + eph - hs/2},
            {epx + epw - hs/2, epy + eph - hs/2}
        };
        gc.setFill(Color.WHITE);
        gc.setStroke(Color.web("#c9a84c"));
        gc.setLineWidth(1);
        for (double[] c : corners) {
            gc.fillRect(c[0], c[1], hs, hs);
            gc.strokeRect(c[0], c[1], hs, hs);
        }
    }

    // ==================== COORDINATE HELPERS ====================

    private double effectivePx(MapLayer el) { return el.getPw() > 0 ? el.getPx() : el.getX() * CELL_SIZE; }
    private double effectivePy(MapLayer el) { return el.getPw() > 0 ? el.getPy() : el.getY() * CELL_SIZE; }
    private double effectivePw(MapLayer el) { return el.getPw() > 0 ? el.getPw() : el.getWidth() * CELL_SIZE; }
    private double effectivePh(MapLayer el) { return el.getPh() > 0 ? el.getPh() : el.getHeight() * CELL_SIZE; }

    // ==================== COLOR PICKER ====================

    private void openColorPicker(MapLayer element) {
        Stage popup = new Stage();
        popup.setTitle("Choose Color");
        popup.initModality(Modality.APPLICATION_MODAL);

        int SIZE = 300;
        Canvas wheel = new Canvas(SIZE, SIZE);
        GraphicsContext wgc = wheel.getGraphicsContext2D();

        double[] chosenHsb = {0.0, 1.0, 1.0};
        double[] chosenAlpha = {1.0};

        Runnable drawWheel = () -> {
            WritableImage wimg = new WritableImage(SIZE, SIZE);
            PixelWriter pw = wimg.getPixelWriter();
            int cx = SIZE/2, cy = SIZE/2, radius = SIZE/2;
            for (int py2 = 0; py2 < SIZE; py2++) {
                for (int px2 = 0; px2 < SIZE; px2++) {
                    double dx = px2 - cx, dy = py2 - cy;
                    double dist = Math.sqrt(dx*dx + dy*dy);
                    if (dist <= radius) {
                        double hue = Math.toDegrees(Math.atan2(dy, dx)) + 180;
                        double sat = dist / radius;
                        Color c = Color.hsb(hue, sat, 1.0, chosenAlpha[0]);
                        pw.setColor(px2, py2, c);
                    } else {
                        pw.setColor(px2, py2, Color.TRANSPARENT);
                    }
                }
            }
            wgc.drawImage(wimg, 0, 0);
        };
        drawWheel.run();

        javafx.scene.shape.Rectangle preview = new javafx.scene.shape.Rectangle(40, 40);
        preview.setFill(Color.hsb(chosenHsb[0], chosenHsb[1], 1.0, chosenAlpha[0]));
        preview.setStroke(Color.web("#c9a84c"));

        wheel.setOnMouseMoved(e -> {
            double dx = e.getX() - SIZE/2.0, dy = e.getY() - SIZE/2.0;
            double dist = Math.sqrt(dx*dx + dy*dy);
            if (dist <= SIZE/2.0) {
                chosenHsb[0] = Math.toDegrees(Math.atan2(dy, dx)) + 180;
                chosenHsb[1] = dist / (SIZE/2.0);
                preview.setFill(Color.hsb(chosenHsb[0], chosenHsb[1], 1.0, chosenAlpha[0]));
            }
        });
        wheel.setOnMouseClicked(e -> {
            double dx = e.getX() - SIZE/2.0, dy = e.getY() - SIZE/2.0;
            double dist = Math.sqrt(dx*dx + dy*dy);
            if (dist <= SIZE/2.0) {
                chosenHsb[0] = Math.toDegrees(Math.atan2(dy, dx)) + 180;
                chosenHsb[1] = dist / (SIZE/2.0);
                preview.setFill(Color.hsb(chosenHsb[0], chosenHsb[1], 1.0, chosenAlpha[0]));
            }
        });

        Slider alphaSlider = new Slider(0, 1, chosenAlpha[0]);
        alphaSlider.setShowTickLabels(true);
        alphaSlider.setShowTickMarks(true);
        Label alphaLabel = new Label("Opacity");
        alphaLabel.setStyle("-fx-text-fill: #d0c5a8;");
        alphaSlider.valueProperty().addListener((obs, oldV, newV) -> {
            chosenAlpha[0] = newV.doubleValue();
            drawWheel.run();
            preview.setFill(Color.hsb(chosenHsb[0], chosenHsb[1], 1.0, chosenAlpha[0]));
        });

        Button applyBtn = new Button("Apply");
        applyBtn.setOnAction(e -> {
            Color c = Color.hsb(chosenHsb[0], chosenHsb[1], 1.0, chosenAlpha[0]);
            element.setFillColor(String.format("#%02x%02x%02x%02x",
                (int)(c.getRed()*255), (int)(c.getGreen()*255),
                (int)(c.getBlue()*255), (int)(c.getOpacity()*255)));
            element.setImagePath(null);
            // If this is a composite group, propagate color to all children too
            if ("GROUP".equals(element.getShapeType()) && element.getChildren() != null) {
                String colorStr = element.getFillColor();
                for (MapLayer child : element.getChildren()) {
                    child.setFillColor(colorStr);
                    child.setImagePath(null);
                }
            }
            renderCanvas();
            popup.close();
        });
        applyBtn.setStyle("-fx-background-color: #2d1b00; -fx-text-fill: #c9a84c; -fx-border-color: #c9a84c;");

        HBox previewRow = new HBox(12, preview, applyBtn);
        previewRow.setAlignment(Pos.CENTER_LEFT);

        VBox popupRoot = new VBox(12, wheel, alphaLabel, alphaSlider, previewRow);
        popupRoot.setPadding(new Insets(16));
        popupRoot.setStyle("-fx-background-color: #1a1a2e;");

        popup.setScene(new javafx.scene.Scene(popupRoot, 340, 440));
        popup.show();
    }

    // ==================== HELPERS ====================

    private int nextZOrder() {
        return map.getLayers().stream().mapToInt(MapLayer::getZOrder).max().orElse(-1) + 1;
    }

    private void computeGroupBounds(MapLayer group) {
        if (group.getChildren() == null || group.getChildren().isEmpty()) return;
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (MapLayer child : group.getChildren()) {
            minX = Math.min(minX, effectivePx(child));
            minY = Math.min(minY, effectivePy(child));
            maxX = Math.max(maxX, effectivePx(child) + effectivePw(child));
            maxY = Math.max(maxY, effectivePy(child) + effectivePh(child));
        }
        group.setPx(minX); group.setPy(minY);
        group.setPw(maxX - minX); group.setPh(maxY - minY);
    }

    private String randomColor() {
        Random rnd = new Random();
        int r = rnd.nextInt(156) + 80, g = rnd.nextInt(156) + 80, b = rnd.nextInt(156) + 80;
        return String.format("#%02x%02x%02xcc", r, g, b);
    }

    private void placeToken(int cx, int cy, String entityItem) {
        String id = entityItem.contains(" | ") ? entityItem.split(" \\| ")[0].trim() : entityItem.trim();
        String type = tokenTypeBox.getValue().toUpperCase();

        String entityName = id;
        String imagePath = null;
        try {
            switch (tokenTypeBox.getValue()) {
                case "Player"  -> { var e = repos.players().getById(id);  if (e != null) { entityName = e.getName(); imagePath = e.getImagePath(); } }
                case "NPC"     -> { var e = repos.npcs().getById(id);     if (e != null) { entityName = e.getName(); imagePath = e.getImagePath(); } }
                case "Monster" -> { var e = repos.monsters().getById(id); if (e != null) { entityName = e.getName(); imagePath = e.getImagePath(); } }
                case "Beast"   -> { var e = repos.beasts().getById(id);   if (e != null) { entityName = e.getName(); imagePath = e.getImagePath(); } }
            }
        } catch (Exception ex) { /* use id as name */ }

        MapLayer token = new MapLayer();
        token.setId("token_" + System.currentTimeMillis());
        token.setLabel(entityName);
        token.setShapeType("TOKEN");
        token.setTokenEntityId(id);
        token.setTokenEntityType(type);
        token.setImagePath(imagePath);
        token.setPx(cx * CELL_SIZE);
        token.setPy(cy * CELL_SIZE);
        token.setPw(CELL_SIZE);
        token.setPh(CELL_SIZE);
        token.setOpacity(1.0);
        token.setZOrder(nextZOrder());
        token.setFinalized(true);
        map.getLayers().add(token);
        selectedElement = token;
        updateActiveElementUI();
        refreshTree();
        renderCanvas();
    }

    private void saveMap() {
        try {
            repos.maps().save(map);
            styledAlert(Alert.AlertType.INFORMATION, "Map saved.").showAndWait();
        } catch (Exception ex) {
            styledAlert(Alert.AlertType.ERROR, "Save failed: " + ex.getMessage()).showAndWait();
        }
    }
}
