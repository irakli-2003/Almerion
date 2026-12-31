package com.dnd.web;

import com.dnd.web.CompanionFixtures.MemoryStore;
import com.dnd.web.CompanionFixtures.TestClock;
import com.dnd.web.CompanionWorld.Art;
import com.dnd.web.CompanionWorld.Cell;
import com.dnd.web.CompanionWorld.Frame;
import com.dnd.web.CompanionWorld.Layer;
import com.dnd.web.CompanionWorld.Token;

import com.dnd.data.CampaignRepositories;
import com.dnd.model.character.PlayerCharacter;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Interop harness: a companion server on 127.0.0.1 with synthetic identities, an in-memory directory and a
 * moving synthetic map. Never touches Firebase or a tunnel; the player's Firebase login write is simulated from stdin.
 * Usage: {@code SyntheticCompanionServer [port] [webOrigin]}; {@code webOrigin} (default {@code http://127.0.0.1:5173}) is
 * the only origin CORS allows, e.g. the web client's dev server. The host's own URL is {@code http://127.0.0.1:<port>}.
 */
public final class SyntheticCompanionServer {
    private SyntheticCompanionServer() { }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8787;
        Path work = Files.createTempDirectory("almerion-synthetic");
        String webOrigin = args.length > 1 ? args[1] : "http://127.0.0.1:5173";

        TestClock clock = new TestClock();
        clock.millis.set(System.currentTimeMillis());
        MemoryStore store = new MemoryStore();
        CompanionFixtures.member(store, "camp1", "gm", "uid-gm", "DM", 1);
        CompanionFixtures.member(store, "camp1", "alice", "uid-alice", "PLAYER", 1);
        CompanionFixtures.member(store, "camp1", "bob", "uid-bob", "PLAYER", 1);
        CompanionFixtures.member(store, "other", "carol", "uid-carol", "PLAYER", 1);
        CharacterAssignments assignments = new CharacterAssignments(work.resolve("assignments.json"));
        assignments.grant("alice", 1, "pc-1", "gm");
        assignments.grant("alice", 1, "pc-2", "gm");
        Art art = new Art(Files.createDirectories(work.resolve("campaign")), "map1.s1",
            List.of(new Layer(null, "#336699", 0, 0, 12, 8, 0, 1.0), new Layer(null, "#884422", 5, 3, 2, 2, 1, 1.0)));

        CompanionServer server = new CompanionServer(new CompanionServer.Config(port, "camp1", "Synthetic campaign", "gm", webOrigin, true),
            new CompanionMembership(store, "camp1", () -> false, clock, 0), assignments, clock);
        Path campaign = work.resolve("campaign");
        PlayerCharacter cara = new PlayerCharacter();
        cara.setId("pc-free");
        cara.setName("Cara");
        cara.setLevel(2);
        cara.setBackstory("Raised by <b>owls</b>.");
        new CampaignRepositories(campaign).players().save(cara);
        CompanionPlayers players = new CompanionPlayers(campaign, "map1", assignments);
        AtomicReference<CompanionWorld.Area> highlight = new AtomicReference<>();
        server.setPlayerActions(new CompanionServer.PlayerActions() {
            @Override public boolean highlight(String characterId, CompanionWorld.Area area) {
                highlight.set(area);
                return true;
            }
            @Override public List<CompanionServer.FreeCharacter> freeCharacters() { return players.freeCharacters(); }
            @Override public Optional<ObjectNode> freeSheet(String id) { return players.freeSheet(id); }
            @Override public Optional<Path> freePortrait(String id) { return players.freePortrait(id); }
        });
        server.start();
        String hostUrl = "http://127.0.0.1:" + server.port();
        server.setPublicOrigin(hostUrl);
        Thread ticker = new Thread(() -> {
            for (int step = 0; !Thread.currentThread().isInterrupted(); step++) {
                clock.millis.set(System.currentTimeMillis());
                server.publish(world(step % 10, art, highlight.get()));
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
            }
        }, "synthetic-ticker");
        ticker.setDaemon(true);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> { ticker.interrupt(); server.stop(); }));
        ticker.start();

        System.out.println("Synthetic companion server: " + hostUrl + "  (CORS allows only " + server.webOrigin() + ")");
        System.out.println("Accounts: alice (pc-1 Aria, whose turn it is, pc-2 Bram), bob (member, no grants, may read the free Cara), carol (other campaign), gm (host).");
        System.out.println("Login: POST /api/v1/session/challenge, then simulate the player's Firebase write by typing");
        System.out.println("  login <accountKey> <nonce> [hostUrl]     (hostUrl defaults to " + hostUrl + ")");
        System.out.println("here, then POST /api/v1/session {accountKey, nonce}. Press Ctrl+C to stop.");
        java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
        for (String line; (line = in.readLine()) != null; ) {
            String[] parts = line.trim().split("\\s+");
            if ((parts.length == 3 || parts.length == 4) && parts[0].equals("login")) {
                CompanionFixtures.login(store, clock, "camp1", parts[1], parts[2], "gm", parts.length == 4 ? parts[3] : hostUrl);
                System.out.println("Wrote companionLogins/camp1/" + parts[1]);
            } else if (!line.isBlank()) {
                System.out.println("Usage: login <accountKey> <nonce> [hostUrl]");
            }
        }
        Thread.currentThread().join();
    }

    /** Aria walks east along row 2, revealing cells; Bram is never placed (status not_on_map). */
    private static CompanionWorld world(int step, Art art, CompanionWorld.Area highlight) {
        int ariaX = 1 + step;
        List<Cell> cells = new ArrayList<>();
        for (int x = Math.max(0, ariaX - 2); x <= Math.min(11, ariaX + 2); x++)
            for (int y = 0; y < 5; y++) cells.add(new Cell(x, y, y == 0 ? "DIFFICULT" : "NORMAL", y == 0, TileRenderer.artVersion(art, x, y)));
        List<Token> tokens = new ArrayList<>(List.of(new Token("a:aria", "Aria", ariaX, 2, "player", true)));
        if (Math.abs(ariaX - 6) <= 2) tokens.add(new Token("a:goblin", "Monster", 6, 3, "monster", false));
        Map<String, CompanionWorld.View> views = new HashMap<>();
        views.put("pc-1", new Frame("map1.s1", "Synthetic keep", 12, 8, cells, tokens, List.of(),
            new CompanionWorld.Turn(true, List.of(new CompanionWorld.Square(ariaX, 1)), highlight)));
        views.put("pc-2", new CompanionWorld.Unavailable("not_on_map"));
        return new CompanionWorld(Map.of("pc-1", "Aria", "pc-2", "Bram"), views, art);
    }
}
