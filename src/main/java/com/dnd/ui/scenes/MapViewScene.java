package com.dnd.ui.scenes;

import com.dnd.data.CampaignRepositories;
import com.dnd.model.world.map.*;
import com.dnd.ui.*;
import javafx.geometry.Insets;
import javafx.scene.*;
import javafx.scene.canvas.*;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;

import java.util.Comparator;
import java.util.List;

public class MapViewScene extends BaseScene {

    private static final double CELL_SIZE = 48.0;

    public MapViewScene(UiSession uiSession) { super(uiSession); }

    @Override
    public Scene build() {
        CampaignRepositories repos = new CampaignRepositories(uiSession.campaignRoot());
        GameMap map = repos.maps().getById(uiSession.getActiveMapId());

        VBox root = new VBox(0);
        root.getStyleClass().add("root");
        root.getChildren().add(backBar(uiSession.isDm() ? SceneType.ENTITY_LIST : SceneType.PLAYER_HOME));

        if (map == null) {
            root.getChildren().add(body("Map not found."));
            return wrapInScene(root);
        }

        // Guard: if grid was deserialized empty, rebuild it
        if ((map.getGrid() == null || map.getGrid().isEmpty()) && map.getWidth() > 0 && map.getHeight() > 0) {
            map.rebuildGridIfReady();
        }

        Label titleLabel = title("Map: " + map.getName());
        HBox header = new HBox(12, titleLabel);
        header.setPadding(new Insets(10, 20, 0, 20));
        root.getChildren().add(header);

        double canvasW = map.getWidth() * CELL_SIZE;
        double canvasH = map.getHeight() * CELL_SIZE;
        Canvas canvas = new Canvas(canvasW, canvasH);
        renderMap(canvas, map);

        Label infoLabel = body("");
        canvas.setOnMouseClicked(e -> {
            int cx = (int)(e.getX() / CELL_SIZE);
            int cy = (int)(e.getY() / CELL_SIZE);
            if (cx >= 0 && cx < map.getWidth() && cy >= 0 && cy < map.getHeight()) {
                GridCell cell = map.getCell(cx, cy);
                if (!cell.getOccupants().isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (MapObject obj : cell.getOccupants()) sb.append(obj).append("  ");
                    infoLabel.setText("Cell (" + cx + "," + cy + "): " + sb);
                } else {
                    infoLabel.setText("Cell (" + cx + "," + cy + "): empty");
                }
            }
        });

        ScrollPane scroll = new ScrollPane(new Group(canvas));
        scroll.setStyle("-fx-background-color: #1a1a2e;");
        scroll.setPrefViewportWidth(860);
        scroll.setPrefViewportHeight(500);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        HBox infoBar = new HBox(infoLabel);
        infoBar.setPadding(new Insets(6, 20, 6, 20));
        infoBar.setStyle("-fx-background-color: #0f0f1e;");

        root.getChildren().addAll(scroll, infoBar);
        return wrapInScene(root);
    }

    private void renderMap(Canvas canvas, GameMap map) {
        GraphicsContext gc = canvas.getGraphicsContext2D();

        gc.setFill(Color.web("#1a1a1a"));
        gc.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());

        if (map.getLayers() != null) {
            List<MapLayer> sorted = map.getLayers().stream()
                .sorted(Comparator.comparingInt(MapLayer::getZOrder))
                .toList();
            for (MapLayer layer : sorted) {
                double lx = layer.getPw() > 0 ? layer.getPx() : layer.getX() * CELL_SIZE;
                double ly = layer.getPw() > 0 ? layer.getPy() : layer.getY() * CELL_SIZE;
                double lw = layer.getPw() > 0 ? layer.getPw() : layer.getWidth() * CELL_SIZE;
                double lh = layer.getPh() > 0 ? layer.getPh() : layer.getHeight() * CELL_SIZE;
                if (layer.getImagePath() != null && uiSession.campaignRoot() != null) {
                    Image img = ImageStore.load(uiSession.campaignRoot(), layer.getImagePath());
                    if (img != null) gc.drawImage(img, lx, ly, lw, lh);
                } else if (layer.getFillColor() != null) {
                    gc.setGlobalAlpha(layer.getOpacity());
                    gc.setFill(Color.web(layer.getFillColor()));
                    String st = layer.getShapeType() != null ? layer.getShapeType() : "RECT";
                    switch (st) {
                        case "CIRCLE" -> gc.fillOval(lx, ly, lw, lh);
                        case "TRIANGLE" -> {
                            if (layer.getPoints() != null && layer.getPoints().size() >= 6) {
                                double[] xs = {lx+layer.getPoints().get(0), lx+layer.getPoints().get(2), lx+layer.getPoints().get(4)};
                                double[] ys = {ly+layer.getPoints().get(1), ly+layer.getPoints().get(3), ly+layer.getPoints().get(5)};
                                gc.fillPolygon(xs, ys, 3);
                            }
                        }
                        case "LINE" -> {
                            gc.setStroke(Color.web(layer.getFillColor())); gc.setLineWidth(3);
                            if (layer.getPoints() != null && layer.getPoints().size() >= 4)
                                gc.strokeLine(lx+layer.getPoints().get(0), ly+layer.getPoints().get(1), lx+layer.getPoints().get(2), ly+layer.getPoints().get(3));
                        }
                        case "PENCIL" -> {
                            if (layer.getStrokePoints() != null && layer.getStrokePoints().size() >= 4) {
                                gc.setStroke(Color.web(layer.getFillColor())); gc.setLineWidth(2);
                                gc.beginPath(); gc.moveTo(lx+layer.getStrokePoints().get(0), ly+layer.getStrokePoints().get(1));
                                for (int i = 2; i < layer.getStrokePoints().size()-1; i+=2)
                                    gc.lineTo(lx+layer.getStrokePoints().get(i), ly+layer.getStrokePoints().get(i+1));
                                gc.stroke();
                            }
                        }
                        default -> gc.fillRect(lx, ly, lw, lh);
                    }
                    gc.setGlobalAlpha(1.0);
                }
                if (layer.getChildren() != null) {
                    for (MapLayer child : layer.getChildren()) {
                        double cx2 = child.getPw() > 0 ? child.getPx() : child.getX() * CELL_SIZE;
                        double cy2 = child.getPw() > 0 ? child.getPy() : child.getY() * CELL_SIZE;
                        double cw2 = child.getPw() > 0 ? child.getPw() : child.getWidth() * CELL_SIZE;
                        double ch2 = child.getPh() > 0 ? child.getPh() : child.getHeight() * CELL_SIZE;
                        if (child.getFillColor() != null) {
                            gc.setFill(Color.web(child.getFillColor()));
                            gc.fillRect(cx2, cy2, cw2, ch2);
                        }
                    }
                }
            }
        }

