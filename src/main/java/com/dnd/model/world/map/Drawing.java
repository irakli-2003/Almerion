package com.dnd.model.world.map;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;

/**
 * A free-form annotation drawn directly on a {@link GameMap} by the DM (e.g. a highlighted
 * room outline, a marked area of effect, a hand-drawn note) - independent of the {@link
 * MapLayer} background images and the {@link MapObject} tokens placed in {@link GridCell}s.
 *
 * <p>{@link #points} are stored in grid-cell units (not pixels), so the drawing stays correctly
 * positioned regardless of the on-screen cell size used to render it.</p>
 */
public class Drawing {

    /** The kind of shape {@link #points} describes. */
    public enum Type { FREEHAND, LINE, RECTANGLE, OVAL }

    private String id;
    private Type type = Type.FREEHAND;
    private String color = "#c9a84c";
    private double lineWidth = 2.0;
    private boolean filled = false;
    /** Flat list of grid-space coordinates: {@code x0, y0, x1, y1, ...}. */
    private List<Double> points = new ArrayList<>();
    /** Stacking order shared with {@link MapLayer}/{@link MapObjectGroup}; higher draws on top. */
    private int zOrder = 0;
    /**
     * How solid this drawing is, from 0 (invisible) to 1 (fully opaque). Annotations are
     * often meant to sit over the map without hiding it - a shaded room, a marked area of
     * effect - which only works if they can be faded.
     */
    private double opacity = 1.0;
    @JsonIgnore
    private transient volatile GameMap.VisibilityGuard visibilityGuard;
    @JsonIgnore
    private transient List<Double> guardedPoints;
    @JsonIgnore
    private transient List<Double> priorPoints;

    public Drawing() {
    }

    public Drawing(String id, Type type, String color, double lineWidth, boolean filled, List<Double> points) {
        this.id = id;
        this.type = type;
        this.color = color;
        this.lineWidth = lineWidth;
        this.filled = filled;
        this.points = points != null ? points : new ArrayList<>();
    }

    public String getId() { return id; }
    public void setId(String id) { requireMutation(); this.id = id; }

    public Type getType() { return type; }
    public void setType(Type type) { requireMutation(); this.type = type; }

    public String getColor() { return color; }
    public void setColor(String color) { requireMutation(); this.color = color; }

    public double getLineWidth() { return lineWidth; }
    public void setLineWidth(double lineWidth) { requireMutation(); this.lineWidth = lineWidth; }

    public boolean isFilled() { return filled; }
    public void setFilled(boolean filled) { requireMutation(); this.filled = filled; }

    public List<Double> getPoints() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        return guard != null && guard.active() ? guardedPoints : points;
    }
    public void setPoints(List<Double> points) {
        requireMutation();
        GameMap.VisibilityGuard guard = visibilityGuard;
        this.points = points == null ? new ArrayList<>()
            : guard != null && guard.active() ? new ArrayList<>(points) : points;
        if (guard != null && guard.active()) guardedPoints = new PointsView(this.points, guard);
    }

    public int getZOrder() { return zOrder; }
    public void setZOrder(int zOrder) { requireMutation(); this.zOrder = zOrder; }

    public double getOpacity() { return opacity; }

    /** Clamped to 0..1 so a bad value in hand-edited JSON cannot make a drawing undrawable. */
    public void setOpacity(double opacity) { requireMutation(); this.opacity = Math.max(0, Math.min(1, opacity)); }

    synchronized void attachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard != null && visibilityGuard != guard && visibilityGuard.active())
            throw new IllegalStateException("A drawing already belongs to another live map draft.");
        priorPoints = points;
        points = new ArrayList<>(points);
        guardedPoints = new PointsView(points, guard);
        visibilityGuard = guard;
    }

    synchronized void detachVisibilityGuard(GameMap.VisibilityGuard guard, boolean rollback) {
        if (visibilityGuard == guard) {
            if (rollback && priorPoints != null) points = priorPoints;
            priorPoints = null;
            guardedPoints = null;
            visibilityGuard = null;
        }
    }

    void commitAttachment() { priorPoints = null; }

    private void requireMutation() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null) guard.requireMutation();
    }

    private final class PointsView extends AbstractList<Double> {
        private final List<Double> points;
        private final GameMap.VisibilityGuard guard;
        PointsView(List<Double> points, GameMap.VisibilityGuard guard) {
            this.points = points;
            this.guard = guard;
        }
        @Override public Double get(int index) { return points.get(index); }
        @Override public int size() { return points.size(); }
        private void requireCurrent() {
            guard.requireMutation();
            if (guard.active() && Drawing.this.points != points)
                throw new IllegalStateException("Drawing points view has been replaced.");
        }
        @Override public Double set(int index, Double point) {
            requireCurrent();
            return points.set(index, point);
        }
        @Override public void add(int index, Double point) {
            requireCurrent();
            points.add(index, point);
            modCount++;
        }
        @Override public Double remove(int index) {
            requireCurrent();
            Double removed = points.remove(index);
            modCount++;
            return removed;
        }
    }
}
