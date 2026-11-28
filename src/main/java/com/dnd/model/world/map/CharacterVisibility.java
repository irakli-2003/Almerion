package com.dnd.model.world.map;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * GM-side visibility calculation. This returns coordinates only, not a player-safe map.
 * The caller must serialize access to the mutable map and recompute after every relevant change.
 */
public final class CharacterVisibility {
    public static final int MAX_RADIUS = 64;

    private CharacterVisibility() {}

    public record Cell(int x, int y) {
        @Override public int hashCode() {
            // The default 31*x+y clusters densely packed grid coordinates.
            return x * 0x9e3779b9 ^ Integer.rotateLeft(y * 0x85ebca6b, 16);
        }
    }

    /** Overrides are scoped by the caller to one scene and character. */
    public record Overrides(Set<Cell> reveal, Set<Cell> hide) {
        public Overrides {
            reveal = Set.copyOf(reveal);
            hide = Set.copyOf(hide);
            if (!java.util.Collections.disjoint(reveal, hide)) {
                throw new IllegalArgumentException("A cell cannot be both revealed and hidden.");
            }
        }

        public static Overrides none() {
            return new Overrides(Set.of(), Set.of());
        }
    }

    /** sceneId must change whenever a scene is replaced, even if its map ID is reused. */
    public record View(String sceneId, String mapId, String characterId, Set<Cell> visible) {
        public View {
            requireId(sceneId, "Scene");
            requireId(mapId, "Map");
            requireId(characterId, "Character token");
            visible = Set.copyOf(visible);
        }
    }

    /** On reset, discard the entire previous view before applying revealed cells. */
    public record Delta(boolean reset, Set<Cell> revealed, Set<Cell> hidden) {
        public Delta {
            revealed = Set.copyOf(revealed);
            hidden = Set.copyOf(hidden);
        }
    }

    /** Calculate only for a token explicitly configured by the GM. */
    public static View calculateConfigured(String sceneId, GameMap map, PlayerToken viewer) {
        Objects.requireNonNull(viewer, "viewer");
        CharacterSightSettings settings = viewer.getSightSettings();
        if (settings == null) throw new IllegalStateException("Character sight is not configured.");
        return calculate(sceneId, map, viewer, settings.radius(), new Overrides(settings.reveal(), settings.hide()));
    }

    public static View calculate(String sceneId, GameMap map, PlayerToken viewer,
                                 int radius, Overrides overrides) {
        requireId(sceneId, "Scene");
        Objects.requireNonNull(map, "map");
        Objects.requireNonNull(viewer, "viewer");
        Objects.requireNonNull(overrides, "overrides");
        requireId(map.getId(), "Map");
        requireId(viewer.getInstanceId(), "Character token");
        if (radius < 0 || radius > MAX_RADIUS) {
            throw new IllegalArgumentException("Sight radius must be between 0 and " + MAX_RADIUS + ".");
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
        if (viewerCount != 1 || !Boolean.FALSE.equals(map.getCell(origin.getX(), origin.getY()).getSightBlocking())) {
            throw new IllegalArgumentException("Viewer must occupy one transparent sight-classified cell.");
        }
        validateOverrides(overrides.reveal(), width, height);
        validateOverrides(overrides.hide(), width, height);

        Set<Cell> visible = new HashSet<>();
        int ox = origin.getX(), oy = origin.getY();
        for (int y = Math.max(0, oy - radius); y <= Math.min(height - 1, oy + radius); y++) {
            for (int x = Math.max(0, ox - radius); x <= Math.min(width - 1, ox + radius); x++) {
                if (map.getCell(x, y).getSightBlocking() != null && hasSight(map, ox, oy, x, y)) {
                    visible.add(new Cell(x, y));
                }
            }
        }
        visible.addAll(overrides.reveal());
        visible.removeAll(overrides.hide());
        return new View(sceneId, map.getId(), viewer.getInstanceId(), visible);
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

    private static void validateOverrides(Set<Cell> cells, int width, int height) {
        for (Cell cell : cells) {
            if (!inBounds(cell.x(), cell.y(), width, height)) {
                throw new IllegalArgumentException("Override is outside the map.");
            }
        }
    }

    private static boolean inBounds(int x, int y, int width, int height) {
        return x >= 0 && y >= 0 && x < width && y < height;
    }

    private static boolean blocks(GameMap map, int x, int y) {
        return !Boolean.FALSE.equals(map.getCell(x, y).getSightBlocking());
    }

    // Supercover center-to-center ray: at an exact corner, either adjacent blocker stops sight.
    private static boolean hasSight(GameMap map, int x, int y, int targetX, int targetY) {
        int dx = Math.abs(targetX - x), dy = Math.abs(targetY - y);
        int sx = Integer.compare(targetX, x), sy = Integer.compare(targetY, y);
        int ix = 0, iy = 0;
        while (ix < dx || iy < dy) {
            int decision = (1 + 2 * ix) * dy - (1 + 2 * iy) * dx;
            if (decision == 0) {
                if (blocks(map, x + sx, y) || blocks(map, x, y + sy)) return false;
                x += sx;
                y += sy;
                ix++;
                iy++;
            } else if (decision < 0) {
                x += sx;
                ix++;
            } else {
                y += sy;
                iy++;
            }
            if (x == targetX && y == targetY) return true;
            if (blocks(map, x, y)) return false;
        }
        return true;
    }

    private static void requireId(String id, String label) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException(label + " ID is required.");
    }
}
