package com.dnd.data;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Serialises a whole campaign for a live session and rebuilds it on a player's machine.
 *
 * <p>The DM's copy stays the only permanent one. What a player receives is a cache that is
 * rewritten from scratch on every join, so a stale local edit can never masquerade as
 * campaign truth, and nothing a player does propagates back.</p>
 *
 * <p>Each catalog is carried as the same wrapper object the campaign files already use
 * ({@code {"players": [...]}} and so on), which means hydrating is a plain file write and
 * the existing {@link CampaignRepositories} can read the result without knowing it came
 * from a session rather than from disk.</p>
 */
public final class SessionSnapshot {

    /** Where a joined session is cached; wiped and rewritten on each join. */
    private static final Path JOINED_ROOT = AppHome.resolve("data", "joined-sessions");

    /**
     * Every catalog carried in a snapshot: the snapshot key, the file it lives in, and the
     * property name inside that file's wrapper object.
     */
    private static final Map<String, Catalog> CATALOGS = new LinkedHashMap<>();

    static {
        catalog("players", CampaignPaths::playersFile, "players");
        catalog("maps", CampaignPaths::mapsFile, "maps");
        catalog("npcs", CampaignPaths::npcsFile, "npcs");
        catalog("monsters", CampaignPaths::monstersFile, "monsters");
        catalog("beasts", CampaignPaths::beastsFile, "beasts");
        catalog("items", CampaignPaths::itemsFile, "items");
        catalog("spells", CampaignPaths::spellsFile, "spells");
        catalog("classes", CampaignPaths::classesFile, "classes");
        catalog("races", CampaignPaths::racesFile, "races");
        catalog("places", CampaignPaths::placesFile, "places");
        catalog("effects", CampaignPaths::effectsFile, "effects");
        catalog("damageTypes", CampaignPaths::damageTypesFile, "damageTypes");
        catalog("languages", CampaignPaths::languagesFile, "languages");
        catalog("alchemyIngredients", CampaignPaths::alchemyIngredientsFile, "ingredients");
        catalog("books", CampaignPaths::booksFile, "books");
        catalog("dice", CampaignPaths::diceFile, "dice");
    }

    private record Catalog(Function<CampaignPaths, Path> file, String property) {
    }

    private static void catalog(String key, Function<CampaignPaths, Path> file, String property) {
        CATALOGS.put(key, new Catalog(file, property));
    }

    private SessionSnapshot() {
    }

    /** Catalogs players get in full: nothing in them gives the story away. */
    private static final java.util.Set<String> SHARED = java.util.Set.of(
        "players", "classes", "races", "damageTypes", "languages", "dice");
    /**
     * Catalogs players only get the entries of that their characters (or classes and races)
     * refer to, so an unfound artifact or a villain's signature spell stays secret.
     */
    private static final java.util.Set<String> REFERENCED = java.util.Set.of("items", "spells", "effects");

