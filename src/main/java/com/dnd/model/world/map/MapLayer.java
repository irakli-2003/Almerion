package com.dnd.model.world.map;

import com.fasterxml.jackson.annotation.JsonIgnore;

public class MapLayer {
    private String id;
    private String label;
    private String imagePath;
    /** Optional solid fill used when {@link #imagePath} is absent (e.g. a color-only layer). */
    private String fillColor;
    private double x = 0;
    private double y = 0;
    private double width = 10;
    private double height = 10;
    private int zOrder = 0;
    /**
     * How solid this layer is, from 0 (invisible) to 1 (fully opaque). Lets a DM stack a
     * faded overlay - fog, lighting, a sketched-in upper floor - over the map below it.
     */
    private double opacity = 1.0;
    @JsonIgnore
    private transient volatile GameMap.VisibilityGuard visibilityGuard;

    public MapLayer() {}
    public MapLayer(String id, String label, String imagePath,
                    double x, double y, double width, double height, int zOrder) {
        this.id = id; this.label = label; this.imagePath = imagePath;
        this.x = x; this.y = y; this.width = width; this.height = height;
        this.zOrder = zOrder;
    }

    public String getId() { return id; }
    public void setId(String id) { requireVisibilityMutation(); this.id = id; }
    public String getLabel() { return label; }
    public void setLabel(String label) { requireVisibilityMutation(); this.label = label; }
    public String getImagePath() { return imagePath; }
    public void setImagePath(String imagePath) { requireVisibilityMutation(); this.imagePath = imagePath; }
    public String getFillColor() { return fillColor; }
    public void setFillColor(String fillColor) { requireVisibilityMutation(); this.fillColor = fillColor; }
    public double getX() { return x; }
    public void setX(double x) { requireVisibilityMutation(); this.x = x; }
    public double getY() { return y; }
    public void setY(double y) { requireVisibilityMutation(); this.y = y; }
    public double getWidth() { return width; }
    public void setWidth(double width) { requireVisibilityMutation(); this.width = width; }
    public double getHeight() { return height; }
    public void setHeight(double height) { requireVisibilityMutation(); this.height = height; }
    public int getZOrder() { return zOrder; }
    public void setZOrder(int zOrder) { requireVisibilityMutation(); this.zOrder = zOrder; }
    public double getOpacity() { return opacity; }

    /** Clamped to 0..1 so a bad value in hand-edited JSON cannot make a layer undrawable. */
    public void setOpacity(double opacity) { requireVisibilityMutation(); this.opacity = Math.max(0, Math.min(1, opacity)); }

    synchronized void attachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard != null && visibilityGuard != guard && visibilityGuard.active())
            throw new IllegalStateException("A layer already belongs to another live map draft.");
        visibilityGuard = guard;
    }

    synchronized void detachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard == guard) visibilityGuard = null;
    }

    private void requireVisibilityMutation() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null) guard.requireMutation();
    }
}
