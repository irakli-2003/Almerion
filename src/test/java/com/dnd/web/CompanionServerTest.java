package com.dnd.web;

import com.dnd.web.CompanionFixtures.MemoryStore;
import com.dnd.web.CompanionFixtures.TestClock;
import com.dnd.web.CompanionWorld.Art;
import com.dnd.web.CompanionWorld.Cell;
import com.dnd.web.CompanionWorld.Frame;
import com.dnd.web.CompanionWorld.Layer;
import com.dnd.web.CompanionWorld.Token;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.dnd.web.CompanionFixtures.HOST_URL;
import static com.dnd.web.CompanionFixtures.JSON;
import static com.dnd.web.CompanionFixtures.WEB_ORIGIN;
import static com.dnd.web.CompanionFixtures.member;
import static com.dnd.web.CompanionFixtures.login;
import static org.junit.Assert.*;

/** The companion server over real HTTP on 127.0.0.1, with synthetic identities and maps. */
public class CompanionServerTest {
    private static final String CAMPAIGN = "camp1";
    private static final String PC1 = "pc-1";
    private static final String PC2 = "pc-2";

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private final TestClock clock = new TestClock();
    private final MemoryStore store = new MemoryStore();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private CharacterAssignments assignments;
    private CompanionServer server;
    private Art art;
    private String base;
    private int clients;

    @Before
    public void start() throws Exception {
        member(store, CAMPAIGN, "gm", "uid-gm", "DM", 1);
        member(store, CAMPAIGN, "alice", "uid-alice", "PLAYER", 1);
        member(store, CAMPAIGN, "bob", "uid-bob", "PLAYER", 3);
        member(store, CAMPAIGN, "fresh", "uid-fresh", "PLAYER", 0);
        member(store, "other", "carol", "uid-carol", "PLAYER", 1);
        assignments = new CharacterAssignments(temp.getRoot().toPath().resolve("assignments.json"));
        assignments.grant("alice", 1, PC1, "gm");
        assignments.grant("bob", 3, PC2, "gm");
        Path campaignRoot = temp.newFolder("campaign").toPath();
        Files.writeString(temp.getRoot().toPath().resolve("secret.txt"), "secret");
        art = new Art(campaignRoot, "map1.s1", List.of(new Layer(null, "#336699", 0, 0, 4, 4, 0, 1.0)));
        server = new CompanionServer(new CompanionServer.Config(0, CAMPAIGN, "Test campaign", "gm", WEB_ORIGIN),
            new CompanionMembership(store, CAMPAIGN, () -> false, clock, 0),
            assignments, clock);
        server.start();
        server.setPublicOrigin(HOST_URL);
        base = "http://127.0.0.1:" + server.port();
        server.publish(world(1));
    }

    @After
    public void stop() {
        server.stop();
    }

    // ── Authentication and membership ───────────────────────────────────────

    @Test
    public void sessionRequiresAFreshRulesBackedLogin() throws Exception {
        assertError(post("/api/v1/session", null), 400, "bad_request");
        assertError(attempt("{\"accountKey\":\"alice\"}"), 400, "bad_request");
        assertError(attempt("{\"accountKey\":\"Alice/..\",\"nonce\":\"" + "n".repeat(43) + "\"}"), 400, "bad_request");
        assertError(attempt("[1,2]"), 400, "bad_request");

        String unknown = "u".repeat(43);
        login(store, clock, CAMPAIGN, "alice", unknown, "gm");
        assertError(attempt("alice", unknown), 401, "invalid_login");

        String missing = challenge();
        assertError(attempt("alice", missing), 401, "invalid_login");
        login(store, clock, CAMPAIGN, "alice", missing, "gm");
        assertError(attempt("alice", missing), 401, "invalid_login");

        String wrongHost = challenge();
        login(store, clock, CAMPAIGN, "alice", wrongHost, "other-gm");
        assertError(attempt("alice", wrongHost), 401, "invalid_login");
        assertNull("a failed login is consumed", store.get("companionLogins/" + CAMPAIGN + "/alice"));

        String relayed = challenge();
        login(store, clock, CAMPAIGN, "alice", relayed, "gm", "https://evil-relay.trycloudflare.com");
        assertError(attempt("alice", relayed), 401, "invalid_login");

        String moved = challenge();
        login(store, clock, CAMPAIGN, "alice", moved, "gm");
        server.setPublicOrigin("https://next-river.trycloudflare.com");
        assertError(attempt("alice", moved), 401, "invalid_login");
        server.setPublicOrigin(HOST_URL);

        String wrongCampaign = challenge();
        login(store, clock, "other", "alice", wrongCampaign, "gm");
        assertError(attempt("alice", wrongCampaign), 401, "invalid_login");

        String mismatch = challenge();
        login(store, clock, CAMPAIGN, "alice", challenge(), "gm");
        assertError(attempt("alice", mismatch), 401, "invalid_login");

        for (String key : List.of("stranger", "carol", "fresh")) {
            String nonce = challenge();
            login(store, clock, CAMPAIGN, key, nonce, "gm");
            assertError(attempt(key, nonce), 403, "not_member");
        }

        String nonce = challenge();
        login(store, clock, CAMPAIGN, "alice", nonce, "gm");
        JsonNode session = JSON.readTree(attempt("alice", nonce).body());
        assertEquals("alice", session.path("accountKey").asText());
        assertEquals(CAMPAIGN, session.path("campaignId").asText());
        assertTrue(session.path("token").asText().length() >= 40);
        assertNull("the login record is deleted after use", store.get("companionLogins/" + CAMPAIGN + "/alice"));
        login(store, clock, CAMPAIGN, "alice", nonce, "gm");
        assertError(attempt("alice", nonce), 401, "invalid_login");
        assertError(get("/api/v1/characters", "wrong-session"), 401, "unauthenticated");
    }

