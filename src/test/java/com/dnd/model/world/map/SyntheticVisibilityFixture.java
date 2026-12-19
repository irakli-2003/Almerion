package com.dnd.model.world.map;

import com.dnd.model.world.map.CharacterVisibility.Cell;
import com.dnd.model.world.map.CharacterVisibility.Delta;
import com.dnd.model.world.map.CharacterVisibilityLifecycle.Change;
import com.dnd.model.world.map.CharacterVisibilityLifecycle.Event;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

/** Fixed, synthetic test input only; this is not a player projection or publisher. */
public final class SyntheticVisibilityFixture {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Comparator<Cell> CELL_ORDER = Comparator.comparingInt(Cell::x).thenComparingInt(Cell::y);

    private SyntheticVisibilityFixture() {}

    public static void main(String[] args) throws Exception {
        System.out.println(MAPPER.writeValueAsString(generate()));
    }

    public static ObjectNode generate() {
        Object lock = new Object();
        synchronized (lock) {
            GameMap map = new GameMap("synthetic-map", "Synthetic ruins", 6, 1);
            for (int x = 0; x <= 2; x++) map.getCell(x, 0).setSightBlocking(false);
            PlayerToken hero = new PlayerToken();
            hero.setInstanceId("hero-a");
            hero.setCharacter(sighted(1));
            map.placeObject(hero, 0, 0);

            CharacterVisibilityLifecycle lifecycle = new CharacterVisibilityLifecycle(lock);
            Delta initial = requireChange(lifecycle.activate("synthetic-scene", map, hero)).delta();
            if (!initial.reset()) throw new IllegalStateException("Expected an initial visibility reset.");
            Set<Cell> visible = new HashSet<>(initial.revealed());
            ObjectNode initialSnapshot = snapshot(visible, hero);

            map.moveObject(hero, 1, 0);
            Delta moved = requireChange(lifecycle.refresh().orElseThrow(
                () -> new IllegalStateException("Expected a visibility change after moving."))).delta();
            if (moved.reset()) throw new IllegalStateException("Unexpected visibility reset after moving.");
            visible.removeAll(moved.hidden());
            visible.addAll(moved.revealed());

            ObjectNode result = MAPPER.createObjectNode();
            result.set("initial", initialSnapshot);
            result.set("initialDelta", delta(initial));
            result.set("moveDelta", delta(moved));
            result.set("moved", snapshot(visible, hero));
            return result;
        }
    }

    private static com.dnd.model.character.PlayerCharacter sighted(int range) {
        com.dnd.model.character.PlayerCharacter character = new com.dnd.model.character.PlayerCharacter();
        character.setSightRange(range);
        return character;
    }

    private static Change requireChange(Event event) {
        if (event instanceof Change change) return change;
        throw new IllegalStateException("Synthetic visibility was invalidated: "
            + ((CharacterVisibilityLifecycle.Invalidated) event).reason());
    }

    private static ObjectNode snapshot(Set<Cell> visible, PlayerToken hero) {
        ObjectNode snapshot = MAPPER.createObjectNode();
        snapshot.put("sceneName", "Synthetic ruins");
        ObjectNode cells = snapshot.putObject("cells");
        visible.stream().sorted(CELL_ORDER).forEach(cell -> {
            ObjectNode entry = cells.putObject(key(cell));
            entry.put("x", cell.x());
            entry.put("y", cell.y());
            entry.put("terrain", "Stone");
        });
        ObjectNode tokens = snapshot.putObject("tokens");
        Position position = hero.getPosition();
        if (position != null && visible.contains(new Cell(position.getX(), position.getY()))) {
            ObjectNode entry = tokens.putObject("hero-a");
            entry.put("id", "hero-a");
            entry.put("label", "Amber");
            entry.put("x", position.getX());
            entry.put("y", position.getY());
        }
        return snapshot;
    }

    private static ObjectNode delta(Delta delta) {
        ObjectNode result = MAPPER.createObjectNode();
        result.put("reset", delta.reset());
        var revealed = result.putArray("revealed");
        delta.revealed().stream().sorted(CELL_ORDER).map(SyntheticVisibilityFixture::key).forEach(revealed::add);
        var hidden = result.putArray("hidden");
        delta.hidden().stream().sorted(CELL_ORDER).map(SyntheticVisibilityFixture::key).forEach(hidden::add);
        return result;
    }

    private static String key(Cell cell) {
        return cell.x() + "_" + cell.y();
    }
}
