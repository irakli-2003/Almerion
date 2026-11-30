package com.dnd.data;

import com.dnd.data.dto.MapCatalog;
import com.dnd.model.world.map.GameMap;
import com.dnd.model.world.map.MapPin;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Campaign maps have unique location names; templates never enter this repository. */
public class MapRepository extends JsonRepository<GameMap, MapCatalog> {
    private final ObjectMapper mapMapper;
    private final Path mapPath;
    private final Path campaignRoot;

    public record LoadedMap(GameMap map, JsonNode revision) {}

    public static final class MapConflictException extends IllegalStateException {
        public MapConflictException() {
            super("This map changed or was deleted since it was opened. Your edits have not been saved. "
                + "Keep this window open or save a separate copy before reopening the current map.");
        }
    }

    public MapRepository(Path path, ObjectMapper mapper) {
        super(path, mapper, MapCatalog::new, MapCatalog.class,
            MapCatalog::getMaps, MapCatalog::setMaps, GameMap::getId);
        this.mapMapper = mapper;
        this.mapPath = path;
        this.campaignRoot = path.toAbsolutePath().normalize().getParent().getParent();
        if (!LiveMapDrafts.hasOpen(campaignRoot)) {
            try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
                OperationHistory.ensureMapIds(path);
            } catch (java.io.IOException e) {
                throw new DataAccessException("Could not establish stable battle-token identities.", e);
            }
        }
    }

    public void validateName(String name, String exceptId) {
        validateName(name, exceptId, list());
    }

    private static void validateName(String name, String exceptId, List<GameMap> maps) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("A unique map name is required.");
        String key = nameKey(name);
        if (key.isEmpty()) throw new IllegalArgumentException("A unique map name is required.");
        for (GameMap map : maps) {
            if (!Objects.equals(exceptId, map.getId()) && key.equals(nameKey(map.getName()))) {
                throw new IllegalArgumentException("A map with this name already exists. Choose a different location name.");
            }
        }
    }

    private void validate(GameMap map, boolean creating) {
        if (map == null) throw new IllegalArgumentException("Map is required.");
        List<GameMap> maps = list();
        GameMap previous = creating ? null : maps.stream()
            .filter(m -> Objects.equals(m.getId(), map.getId())).findFirst().orElse(null);
        // Old campaigns may already contain duplicate/blank names. Saving their battle state
        // must still work; creating or renaming a map always enforces the new rule.
        if (previous != null && Objects.equals(previous.getName(), map.getName())) return;
        validateName(map.getName(), creating ? null : map.getId(), maps);
        map.setName(map.getName().strip());
    }

    @Override public void add(GameMap map) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) { validate(map, true); super.add(map); }
        }
    }
    @Override public void update(GameMap map) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) { validate(map, false); keepWorldState(map); super.update(map); }
        }
    }
    @Override public void save(GameMap map) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) { validate(map, false); keepWorldState(map); super.save(map); }
        }
    }

    @Override public void updateIfUnchanged(GameMap expected, GameMap replacement) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) { super.updateIfUnchanged(expected, replacement); }
        }
    }

    /** Loads the editable map and its immutable baseline together. */
    public LoadedMap loadForEditing(String id) {
        synchronized (OperationHistory.catalogueLock()) {
            GameMap map = getById(id);
            return map == null ? null : new LoadedMap(map, rawRevision(id));
        }
    }

    /** Applies a rename to the current map instead of writing an older whole-map copy. */
    public void rename(String id, String name) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) {
                GameMap current = getById(id);
                if (current == null) throw new MapConflictException();
                current.setName(name);
                update(current);
            }
        }
    }

    /** Refuses to write an edited map if the same stored map differs from its loaded baseline. */
    public JsonNode saveIfUnchanged(GameMap map, JsonNode revision, boolean worldLayout) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) {
                GameMap stored = getById(map.getId());
                if (stored == null || revision == null || !revision.equals(rawRevision(map.getId()))) {
                    throw new MapConflictException();
                }

                if (worldLayout) {
                    if (!stored.isWorldMap()) throw new MapConflictException();
                    for (MapPin pin : map.getMapLinks()) {
                        if (getById(pin.getMapId()) == null || Objects.equals(pin.getMapId(), map.getId())) {
                            throw new IllegalArgumentException("Choose a map to link to.");
                        }
                    }
                    map.setWorldMap(true);
                    map.setPartyPosition(stored.getPartyPosition());
                    refreshPinNames(map);
                    saveWorldState(map);
                } else {
                    save(map);
                }
                return rawRevision(map.getId());
            }
        }
    }

    /** Saves a separate map without changing the source or its editing baseline. */
    public GameMap saveCopy(GameMap source, String name) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) {
                GameMap copy = mapMapper.convertValue(source, GameMap.class);
                copy.setId(java.util.UUID.randomUUID().toString());
                copy.setName(name);
                if (copy.isWorldMap()) copy.setPartyPosition(null);
                add(copy);
                return copy;
            }
        }
    }

    boolean isCurrent(String id, JsonNode revision) {
        synchronized (OperationHistory.catalogueLock()) {
            return revision != null && revision.equals(rawRevision(id));
        }
    }

    JsonNode saveDraft(GameMap map, JsonNode revision) {
        synchronized (OperationHistory.catalogueLock()) {
            if (!isCurrent(map.getId(), revision)) throw new MapConflictException();
            validate(map, false);
            if (map.isWorldMap()) {
                for (MapPin pin : map.getMapLinks()) {
                    if (getById(pin.getMapId()) == null || Objects.equals(pin.getMapId(), map.getId()))
                        throw new IllegalArgumentException("Choose a map to link to.");
                }
                var names = names();
                if (pinNamesNeedRefresh(map, names))
                    throw new IllegalStateException("Map names changed during save. The draft is retained; try again.");
            }
            try {
                JsonNode catalogue = mapMapper.readTree(mapPath.toFile());
                if (!(catalogue.path("maps") instanceof com.fasterxml.jackson.databind.node.ArrayNode maps))
                    throw new IllegalStateException("Invalid map catalogue.");
                for (int i = 0; i < maps.size(); i++) {
                    if (map.getId().equals(maps.get(i).path("id").asText())) {
                        JsonNode replacement = mapMapper.valueToTree(map);
                        maps.set(i, replacement);
                        OperationHistory.writeCatalogue(mapPath, mapMapper.writeValueAsBytes(catalogue));
                        return replacement.deepCopy();
                    }
                }
                throw new MapConflictException();
            } catch (java.io.IOException error) {
                throw new DataAccessException("Could not save the shared map.", error);
            }
        }
    }

    GameMap saveDraftCopy(GameMap source, String name) {
        synchronized (OperationHistory.catalogueLock()) {
            if (!java.nio.file.Files.isRegularFile(mapPath, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IllegalStateException("The saved map catalogue is missing or inaccessible.");
            GameMap copy = mapMapper.convertValue(source, GameMap.class);
            copy.setId(java.util.UUID.randomUUID().toString());
            copy.setName(name);
            if (copy.isWorldMap()) copy.setPartyPosition(null);
            validate(copy, true);
            try {
                JsonNode catalogue = mapMapper.readTree(mapPath.toFile());
                if (!(catalogue.path("maps") instanceof com.fasterxml.jackson.databind.node.ArrayNode maps))
                    throw new IllegalStateException("Invalid map catalogue.");
                maps.add(mapMapper.valueToTree(copy));
                OperationHistory.writeCatalogue(mapPath, mapMapper.writeValueAsBytes(catalogue));
            } catch (java.io.IOException error) {
                throw new DataAccessException("Could not save the map copy.", error);
            }
            return copy;
        }
    }

    private JsonNode rawRevision(String id) {
        try {
            byte[] data = java.nio.file.Files.readAllBytes(mapPath);
            if (mapMapper.isEnabled(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY))
                return rawRevisionFromTree(id, data);
            try (var parser = mapMapper.getFactory().createParser(data)) {
                if (parser.nextToken() != JsonToken.START_OBJECT)
                    throw new IllegalStateException("Invalid map catalogue.");
                // Reader-backed parsers (e.g. UTF-16) expose character, not byte, offsets.
                if (parser.currentTokenLocation().getByteOffset() < 0)
                    return rawRevisionFromTree(id, data);
                int start = -1, end = -1, matches = 0;
                boolean validMaps = false;
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    String field = parser.currentName();
                    var value = parser.nextToken();
                    if (!"maps".equals(field)) {
                        parser.skipChildren();
                        continue;
                    }
                    validMaps = value == JsonToken.START_ARRAY;
                    start = end = -1;
                    matches = 0;
                    if (!validMaps) {
                        parser.skipChildren();
                        continue;
                    }
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        int candidateStart = Math.toIntExact(parser.currentTokenLocation().getByteOffset());
                        String candidateId = "";
                        if (parser.currentToken() == JsonToken.START_OBJECT) {
                            while (parser.nextToken() != JsonToken.END_OBJECT) {
                                String property = parser.currentName();
                                parser.nextToken();
                                if ("id".equals(property)) {
                                    JsonNode idNode = mapMapper.readTree(parser);
                                    candidateId = idNode.asText();
                                } else {
                                    parser.skipChildren();
                                }
                            }
                        } else {
                            if (parser.currentToken() == JsonToken.VALUE_STRING) parser.getText();
                            parser.skipChildren();
                        }
                        if (id.equals(candidateId)) {
                            matches++;
                            start = candidateStart;
                            end = Math.toIntExact(parser.currentLocation().getByteOffset());
                        }
                    }

                }
                if (!validMaps) throw new IllegalStateException("Invalid map catalogue.");
                if (matches > 1) throw new IllegalStateException("Duplicate map ID: " + id);
                if (matches == 0) throw new MapConflictException();
                return mapMapper.readTree(data, start, end - start);
            }
        } catch (java.io.IOException e) {
            throw new DataAccessException("Could not read the map revision.", e);
        }
    }

    private JsonNode rawRevisionFromTree(String id, byte[] data) throws java.io.IOException {
        JsonNode maps = mapMapper.readTree(data).path("maps");
        if (!maps.isArray()) throw new IllegalStateException("Invalid map catalogue.");
        JsonNode found = null;
        for (JsonNode candidate : maps) {
            if (id.equals(candidate.path("id").asText())) {
                if (found != null) throw new IllegalStateException("Duplicate map ID: " + id);
                found = candidate;
            }
        }
        if (found == null) throw new MapConflictException();
        return found.deepCopy();
    }

    /**
     * World pins, the world flag and the party marker belong to the World Map panel. Battle and
     * terrain editors save whole maps from older in-memory copies, so they must not overwrite them.
     */
    private void keepWorldState(GameMap map) {
        GameMap stored = getById(map.getId());
        if (stored == null) return;
        map.setWorldMap(stored.isWorldMap());
        map.setMapLinks(stored.getMapLinks());
        map.setPartyPosition(stored.getPartyPosition());
    }

    /** Saves a map including its world state; only {@link WorldMaps} should call this. */
    void saveWorldState(GameMap map) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) {
                validate(map, false);
                super.save(map);
            }
        }
    }

    /** Refuses to delete the campaign's last world map and removes pins leading to a deleted map. */
    @Override
    public boolean delete(String id) {
        try (var writer = LiveMapDrafts.beginWrite(campaignRoot)) {
            synchronized (OperationHistory.catalogueLock()) {
                return deleteLocked(id);
            }
        }
    }

    private boolean deleteLocked(String id) {
        GameMap target = id == null ? null : getById(id);
        if (target != null && target.isWorldMap()
            && list().stream().filter(GameMap::isWorldMap).count() <= 1) {
            throw new IllegalStateException("Every campaign needs at least one world map. Create another world map before deleting this one.");
        }
        boolean deleted = super.delete(id);
        if (deleted) {
            for (GameMap map : list()) {
                if (map.getMapLinks().removeIf(pin -> id.equals(pin.getMapId()))) super.save(map);
            }
        }
        return deleted;
    }

    private static String nameKey(String name) {
        return name == null ? "" : Normalizer.normalize(name, Normalizer.Form.NFKC)
            .strip().replaceAll("(?U)\\s+", " ").toLowerCase(Locale.ROOT);
    }

    public void refreshPinNames(GameMap map) {
        refreshPinNames(map, names());
    }

    public void refreshPinNames(GameMap map, java.util.Map<String, String> names) {
        for (var pin : map.getMapLinks()) {
            String name = names.get(pin.getMapId());
            if (name != null && !name.isBlank() && !Objects.equals(name, pin.getName())) pin.setName(name);
        }
    }

    public boolean pinNamesNeedRefresh(GameMap map, java.util.Map<String, String> names) {
        return map.getMapLinks().stream().anyMatch(pin -> {
            String name = names.get(pin.getMapId());
            return name != null && !name.isBlank() && !Objects.equals(name, pin.getName());
        });
    }

    public java.util.Map<String, String> names() {
        var names = new java.util.LinkedHashMap<String, String>();
        for (GameMap target : list()) names.put(target.getId(), target.getName());
        return names;
    }
}
