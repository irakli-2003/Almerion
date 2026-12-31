package com.dnd.web;

import com.dnd.model.world.map.CharacterVisibility;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * An immutable picture of what every assigned character can see right now, published by the app
 * whenever the shared live map changes. It holds only what players may receive: visible cells and
 * the tokens standing in them. GM notes, drawings and hidden squares never enter it.
 */
public record CompanionWorld(Map<String, String> characterNames, Map<String, View> views, Art art) {
    /** With {@link #MAX_VISIBLE_TOKENS} this keeps every snapshot well under the 2 MiB event limit. */
    public static final int MAX_CELLS_PER_SIDE = 128;
    public static final int MAX_VISIBLE_TOKENS = 512;
    /** Shadow polygons per snapshot; the nearest are kept. */
    public static final int MAX_SHADOWS = 1024;
    public static final CompanionWorld EMPTY = new CompanionWorld(Map.of(), Map.of(), Art.NONE);

    public CompanionWorld {
        characterNames = Map.copyOf(characterNames);
        views = Map.copyOf(views);
        Objects.requireNonNull(art);
    }

    /**
     * One visible square. {@code art} versions its picture, or is null when it has none. {@code dim}
     * is 0 when sharp up to {@code CharacterVisibility.DIM_LEVELS} when almost dark.
     */
    public record Cell(int x, int y, String terrain, boolean blocks, String art, int dim) {
        public Cell(int x, int y, String terrain, boolean blocks, String art) {
            this(x, y, terrain, blocks, art, 0);
        }
    }

    /** A token in a visible square. {@code id} is internal and never leaves the server. */
    public record Token(String id, String label, int x, int y, String kind, boolean self) { }

    public sealed interface View permits Frame, Unavailable { }

    /** A rectangle of squares the player whose turn it is points at. */
    public record Area(int x, int y, int width, int height) { }

    /**
     * What the current battle turn means for one viewer. {@code yours} lets them highlight squares, {@code range}
     * holds the visible squares they can still reach, and {@code highlight} (or null) is shown to everyone.
     */
    public record Turn(boolean yours, List<Square> range, Area highlight) {
        public static final Turn NONE = new Turn(false, List.of(), null);

        public Turn { range = List.copyOf(range); }
    }

    public record Square(int x, int y) { }

    /** {@code shadows} are the areas hidden behind visible opaque squares, as polygons in cell units. */
    public record Frame(String mapKey, String mapName, int width, int height, List<Cell> cells, List<Token> tokens,
                        List<CharacterVisibility.Shadow> shadows, Turn turn) implements View {
        public Frame {
            cells = List.copyOf(cells);
            tokens = List.copyOf(tokens);
            shadows = List.copyOf(shadows);
            Objects.requireNonNull(turn);
        }

        public Frame(String mapKey, String mapName, int width, int height, List<Cell> cells, List<Token> tokens) {
            this(mapKey, mapName, width, height, cells, tokens, List.of(), Turn.NONE);
        }

        public Optional<Cell> cell(int x, int y) {
            for (Cell c : cells) if (c.x() == x && c.y() == y) return Optional.of(c);
            return Optional.empty();
        }
    }

    public record Unavailable(String reason) implements View { }

    /** Map art the server may cut per-cell tiles from. */
    public record Art(Path campaignRoot, String mapKey, List<Layer> layers) {
        public static final Art NONE = new Art(null, "", List.of());

        public Art { layers = List.copyOf(layers); }
    }

    /** One background layer in cell units, as the map editor draws it. */
    public record Layer(String imagePath, String fillColor, double x, double y, double width, double height,
                        int zOrder, double opacity) { }

    /** The id players use for a desktop character id, or empty when it can't be expressed safely. */
    public static Optional<String> publicId(String characterId) {
        if (characterId == null || characterId.isEmpty()) return Optional.empty();
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(characterId.getBytes(StandardCharsets.UTF_8));
        return encoded.length() <= 128 ? Optional.of(encoded) : Optional.empty();
    }

    public static Optional<String> characterId(String publicId) {
        if (publicId == null || !publicId.matches("[A-Za-z0-9_-]{1,128}")) return Optional.empty();
        try {
            String id = new String(Base64.getUrlDecoder().decode(publicId), StandardCharsets.UTF_8);
            return publicId(id).filter(publicId::equals).map(ignored -> id);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
