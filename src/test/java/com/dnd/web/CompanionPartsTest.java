package com.dnd.web;

import com.dnd.data.BattleTurns;
import com.dnd.data.CampaignRepositories;
import com.dnd.model.character.PlayerCharacter;
import com.dnd.model.world.map.CharacterVisibility;
import com.dnd.model.world.map.GameMap;
import com.dnd.model.world.map.MonsterToken;
import com.dnd.model.world.map.PlayerToken;
import com.dnd.web.CompanionFixtures.MemoryStore;
import com.dnd.web.CompanionWorld.Cell;
import com.dnd.web.CompanionWorld.Frame;
import com.dnd.web.CompanionWorld.Token;
import com.dnd.web.CompanionWorld.Unavailable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.dnd.web.CompanionFixtures.JSON;
import static org.junit.Assert.*;

public class CompanionPartsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    // ── Projection from the real map model ──────────────────────────────────

    @Test
    public void worldContainsOnlyWhatEachCharacterSees() {
        GameMap map = new GameMap("map1", "Synthetic keep", 6, 2);
        map.getCell(0, 1).setPassable(false);
        PlayerToken aria = player("pc-1", "Aria", "tok-aria");
        aria.getCharacter().setSightRange(1);
        map.placeObject(aria, 0, 0);
        MonsterToken near = new MonsterToken();
        near.setInstanceId("goblin-near");
        map.placeObject(near, 1, 0);
        MonsterToken hidden = new MonsterToken();
        hidden.setInstanceId("goblin-hidden");
        map.placeObject(hidden, 5, 0);

        CompanionWorld world = CompanionWorlds.build(map, "scene", temp.getRoot().toPath(),
            Map.of("pc-1", "Aria", "pc-2", "Bram"), List.of("pc-1", "pc-2"));
        Frame frame = (Frame) world.views().get("pc-1");
        assertTrue(frame.cell(1, 0).isPresent());
        assertTrue(frame.cell(5, 0).isEmpty());
        assertTrue(frame.cell(0, 1).orElseThrow().blocks());
        assertFalse(frame.cell(0, 0).orElseThrow().blocks());
        assertEquals(Set.of("Aria", "Monster"), Set.copyOf(frame.tokens().stream().map(Token::label).toList()));
        Token self = frame.tokens().stream().filter(Token::self).findFirst().orElseThrow();
        assertEquals("Aria", self.label());
        assertEquals("player", self.kind());
        assertEquals("monster", frame.tokens().stream().filter(t -> !t.self()).findFirst().orElseThrow().kind());
        assertFalse(frame.tokens().stream().anyMatch(t -> t.x() == 5));
        assertEquals(new Unavailable("not_on_map"), world.views().get("pc-2"));

        PlayerToken twin = player("pc-1", "Aria", "tok-twin");
        map.placeObject(twin, 2, 1);
        assertEquals(new Unavailable("ambiguous_token"), CompanionWorlds.build(map, "scene", temp.getRoot().toPath(),
            Map.of("pc-1", "Aria"), List.of("pc-1")).views().get("pc-1"));
    }

    @Test
    public void framesCarryDimLevelsAndShadows() {
        GameMap map = new GameMap("map1", "Hall", 9, 1);
        PlayerToken aria = player("pc-1", "Aria", "tok-aria");
        aria.getCharacter().setSightRange(2);
        map.placeObject(aria, 0, 0);
        MonsterToken far = new MonsterToken();
        far.setInstanceId("goblin-far");
        map.placeObject(far, 4, 0);
        Path root = temp.getRoot().toPath();
        Frame open = (Frame) CompanionWorlds.build(map, "scene", root, Map.of("pc-1", "Aria"), List.of("pc-1"))
            .views().get("pc-1");
        assertEquals(Set.of(0, 1, 2, 3, 4), Set.copyOf(open.cells().stream().map(Cell::x).toList()));
        assertEquals(0, open.cell(2, 0).orElseThrow().dim());
        assertTrue(open.cell(3, 0).orElseThrow().dim() > 0);
        assertEquals(CharacterVisibility.DIM_LEVELS, open.cell(4, 0).orElseThrow().dim());
        assertFalse("a fully dark square shows no token", open.tokens().stream().anyMatch(t -> t.x() == 4));
        assertTrue("tokens cast no shadow", open.shadows().isEmpty());

        map.getCell(1, 0).setPassable(false);
        Frame walled = (Frame) CompanionWorlds.build(map, "scene", root, Map.of("pc-1", "Aria"), List.of("pc-1"))
            .views().get("pc-1");
        assertEquals(Set.of(0, 1), Set.copyOf(walled.cells().stream().map(Cell::x).toList()));
        assertTrue(walled.cell(1, 0).orElseThrow().blocks());
        assertEquals(1, walled.shadows().size());
        assertEquals(1, walled.shadows().get(0).x());
        assertFalse(walled.shadows().get(0).points().isEmpty());
    }

    @Test
    public void onlyTheCurrentPlayerGetsARangeAndItStaysInsideWhatTheySee() {
        GameMap map = new GameMap("map1", "Hall", 9, 3);
        PlayerToken aria = player("pc-1", "Aria", "tok-aria");
        aria.getCharacter().setSightRange(2);
        PlayerToken bram = player("pc-2", "Bram", "tok-bram");
        map.placeObject(aria, 0, 1);
        map.placeObject(bram, 0, 0);
        map.getCell(1, 1).setPassable(false);
        Path root = temp.getRoot().toPath();
        Object battle = new Object();
        BattleTurns.publish(root, battle, new BattleTurns.View("turn-1", 1, Map.of("pc-1", 0, "pc-2", 1)));
        try {
            assertFalse("a battle on another map gives no turn here", frame(map, root, "pc-1").turn().yours());
            map.setInitiativePosition(new GameMap.InitiativePosition("tok-aria", 1));
            assertTrue(BattleTurns.highlight(root, "pc-1", "map1", 3, 1, 2, 1));
            assertFalse("only the current player may point", BattleTurns.highlight(root, "pc-2", "map1", 0, 0, 1, 1));

            Frame mine = frame(map, root, "pc-1");
            assertTrue(mine.turn().yours());
            assertFalse(mine.turn().range().isEmpty());
            for (CompanionWorld.Square s : mine.turn().range()) {
                assertTrue("unseen square " + s, mine.cell(s.x(), s.y()).isPresent());
                assertTrue("dark square " + s, mine.cell(s.x(), s.y()).orElseThrow().dim() < CharacterVisibility.DIM_LEVELS);
                assertNotEquals("wall", new CompanionWorld.Square(1, 1), s);
            }
            Frame other = frame(map, root, "pc-2");
            assertFalse(other.turn().yours());
            assertTrue(other.turn().range().isEmpty());
            assertEquals("everyone sees the highlight", new CompanionWorld.Area(3, 1, 2, 1), other.turn().highlight());

            BattleTurns.publish(root, battle, new BattleTurns.View("turn-2", 1, Map.of("pc-1", 1, "pc-2", 0)));
            assertNull("the next turn starts clean", frame(map, root, "pc-1").turn().highlight());
        } finally {
            BattleTurns.clear(root, battle);
        }
    }

    private static Frame frame(GameMap map, Path root, String id) {
        return (Frame) CompanionWorlds.build(map, "scene", root, Map.of("pc-1", "Aria", "pc-2", "Bram"),
            List.of("pc-1", "pc-2")).views().get(id);
    }

    @Test
    public void onlyUntakenCharactersCanBeBrowsed() throws Exception {
        Path root = temp.newFolder("roster").toPath();
        CampaignRepositories repos = new CampaignRepositories(root);
        for (String id : List.of("free", "linked", "locked", "granted")) {
            PlayerCharacter pc = new PlayerCharacter();
            pc.setId(id);
            pc.setName(id);
            pc.setBackstory("Story of " + id);
            if (id.equals("linked")) pc.setOwnerUsername("bob");
            if (id.equals("locked")) pc.setPassword("secret");
            repos.players().save(pc);
        }
        CharacterAssignments grants = new CharacterAssignments(root.resolve("grants.json"));
        grants.grant("alice", 1, "granted", "gm");
        CompanionPlayers players = new CompanionPlayers(root, "map1", grants);
        assertEquals(List.of("free"), players.freeCharacters().stream().map(CompanionServer.FreeCharacter::characterId).toList());
        assertEquals("Story of free", players.freeSheet("free").orElseThrow().path("backstory").asText());
        for (String id : List.of("linked", "locked", "granted", "missing")) assertTrue(id, players.freeSheet(id).isEmpty());
    }

    @Test
    public void oversizedMapsAreUnavailable() {
        GameMap map = new GameMap("big", "Big", CompanionWorld.MAX_CELLS_PER_SIDE + 1, 1);
        assertEquals(new Unavailable("map_too_large"), CompanionWorlds.build(map, "s", temp.getRoot().toPath(),
            Map.of("pc-1", "Aria"), List.of("pc-1")).views().get("pc-1"));
    }

    private static PlayerToken player(String id, String name, String instance) {
        PlayerCharacter pc = new PlayerCharacter();
        pc.setId(id);
        pc.setName(name);
        PlayerToken token = new PlayerToken(pc);
        token.setInstanceId(instance);
        return token;
    }

    // ── Stream bounds ───────────────────────────────────────────────────────

    @Test
    public void worstCaseSnapshotFitsTheEventLimit() {
        int side = CompanionWorld.MAX_CELLS_PER_SIDE;
        List<Cell> cells = new ArrayList<>();
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++)
            cells.add(new Cell(x, y, "DIFFICULT", false, "A".repeat(16)));
        List<Token> tokens = new ArrayList<>();
        String label = "\u0001".repeat(64);
        for (int i = 0; i < CompanionWorld.MAX_VISIBLE_TOKENS; i++)
            tokens.add(new Token("a:" + i, label, side - 1, side - 1, "monster", false));
        StreamProjector projector = new StreamProjector(JSON);
        var events = projector.next(new Frame("m.s", "\u0001".repeat(100), side, side, cells, tokens));
        assertEquals("snapshot", events.get(0).name());
        assertTrue(events.get(0).data().toString().getBytes(StandardCharsets.UTF_8).length < CompanionServer.MAX_EVENT_BYTES);

        tokens.add(new Token("a:extra", "x", 0, 0, "item", false));
        var status = projector.next(new Frame("m.s", "M", side, side, cells, tokens));
        assertEquals("status", status.get(0).name());
        assertEquals("too_many_tokens", status.get(0).data().path("reason").asText());
    }

    @Test
    public void largeChangesAndMapSwitchesSendSnapshots() {
        StreamProjector projector = new StreamProjector(JSON);
        var first = projector.next(new Frame("m.a", "M", 128, 128, List.of(), List.of())).get(0);
        assertEquals(1, first.data().path("seq").asLong());
        List<Cell> many = new ArrayList<>();
        for (int i = 0; i < StreamProjector.MAX_DELTA_ENTRIES + 1; i++) many.add(new Cell(i % 128, i / 128, "NORMAL", false, null));
        var big = projector.next(new Frame("m.a", "M", 128, 128, many, List.of())).get(0);
        assertEquals("snapshot", big.name());
        assertEquals(first.data().path("streamId"), big.data().path("streamId"));
        assertEquals(2, big.data().path("seq").asLong());
        assertTrue(projector.next(new Frame("m.a", "M", 128, 128, many, List.of())).isEmpty());
        var switched = projector.next(new Frame("m.b", "M", 128, 128, many, List.of())).get(0);
        assertEquals("snapshot", switched.name());
        assertNotEquals(first.data().path("streamId"), switched.data().path("streamId"));
        assertEquals(1, switched.data().path("seq").asLong());
    }

    // ── Assignments ─────────────────────────────────────────────────────────

    @Test
    public void grantsAreBoundToTheMembershipEpochAndPersist() throws Exception {
        Path file = temp.getRoot().toPath().resolve("a").resolve("assignments.json");
        CharacterAssignments a = new CharacterAssignments(file);
        a.grant("alice", 1, "pc-1", "gm");
        a.grant("alice", 2, "pc-2", "gm");
        assertFalse("an older epoch's grants are dropped", a.allows("alice", 1, "pc-1"));
        assertTrue(a.allows("alice", 2, "pc-2"));
        assertFalse(a.allows("alice", 3, "pc-2"));
        assertTrue(new CharacterAssignments(file).allows("alice", 2, "pc-2"));
        assertThrows(IllegalArgumentException.class, () -> a.grant("alice", 0, "pc-3", "gm"));
        for (int i = 0; i < CharacterAssignments.MAX_PER_ACCOUNT - 1; i++) a.grant("alice", 2, "x" + i, "gm");
        assertThrows(IllegalStateException.class, () -> a.grant("alice", 2, "overflow", "gm"));
        Files.writeString(file, "{ damaged");
        assertTrue(new CharacterAssignments(file).all().isEmpty());
    }

    @Test
    public void matchLinksMirrorsCharacterOwnershipAndKeepsUnchangedGrants() throws Exception {
        Path file = temp.getRoot().toPath().resolve("m").resolve("assignments.json");
        CharacterAssignments a = new CharacterAssignments(file);
        a.grant("alice", 1, "pc-1", "gm");
        a.grant("bob", 1, "pc-old", "gm");
        long kept = a.all().stream().filter(g -> g.characterId().equals("pc-1")).findFirst().orElseThrow().grantedAtMillis();
        assertTrue(a.matchLinks(Map.of("alice", 1L, "bob", 1L, "carol", 2L),
            Map.of("alice", List.of("pc-1", "pc-2"), "bob", List.of(), "carol", List.of("pc-3"), "nobody", List.of("pc-4")), "gm"));
        assertTrue(a.allows("alice", 1, "pc-1"));
        assertTrue(a.allows("alice", 1, "pc-2"));
        assertFalse("unlinked characters are revoked", a.allows("bob", 1, "pc-old"));
        assertTrue(a.allows("carol", 2, "pc-3"));
        assertFalse("accounts without an epoch get nothing", a.all().stream().anyMatch(g -> g.characterId().equals("pc-4")));
        assertEquals(kept, a.all().stream().filter(g -> g.characterId().equals("pc-1")).findFirst().orElseThrow().grantedAtMillis());
        assertFalse("matching again changes nothing", a.matchLinks(Map.of("alice", 1L, "carol", 2L),
            Map.of("alice", List.of("pc-2", "pc-1"), "carol", List.of("pc-3")), "gm"));
    }

    // ── Hosting gate and helpers ────────────────────────────────────────────

    @Test
    public void onlyAnAdminGmMayHostUntilThePolicyIsRelaxed() {
        MemoryStore store = new MemoryStore();
        CompanionFixtures.member(store, "c", "gm", "u1", "DM", 1);
        CompanionFixtures.member(store, "c", "admin", "u2", "DM", 1);
        CompanionFixtures.member(store, "c", "player", "u3", "PLAYER", 1);
        store.put("hostingAdmins/admin", true);
        store.put("hostingAdmins/player", true);
        CompanionHosting.requireMayHost(store, "c", "admin");
        assertThrows(CompanionHosting.NotAllowedException.class, () -> CompanionHosting.requireMayHost(store, "c", "gm"));
        assertThrows(CompanionHosting.NotAllowedException.class, () -> CompanionHosting.requireMayHost(store, "c", "player"));
        assertThrows(CompanionHosting.NotAllowedException.class, () -> CompanionHosting.requireMayHost(store, "c", "outsider"));
        store.put("hostingPolicy/anyGm", true);
        CompanionHosting.requireMayHost(store, "c", "gm");
        assertThrows(CompanionHosting.NotAllowedException.class, () -> CompanionHosting.requireMayHost(store, "c", "player"));
        assertEquals("https://abc.trycloudflare.com", CompanionHosting.publish(store, "c", "gm", "https://ABC.trycloudflare.com/"));
        assertEquals("gm", store.get("campaigns/c/companionHost/hostKey").asText());
        CompanionHosting.withdraw(store, "c");
        assertNull(store.get("campaigns/c/companionHost"));
    }

    @Test
    public void addressesAndTunnelOutputAreValidated() {
        assertEquals("https://maps.example.com", CompanionHosting.normalizeOrigin(" https://Maps.Example.com/ "));
        for (String bad : List.of("http://maps.example.com", "https://maps.example.com/path", "https://maps.example.com:8443",
                "https://user@maps.example.com", "javascript:alert(1)", "https://", ""))
            assertThrows(bad, IllegalArgumentException.class, () -> CompanionHosting.normalizeOrigin(bad));
        assertEquals("https://quiet-river-12.trycloudflare.com", CloudflaredTunnel.quickUrl(
            "2026-01-01T00:00:00Z INF |  https://quiet-river-12.trycloudflare.com  |").orElseThrow());
        assertTrue(CloudflaredTunnel.quickUrl("INF Requesting new quick Tunnel on trycloudflare.com...").isEmpty());
        assertEquals("almerion-test", CompanionHost.projectIdOf("https://almerion-test-default-rtdb.firebaseio.com"));
        assertEquals("cGMtMQ", CompanionWorld.publicId("pc-1").orElseThrow());
        assertEquals("pc-1", CompanionWorld.characterId("cGMtMQ").orElseThrow());
        assertTrue(CompanionWorld.characterId("cGMtMQ=").isEmpty());
    }

    @Test
    public void tilesRenderOnlyTheirOwnSquare() throws Exception {
        Path root = temp.newFolder("campaign").toPath();
        var art = new CompanionWorld.Art(root, "m.s", List.of(
            new CompanionWorld.Layer(null, "#ff0000", 0, 0, 1, 1, 0, 1.0),
            new CompanionWorld.Layer("../outside.png", null, 0, 0, 4, 4, 1, 1.0)));
        assertNotNull(TileRenderer.artVersion(art, 0, 0));
        assertNotEquals(TileRenderer.artVersion(art, 0, 0), TileRenderer.artVersion(art, 1, 1));
        assertNull(TileRenderer.artVersion(art, 9, 9));
        var image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(new TileRenderer().render(art, 0, 0)));
        assertEquals(StreamProjector.CELL_SIZE, image.getWidth());
        assertEquals(0xffff0000, image.getRGB(24, 24));
        assertNull(TileRenderer.inside(root, "../outside.png"));
    }
}