    /**
     * Reads a campaign off disk into the JSON the GM pushes to players.
     *
     * <p>Only what players need is carried: characters, classes, races and the reference
     * lists in full, and items, spells and effects that something they hold refers to. NPCs,
     * monsters, beasts, maps, places, books and ingredients stay on the GM's machine.</p>
     *
     * <p>Files are copied through verbatim rather than round-tripped through the model
     * classes, so a field this build doesn't know about still reaches the players.</p>
     */
    public static String capture(Path campaignRoot, String campaignName) {
        ObjectMapper mapper = JsonMappers.create();
        CampaignPaths paths = new CampaignPaths(campaignRoot);
        ObjectNode root = mapper.createObjectNode();
        root.put("campaign", campaignName);
        var battleTurns = BattleTurns.view(campaignRoot);
        if (battleTurns != null) root.set("battleTurns", mapper.valueToTree(battleTurns));
        root.set("statSchema", mapper.valueToTree(StatSchemas.load(campaignRoot)));
        com.dnd.cloud.CampaignMeta.idOf(campaignRoot).ifPresent(id -> root.put("campaignId", id));

        Map<String, JsonNode> loaded = new LinkedHashMap<>();
        for (Map.Entry<String, Catalog> entry : CATALOGS.entrySet()) {
            if (!SHARED.contains(entry.getKey()) && !REFERENCED.contains(entry.getKey())) continue;
            Catalog catalog = entry.getValue();
            Path file = catalog.file().apply(paths);
            if (!Files.exists(file)) continue;
            try {
                JsonNode wrapper = mapper.readTree(Files.readString(file));
                JsonNode array = wrapper.get(catalog.property());
                if (array != null && array.isArray()) loaded.put(entry.getKey(), stripSecrets(array));
            } catch (IOException e) {
                throw new DataAccessException("Failed to read " + file + " while building the session snapshot", e);
            }
        }

        // Everything the shared catalogs mention, then whatever those entries mention in turn
        // (a sword that casts a spell that applies an effect), until nothing new turns up.
        java.util.Set<String> mentioned = new java.util.HashSet<>();
        for (String key : SHARED) {
            if (loaded.containsKey(key)) collectStrings(loaded.get(key), mentioned);
        }
        Map<String, com.fasterxml.jackson.databind.node.ArrayNode> kept = new LinkedHashMap<>();
        for (String key : REFERENCED) kept.put(key, mapper.createArrayNode());
        java.util.Set<JsonNode> taken = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String key : REFERENCED) {
                JsonNode array = loaded.get(key);
                if (array == null) continue;
                for (JsonNode element : array) {
                    JsonNode id = element.get("id");
                    if (id == null || taken.contains(element) || !mentioned.contains(id.asText())) continue;
                    taken.add(element);
                    kept.get(key).add(element);
                    collectStrings(element, mentioned);
                    grew = true;
                }
            }
        }
        for (String key : CATALOGS.keySet()) {
            if (SHARED.contains(key) && loaded.containsKey(key)) root.set(key, loaded.get(key));
            else if (kept.containsKey(key) && loaded.containsKey(key)) root.set(key, kept.get(key));
        }
        try {
            return mapper.writeValueAsString(root);
        } catch (IOException e) {
            throw new DataAccessException("Failed to serialise the session snapshot", e);
        }
    }

    /**
     * Rebuilds a snapshot into a local campaign directory a player can browse.
     *
     * @return the directory the campaign was written to
     */
    public static Path hydrate(String json, String sessionId) {
        return hydrate(json, sessionId, null);
    }

    /** Update only changed catalogs after a successful initial hydration. */
    public static Path hydrate(String json, String sessionId, String previousJson) {
        ObjectMapper mapper = JsonMappers.create();
        Path root = JOINED_ROOT.resolve(sanitize(sessionId));
        CampaignPaths paths = new CampaignPaths(root);

        JsonNode snapshot;
        JsonNode previous;
        try {
            snapshot = mapper.readTree(json);
            if (snapshot == null || !snapshot.isObject()) throw new IOException("Expected a session snapshot object");
            previous = previousJson == null ? null : mapper.readTree(previousJson);
        } catch (IOException e) {
            throw new DataAccessException("The session data from the GM could not be read", e);
        }

        try (var writer = LiveMapDrafts.beginWrite(root)) {
            if (previous == null) deleteRecursively(root);
            Files.createDirectories(paths.worldDir());
            Files.createDirectories(paths.playersDir());

            for (Map.Entry<String, Catalog> entry : CATALOGS.entrySet()) {
                Catalog catalog = entry.getValue();
                JsonNode array = snapshot.get(entry.getKey());
                if (previous != null && java.util.Objects.equals(array, previous.get(entry.getKey()))) continue;
                ObjectNode wrapper = mapper.createObjectNode();
                // An absent catalog is written as an empty one, so every file the campaign
                // repositories expect exists and a partial snapshot still opens.
                wrapper.set(catalog.property(), array != null && array.isArray() ? array : mapper.createArrayNode());
                Path file = catalog.file().apply(paths);
                Files.createDirectories(file.getParent());
                Files.writeString(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(wrapper));
            }
            if (snapshot.has("statSchema") && (previous == null
                    || !snapshot.get("statSchema").equals(previous.get("statSchema")))) {
                StatSchemas.save(root, mapper.treeToValue(snapshot.get("statSchema"),
                    com.dnd.model.character.stats.StatSchema.class));
            }
        } catch (IOException e) {
            throw new DataAccessException("Failed to write the joined session to " + root, e);
        }
        return root;
    }

    /** Campaign name carried in a snapshot, or a neutral fallback. */
    public static BattleTurns.Hint turnOf(String json, String playerId) {
        if (json == null || playerId == null) return null;
        try {
            var battle = JsonMappers.create().readTree(json).path("battleTurns");
            var remaining = battle.path("distances").path(playerId);
            if (!battle.path("turn").isTextual() || !remaining.isInt() || remaining.asInt() < 0) return null;
            return new BattleTurns.Hint(battle.path("turn").asText(), remaining.asInt());
        } catch (IOException e) {
            throw new DataAccessException("Could not read the battle turn from the session snapshot", e);
        }
    }

    public static String campaignNameOf(String json) {
        try {
            JsonNode node = JsonMappers.create().readTree(json).get("campaign");
            if (node != null && !node.asText().isBlank()) return node.asText();
        } catch (IOException ignored) {
            // A snapshot without a readable name is still perfectly playable.
        }
        return "Live Session";
    }

    /** Registered campaign id carried in a snapshot (see {@code CampaignMeta}), or null. */
    public static String campaignIdOf(String json) {
        try {
            JsonNode node = JsonMappers.create().readTree(json).get("campaignId");
            if (node != null && !node.asText().isBlank()) return node.asText();
        } catch (IOException ignored) {
            // Treated as an unregistered campaign.
        }
        return null;
    }

    /**
     * Removes credential material before a catalog leaves the DM's machine. Character
     * access passwords are the DM's business, and a snapshot goes to every player at the
     * table, so the hashes and salts are dropped rather than broadcast.
     */
    private static JsonNode stripSecrets(JsonNode array) {
        for (JsonNode element : array) {
            if (element instanceof ObjectNode object) {
                object.remove("passwordHash");
                object.remove("passwordSalt");
            }
        }
        return array;
    }

    private static void collectStrings(JsonNode node, java.util.Set<String> out) {
        if (node == null) return;
        if (node.isTextual()) {
            out.add(node.asText());
        } else if (node.isContainerNode()) {
            for (JsonNode child : node) collectStrings(child, out);
        }
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (var walk = Files.walk(path)) {
            for (Path entry : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(entry);
            }
        }
    }

    private static String sanitize(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return "session";
        String cleaned = sessionId.replaceAll("[^A-Za-z0-9_-]+", "-");
        return cleaned.isBlank() ? "session" : cleaned;
    }
}
