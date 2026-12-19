package com.dnd.model.world.map;

import com.dnd.model.world.map.CharacterVisibility.Cell;
import com.dnd.model.world.map.CharacterVisibility.Delta;
import com.dnd.model.world.map.CharacterVisibilityLifecycle.Change;
import com.dnd.model.world.map.CharacterVisibilityLifecycle.Event;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Synthetic test-only projection assumptions, not an authorization or publication mechanism. */
public final class SyntheticCharacterProjectionFixture {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Comparator<Cell> CELL_ORDER = Comparator.comparingInt(Cell::x).thenComparingInt(Cell::y);
    private static final Cell SECRET_CELL = new Cell(6, 0);
    private static final String SECRET_TERRAIN = "SYNTHETIC_HIDDEN_CELL_MARKER";
    private static final String SECRET_TOKEN = "SYNTHETIC_HIDDEN_TOKEN_MARKER";
    private static final String GM_NOTE = "SYNTHETIC_GM_METADATA_MARKER";

    private record FixtureToken(PlayerToken token, String label, String gmNote) {}

    private SyntheticCharacterProjectionFixture() {}

    public static void main(String[] args) throws Exception {
        System.out.println(MAPPER.writeValueAsString(generate()));
    }

    public static ObjectNode generate() {
        Object lock = new Object();
        synchronized (lock) {
            GameMap map = new GameMap("synthetic-map", "Synthetic ruins", 10, 1);
            for (int x = 0; x < 6; x++) map.getCell(x, 0).setSightBlocking(false);
            PlayerToken a = token("hero-a", 1);
            PlayerToken b = token("hero-b", 1);
            PlayerToken sentry = token("sentry", 1);
            PlayerToken secret = token(SECRET_TOKEN, 1);
            map.placeObject(a, 0, 0);
            map.placeObject(b, 9, 0);
            map.placeObject(sentry, 0, 0);
            map.placeObject(secret, SECRET_CELL.x(), SECRET_CELL.y());
            List<FixtureToken> tokens = List.of(new FixtureToken(a, "Amber", GM_NOTE),
                new FixtureToken(b, "Blue", GM_NOTE), new FixtureToken(sentry, "Sentry", GM_NOTE),
                new FixtureToken(secret, SECRET_TOKEN, GM_NOTE));
            Viewer first = new Viewer(lock, map, a);
            Viewer second = new Viewer(lock, map, b);
            ObjectNode aOutput = MAPPER.createObjectNode();
            ObjectNode bOutput = MAPPER.createObjectNode();
            aOutput.set("initial", snapshot(first.visible, tokens));
            bOutput.set("initial", snapshot(second.visible, tokens));

            map.moveObject(a, 1, 0);
            aOutput.set("moveDelta", first.refresh());
            bOutput.set("moveDelta", second.refresh());
            aOutput.set("moved", snapshot(first.visible, tokens));
            bOutput.set("moved", snapshot(second.visible, tokens));

            map.moveObject(a, 3, 0);
            aOutput.set("rehideDelta", first.refresh());
            bOutput.set("rehideDelta", second.refresh());
            aOutput.set("rehidden", snapshot(first.visible, tokens));
            bOutput.set("rehidden", snapshot(second.visible, tokens));

            ObjectNode recipients = MAPPER.createObjectNode();
            recipients.set("hero-a", aOutput);
            recipients.set("hero-b", bOutput);
            ObjectNode result = MAPPER.createObjectNode();
            result.set("recipients", recipients);
            return result;
        }
    }

    private static PlayerToken token(String id, int radius) {
        PlayerToken token = new PlayerToken();
        token.setInstanceId(id);
        com.dnd.model.character.PlayerCharacter character = new com.dnd.model.character.PlayerCharacter();
        character.setSightRange(radius);
        token.setCharacter(character);
        return token;
    }

    private static final class Viewer {
        private final CharacterVisibilityLifecycle lifecycle;
        private final Set<Cell> visible = new HashSet<>();

        private Viewer(Object lock, GameMap map, PlayerToken token) {
            lifecycle = new CharacterVisibilityLifecycle(lock);
            Delta initial = change(lifecycle.activate("synthetic-scene", map, token)).delta();
            if (!initial.reset()) throw new IllegalStateException("Expected initial reset.");
            visible.addAll(initial.revealed());
        }

        private ObjectNode refresh() {
            Optional<Event> event = lifecycle.refresh();
            if (event.isEmpty()) return null;
            Delta delta = change(event.get()).delta();
            if (delta.reset()) throw new IllegalStateException("Unexpected reset.");
            visible.removeAll(delta.hidden());
            visible.addAll(delta.revealed());
            return delta(delta);
        }
    }

    private static Change change(Event event) {
        if (event instanceof Change change) return change;
        throw new IllegalStateException(((CharacterVisibilityLifecycle.Invalidated) event).reason());
    }

    private static ObjectNode snapshot(Set<Cell> visible, List<FixtureToken> tokens) {
        ObjectNode result = MAPPER.createObjectNode();
        result.put("sceneName", "Synthetic ruins");
        ObjectNode cells = result.putObject("cells");
        visible.stream().sorted(CELL_ORDER).forEach(cell -> {
            ObjectNode entry = cells.putObject(key(cell));
            entry.put("x", cell.x());
            entry.put("y", cell.y());
            entry.put("terrain", cell.equals(SECRET_CELL) ? SECRET_TERRAIN : "Stone");
        });
        ObjectNode projectedTokens = result.putObject("tokens");
        for (FixtureToken item : tokens) {
            Position pos = item.token().getPosition();
            if (!visible.contains(new Cell(pos.getX(), pos.getY()))) continue;
            ObjectNode entry = projectedTokens.putObject(item.token().getInstanceId());
            entry.put("id", item.token().getInstanceId());
            entry.put("label", item.label());
            entry.put("x", pos.getX());
            entry.put("y", pos.getY());
        }
        return result;
    }

    private static ObjectNode delta(Delta delta) {
        ObjectNode result = MAPPER.createObjectNode();
        result.put("reset", delta.reset());
        var revealed = result.putArray("revealed");
        delta.revealed().stream().sorted(CELL_ORDER).map(SyntheticCharacterProjectionFixture::key).forEach(revealed::add);
        var hidden = result.putArray("hidden");
        delta.hidden().stream().sorted(CELL_ORDER).map(SyntheticCharacterProjectionFixture::key).forEach(hidden::add);
        return result;
    }

    private static String key(Cell cell) {
        return cell.x() + "_" + cell.y();
    }
}
