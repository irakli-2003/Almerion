package com.dnd.model.world.map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.*;

public class SyntheticCharacterProjectionFixtureTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test public void charactersReceiveOnlyTheirCurrentVisibleCellsAndTokens() throws Exception {
        JsonNode output = SyntheticCharacterProjectionFixture.generate();
        JsonNode recipients = output.path("recipients");
        assertEquals(Set.of("hero-a", "hero-b"), keys(recipients));
        JsonNode a = recipients.path("hero-a");
        JsonNode b = recipients.path("hero-b");
        assertEquals(Set.of("0_0", "1_0", "2_0"), keys(a.path("initial").path("cells")));
        assertEquals(Set.of("0_0", "1_0", "2_0", "3_0"), keys(a.path("moved").path("cells")));
        assertEquals(Set.of("1_0", "2_0", "3_0", "4_0", "5_0"), keys(a.path("rehidden").path("cells")));
        assertEquals(Set.of("7_0", "8_0", "9_0"), keys(b.path("initial").path("cells")));
        assertEquals(Set.of("hero-a", "sentry"), keys(a.path("initial").path("tokens")));
        assertEquals(Set.of("hero-a", "sentry"), keys(a.path("moved").path("tokens")));
        assertEquals(Set.of("hero-a"), keys(a.path("rehidden").path("tokens")));
        assertEquals(Set.of("hero-b"), keys(b.path("initial").path("tokens")));
        assertEquals(b.path("initial"), b.path("moved"));
        assertEquals(b.path("initial"), b.path("rehidden"));
        assertEquals(0, a.path("initial").path("tokens").path("hero-a").path("x").asInt());
        assertEquals(1, a.path("moved").path("tokens").path("hero-a").path("x").asInt());
        assertEquals(3, a.path("rehidden").path("tokens").path("hero-a").path("x").asInt());
        assertEquals(MAPPER.readTree("{\"reset\":false,\"revealed\":[\"3_0\"],\"hidden\":[]}"),
            a.path("moveDelta"));
        assertEquals(MAPPER.readTree("{\"reset\":false,\"revealed\":[\"4_0\",\"5_0\"],\"hidden\":[\"0_0\"]}"),
            a.path("rehideDelta"));
        assertTrue(b.path("moveDelta").isNull());
        assertTrue(b.path("rehideDelta").isNull());
        assertEquals(a.path("moved"), replay(a.path("initial"), a.path("moveDelta"), a.path("moved")));
        assertEquals(a.path("rehidden"), replay(a.path("moved"), a.path("rehideDelta"), a.path("rehidden")));

        for (JsonNode recipient : recipients) {
            for (String stage : new String[] {"initial", "moved", "rehidden"}) {
                JsonNode snapshot = recipient.path(stage);
                assertEquals(Set.of("sceneName", "cells", "tokens"), keys(snapshot));
                assertFalse(snapshot.path("cells").has("6_0"));
                for (JsonNode cell : snapshot.path("cells")) {
                    assertEquals(Set.of("x", "y", "terrain"), keys(cell));
                }
                for (JsonNode token : snapshot.path("tokens")) {
                    assertEquals(Set.of("id", "label", "x", "y"), keys(token));
                }
            }
            String json = MAPPER.writeValueAsString(recipient);
            assertFalse(json.contains("SYNTHETIC_HIDDEN_CELL_MARKER"));
            assertFalse(json.contains("SYNTHETIC_HIDDEN_TOKEN_MARKER"));
            assertFalse(json.contains("SYNTHETIC_GM_METADATA_MARKER"));
        }
    }

    @Test public void outputIsDeterministic() throws Exception {
        assertEquals(MAPPER.writeValueAsString(SyntheticCharacterProjectionFixture.generate()),
            MAPPER.writeValueAsString(SyntheticCharacterProjectionFixture.generate()));
    }

    private Set<String> keys(JsonNode node) {
        Set<String> keys = new HashSet<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private JsonNode replay(JsonNode previous, JsonNode delta, JsonNode next) {
        ObjectNode result = (ObjectNode) previous.deepCopy();
        ObjectNode cells = (ObjectNode) result.path("cells");
        for (JsonNode key : delta.path("hidden")) cells.remove(key.asText());
        for (JsonNode key : delta.path("revealed")) {
            cells.set(key.asText(), next.path("cells").path(key.asText()).deepCopy());
        }
        ObjectNode tokens = (ObjectNode) result.path("tokens");
        for (String id : keys(tokens)) {
            if (!next.path("tokens").has(id)) tokens.remove(id);
        }
        next.path("tokens").fields().forEachRemaining(entry -> tokens.set(entry.getKey(), entry.getValue().deepCopy()));
        return result;
    }
}
