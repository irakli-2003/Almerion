package com.dnd.model.world.map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import java.util.Set;
import java.util.HashSet;

import static org.junit.Assert.*;

public class SyntheticVisibilityFixtureTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test public void syntheticSnapshotsFollowRealVisibilityAndOnlyChangeTheMovedToken() throws Exception {
        JsonNode fixture = MAPPER.readTree(MAPPER.writeValueAsString(SyntheticVisibilityFixture.generate()));
        JsonNode initial = fixture.path("initial");
        JsonNode moved = fixture.path("moved");
        assertEquals("Synthetic ruins", initial.path("sceneName").asText());
        assertEquals(Set.of("sceneName", "cells", "tokens"), keys(initial));
        assertEquals(Set.of("sceneName", "cells", "tokens"), keys(moved));
        assertEquals(Set.of("0_0", "1_0", "2_0"), keys(initial.path("cells")));
        assertFalse(initial.path("cells").has("3_0"));
        assertFalse(initial.path("cells").has("0_1"));
        assertEquals(Set.of("0_0", "1_0", "2_0", "3_0"), keys(moved.path("cells")));
        assertEquals(initial.path("cells").path("0_0"), moved.path("cells").path("0_0"));
        assertEquals(initial.path("cells").path("1_0"), moved.path("cells").path("1_0"));
        assertEquals(initial.path("cells").path("2_0"), moved.path("cells").path("2_0"));
        assertEquals(MAPPER.readTree("{\"x\":3,\"y\":0,\"terrain\":\"Stone\"}"), moved.path("cells").path("3_0"));
        assertEquals(MAPPER.readTree("{\"id\":\"hero-a\",\"label\":\"Amber\",\"x\":0,\"y\":0}"),
            initial.path("tokens").path("hero-a"));
        assertEquals(MAPPER.readTree("{\"id\":\"hero-a\",\"label\":\"Amber\",\"x\":1,\"y\":0}"),
            moved.path("tokens").path("hero-a"));
        assertEquals(Set.of("hero-a"), keys(initial.path("tokens")));
        assertEquals(Set.of("hero-a"), keys(moved.path("tokens")));
        assertEquals(MAPPER.readTree("{\"reset\":true,\"revealed\":[\"0_0\",\"1_0\",\"2_0\"],\"hidden\":[]}"),
            fixture.path("initialDelta"));
        assertEquals(MAPPER.readTree("{\"reset\":false,\"revealed\":[\"3_0\"],\"hidden\":[]}"),
            fixture.path("moveDelta"));
        for (JsonNode cell : moved.path("cells")) {
            assertEquals(Set.of("x", "y", "terrain"), keys(cell));
            assertTrue(cell.path("x").asInt() >= 0 && cell.path("x").asInt() < 4);
            assertTrue(cell.path("y").asInt() >= 0 && cell.path("y").asInt() < 4);
            assertFalse(cell.path("terrain").asText().isBlank());
        }
        ObjectNode replay = (ObjectNode) initial.deepCopy();
        ObjectNode replayCells = (ObjectNode) replay.path("cells");
        for (JsonNode key : fixture.path("moveDelta").path("hidden")) replayCells.remove(key.asText());
        for (JsonNode key : fixture.path("moveDelta").path("revealed")) {
            replayCells.set(key.asText(), moved.path("cells").path(key.asText()).deepCopy());
        }
        ((ObjectNode) replay.path("tokens")).set("hero-a", moved.path("tokens").path("hero-a").deepCopy());
        assertEquals(moved, replay);
    }

    @Test public void outputIsDeterministic() throws Exception {
        assertEquals(MAPPER.writeValueAsString(SyntheticVisibilityFixture.generate()),
            MAPPER.writeValueAsString(SyntheticVisibilityFixture.generate()));
    }

    private Set<String> keys(JsonNode node) {
        Set<String> result = new HashSet<>();
        node.fieldNames().forEachRemaining(result::add);
        return result;
    }
}
