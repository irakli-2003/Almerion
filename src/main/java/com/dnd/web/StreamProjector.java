package com.dnd.web;

import com.dnd.model.world.map.CharacterVisibility;
import com.dnd.web.CompanionWorld.Cell;
import com.dnd.web.CompanionWorld.Frame;
import com.dnd.web.CompanionWorld.Token;
import com.dnd.web.CompanionWorld.View;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Turns successive views of one character into the stream contract: a snapshot, then small
 * ordered deltas. A map change starts a new stream id; a view that becomes unavailable sends a
 * status and the next frame starts over with a snapshot.
 */
final class StreamProjector {
    static final int MAX_DELTA_ENTRIES = 4096;
    static final int CELL_SIZE = 48;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** One SSE event. */
    record Event(String name, ObjectNode data) { }

    private final ObjectMapper json;
    private String streamId;
    private long seq;
    private String mapKey;
    private String unavailable;
    private Map<Long, Cell> cells = Map.of();
    private Map<String, ObjectNode> tokens = Map.of();
    private ArrayNode shadows;
    private ObjectNode turn;
    private final Map<String, String> tokenIds = new HashMap<>();

    StreamProjector(ObjectMapper json) { this.json = json; }

    /** Events that bring the client from what it has to {@code view}; empty when nothing changed. */
    List<Event> next(View view) {
        if (view instanceof CompanionWorld.Unavailable u) {
            if (u.reason().equals(unavailable)) return List.of();
            unavailable = u.reason();
            mapKey = null;
            if (streamId == null) newStream();
            ObjectNode data = header();
            data.put("state", "unavailable");
            data.put("reason", u.reason());
            return List.of(new Event("status", data));
        }
        Frame frame = (Frame) view;
        if (frame.width() > CompanionWorld.MAX_CELLS_PER_SIDE || frame.height() > CompanionWorld.MAX_CELLS_PER_SIDE)
            return next(new CompanionWorld.Unavailable("map_too_large"));
        if (frame.tokens().size() > CompanionWorld.MAX_VISIBLE_TOKENS)
            return next(new CompanionWorld.Unavailable("too_many_tokens"));
        unavailable = null;
        Map<Long, Cell> nextCells = new LinkedHashMap<>();
        for (Cell c : frame.cells()) nextCells.put(key(c.x(), c.y()), c);
        if (!frame.mapKey().equals(mapKey)) {
            newStream();
            tokenIds.clear();
            mapKey = frame.mapKey();
            return List.of(snapshot(frame, nextCells));
        }
        Map<String, ObjectNode> nextTokens = tokens(frame);
        ArrayNode reveal = json.createArrayNode();
        ArrayNode hide = json.createArrayNode();
        ArrayNode upsert = json.createArrayNode();
        ArrayNode remove = json.createArrayNode();
        nextCells.forEach((k, c) -> { if (!c.equals(cells.get(k))) reveal.add(cell(c)); });
        cells.forEach((k, c) -> {
            if (!nextCells.containsKey(k)) hide.add(json.createObjectNode().put("x", c.x()).put("y", c.y()));
        });
        nextTokens.forEach((id, t) -> { if (!t.equals(tokens.get(id))) upsert.add(t); });
        tokens.keySet().forEach(id -> { if (!nextTokens.containsKey(id)) remove.add(id); });
        ArrayNode nextShadows = shadows(frame);
        boolean shadowsChanged = !nextShadows.equals(shadows);
        ObjectNode nextTurn = turn(frame);
        boolean turnChanged = !nextTurn.equals(turn);
        int entries = reveal.size() + hide.size() + upsert.size() + remove.size() + (shadowsChanged ? 1 : 0)
            + (turnChanged ? 1 : 0);
        if (entries == 0) return List.of();
        if (entries > MAX_DELTA_ENTRIES) return List.of(snapshot(frame, nextCells));
        cells = nextCells;
        tokens = nextTokens;
        shadows = nextShadows;
        turn = nextTurn;
        ObjectNode data = header();
        data.set("reveal", reveal);
        data.set("hide", hide);
        data.set("upsert", upsert);
        data.set("remove", remove);
        if (shadowsChanged) data.set("shadows", nextShadows);
        if (turnChanged) data.set("turn", nextTurn);
        return List.of(new Event("delta", data));
    }

    private Event snapshot(Frame frame, Map<Long, Cell> nextCells) {
        cells = nextCells;
        tokens = tokens(frame);
        shadows = shadows(frame);
        turn = turn(frame);
        ObjectNode data = header();
        data.putObject("map").put("name", frame.mapName()).put("width", frame.width())
            .put("height", frame.height()).put("cellSize", CELL_SIZE);
        ArrayNode cellArray = data.putArray("cells");
        nextCells.values().forEach(c -> cellArray.add(cell(c)));
        ArrayNode tokenArray = data.putArray("tokens");
        tokens.values().forEach(tokenArray::add);
        data.set("shadows", shadows);
        data.set("turn", turn);
        return new Event("snapshot", data);
    }

    /** {@code range} is a flat [x1, y1, x2, y2, ...] list of squares. */
    private ObjectNode turn(Frame frame) {
        CompanionWorld.Turn t = frame.turn();
        ObjectNode node = json.createObjectNode().put("yours", t.yours());
        ArrayNode range = node.putArray("range");
        for (CompanionWorld.Square s : t.range()) range.add(s.x()).add(s.y());
        if (t.highlight() == null) node.putNull("highlight");
        else node.putObject("highlight").put("x", t.highlight().x()).put("y", t.highlight().y())
            .put("width", t.highlight().width()).put("height", t.highlight().height());
        return node;
    }

    /** Each shadow is a flat [x1, y1, x2, y2, ...] list in cell units. */
    private ArrayNode shadows(Frame frame) {
        ArrayNode out = json.createArrayNode();
        for (CharacterVisibility.Shadow s : frame.shadows()) {
            ArrayNode polygon = out.addArray();
            for (CharacterVisibility.Point p : s.points()) polygon.add(p.x()).add(p.y());
        }
        return out;
    }

    private Map<String, ObjectNode> tokens(Frame frame) {
        Map<String, ObjectNode> out = new LinkedHashMap<>();
        for (Token t : frame.tokens()) {
            String id = tokenIds.computeIfAbsent(t.id(), ignored -> "t" + (tokenIds.size() + 1));
            if (out.containsKey(id)) continue;
            out.put(id, json.createObjectNode().put("id", id).put("label", truncate(t.label(), 64))
                .put("x", t.x()).put("y", t.y()).put("kind", t.kind()).put("self", t.self()));
        }
        return out;
    }

    private ObjectNode cell(Cell c) {
        ObjectNode node = json.createObjectNode().put("x", c.x()).put("y", c.y()).put("t", c.terrain()).put("b", c.blocks());
        if (c.dim() > 0) node.put("d", c.dim());
        if (c.art() == null) node.putNull("art"); else node.put("art", c.art());
        return node;
    }

    private ObjectNode header() {
        return json.createObjectNode().put("streamId", streamId).put("seq", ++seq);
    }

    private void newStream() {
        byte[] bytes = new byte[9];
        RANDOM.nextBytes(bytes);
        streamId = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        seq = 0;
    }

    private static long key(int x, int y) { return ((long) x << 32) | (y & 0xffffffffL); }

    static String truncate(String value, int max) {
        String text = Objects.toString(value, "");
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** For tests and the tile endpoint: the public token ids issued so far. */
    List<String> issuedTokenIds() { return new ArrayList<>(tokenIds.values()); }
}
