package com.dnd.web;

import com.dnd.cloud.CloudStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

/** Synthetic directory data for web companion tests. No network. */
final class CompanionFixtures {
    static final String PROJECT = "almerion-test";
    static final ObjectMapper JSON = new ObjectMapper();

    static final String HOST_URL = "https://abc-def.trycloudflare.com";
    static final String WEB_ORIGIN = "https://almerion-test.web.app";

    private CompanionFixtures() { }

    /**
     * What the player's browser writes with its own Firebase sign-in. Cloud rules (tested against the emulator) ensure
     * only the verified owner of {@code key}, while a member, can write it, and only naming the live host's key and URL;
     * here the directory is trusted.
     */
    static void login(MemoryStore store, TestClock clock, String campaign, String key, String nonce, String hostKey) {
        login(store, clock, campaign, key, nonce, hostKey, HOST_URL);
    }

    static void login(MemoryStore store, TestClock clock, String campaign, String key, String nonce, String hostKey, String hostUrl) {
        store.put("companionLogins/" + campaign + "/" + key, JSON.createObjectNode().put("nonce", nonce)
            .put("hostKey", hostKey).put("hostUrl", hostUrl).put("createdAt", clock.millis()));
    }

    static void member(MemoryStore store, String campaign, String key, String uid, String role, long epoch) {
        store.put("profiles/" + key, JSON.createObjectNode().put("uid", uid).put("username", key));
        ObjectNode m = JSON.createObjectNode().put("username", key).put("role", role);
        if (epoch > 0) m.put("epoch", epoch);
        store.put("campaigns/" + campaign + "/members/" + key, m);
    }

    /** A controllable clock. */
    static final class TestClock extends Clock {
        final AtomicLong millis = new AtomicLong(1_800_000_000_000L);

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis.get()); }
        @Override public long millis() { return millis.get(); }
        void advance(long ms) { millis.addAndGet(ms); }
    }

    /** A JSON tree with Firebase-like paths. */
    static final class MemoryStore implements CloudStore {
        private final ObjectNode root = JSON.createObjectNode();
        volatile boolean failing;

        @Override
        public synchronized JsonNode get(String path) {
            if (failing) throw new CloudException("down", true);
            JsonNode node = root;
            for (String part : path.split("/")) {
                node = node.get(part);
                if (node == null) return null;
            }
            return node.deepCopy();
        }

        @Override
        public synchronized void put(String path, Object value) {
            String[] parts = path.split("/");
            ObjectNode node = root;
            for (int i = 0; i < parts.length - 1; i++) {
                JsonNode child = node.get(parts[i]);
                node = child instanceof ObjectNode o ? o : node.putObject(parts[i]);
            }
            node.set(parts[parts.length - 1], JSON.valueToTree(value));
        }

        @Override
        public synchronized void delete(String path) {
            String[] parts = path.split("/");
            JsonNode node = root;
            for (int i = 0; i < parts.length - 1 && node != null; i++) node = node.get(parts[i]);
            if (node instanceof ObjectNode o) o.remove(parts[parts.length - 1]);
        }
    }
}
