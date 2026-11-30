package com.dnd.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies Firebase Authentication ID tokens locally, without a service account: RS256 against
 * Google's published securetoken keys, the project's audience and issuer, the token lifetime and
 * a verified email address.
 */
public final class FirebaseIdTokenVerifier {
    public static final int MAX_TOKEN_LENGTH = 8192;
    private static final long SKEW_SECONDS = 300;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Base64.Decoder URL = Base64.getUrlDecoder();

    /** A verified Firebase identity. */
    public record Identity(String uid, String email) { }

    /** Looks up a signing key by its key id; {@code null} when unknown. */
    @FunctionalInterface
    public interface KeySource {
        PublicKey key(String keyId);
    }

    public static final class InvalidTokenException extends RuntimeException {
        private final boolean unverifiedEmail;

        InvalidTokenException(String message) { this(message, false); }

        InvalidTokenException(String message, boolean unverifiedEmail) {
            super(message);
            this.unverifiedEmail = unverifiedEmail;
        }

        public boolean unverifiedEmail() { return unverifiedEmail; }
    }

    private final String projectId;
    private final KeySource keys;
    private final Clock clock;

    public FirebaseIdTokenVerifier(String projectId, KeySource keys, Clock clock) {
        if (projectId == null || !projectId.matches("[a-z0-9-]{4,64}"))
            throw new IllegalArgumentException("A Firebase project id is required.");
        this.projectId = projectId;
        this.keys = Objects.requireNonNull(keys);
        this.clock = Objects.requireNonNull(clock);
    }

    public String projectId() { return projectId; }

    public Identity verify(String token) {
        if (token == null || token.isEmpty() || token.length() > MAX_TOKEN_LENGTH)
            throw new InvalidTokenException("Missing or oversized token.");
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) throw new InvalidTokenException("Malformed token.");
        JsonNode header = decode(parts[0]);
        JsonNode payload = decode(parts[1]);
        if (!"RS256".equals(header.path("alg").asText()) || !header.path("kid").isTextual())
            throw new InvalidTokenException("Unsupported token algorithm.");
        PublicKey key = keys.key(header.path("kid").asText());
        if (key == null) throw new InvalidTokenException("Unknown signing key.");
        boolean signed;
        try {
            Signature rsa = Signature.getInstance("SHA256withRSA");
            rsa.initVerify(key);
            rsa.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            signed = rsa.verify(URL.decode(parts[2]));
        } catch (Exception e) {
            signed = false;
        }
        if (!signed) throw new InvalidTokenException("Bad token signature.");
        long now = clock.instant().getEpochSecond();
        if (!projectId.equals(payload.path("aud").asText())
                || !("https://securetoken.google.com/" + projectId).equals(payload.path("iss").asText()))
            throw new InvalidTokenException("Token is for another project.");
        if (!payload.path("exp").canConvertToLong() || payload.path("exp").asLong() <= now)
            throw new InvalidTokenException("Token expired.");
        if (!payload.path("iat").canConvertToLong() || payload.path("iat").asLong() > now + SKEW_SECONDS)
            throw new InvalidTokenException("Token issued in the future.");
        if (payload.has("auth_time") && (!payload.path("auth_time").canConvertToLong()
                || payload.path("auth_time").asLong() > now + SKEW_SECONDS))
            throw new InvalidTokenException("Token authenticated in the future.");
        String uid = payload.path("sub").asText("");
        if (uid.isEmpty() || uid.length() > 128 || !uid.equals(payload.path("user_id").asText(uid)))
            throw new InvalidTokenException("Token has no subject.");
        if (!payload.path("email_verified").asBoolean(false) || !payload.path("email").isTextual())
            throw new InvalidTokenException("Email address is not verified.", true);
        return new Identity(uid, payload.path("email").asText());
    }

    private static JsonNode decode(String part) {
        JsonNode node;
        try {
            node = JSON.readTree(URL.decode(part));
        } catch (Exception e) {
            node = null;
        }
        if (node == null || !node.isObject()) throw new InvalidTokenException("Malformed token.");
        return node;
    }

    /** Google's securetoken JWKS, cached for the advertised max-age and refreshed for unseen key ids. */
    public static final class GoogleKeys implements KeySource {
        static final URI JWKS = URI.create(
            "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com");
        private static final Pattern MAX_AGE = Pattern.compile("max-age=(\\d+)");
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        private final Clock clock;
        private Map<String, PublicKey> cached = Map.of();
        private long expiresAt;
        private long lastFetch = Long.MIN_VALUE / 2;

        public GoogleKeys(Clock clock) { this.clock = clock; }

        @Override public synchronized PublicKey key(String keyId) {
            long now = clock.millis();
            PublicKey key = now < expiresAt ? cached.get(keyId) : null;
            if (key == null && now - lastFetch > 60_000) {
                lastFetch = now;
                try {
                    refresh(now);
                } catch (Exception e) {
                    return null;
                }
                key = cached.get(keyId);
            }
            return key;
        }

        private void refresh(long now) throws Exception {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(JWKS).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException("JWKS " + response.statusCode());
            Map<String, PublicKey> next = new HashMap<>();
            KeyFactory rsa = KeyFactory.getInstance("RSA");
            for (JsonNode jwk : JSON.readTree(response.body()).path("keys")) {
                if (!"RSA".equals(jwk.path("kty").asText()) || !jwk.path("kid").isTextual()) continue;
                next.put(jwk.path("kid").asText(), rsa.generatePublic(new RSAPublicKeySpec(
                    new BigInteger(1, URL.decode(jwk.path("n").asText())), new BigInteger(1, URL.decode(jwk.path("e").asText())))));
            }
            if (next.isEmpty()) throw new IllegalStateException("JWKS has no keys");
            long maxAge = 3600;
            Matcher m = MAX_AGE.matcher(response.headers().firstValue("cache-control").orElse(""));
            if (m.find()) maxAge = Math.min(Long.parseLong(m.group(1)), 86_400);
            cached = Map.copyOf(next);
            expiresAt = now + maxAge * 1000;
        }
    }
}
