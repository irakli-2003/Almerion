package com.dnd.web;

import com.dnd.cloud.CloudStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;

/** Synthetic Firebase identities and directory data for web companion tests. No network. */
final class CompanionFixtures {
    static final String PROJECT = "almerion-test";
    static final ObjectMapper JSON = new ObjectMapper();
    private static final KeyPair KEYS = keys();

    private CompanionFixtures() { }

    static FirebaseIdTokenVerifier verifier(Clock clock) {
        return new FirebaseIdTokenVerifier(PROJECT, kid -> "k1".equals(kid) ? KEYS.getPublic() : null, clock);
    }

    static String token(TestClock clock, String uid, boolean verified) {
        long now = clock.millis() / 1000;
        ObjectNode payload = JSON.createObjectNode().put("aud", PROJECT).put("iss", "https://securetoken.google.com/" + PROJECT)
            .put("sub", uid).put("user_id", uid).put("email", uid + "@example.test").put("email_verified", verified)
            .put("iat", now - 10).put("auth_time", now - 10).put("exp", now + 3600);
        return sign(JSON.createObjectNode().put("alg", "RS256").put("kid", "k1"), payload, KEYS);
    }

    static String sign(ObjectNode header, ObjectNode payload, KeyPair keys) {
        try {
            Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
            String body = url.encodeToString(JSON.writeValueAsBytes(header)) + "." + url.encodeToString(JSON.writeValueAsBytes(payload));
            Signature rsa = Signature.getInstance("SHA256withRSA");
            rsa.initSign(keys.getPrivate());
            rsa.update(body.getBytes(StandardCharsets.US_ASCII));
            return body + "." + url.encodeToString(rsa.sign());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static KeyPair keys() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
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