        gc.setStroke(Color.web("#ffffff22"));
        gc.setLineWidth(0.5);
        for (int x = 0; x <= map.getWidth(); x++)
            gc.strokeLine(x * CELL_SIZE, 0, x * CELL_SIZE, map.getHeight() * CELL_SIZE);
        for (int y = 0; y <= map.getHeight(); y++)
            gc.strokeLine(0, y * CELL_SIZE, map.getWidth() * CELL_SIZE, y * CELL_SIZE);

        for (int y = 0; y < map.getHeight(); y++) {
            for (int x = 0; x < map.getWidth(); x++) {
                GridCell cell = map.getCell(x, y);
                if (!cell.isPassable()) {
                    gc.setFill(Color.web("#33333388"));
                    gc.fillRect(x * CELL_SIZE, y * CELL_SIZE, CELL_SIZE, CELL_SIZE);
                }
            }
        }

        for (int y = 0; y < map.getHeight(); y++) {
            for (int x = 0; x < map.getWidth(); x++) {
                GridCell cell = map.getCell(x, y);
                int slot = 0;
                for (MapObject obj : cell.getOccupants()) {
                    drawToken(gc, obj, x, y, slot);
                    slot++;
                }
            }
        }
    }

    private void drawToken(GraphicsContext gc, MapObject obj, int cx, int cy, int slot) {
        double bx = cx * CELL_SIZE + slot * 6;
        double by = cy * CELL_SIZE + slot * 6;
        double size = CELL_SIZE - 8 - slot * 6;
        if (size < 8) return;

        Color tokenColor;
        String label;
        String imgPath = null;

        if (obj instanceof PlayerToken pt) {
            tokenColor = Color.web("#4466aa");
            label = pt.getCharacter() != null ? abbrev(pt.getCharacter().getName()) : "P";
            if (pt.getCharacter() != null) imgPath = pt.getCharacter().getImagePath();
        } else if (obj instanceof NpcToken nt) {
            tokenColor = Color.web("#66aa44");
            label = nt.getNpc() != null ? abbrev(nt.getNpc().getName()) : "N";
            if (nt.getNpc() != null) imgPath = nt.getNpc().getImagePath();
        } else if (obj instanceof MonsterToken mt) {
            tokenColor = Color.web("#aa4444");
            label = mt.getMonster() != null ? abbrev(mt.getMonster().getName()) : "M";
            if (mt.getMonster() != null) imgPath = mt.getMonster().getImagePath();
        } else if (obj instanceof BeastToken bt) {
            tokenColor = Color.web("#aa7744");
            label = "B";
        } else {
            tokenColor = Color.web("#aaaa44");
            label = obj.getSymbol();
        }

        boolean drewImage = false;
        if (imgPath != null && uiSession.campaignRoot() != null) {
            Image img = ImageStore.load(uiSession.campaignRoot(), imgPath);
            if (img != null) {
                gc.save();
                gc.beginPath();
                gc.arc(bx + size / 2, by + size / 2, size / 2, size / 2, 0, 360);
                gc.clip();
                gc.drawImage(img, bx, by, size, size);
                gc.restore();
                drewImage = true;
            }
        }

        if (!drewImage) {
            gc.setFill(tokenColor.deriveColor(0, 1, 0.5, 0.85));
            gc.fillOval(bx, by, size, size);
            gc.setStroke(tokenColor);
            gc.setLineWidth(1.5);
            gc.strokeOval(bx, by, size, size);
            gc.setFill(Color.WHITE);
            gc.setFont(javafx.scene.text.Font.font("Georgia", javafx.scene.text.FontWeight.BOLD, size * 0.4));
            gc.setTextAlign(javafx.scene.text.TextAlignment.CENTER);
            gc.setTextBaseline(javafx.geometry.VPos.CENTER);
            gc.fillText(label, bx + size / 2, by + size / 2);
        }

        gc.setStroke(tokenColor);
        gc.setLineWidth(1.5);
        gc.strokeOval(bx, by, size, size);
    }

    private String abbrev(String name) {
        if (name == null || name.isBlank()) return "?";
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 1) return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase();
        return String.valueOf(parts[0].charAt(0)).toUpperCase() + String.valueOf(parts[1].charAt(0)).toUpperCase();
    }
}