    @Test
    public void expiredChallengesStaleRecordsAndIdTokensAreRejected() throws Exception {
        String late = challenge();
        clock.advance(CompanionServer.CHALLENGE_MILLIS + 1);
        login(store, clock, CAMPAIGN, "alice", late, "gm");
        assertError(attempt("alice", late), 401, "invalid_login");

        String stale = challenge();
        login(store, clock, CAMPAIGN, "alice", stale, "gm");
        store.put("companionLogins/" + CAMPAIGN + "/alice/createdAt", clock.millis() - 5 * 60_000);
        assertError(attempt("alice", stale), 401, "invalid_login");

        String nonce = challenge();
        login(store, clock, CAMPAIGN, "alice", nonce, "gm");
        HttpRequest withIdToken = request("/api/v1/session", "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1aWQtYWxpY2UifQ.c2ln")
            .header("Origin", WEB_ORIGIN).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body("alice", nonce))).build();
        assertError(http.send(withIdToken, HttpResponse.BodyHandlers.ofString()), 400, "bad_request");
        assertError(get("/api/v1/session/challenge", null), 405, "bad_request");
        JsonNode info = JSON.readTree(get("/api/v1/info", null).body());
        assertEquals("gm", info.path("hostKey").asText());
    }

    @Test
    public void charactersListsOnlyCurrentGrants() throws Exception {
        String alice = session("alice");
        JsonNode list = JSON.readTree(get("/api/v1/characters", alice).body()).path("characters");
        assertEquals(1, list.size());
        assertEquals(publicId(PC1), list.get(0).path("characterId").asText());
        assertEquals("Aria", list.get(0).path("name").asText());
        assertTrue(list.get(0).path("available").asBoolean());
        assertError(get("/api/v1/characters/" + publicId(PC2) + "/stream", alice), 404, "not_assigned");
        assertError(get("/api/v1/characters/" + publicId("nope") + "/stream", alice), 404, "not_assigned");
        assertError(get("/api/v1/characters/@@/stream", alice), 404, "not_found");
    }

    @Test
    public void sessionsExpire() throws Exception {
        String alice = session("alice");
        Sse sse = stream(alice, PC1);
        assertEquals("snapshot", sse.next().name);
        clock.advance(CompanionServer.SESSION_MILLIS + 1);
        server.publish(world(2));
        assertClosed(sse, "expired");
        assertError(get("/api/v1/characters", alice), 401, "unauthenticated");
    }

    // ── Streams ─────────────────────────────────────────────────────────────

    @Test
    public void streamSendsVisibleSnapshotThenDeltas() throws Exception {
        Sse sse = stream(session("alice"), PC1);
        Event snapshot = sse.next();
        assertEquals("snapshot", snapshot.name);
        JsonNode data = snapshot.data;
        assertEquals(1, data.path("seq").asLong());
        assertEquals(10, data.path("map").path("width").asInt());
        assertEquals(48, data.path("map").path("cellSize").asInt());
        assertEquals(2, data.path("cells").size());
        for (JsonNode c : data.path("cells")) {
            assertTrue(c.has("t") && c.has("b") && c.has("art"));
            assertTrue(c.path("x").asInt() < 4);
        }
        assertEquals(2, data.path("tokens").size());
        JsonNode self = data.path("tokens").get(0);
        assertEquals("Aria", self.path("label").asText());
        assertTrue(self.path("self").asBoolean());
        assertTrue(self.path("id").asText().matches("[A-Za-z0-9]{1,16}"));
        assertFalse(snapshot.raw.contains("goblin-secret"));

        server.publish(world(2));
        Event delta = sse.next();
        assertEquals("delta", delta.name);
        assertEquals(data.path("streamId").asText(), delta.data.path("streamId").asText());
        assertEquals(2, delta.data.path("seq").asLong());
        assertEquals(1, delta.data.path("reveal").size());
        assertEquals(0, delta.data.path("hide").size());
        assertEquals(1, delta.data.path("upsert").size());
        assertEquals(0, delta.data.path("remove").size());
    }

    @Test
    public void currentPlayerHighlightsSquaresAndOthersCannot() throws Exception {
        FakePlayers players = new FakePlayers();
        server.setPlayerActions(players);
        String alice = session("alice");
        String path = "/api/v1/characters/" + publicId(PC1) + "/highlight";
        String square = "{\"x\":3,\"y\":4,\"width\":2,\"height\":1}";
        assertError(send("POST", path, alice, square), 409, "not_your_turn");

        Frame idle = (Frame) world(1).views().get(PC1);
        Sse sse = stream(alice, PC1);
        assertFalse(sse.next().data.path("turn").path("yours").asBoolean());
        server.publish(world(1, Map.of(PC1, new Frame(idle.mapKey(), idle.mapName(), 10, 10, idle.cells(), idle.tokens(),
            List.of(), new CompanionWorld.Turn(true, List.of(new CompanionWorld.Square(2, 1)), new CompanionWorld.Area(3, 4, 2, 1))))));
        JsonNode turn = sse.next().data.path("turn");
        assertEquals("{\"yours\":true,\"range\":[2,1],\"highlight\":{\"x\":3,\"y\":4,\"width\":2,\"height\":1}}", turn.toString());

        assertEquals(204, send("POST", path, alice, square).statusCode());
        assertEquals(new CompanionWorld.Area(3, 4, 2, 1), players.area);
        assertError(send("POST", path, alice, "{\"x\":9,\"y\":0,\"width\":2,\"height\":1}"), 400, "bad_request");
        assertError(send("POST", path, alice, "{\"x\":\"1\"}"), 400, "bad_request");
        assertError(send("POST", path, session("bob"), square), 404, "not_assigned");
        assertEquals(204, send("DELETE", path, alice, "").statusCode());
        assertNull(players.area);
    }

    @Test
    public void onlyPlayersWithoutACharacterBrowseFreeOnes() throws Exception {
        server.setPlayerActions(new FakePlayers());
        assertError(get("/api/v1/free-characters", null), 401, "unauthenticated");
        assertError(get("/api/v1/free-characters", session("alice")), 403, "has_character");
        assertError(get("/api/v1/free-characters/" + publicId("pc-free"), session("alice")), 403, "has_character");

        member(store, CAMPAIGN, "dana", "uid-dana", "PLAYER", 1);
        String dana = session("dana");
        JsonNode list = JSON.readTree(get("/api/v1/free-characters", dana).body()).path("characters");
        assertEquals(1, list.size());
        assertEquals("Cara", list.get(0).path("name").asText());
        String id = list.get(0).path("characterId").asText();
        assertEquals("Cara", JSON.readTree(get("/api/v1/free-characters/" + id, dana).body()).path("name").asText());
        assertError(get("/api/v1/free-characters/" + publicId(PC1), dana), 404, "not_available");
        assertError(get("/api/v1/free-characters/" + id + "/portrait", dana), 404, "not_available");
    }

    private static final class FakePlayers implements CompanionServer.PlayerActions {
        volatile CompanionWorld.Area area;

        @Override public boolean highlight(String characterId, CompanionWorld.Area area) {
            this.area = area;
            return true;
        }
        @Override public List<CompanionServer.FreeCharacter> freeCharacters() {
            return List.of(new CompanionServer.FreeCharacter("pc-free", "Cara", "Elf", "Ranger", 2));
        }
        @Override public java.util.Optional<com.fasterxml.jackson.databind.node.ObjectNode> freeSheet(String id) {
            return id.equals("pc-free") ? java.util.Optional.of(JSON.createObjectNode().put("name", "Cara")) : java.util.Optional.empty();
        }
        @Override public java.util.Optional<Path> freePortrait(String id) { return java.util.Optional.empty(); }
    }

    @Test
    public void unavailableIsNotTerminalAndAFreshSnapshotFollows() throws Exception {
        Sse sse = stream(session("alice"), PC1);
        String first = sse.next().data.path("streamId").asText();
        server.publish(world(1, Map.of(PC1, new CompanionWorld.Unavailable("not_on_map"))));
        Event status = sse.next();
        assertEquals("status", status.name);
        assertEquals("unavailable", status.data.path("state").asText());
        assertEquals("not_on_map", status.data.path("reason").asText());
        server.publish(world(1));
        Event again = sse.next();
        assertEquals("snapshot", again.name);
        assertNotEquals(first, again.data.path("streamId").asText());
        assertEquals(1, again.data.path("seq").asLong());
    }

    @Test
    public void revokeDuringAStreamClosesItImmediately() throws Exception {
        Sse sse = stream(session("alice"), PC1);
        assertEquals("snapshot", sse.next().name);
        Thread churn = new Thread(() -> {
            for (int i = 0; i < 200 && !Thread.currentThread().isInterrupted(); i++) server.publish(world(1 + i % 2));
        });
        churn.start();
        assignments.revoke("alice", PC1);
        churn.join();
        Event e;
        do { e = sse.next(); } while (!e.name.equals("closed"));
        assertEquals("revoked", e.data.path("reason").asText());
        assertNull(sse.poll(500));
        assertError(get("/api/v1/characters/" + publicId(PC1) + "/stream", session("alice")), 404, "not_assigned");
    }

    @Test
    public void removedThenRejoinedMemberNeedsAFreshGrant() throws Exception {
        String alice = session("alice");
        Sse sse = stream(alice, PC1);
        assertEquals("snapshot", sse.next().name);
        store.delete("campaigns/" + CAMPAIGN + "/members/alice");
        server.membershipChanged();
        assertClosed(sse, "membership");
        assertError(get("/api/v1/characters", alice), 401, "unauthenticated");
        String again = challenge();
        login(store, clock, CAMPAIGN, "alice", again, "gm");
        assertError(attempt("alice", again), 403, "not_member");

        member(store, CAMPAIGN, "alice", "uid-alice", "PLAYER", 2);
        server.membershipChanged();
        String rejoined = session("alice");
        assertEquals(0, JSON.readTree(get("/api/v1/characters", rejoined).body()).path("characters").size());
        assertError(get("/api/v1/characters/" + publicId(PC1) + "/stream", rejoined), 404, "not_assigned");
        assignments.grant("alice", 2, PC1, "gm");
        assertEquals(1, JSON.readTree(get("/api/v1/characters", rejoined).body()).path("characters").size());
        assertFalse(assignments.allows("alice", 1, PC1));
    }

    @Test
    public void deletedOrRenamedCharacterClosesTheStream() throws Exception {
        Sse sse = stream(session("alice"), PC1);
        assertEquals("snapshot", sse.next().name);
        server.publish(new CompanionWorld(Map.of(PC2, "Bram"), Map.of(), art));
        assertClosed(sse, "character");
        assignments.retainCharacters(List.of(PC2, "pc-1-renamed"));
        assertFalse(assignments.allows("alice", 1, PC1));
        assertFalse(assignments.allows("alice", 1, "pc-1-renamed"));
    }

    @Test
    public void unreachableDirectoryPausesInsteadOfLeaking() throws Exception {
        String alice = session("alice");
        Sse sse = stream(alice, PC1);
        assertEquals("snapshot", sse.next().name);
        store.failing = true;
        server.publish(world(2));
        Event status = sse.next();
        assertEquals("status", status.name);
        assertEquals("directory_unavailable", status.data.path("reason").asText());
        assertError(get("/api/v1/characters", alice), 503, "unavailable");
    }

    // ── Tiles ───────────────────────────────────────────────────────────────

    @Test
    public void tilesAreServedOnlyForVisibleCells() throws Exception {
        String alice = session("alice");
        HttpResponse<byte[]> tile = http.send(request("/api/v1/characters/" + publicId(PC1) + "/tiles/1/1.png", alice).build(),
            HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, tile.statusCode());
        assertEquals("image/png", tile.headers().firstValue("Content-Type").orElse(""));
        assertTrue(tile.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertEquals((byte) 0x89, tile.body()[0]);
        assertError(get("/api/v1/characters/" + publicId(PC1) + "/tiles/3/3.png", alice), 404, "not_found");
        assertError(get("/api/v1/characters/" + publicId(PC2) + "/tiles/1/1.png", alice), 404, "not_assigned");
        assertError(get("/api/v1/characters/" + publicId(PC1) + "/tiles/1/1.png", null), 401, "unauthenticated");
    }

    // ── Hardening ───────────────────────────────────────────────────────────

    @Test
    public void rejectsForeignHostsOriginsAndOversizedBodies() throws Exception {
        assertTrue(raw("GET /api/v1/info HTTP/1.1\r\nHost: evil.example\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 421"));
        assertTrue(raw("GET /api/v1/info HTTP/1.1\r\nHost: 127.0.0.1:" + server.port() + "\r\nConnection: close\r\n\r\n")
            .startsWith("HTTP/1.1 200"));
        server.setPublicOrigin("https://abc-def.trycloudflare.com");
        assertTrue(raw("GET /api/v1/info HTTP/1.1\r\nHost: abc-def.trycloudflare.com\r\nConnection: close\r\n\r\n")
            .startsWith("HTTP/1.1 200"));

        HttpRequest noOrigin = HttpRequest.newBuilder(URI.create(base + "/api/v1/session"))
            .POST(HttpRequest.BodyPublishers.ofString(body("alice", "n".repeat(43)))).build();
        assertError(http.send(noOrigin, HttpResponse.BodyHandlers.ofString()), 403, "forbidden_origin");
        HttpRequest evil = HttpRequest.newBuilder(URI.create(base + "/api/v1/session")).header("Origin", "https://evil.example")
            .POST(HttpRequest.BodyPublishers.ofString(body("alice", "n".repeat(43)))).build();
        assertError(http.send(evil, HttpResponse.BodyHandlers.ofString()), 403, "forbidden_origin");
        HttpRequest big = HttpRequest.newBuilder(URI.create(base + "/api/v1/session")).header("Origin", WEB_ORIGIN)
            .POST(HttpRequest.BodyPublishers.ofString("x".repeat(CompanionServer.MAX_BODY + 1))).build();
        assertError(http.send(big, HttpResponse.BodyHandlers.ofString()), 413, "payload_too_large");

        HttpResponse<String> info = get("/api/v1/info", null);
        assertEquals("no-store", info.headers().firstValue("Cache-Control").orElse(""));
        assertTrue(info.headers().firstValue("Content-Security-Policy").orElse("").contains("frame-ancestors 'none'"));
        assertEquals("nosniff", info.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertFalse(info.body().contains("uid-"));
    }

    @Test
    public void hostServesNoPagesScriptsOrSignInConfig() throws Exception {
        String host = "Host: 127.0.0.1:" + server.port() + "\r\nConnection: close\r\n\r\n";
        String landing = raw("GET / HTTP/1.1\r\n" + host);
        assertTrue(landing.startsWith("HTTP/1.1 200"));
        assertTrue(landing.contains(WEB_ORIGIN));
        assertFalse(landing.toLowerCase(java.util.Locale.ROOT).contains("<script"));
        assertTrue(landing, landing.toLowerCase(java.util.Locale.ROOT).contains("content-security-policy: default-src 'none'"));
        for (String path : List.of("/index.html", "/campaign/live", "/app.js", "/../secret.txt", "/%2e%2e/secret.txt",
                "/..%5csecret.txt", "/a/../../secret.txt", "/C:/Windows/win.ini")) {
            String response = raw("GET " + path + " HTTP/1.1\r\n" + host);
            assertFalse(path, response.contains("secret\r\n") || response.endsWith("secret"));
            assertTrue(path + " -> " + response.lines().findFirst().orElse(""),
                response.startsWith("HTTP/1.1 400") || response.startsWith("HTTP/1.1 404"));
        }
        JsonNode info = JSON.readTree(get("/api/v1/info", null).body());
        for (String field : List.of("firebaseApiKey", "firebaseDatabaseUrl", "firebaseProjectId", "apiKey", "databaseUrl"))
            assertFalse(field, info.has(field));
        assertEquals(HOST_URL, info.path("hostUrl").asText());
        assertEquals(WEB_ORIGIN, info.path("webOrigin").asText());

        server.setPublicOrigin(null);
        assertError(post("/api/v1/session/challenge", null), 503, "host_offline");
    }

    @Test
    public void corsAllowsOnlyTheConfiguredWebOrigin() throws Exception {
        HttpResponse<String> pre = preflight("/api/v1/session", WEB_ORIGIN, "POST", "content-type");
        assertEquals(204, pre.statusCode());
        assertEquals(WEB_ORIGIN, pre.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertTrue(pre.headers().firstValue("Access-Control-Allow-Methods").orElse("").contains("POST"));
        assertTrue(pre.headers().firstValue("Access-Control-Allow-Headers").orElse("").contains("Authorization"));
        assertTrue(pre.headers().firstValue("Access-Control-Allow-Credentials").isEmpty());
        assertEquals("Origin", pre.headers().firstValue("Vary").orElse(""));
        assertEquals(204, preflight("/api/v1/characters", WEB_ORIGIN, "GET", "authorization").statusCode());

        assertError(preflight("/api/v1/session", "https://evil.example", "POST", "content-type"), 403, "forbidden_origin");
        assertError(preflight("/api/v1/session", base, "POST", "content-type"), 403, "forbidden_origin");
        assertError(preflight("/api/v1/session", HOST_URL, "POST", "content-type"), 403, "forbidden_origin");
        assertError(preflight("/api/v1/session", WEB_ORIGIN, "PUT", "content-type"), 403, "forbidden_origin");
        assertError(preflight("/api/v1/session", WEB_ORIGIN, "POST", "content-type, x-steal"), 403, "forbidden_origin");
        assertError(preflight("/", WEB_ORIGIN, "GET", ""), 403, "forbidden_origin");

        HttpResponse<String> allowed = http.send(request("/api/v1/info", null).header("Origin", WEB_ORIGIN).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertEquals(200, allowed.statusCode());
        assertEquals(WEB_ORIGIN, allowed.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertTrue(allowed.headers().firstValue("Access-Control-Allow-Credentials").isEmpty());
        assertTrue(allowed.headers().firstValue("Set-Cookie").isEmpty());
        HttpResponse<String> plain = get("/api/v1/info", null);
        assertTrue("no CORS grant without an Origin", plain.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
        for (String origin : List.of("https://evil.example", base, HOST_URL, "null", WEB_ORIGIN + ".evil.example")) {
            HttpResponse<String> denied = http.send(request("/api/v1/info", null).header("Origin", origin).GET().build(),
                HttpResponse.BodyHandlers.ofString());
            assertError(denied, 403, "forbidden_origin");
            assertTrue(origin, denied.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
        }
        HttpResponse<String> unauth = get("/api/v1/characters", "nope");
        assertError(unauth, 401, "unauthenticated");
        HttpResponse<String> corsError = http.send(request("/api/v1/characters", "nope").header("Origin", WEB_ORIGIN).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertError(corsError, 401, "unauthenticated");
        assertEquals("errors are readable by the site", WEB_ORIGIN, corsError.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
    }

    @Test
    public void webAndPublicOriginsAreStrict() {
        assertEquals(WEB_ORIGIN, new CompanionServer.Config(0, "c", "C", "gm", " https://Almerion-Test.web.app/ ").webOrigin());
        for (String bad : List.of("http://127.0.0.1:5173", "http://localhost:5173", "https://a.web.app/path", "", "*"))
            assertThrows(bad, IllegalArgumentException.class, () -> new CompanionServer.Config(0, "c", "C", "gm", bad));
        assertEquals("http://127.0.0.1:5173", new CompanionServer.Config(0, "c", "C", "gm", "http://127.0.0.1:5173", true).webOrigin());
        assertThrows(IllegalArgumentException.class, () -> new CompanionServer.Config(0, "c", "C", "gm", "http://evil.example:80", true));
        assertThrows(IllegalArgumentException.class, () -> server.setPublicOrigin("http://127.0.0.1:" + server.port()));
        assertEquals("https://almerion-test.web.app", CompanionHosting.webOrigin("almerion-test"));
        assertEquals("https://play.example.org", CompanionHosting.webOrigin(" https://Play.example.org/ ", "almerion-test"));
        assertEquals("https://almerion-test.web.app", CompanionHosting.webOrigin("", "almerion-test"));
        assertThrows(IllegalArgumentException.class, () -> CompanionHosting.webOrigin("http://play.example.org", "almerion-test"));
    }

    @Test
    public void sessionCreationIsRateLimited() throws Exception {
        int limited = 0;
        for (int i = 0; i < 14; i++) if (post("/api/v1/session", "bad").statusCode() == 429) limited++;
        assertTrue(limited >= 3);
        HttpResponse<String> last = post("/api/v1/session", "bad");
        assertError(last, 429, "rate_limited");
        assertEquals("10", last.headers().firstValue("Retry-After").orElse(""));
        int challengesLimited = 0;
        for (int i = 0; i < 12; i++) if (post("/api/v1/session/challenge", null).statusCode() == 429) challengesLimited++;
        assertTrue(challengesLimited >= 1);
    }

    @Test
    public void viewersAndDisconnect() throws Exception {
        Sse sse = stream(session("alice"), PC1);
        assertEquals("snapshot", sse.next().name);
        assertEquals(List.of(new CompanionServer.Viewer("alice", "alice", PC1)), server.viewers());
        server.disconnect("alice");
        assertClosed(sse, "expired");
        assertTrue(server.sessionAccounts().isEmpty());
    }

    @Test
    public void stopClosesStreamsWithShutdown() throws Exception {
        Sse sse = stream(session("alice"), PC1);
        assertEquals("snapshot", sse.next().name);
        server.stop();
        assertClosed(sse, "shutdown");
    }

    // ── Long poll ───────────────────────────────────────────────────────────

    @Test
    public void pollOpensWithASnapshotThenDeliversDeltasOnTheSameCursor() throws Exception {
        String alice = session("alice");
        JsonNode first = poll(alice, PC1, null);
        String cursor = first.path("cursor").asText();
        assertTrue(cursor.matches("[A-Za-z0-9_-]{22,64}"));
        assertEquals(1, first.path("events").size());
        JsonNode snapshot = first.path("events").get(0);
        assertEquals("snapshot", snapshot.path("event").asText());
        assertEquals(1, snapshot.path("data").path("seq").asLong());
        assertFalse(first.toString().contains("goblin-secret"));
        assertEquals(List.of(new CompanionServer.Viewer("alice", "alice", PC1)), server.viewers());

        server.publish(world(2));
        JsonNode next = poll(alice, PC1, cursor);
        assertEquals(cursor, next.path("cursor").asText());
        JsonNode delta = next.path("events").get(0);
        assertEquals("delta", delta.path("event").asText());
        assertEquals(2, delta.path("data").path("seq").asLong());
        assertEquals(snapshot.path("data").path("streamId").asText(), delta.path("data").path("streamId").asText());
    }

    @Test
    public void pollCursorsAreBoundToTheirSessionAndCharacterAndEndOnRevoke() throws Exception {
        String alice = session("alice");
        String cursor = poll(alice, PC1, null).path("cursor").asText();
        assertError(get(pollPath(PC1, cursor), session("alice")), 410, "stream_gone");
        assertError(get(pollPath(PC1, "A".repeat(32)), alice), 410, "stream_gone");
        assertError(get(pollPath(PC2, null), alice), 404, "not_assigned");

        assignments.revoke("alice", PC1);
        JsonNode events;
        do { events = poll(alice, PC1, cursor).path("events"); } while (events.isEmpty());
        JsonNode closed = events.get(events.size() - 1);
        assertEquals("closed", closed.path("event").asText());
        assertEquals("revoked", closed.path("data").path("reason").asText());
        assertError(get(pollPath(PC1, cursor), alice), 410, "stream_gone");
        assertTrue(server.viewers().isEmpty());
    }

    @Test
    public void abandonedPollViewsAreDroppedAndReopeningReplacesTheOldView() throws Exception {
        String alice = session("alice");
        String first = poll(alice, PC1, null).path("cursor").asText();
        String second = poll(alice, PC1, null).path("cursor").asText();
        assertEquals(1, server.openStreams());
        assertError(get(pollPath(PC1, first), alice), 410, "stream_gone");

        clock.advance(CompanionServer.POLL_IDLE_MILLIS);
        server.publish(world(2));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (server.openStreams() > 0 && System.nanoTime() < deadline) Thread.sleep(20);
        assertEquals(0, server.openStreams());
        assertError(get(pollPath(PC1, second), alice), 410, "stream_gone");
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    private static String pollPath(String characterId, String cursor) {
        return "/api/v1/characters/" + publicId(characterId) + "/poll" + (cursor == null ? "" : "?cursor=" + cursor);
    }

    private JsonNode poll(String session, String characterId, String cursor) throws Exception {
        HttpResponse<String> r = http.send(request(pollPath(characterId, cursor), session)
            .timeout(Duration.ofSeconds(40)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(r.body(), 200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        return JSON.readTree(r.body());
    }
    private CompanionWorld world(int step) {
        return world(step, Map.of());
    }

    /** Alice's Aria stands at (1,1); in step 2 she sees one more cell and has moved. */
    private CompanionWorld world(int step, Map<String, CompanionWorld.View> overrides) {
        List<Cell> cells = new ArrayList<>(List.of(cell(1, 1), cell(2, 1)));
        if (step == 2) cells.add(cell(2, 2));
        int ariaX = step == 2 ? 2 : 1;
        List<Token> tokens = List.of(new Token("a:aria", "Aria", ariaX, 1, "player", true),
            new Token("a:goblin", "Monster", 2, 1, "monster", false));
        Map<String, CompanionWorld.View> views = new java.util.HashMap<>();
        views.put(PC1, new Frame("map1.s1", "Synthetic keep", 10, 10, cells, tokens));
        views.put(PC2, new Frame("map1.s1", "Synthetic keep", 10, 10, List.of(cell(8, 8)),
            List.of(new Token("a:goblin-secret", "Monster", 8, 8, "monster", false))));
        views.putAll(overrides);
        return new CompanionWorld(Map.of(PC1, "Aria", PC2, "Bram"), views, art);
    }

    private Cell cell(int x, int y) {
        return new Cell(x, y, "NORMAL", false, TileRenderer.artVersion(art, x, y));
    }

    private static String publicId(String id) {
        return CompanionWorld.publicId(id).orElseThrow();
    }

    /** A full login: challenge, the player's rules-checked record write, then the exchange. */
    private String session(String accountKey) throws Exception {
        String nonce = challenge();
        login(store, clock, CAMPAIGN, accountKey, nonce, "gm");
        HttpResponse<String> r = attempt(accountKey, nonce);
        assertEquals(r.body(), 200, r.statusCode());
        return JSON.readTree(r.body()).path("token").asText();
    }

    private String challenge() throws Exception {
        HttpResponse<String> r = http.send(request("/api/v1/session/challenge", null).header("Origin", WEB_ORIGIN)
            .header("CF-Connecting-IP", nextClient()).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(r.body(), 200, r.statusCode());
        JsonNode out = JSON.readTree(r.body());
        assertEquals(CAMPAIGN, out.path("campaignId").asText());
        assertEquals("gm", out.path("hostKey").asText());
        assertEquals(HOST_URL, out.path("hostUrl").asText());
        return out.path("nonce").asText();
    }

    /** Each login comes from its own tunnelled client address so per-address rate limits stay out of the way. */
    private String nextClient() {
        return "10.0." + (clients / 250) + "." + (++clients % 250);
    }

    private static String body(String accountKey, String nonce) {
        return JSON.createObjectNode().put("accountKey", accountKey).put("nonce", nonce).toString();
    }

    private HttpResponse<String> attempt(String accountKey, String nonce) throws Exception {
        return attempt(body(accountKey, nonce));
    }

    private HttpResponse<String> attempt(String json) throws Exception {
        return http.send(request("/api/v1/session", null).header("Origin", WEB_ORIGIN).header("Content-Type", "application/json")
            .header("CF-Connecting-IP", nextClient())
            .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String bearer) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        return b;
    }

    private HttpResponse<String> get(String path, String bearer) throws Exception {
        return http.send(request(path, bearer).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> preflight(String path, String origin, String method, String headers) throws Exception {
        HttpRequest.Builder b = request(path, null).header("Origin", origin).header("Access-Control-Request-Method", method);
        if (!headers.isEmpty()) b.header("Access-Control-Request-Headers", headers);
        return http.send(b.method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String bearer) throws Exception {
        return http.send(request(path, bearer).header("Origin", WEB_ORIGIN).POST(HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(String method, String path, String bearer, String body) throws Exception {
        return http.send(request(path, bearer).header("Origin", WEB_ORIGIN)
            .method(method, HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertEquals(response.body(), status, response.statusCode());
        assertEquals(code, JSON.readTree(response.body()).path("error").asText());
    }

    private String raw(String request) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", server.port())) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void assertClosed(Sse sse, String reason) throws Exception {
        Event e;
        do { e = sse.next(); } while (!e.name.equals("closed"));
        assertEquals(reason, e.data.path("reason").asText());
    }

    record Event(String name, JsonNode data, String raw) { }

    private Sse stream(String session, String characterId) throws Exception {
        HttpResponse<InputStream> r = http.send(request("/api/v1/characters/" + publicId(characterId) + "/stream", session)
            .timeout(Duration.ofSeconds(60)).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
        return new Sse(r.body());
    }

    /** Reads SSE frames on a daemon thread. */
    static final class Sse {
        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();

        Sse(InputStream in) {
            Thread t = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String name = null;
                    String data = null;
                    for (String line; (line = reader.readLine()) != null; ) {
                        if (line.startsWith("event: ")) name = line.substring(7);
                        else if (line.startsWith("data: ")) data = line.substring(6);
                        else if (line.isEmpty() && name != null) {
                            events.add(new Event(name, JSON.readTree(data), data));
                            name = null;
                            data = null;
                        }
                    }
                } catch (Exception ignored) {
                    // Stream ended.
                }
            }, "test-sse");
            t.setDaemon(true);
            t.start();
        }

        Event next() throws InterruptedException {
            Event e = events.poll(10, TimeUnit.SECONDS);
            assertNotNull("no SSE event", e);
            return e;
        }

        Event poll(long millis) throws InterruptedException { return events.poll(millis, TimeUnit.MILLISECONDS); }
    }

    static final class Base64Url {
        static String of(String s) {
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
        }
    }
}
