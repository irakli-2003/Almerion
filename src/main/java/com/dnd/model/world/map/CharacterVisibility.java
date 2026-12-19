package com.dnd.model.world.map;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * GM-side visibility calculation. This returns coordinates only, not a player-safe map.
 * The caller must serialize access to the mutable map and recompute after every relevant change.
 *
 * <p>A character sees out to twice its sight range. Out to the range itself everything is sharp;
 * from there the picture fades in {@link #DIM_LEVELS} steps until it is black at double the range.
 * Opaque squares (walls, impassable ground) cast real shadows: a
 * square is visible when any part of it can be reached by a straight line that crosses no other
 * opaque square, so the edge of a shadow cuts squares partway through. A visible wall square is
 * always shown whole. Tokens never hide anything; they only dim the squares behind them. The
 * viewer's own square and the square being looked at never block.</p>
 */
public final class CharacterVisibility {
    public static final int MAX_RADIUS = 64;
    /** A dim of 0 is sharp; this is fully dark. */
    public static final int DIM_LEVELS = 8;
    private static final double[] SAMPLES = {0.17, 0.5, 0.83};

    private CharacterVisibility() {}

    public record Cell(int x, int y) {
        @Override public int hashCode() {
            // The default 31*x+y clusters densely packed grid coordinates.
            return x * 0x9e3779b9 ^ Integer.rotateLeft(y * 0x85ebca6b, 16);
        }
    }

    public record Point(double x, double y) { }

    /** The area hidden behind one opaque square, in cell units, as a closed polygon. */
    public record Shadow(int x, int y, List<Point> points) {
        public Shadow {
            points = List.copyOf(points);
        }
    }

    /**
     * sceneId must change whenever a scene is replaced, even if its map ID is reused.
     * {@code dim} maps every visible square to 0..{@link #DIM_LEVELS}; {@code shadows} are the
     * shadows of the visible opaque squares, nearest first.
     */
    public record View(String sceneId, String mapId, String characterId, Set<Cell> visible,
                       Map<Cell, Integer> dim, List<Shadow> shadows, int range) {
        public View {
            requireId(sceneId, "Scene");
            requireId(mapId, "Map");
            requireId(characterId, "Character token");
            visible = Set.copyOf(visible);
            dim = Map.copyOf(dim);
            shadows = List.copyOf(shadows);
        }
    }

    /** On reset, discard the entire previous view before applying revealed cells. */
    public record Delta(boolean reset, Set<Cell> revealed, Set<Cell> hidden) {
        public Delta {
            revealed = Set.copyOf(revealed);
            hidden = Set.copyOf(hidden);
        }
    }

    /** Uses only what the token itself carries; callers with catalogs pass the range explicitly. */
    public static View calculate(String sceneId, GameMap map, PlayerToken viewer) {
        Objects.requireNonNull(viewer, "viewer");
        return calculate(sceneId, map, viewer, SightRanges.of(map, viewer).range());
    }

    public static View calculate(String sceneId, GameMap map, PlayerToken viewer, int range) {
        requireId(sceneId, "Scene");
        Objects.requireNonNull(map, "map");
        Objects.requireNonNull(viewer, "viewer");
        requireId(map.getId(), "Map");
        requireId(viewer.getInstanceId(), "Character token");
        if (range < 1 || range > MAX_RADIUS) {
            throw new IllegalArgumentException("Sight range must be between 1 and " + MAX_RADIUS + ".");
        }
        int width = map.getWidth(), height = map.getHeight();
        if (width < 1 || height < 1 || width > GameMap.MAX_DIMENSION || height > GameMap.MAX_DIMENSION
                || map.getGrid() == null || map.getGrid().size() != height) {
            throw new IllegalArgumentException("Map grid does not match its dimensions.");
        }
        Position origin = viewer.getPosition();
        if (origin == null || !inBounds(origin.getX(), origin.getY(), width, height)) {
            throw new IllegalArgumentException("Viewer is not positioned on this map.");
        }
        boolean[][] wall = new boolean[width][height];
        boolean[][] token = new boolean[width][height];
        int viewerCount = 0;
        for (int y = 0; y < height; y++) {
            List<GridCell> row = map.getGrid().get(y);
            if (row == null || row.size() != width) {
                throw new IllegalArgumentException("Map grid does not match its dimensions.");
            }
            for (int x = 0; x < width; x++) {
                GridCell cell = row.get(x);
                if (cell == null || cell.getOccupants() == null) {
                    throw new IllegalArgumentException("Map grid contains an invalid cell.");
                }
                wall[x][y] = cell.isOpaque();
                token[x][y] = !cell.getOccupants().isEmpty();
                for (MapObject occupant : cell.getOccupants()) {
                    if (occupant instanceof PlayerToken player
                            && viewer.getInstanceId().equals(player.getInstanceId())) {
                        if (player != viewer || x != origin.getX() || y != origin.getY()) {
                            throw new IllegalArgumentException("Viewer identity or position is ambiguous.");
                        }
                        viewerCount++;
                    }
                }
            }
        }
        if (viewerCount != 1) throw new IllegalArgumentException("Viewer must occupy exactly one cell.");

        int ox = origin.getX(), oy = origin.getY();
        double vx = ox + 0.5, vy = oy + 0.5;
        double reach = 2.0 * range;
        int reachCells = (int) Math.ceil(reach) + 1;
        Set<Cell> visible = new HashSet<>();
        Map<Cell, Integer> dim = new HashMap<>();
        List<Shadow> shadows = new ArrayList<>();
        List<Double> distances = new ArrayList<>();
        for (int y = Math.max(0, oy - reachCells); y <= Math.min(height - 1, oy + reachCells); y++) {
            for (int x = Math.max(0, ox - reachCells); x <= Math.min(width - 1, ox + reachCells); x++) {
                double distance = Math.hypot(x + 0.5 - vx, y + 0.5 - vy);
                boolean seen = x == ox && y == oy;
                for (int i = 0; !seen && i < SAMPLES.length; i++) {
                    for (int j = 0; !seen && j < SAMPLES.length; j++) {
                        double px = x + SAMPLES[i], py = y + SAMPLES[j];
                        if (Math.hypot(px - vx, py - vy) > reach) continue;
                        seen = clear(wall, width, height, ox, oy, vx, vy, px, py, x, y);
                    }
                }
                if (!seen) continue;
                Cell cell = new Cell(x, y);
                visible.add(cell);
                int level = dimOf(distance, range);
                if (!(x == ox && y == oy)) {
                    level = Math.max(level, behindToken(token, ox, oy, vx, vy, x, y));
                }
                dim.put(cell, level);
                if (wall[x][y] && !(x == ox && y == oy)) {
                    shadows.add(shadow(x, y, vx, vy, reach + 3));
                    distances.add(distance);
                }
            }
        }
        Integer[] order = new Integer[shadows.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> Double.compare(distances.get(a), distances.get(b)));
        List<Shadow> sorted = new ArrayList<>(order.length);
        for (int index : order) sorted.add(shadows.get(index));
        return new View(sceneId, map.getId(), viewer.getInstanceId(), visible, dim, sorted, range);
    }

    public static Delta difference(View previous, View current) {
        Objects.requireNonNull(current, "current");
        boolean reset = previous == null || !previous.sceneId().equals(current.sceneId())
            || !previous.mapId().equals(current.mapId()) || !previous.characterId().equals(current.characterId());
        Set<Cell> revealed = new HashSet<>(current.visible());
        Set<Cell> hidden = new HashSet<>();
        if (!reset) {
            revealed.removeAll(previous.visible());
            hidden.addAll(previous.visible());
            hidden.removeAll(current.visible());
        }
        return new Delta(reset, revealed, hidden);
    }

    /**
     * Tokens do not hide what is behind them, they only blur it: along the line to the cell centre,
     * the first token crossed makes the cell behind it as dim as a cell that many squares past the
     * sight range (1 for the next square, up to {@link #DIM_LEVELS}). 0 when nothing is in the way.
     */
    private static int behindToken(boolean[][] token, int ox, int oy, double vx, double vy, int tx, int ty) {
        double px = tx + 0.5, py = ty + 0.5;
        double dx = px - vx, dy = py - vy;
        int stepX = (int) Math.signum(dx), stepY = (int) Math.signum(dy);
        double deltaX = dx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dx);
        double deltaY = dy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dy);
        double maxX = dx == 0 ? Double.POSITIVE_INFINITY : ((stepX > 0 ? ox + 1 : ox) - vx) / dx;
        double maxY = dy == 0 ? Double.POSITIVE_INFINITY : ((stepY > 0 ? oy + 1 : oy) - vy) / dy;
        int cx = ox, cy = oy;
        int guard = Math.abs(tx - ox) + Math.abs(ty - oy) + 4;
        while ((cx != tx || cy != ty) && guard-- > 0) {
            if (maxX < maxY) { cx += stepX; maxX += deltaX; }
            else { cy += stepY; maxY += deltaY; }
            if (cx == tx && cy == ty) return 0;
            if (cx < 0 || cy < 0 || cx >= token.length || cy >= token[0].length) return 0;
            if (token[cx][cy]) {
                double behind = Math.hypot(px - (cx + 0.5), py - (cy + 0.5));
                return (int) Math.min(DIM_LEVELS, Math.max(1, Math.ceil(behind)));
            }
        }
        return 0;
    }

    static int dimOf(double distance, int range) {
        if (distance <= range) return 0;
        return (int) Math.min(DIM_LEVELS, Math.ceil(DIM_LEVELS * (distance - range) / range));
    }

    private static boolean inBounds(int x, int y, int width, int height) {
        return x >= 0 && y >= 0 && x < width && y < height;
    }

    /**
     * Whether the straight line from the viewer to {@code (px, py)} crosses no opaque square other
     * than the viewer's and the target's. A line through the exact corner of two squares is
     * stopped only when both of them are opaque.
     */
    private static boolean clear(boolean[][] opaque, int width, int height, int ox, int oy,
                                 double vx, double vy, double px, double py, int tx, int ty) {
        double dx = px - vx, dy = py - vy;
        int stepX = (int) Math.signum(dx), stepY = (int) Math.signum(dy);
        double deltaX = dx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dx);
        double deltaY = dy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / dy);
        double maxX = dx == 0 ? Double.POSITIVE_INFINITY : ((stepX > 0 ? ox + 1 : ox) - vx) / dx;
        double maxY = dy == 0 ? Double.POSITIVE_INFINITY : ((stepY > 0 ? oy + 1 : oy) - vy) / dy;
        int cx = ox, cy = oy;
        int guard = Math.abs(tx - ox) + Math.abs(ty - oy) + 4;
        while ((cx != tx || cy != ty) && guard-- > 0) {
            if (Math.abs(maxX - maxY) < 1e-9) {
                boolean a = inBounds(cx + stepX, cy, width, height) && opaque[cx + stepX][cy];
                boolean b = inBounds(cx, cy + stepY, width, height) && opaque[cx][cy + stepY];
                if (a && b) return false;
                cx += stepX;
                cy += stepY;
                maxX += deltaX;
                maxY += deltaY;
            } else if (maxX < maxY) {
                cx += stepX;
                maxX += deltaX;
            } else {
                cy += stepY;
                maxY += deltaY;
            }
            if (!inBounds(cx, cy, width, height)) return false;
            if ((cx != tx || cy != ty) && opaque[cx][cy]) return false;
        }
        return cx == tx && cy == ty;
    }

    /**
     * The region behind one square as seen from the viewer: the square's far edges joined to the
     * same corners pushed out along the viewer's lines of sight. The square itself is not covered.
     */
    private static Shadow shadow(int x, int y, double vx, double vy, double length) {
        double[][] corners = {{x, y}, {x + 1, y}, {x + 1, y + 1}, {x, y + 1}};
        // Edge i runs corner i -> i+1; it faces the viewer when the viewer is on its outer side.
        boolean[] facing = new boolean[4];
        for (int i = 0; i < 4; i++) {
            double[] a = corners[i], b = corners[(i + 1) % 4];
            double cross = (b[0] - a[0]) * (vy - a[1]) - (b[1] - a[1]) * (vx - a[0]);
            facing[i] = cross < 0;
        }
        int start = -1;
        for (int i = 0; i < 4; i++) {
            if (facing[i] && !facing[(i + 1) % 4]) { start = (i + 1) % 4; break; }
        }
        List<Point> far = new ArrayList<>();
        if (start < 0) {
            for (double[] c : corners) far.add(new Point(c[0], c[1]));
        } else {
            int i = start;
            far.add(new Point(corners[i][0], corners[i][1]));
            while (!facing[i]) {
                i = (i + 1) % 4;
                far.add(new Point(corners[i][0], corners[i][1]));
            }
        }
        List<Point> polygon = new ArrayList<>(far);
        for (int i = far.size() - 1; i >= 0; i--) {
            Point c = far.get(i);
            double dx = c.x() - vx, dy = c.y() - vy;
            double scale = length / Math.max(1e-6, Math.hypot(dx, dy));
            polygon.add(new Point(round(vx + dx * scale), round(vy + dy * scale)));
        }
        return new Shadow(x, y, polygon);
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static void requireId(String id, String label) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException(label + " ID is required.");
    }
}
