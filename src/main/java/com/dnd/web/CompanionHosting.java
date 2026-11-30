package com.dnd.web;

import com.dnd.cloud.CloudStore;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Who may host the web companion. During the pilot only accounts listed under
 * {@code hostingAdmins/<accountKey>} (set from the Firebase console; no client can write it) may
 * publish a campaign's {@code companionHost}. Setting {@code hostingPolicy/anyGm} relaxes this to
 * every GM of their own campaigns. Firebase rules enforce the same condition on the published
 * record, which is the only way players discover a host.
 */
public final class CompanionHosting {
    static final Pattern PUBLIC_ORIGIN = Pattern.compile(
        "https://[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+/?");

    private CompanionHosting() { }

    public static final class NotAllowedException extends RuntimeException {
        NotAllowedException(String message) { super(message); }
    }

    /** Throws unless {@code accountKey} is a GM of the campaign and allowed to host it. */
    public static void requireMayHost(CloudStore store, String campaignId, String accountKey) {
        JsonNode role = store.get("campaigns/" + campaignId + "/members/" + accountKey + "/role");
        if (role == null || !"DM".equals(role.asText()))
            throw new NotAllowedException("Only a Game Master of this campaign can host its web companion.");
        if (!mayHost(store, accountKey))
            throw new NotAllowedException("Web companion hosting is limited to the app administrator during the pilot.");
    }

    public static boolean mayHost(CloudStore store, String accountKey) {
        JsonNode admin = store.get("hostingAdmins/" + accountKey);
        if (admin != null && admin.isBoolean() && admin.asBoolean()) return true;
        JsonNode anyGm = store.get("hostingPolicy/anyGm");
        return anyGm != null && anyGm.isBoolean() && anyGm.asBoolean();
    }

    /** Publishes the public origin players should use. Firebase rules repeat the gate. */
    public static String publish(CloudStore store, String campaignId, String accountKey, String url) {
        String origin = normalizeOrigin(url);
        requireMayHost(store, campaignId, accountKey);
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("url", origin);
        record.put("hostKey", accountKey);
        record.put("startedAtMillis", System.currentTimeMillis());
        store.put("campaigns/" + campaignId + "/companionHost", record);
        return origin;
    }

    public static void withdraw(CloudStore store, String campaignId) {
        store.delete("campaigns/" + campaignId + "/companionHost");
    }

    /**
     * The single owner-controlled site that serves sign-in and the player page: an https origin set with
     * {@code -Ddnd.companion.webOrigin}, else {@code configured} ({@code webOrigin} in {@code cloud.properties}),
     * else Firebase Hosting's {@code https://<projectId>.web.app}. Hosts never serve that page themselves, so a
     * GM's laptop can't capture players' Firebase sign-in.
     */
    public static String webOrigin(String configured, String projectId) {
        String override = System.getProperty("dnd.companion.webOrigin");
        if (override != null && !override.isBlank()) return normalizeOrigin(override);
        if (configured != null && !configured.isBlank()) return normalizeOrigin(configured);
        return webOrigin(projectId);
    }

    public static String webOrigin(String projectId) {
        String override = System.getProperty("dnd.companion.webOrigin");
        if (override != null && !override.isBlank()) return normalizeOrigin(override);
        if (projectId == null || !projectId.matches("[a-z0-9-]{4,64}"))
            throw new IllegalStateException("The companion site can't be worked out; set -Ddnd.companion.webOrigin.");
        return "https://" + projectId + ".web.app";
    }

    /** {@code https://host} without path, query or port; rejects anything else. */
    public static String normalizeOrigin(String url) {
        String value = url == null ? "" : url.trim().toLowerCase(java.util.Locale.ROOT);
        if (value.length() > 200 || !PUBLIC_ORIGIN.matcher(value).matches())
            throw new IllegalArgumentException("The public address must look like https://name.example.com");
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
