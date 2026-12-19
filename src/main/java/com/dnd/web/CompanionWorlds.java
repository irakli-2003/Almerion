package com.dnd.web;

import com.dnd.model.world.map.BeastToken;
import com.dnd.model.world.map.CharacterVisibility;
import com.dnd.model.world.map.GameMap;
import com.dnd.model.world.map.GridCell;
import com.dnd.model.world.map.MapActor;
import com.dnd.model.world.map.MapItemToken;
import com.dnd.model.world.map.MapLayer;
import com.dnd.model.world.map.MapObject;
import com.dnd.model.world.map.MonsterToken;
import com.dnd.model.world.map.NpcToken;
import com.dnd.model.world.map.PlayerToken;
import com.dnd.model.world.map.SightRanges;
import com.dnd.model.world.map.TerrainType;
import com.dnd.web.CompanionWorld.Art;
import com.dnd.web.CompanionWorld.Cell;
import com.dnd.web.CompanionWorld.Frame;
import com.dnd.web.CompanionWorld.Layer;
import com.dnd.web.CompanionWorld.Token;
import com.dnd.web.CompanionWorld.Unavailable;
import com.dnd.web.CompanionWorld.View;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes what each assigned character sees on the shared map, using the same line of sight and
 * GM overrides as the desktop preview. Must run where the map may be read (the JavaFX thread for a
 * live draft). Only player character names are shown; other tokens are labelled by kind so a
 * disguised creature's name is not given away.
 */
public final class CompanionWorlds {
    private CompanionWorlds() { }

    /** Works out how far a viewer sees; catalog-aware callers add race, class and item bonuses. */
    @FunctionalInterface
    public interface SightLookup {
        SightRanges.Result of(GameMap map, PlayerToken viewer);
    }

    public static CompanionWorld build(GameMap map, String sceneId, Path campaignRoot,
                                       Map<String, String> characterNames, Collection<String> characterIds) {
        return build(map, sceneId, campaignRoot, characterNames, characterIds, SightRanges::of);
    }

    public static CompanionWorld build(GameMap map, String sceneId, Path campaignRoot,
                                       Map<String, String> characterNames, Collection<String> characterIds,
                                       SightLookup sight) {
        String mapKey = map.getId() + "." + sceneId;
        Art art = new Art(campaignRoot, mapKey, layers(map));
        Map<String, View> views = new LinkedHashMap<>();
        if (map.getWidth() > CompanionWorld.MAX_CELLS_PER_SIDE || map.getHeight() > CompanionWorld.MAX_CELLS_PER_SIDE) {
            for (String id : characterIds) views.put(id, new Unavailable("map_too_large"));
            return new CompanionWorld(characterNames, views, art);
        }
        Map<String, List<PlayerToken>> tokensByCharacter = new HashMap<>();
        for (int y = 0; y < map.getHeight(); y++) {
            for (int x = 0; x < map.getWidth(); x++) {
                for (MapObject o : map.getCell(x, y).getOccupants()) {
                    if (o instanceof PlayerToken p && p.getCharacter() != null && p.getCharacter().getId() != null)
                        tokensByCharacter.computeIfAbsent(p.getCharacter().getId(), k -> new ArrayList<>()).add(p);
                }
            }
        }
        for (String id : characterIds) views.put(id, view(map, sceneId, mapKey, art, tokensByCharacter.get(id), sight));
        return new CompanionWorld(characterNames, views, art);
    }

    private static View view(GameMap map, String sceneId, String mapKey, Art art, List<PlayerToken> tokens,
                             SightLookup lookup) {
        if (tokens == null || tokens.isEmpty()) return new Unavailable("not_on_map");
        if (tokens.size() > 1) return new Unavailable("ambiguous_token");
        PlayerToken viewer = tokens.get(0);
        CharacterVisibility.View sight;
        try {
            sight = CharacterVisibility.calculate(sceneId, map, viewer, lookup.of(map, viewer).range());
        } catch (RuntimeException e) {
            return new Unavailable("sight_unavailable");
        }
        List<Cell> cells = new ArrayList<>();
        List<Token> visibleTokens = new ArrayList<>();
        for (CharacterVisibility.Cell c : sight.visible()) {
            GridCell cell = map.getCell(c.x(), c.y());
            TerrainType terrain = cell.getTerrain() == null ? TerrainType.NORMAL : cell.getTerrain();
            cells.add(new Cell(c.x(), c.y(), terrain.name(), cell.isOpaque(),
                TileRenderer.artVersion(art, c.x(), c.y()), sight.dim().getOrDefault(c, 0)));
            if (sight.dim().getOrDefault(c, 0) >= CharacterVisibility.DIM_LEVELS) continue;
            int index = 0;
            for (MapObject o : cell.getOccupants()) {
                String id = o instanceof MapActor a && a.getInstanceId() != null ? "a:" + a.getInstanceId()
                    : "o:" + c.x() + ":" + c.y() + ":" + index;
                index++;
                visibleTokens.add(new Token(id, label(o), c.x(), c.y(), kind(o), o == viewer));
            }
        }
        cells.sort((a, b) -> a.y() != b.y() ? Integer.compare(a.y(), b.y()) : Integer.compare(a.x(), b.x()));
        List<CharacterVisibility.Shadow> shadows = sight.shadows().size() > CompanionWorld.MAX_SHADOWS
            ? sight.shadows().subList(0, CompanionWorld.MAX_SHADOWS) : sight.shadows();
        return new Frame(mapKey, StreamProjector.truncate(map.getName(), 100), map.getWidth(), map.getHeight(),
            cells, visibleTokens, shadows);
    }

    static String kind(MapObject o) {
        if (o instanceof PlayerToken) return "player";
        if (o instanceof NpcToken) return "npc";
        if (o instanceof MonsterToken) return "monster";
        if (o instanceof BeastToken) return "beast";
        if (o instanceof MapItemToken) return "item";
        return "entity";
    }

    static String label(MapObject o) {
        if (o instanceof PlayerToken p && p.getCharacter() != null && p.getCharacter().getName() != null)
            return StreamProjector.truncate(p.getCharacter().getName(), 64);
        return switch (kind(o)) {
            case "player" -> "Player";
            case "npc" -> "NPC";
            case "monster" -> "Monster";
            case "beast" -> "Beast";
            case "item" -> "Item";
            default -> "Object";
        };
    }

    private static List<Layer> layers(GameMap map) {
        List<Layer> out = new ArrayList<>();
        if (map.getLayers() == null) return out;
        for (MapLayer l : map.getLayers()) {
            if (l == null) continue;
            out.add(new Layer(l.getImagePath(), l.getFillColor(), l.getX(), l.getY(), l.getWidth(), l.getHeight(),
                l.getZOrder(), l.getOpacity()));
        }
        return out;
    }
}
