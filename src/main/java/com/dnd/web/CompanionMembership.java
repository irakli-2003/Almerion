package com.dnd.web;

import com.dnd.cloud.CloudStore;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Who belongs to the hosted campaign right now, read from the shared directory. Results are
 * cached briefly; an offline directory makes every lookup fail closed.
 */
public final class CompanionMembership {
    /** A current member. {@code epoch} is the durable membership epoch, or 0 if never stamped. */
    public record Member(String accountKey, String username, boolean gm, long epoch) { }

    public static final class UnavailableException extends RuntimeException {
        UnavailableException(String message) { super(message); }
    }

    private final CloudStore store;
    private final String campaignId;
    private final BooleanSupplier offline;
    private final Clock clock;
    private final long ttlMillis;
    private Map<String, Member> members;
    private long loadedAt;

    public CompanionMembership(CloudStore store, String campaignId, BooleanSupplier offline, Clock clock, long ttlMillis) {
        this.store = Objects.requireNonNull(store);
        this.campaignId = Objects.requireNonNull(campaignId);
        this.offline = Objects.requireNonNull(offline);
        this.clock = Objects.requireNonNull(clock);
        this.ttlMillis = ttlMillis;
    }

    public String campaignId() { return campaignId; }

    public synchronized Optional<Member> byKey(String accountKey) {
        return Optional.ofNullable(current().get(accountKey));
    }

    /** Re-reads the directory now and returns the member, bypassing the cache. */
    public synchronized Optional<Member> freshByKey(String accountKey) {
        members = null;
        return byKey(accountKey);
    }

    /**
     * A companion login record a player wrote with its own Firebase sign-in. Cloud rules only accept it from
     * the verified owner of {@code accountKey} while that account is a member, and only let the host DM read it.
     */
    public record Login(String nonce, String hostKey, String hostUrl, long createdAt) { }

    /** Reads and deletes the login record for {@code accountKey}, so it can be used at most once. */
    public synchronized Optional<Login> consumeLogin(String accountKey) {
        String path = "companionLogins/" + campaignId + "/" + accountKey;
        JsonNode node = read(path);
        if (node == null || node.isNull() || node.isMissingNode()) return Optional.empty();
        try {
            store.delete(path);
        } catch (RuntimeException e) {
            throw new UnavailableException("The campaign directory can't be reached.");
        }
        if (!node.path("nonce").isTextual() || !node.path("hostKey").isTextual() || !node.path("hostUrl").isTextual()
                || !node.path("createdAt").canConvertToLong())
            return Optional.empty();
        return Optional.of(new Login(node.path("nonce").asText(), node.path("hostKey").asText(), node.path("hostUrl").asText(),
            node.path("createdAt").asLong()));
    }

    /** Forces the next lookup to re-read the directory. */
    public synchronized void invalidate() {
        members = null;
    }

    private Map<String, Member> current() {
        long now = clock.millis();
        if (members != null && now - loadedAt < ttlMillis) return members;
        JsonNode node = read("campaigns/" + campaignId + "/members");
        Map<String, Member> next = new HashMap<>();
        if (node != null && node.isObject()) {
            node.fields().forEachRemaining(entry -> {
                JsonNode m = entry.getValue();
                String role = m.path("role").asText();
                if (!m.path("username").isTextual() || !("DM".equals(role) || "PLAYER".equals(role))) return;
                long epoch = m.path("epoch").canConvertToLong() ? m.path("epoch").asLong() : 0;
                next.put(entry.getKey(), new Member(entry.getKey(), m.path("username").asText(), "DM".equals(role), epoch));
            });
        }
        members = Map.copyOf(next);
        loadedAt = now;
        return members;
    }

    private JsonNode read(String path) {
        JsonNode node;
        try {
            node = store.get(path);
        } catch (RuntimeException e) {
            members = null;
            throw new UnavailableException("The campaign directory can't be reached.");
        }
        if (offline.getAsBoolean()) {
            members = null;
            throw new UnavailableException("The campaign directory is offline.");
        }
        return node;
    }
}
