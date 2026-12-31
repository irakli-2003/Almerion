package com.dnd.data;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Live, player-safe turn hints. GM map data never travels with these. */
public final class BattleTurns {
    public record Hint(String turn, int remaining) { }
    public record View(String turn, int round, Map<String, Integer> distances) {
        public View { distances = Map.copyOf(distances); }
        public Hint forPlayer(String player) {
            Integer count = player == null ? null : distances.get(player);
            return count == null ? null : new Hint(turn, count);
        }
    }
    /** Squares the player whose turn it is points at; it lives only as long as that turn. */
    public record Highlight(String turn, String mapId, int x, int y, int width, int height) { }
    private record Entry(Object source, View view) { }
    private static final Map<Path, Entry> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<Path, Highlight> HIGHLIGHTS = new ConcurrentHashMap<>();
    private static final Map<Object, Runnable> HIGHLIGHT_LISTENERS = new ConcurrentHashMap<>();

    private BattleTurns() { }

    public static View view(Path campaign) {
        Entry entry = campaign == null ? null : ACTIVE.get(key(campaign));
        return entry == null ? null : entry.view();
    }

    public static boolean publish(Path campaign, Object source, View view) {
        Entry next = new Entry(source, view);
        return !next.equals(ACTIVE.put(key(campaign), next));
    }

    public static boolean clear(Path campaign, Object source) {
        Path key = key(campaign);
        Entry current = ACTIVE.get(key);
        return current != null && current.source() == source && ACTIVE.remove(key, current);
    }

    /** The current turn's highlight on this map, or null. */
    public static Highlight highlight(Path campaign, String mapId) {
        View view = view(campaign);
        Highlight mark = view == null ? null : HIGHLIGHTS.get(key(campaign));
        return mark != null && mark.turn().equals(view.turn()) && mark.mapId().equals(mapId) ? mark : null;
    }

    /** Marks squares for the player whose turn it is; false when it isn't their turn. */
    public static boolean highlight(Path campaign, String player, String mapId, int x, int y, int width, int height) {
        View view = playing(campaign, player);
        if (view == null) return false;
        HIGHLIGHTS.put(key(campaign), new Highlight(view.turn(), mapId, x, y, width, height));
        HIGHLIGHT_LISTENERS.values().forEach(Runnable::run);
        return true;
    }

    /** Removes the highlight of the player whose turn it is; false when it isn't their turn. */
    public static boolean clearHighlight(Path campaign, String player) {
        if (playing(campaign, player) == null) return false;
        HIGHLIGHTS.remove(key(campaign));
        HIGHLIGHT_LISTENERS.values().forEach(Runnable::run);
        return true;
    }

    /** {@code listener} may run on any thread. */
    public static void listenHighlights(Object owner, Runnable listener) { HIGHLIGHT_LISTENERS.put(owner, listener); }
    public static void unlistenHighlights(Object owner) { HIGHLIGHT_LISTENERS.remove(owner); }

    private static View playing(Path campaign, String player) {
        View view = view(campaign);
        Hint hint = view == null ? null : view.forPlayer(player);
        return hint != null && hint.remaining() == 0 ? view : null;
    }

    public static String newTurn() { return UUID.randomUUID().toString(); }
    private static Path key(Path campaign) { return campaign.toAbsolutePath().normalize(); }
}
