package com.dnd.model.world.map;

import java.util.ArrayList;
import java.util.List;

public class MapLayer {
    // --- Existing fields (backward compat) ---
    private String id;
    private String label;
    private String imagePath;
    private double x = 0;
    private double y = 0;
    private double width = 10;
    private double height = 10;
    private int zOrder = 0;

    // --- New fields ---
    private String shapeType = "RECT";
    private String fillColor;
    private double px = 0;
    private double py = 0;
    private double pw = 0;
    private double ph = 0;
    private List<Double> points = new ArrayList<>();
    private List<Double> strokePoints = new ArrayList<>();
    private double opacity = 1.0;
    private List<MapLayer> children = new ArrayList<>();
    private boolean finalized = false;
    private String tokenEntityId;
    private String tokenEntityType;

    public MapLayer() {}
    public MapLayer(String id, String label, String imagePath,
                    double x, double y, double width, double height, int zOrder) {
        this.id = id; this.label = label; this.imagePath = imagePath;
        this.x = x; this.y = y; this.width = width; this.height = height;
        this.zOrder = zOrder;
    }

    // --- Existing getters/setters ---
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = label; }
    public String getImagePath() { return imagePath; }
    public void setImagePath(String imagePath) { this.imagePath = imagePath; }
    public double getX() { return x; }
    public void setX(double x) { this.x = x; }
    public double getY() { return y; }
    public void setY(double y) { this.y = y; }
    public double getWidth() { return width; }
    public void setWidth(double width) { this.width = width; }
    public double getHeight() { return height; }
    public void setHeight(double height) { this.height = height; }
    public int getZOrder() { return zOrder; }
    public void setZOrder(int zOrder) { this.zOrder = zOrder; }

    // --- New getters/setters ---
    public String getShapeType() { return shapeType; }
    public void setShapeType(String shapeType) { this.shapeType = shapeType; }
    public String getFillColor() { return fillColor; }
    public void setFillColor(String fillColor) { this.fillColor = fillColor; }
    public double getPx() { return px; }
    public void setPx(double px) { this.px = px; }
    public double getPy() { return py; }
    public void setPy(double py) { this.py = py; }
    public double getPw() { return pw; }
    public void setPw(double pw) { this.pw = pw; }
    public double getPh() { return ph; }
    public void setPh(double ph) { this.ph = ph; }
    public List<Double> getPoints() { return points; }
    public void setPoints(List<Double> points) { this.points = points; }
    public List<Double> getStrokePoints() { return strokePoints; }
    public void setStrokePoints(List<Double> strokePoints) { this.strokePoints = strokePoints; }
    public double getOpacity() { return opacity; }
    public void setOpacity(double opacity) { this.opacity = opacity; }
    public List<MapLayer> getChildren() { return children; }
    public void setChildren(List<MapLayer> children) { this.children = children; }
    public boolean isFinalized() { return finalized; }
    public void setFinalized(boolean finalized) { this.finalized = finalized; }
    public String getTokenEntityId() { return tokenEntityId; }
    public void setTokenEntityId(String tokenEntityId) { this.tokenEntityId = tokenEntityId; }
    public String getTokenEntityType() { return tokenEntityType; }
    public void setTokenEntityType(String tokenEntityType) { this.tokenEntityType = tokenEntityType; }
}
