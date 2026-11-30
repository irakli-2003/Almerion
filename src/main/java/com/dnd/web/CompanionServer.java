package com.dnd.web;

import com.dnd.web.CompanionMembership.Member;
import com.dnd.web.CompanionWorld.Frame;
import com.dnd.web.CompanionWorld.View;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The web companion server: lets campaign members follow, read only, what their assigned
 * characters can see on the GM's live map. It listens on 127.0.0.1 only; players reach it through
 * a tunnel the GM runs (see Documentation/web-companion-server.md). It has no JavaFX dependency so
 * the same code can later run headless.
 */
public final class CompanionServer implements AutoCloseable {
    public static final int DEFAULT_PORT = 8787;
    static final long SESSION_MILLIS = 60 * 60_000L;
    static final long SESSION_IDLE_MILLIS = 15 * 60_000L;
    static final long PING_MILLIS = 15_000;
    static final int MAX_BODY = 16 * 1024;
    static final int MAX_EVENT_BYTES = 2 * 1024 * 1024;
    static final int MAX_STREAMS = 24;
    static final int MAX_STREAMS_PER_SESSION = 4;
    static final int MAX_SESSIONS = 256;
    static final int MAX_SESSIONS_PER_ACCOUNT = 8;
    static final long CHALLENGE_MILLIS = 60_000;
    static final long CLOCK_SKEW_MILLIS = 30_000;
    static final int MAX_CHALLENGES = 512;
    static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:; "
        + "connect-src 'self' https://identitytoolkit.googleapis.com https://securetoken.googleapis.com; "
        + "frame-ancestors 'none'; base-uri 'none'; form-action 'none'";
    private static final System.Logger LOG = System.getLogger(CompanionServer.class.getName());
    private static final Pattern STREAM = Pattern.compile("/api/v1/characters/([A-Za-z0-9_-]{1,128})/stream");
    private static final Pattern TILE = Pattern.compile("/api/v1/characters/([A-Za-z0-9_-]{1,128})/tiles/(\\d{1,3})/(\\d{1,3})\\.png");
    private static final SecureRandom RANDOM = new SecureRandom();

    static {
        // Bound how long a client may take to send a request; responses (streams) stay open.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null)
            System.setProperty("sun.net.httpserver.maxReqTime", "30");
    }

    /** Fixed settings for one hosting run. {@code bundleDir} may be null for a placeholder page. */
    /**
     * {@code databaseUrl} and {@code apiKey} are the public Firebase web config; when set, the bundled client may
     * read the campaign directory directly with the player's own Firebase sign-in.
     */
    public record Config(int port, String campaignId, String campaignName, String hostKey, Path bundleDir,
                         String databaseUrl, String apiKey, String projectId) {
        public Config {
            Objects.requireNonNull(campaignId);
            Objects.requireNonNull(hostKey);
            campaignName = Objects.toString(campaignName, "");
            databaseUrl = databaseOrigin(databaseUrl);
            apiKey = apiKey == null || !apiKey.matches("[A-Za-z0-9_-]{10,100}") ? null : apiKey;
            projectId = projectId == null || !projectId.matches("[a-z0-9-]{1,64}") ? null : projectId;
        }

        public Config(int port, String campaignId, String campaignName, String hostKey, Path bundleDir,
                      String databaseUrl, String apiKey) {
            this(port, campaignId, campaignName, hostKey, bundleDir, databaseUrl, apiKey, null);
        }

        public Config(int port, String campaignId, String campaignName, String hostKey, Path bundleDir) {
            this(port, campaignId, campaignName, hostKey, bundleDir, null, null, null);
        }

        /** Content-Security-Policy for every response. */
        String csp() {
            String rtdb = databaseUrl == null ? "" : " " + databaseUrl + " wss://" + databaseUrl.substring("https://".length());
            return CSP.replace("https://securetoken.googleapis.com;", "https://securetoken.googleapis.com" + rtdb + ";");
        }

        private static String databaseOrigin(String url) {
            if (url == null || url.isBlank()) return null;
            try {
                URI uri = URI.create(url.trim());
                String host = uri.getHost();
                if (!"https".equals(uri.getScheme()) || host == null || uri.getPort() != -1 || uri.getUserInfo() != null
                        || !host.matches("[a-z0-9-]+(\\.[a-z0-9-]+)*\\.(firebaseio\\.com|firebasedatabase\\.app)")) return null;
                return "https://" + host;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    private final Config config;
    private final CompanionMembership membership;
    private final CharacterAssignments assignments;
    private final TileRenderer tiles = new TileRenderer();
    private final Clock clock;
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<CompanionWorld> world = new AtomicReference<>(CompanionWorld.EMPTY);
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Set<Stream> streams = ConcurrentHashMap.newKeySet();
    private final RateLimiter apiLimit = new RateLimiter(60, 1.0);
    private final RateLimiter sessionLimit = new RateLimiter(10, 10 / 60.0);
    private final RateLimiter challengeLimit = new RateLimiter(10, 10 / 60.0);
    private final Map<String, Long> challenges = new java.util.HashMap<>();
    private final AtomicBoolean evaluationPending = new AtomicBoolean();
    private final Object evaluation = new Object();
    private volatile String publicOrigin;
    private HttpServer server;
    private ExecutorService workers;
    private ScheduledExecutorService scheduler;
    private volatile boolean stopped;

    public CompanionServer(Config config, CompanionMembership membership,
                           CharacterAssignments assignments, Clock clock) {
        this.config = Objects.requireNonNull(config);
        this.membership = Objects.requireNonNull(membership);
        this.assignments = Objects.requireNonNull(assignments);
        this.clock = Objects.requireNonNull(clock);
        if (!membership.campaignId().equals(config.campaignId()))
            throw new IllegalArgumentException("Membership is for another campaign.");
        assignments.listen(assignmentListener);
    }

    private final Runnable assignmentListener = this::requestEvaluation;

    /** Starts listening on 127.0.0.1; returns the bound port. */
    public synchronized int start() throws IOException {
        if (server != null) return port();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), config.port()), 32);
        workers = Executors.newFixedThreadPool(MAX_STREAMS + 16, daemon("almerion-companion-http"));
        scheduler = Executors.newSingleThreadScheduledExecutor(daemon("almerion-companion-sweep"));
        server.setExecutor(workers);
        server.createContext("/", this::handle);
        server.start();
        scheduler.scheduleWithFixedDelay(this::evaluateAll, 2, 2, TimeUnit.SECONDS);
        return port();
    }

    public int port() { return server.getAddress().getPort(); }

    /** The https origin players use, e.g. from the tunnel; null while only local. */
    public void setPublicOrigin(String origin) {
        publicOrigin = origin == null ? null : CompanionHosting.normalizeOrigin(origin);
    }

    public String publicOrigin() { return publicOrigin; }

    /** Publishes what every character sees now; open streams receive the difference. */
    public void publish(CompanionWorld next) {
        world.set(Objects.requireNonNull(next));
        requestEvaluation();
    }

    public int openStreams() { return streams.size(); }

    @Override public void close() { stop(); }

    public synchronized void stop() {
        if (server == null || stopped) return;
        stopped = true;
        assignments.unlisten(assignmentListener);
        for (Stream s : List.copyOf(streams)) s.close("shutdown");
        server.stop(1);
        scheduler.shutdownNow();
        workers.shutdownNow();
        sessions.clear();
    }

    // ── Validity ────────────────────────────────────────────────────────────

    private void requestEvaluation() {
        if (scheduler == null || stopped || !evaluationPending.compareAndSet(false, true)) return;
        try {
            scheduler.execute(() -> {
                evaluationPending.set(false);
                evaluateAll();
            });
        } catch (RuntimeException e) {
            evaluationPending.set(false);
        }
    }

    private void evaluateAll() {
        try {
            assignments.refresh();
        } catch (RuntimeException ignored) {
            // A refresh failure keeps the last grants; they can only shrink on a later read.
        }
        long now = clock.millis();
        sessions.values().removeIf(s -> s.expired(now) && s.streams.isEmpty());
        for (Stream s : List.copyOf(streams)) evaluate(s);
    }

    private void evaluate(Stream stream) {
        synchronized (evaluation) {
            if (stream.closed) return;
            Session session = stream.session;
            if (session.revoked || clock.millis() >= session.expiresAt) {
                stream.close("expired");
                return;
            }
            Optional<Member> member;
            try {
                member = membership.byKey(session.accountKey);
            } catch (CompanionMembership.UnavailableException e) {
                stream.send(stream.projector.next(new CompanionWorld.Unavailable("directory_unavailable")));
                return;
            }
            if (member.isEmpty() || member.get().epoch() != session.epoch) {
                session.revoked = true;
                stream.close("membership");
                return;
            }
            CompanionWorld current = world.get();
            if (!current.characterNames().containsKey(stream.characterId)) {
                stream.close("character");
                return;
            }
            if (!assignments.allows(session.accountKey, session.epoch, stream.characterId)) {
                stream.close("revoked");
                return;
            }
            View view = current.views().getOrDefault(stream.characterId, new CompanionWorld.Unavailable("not_on_map"));
            List<StreamProjector.Event> events = stream.projector.next(view);
            // Unreachable within the map and token caps; kept so a bug can't send an oversized frame.
            if (events.stream().anyMatch(e -> e.data().toString().getBytes(StandardCharsets.UTF_8).length > MAX_EVENT_BYTES))
                events = stream.projector.next(new CompanionWorld.Unavailable("map_too_large"));
            stream.send(events);
        }
    }

    // ── HTTP ────────────────────────────────────────────────────────────────

    private void handle(HttpExchange exchange) throws IOException {
        int status = 500;
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getRawPath();
        try {
            status = route(exchange, method, path == null ? "" : path);
        } catch (HttpError e) {
            status = e.status;
            error(exchange, e);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Web companion request failed: " + e.getClass().getSimpleName());
            status = 500;
            error(exchange, new HttpError(500, "internal", "Something went wrong."));
        } finally {
            LOG.log(System.Logger.Level.DEBUG, () -> method + " " + sanitize(path) + " " + exchange.getResponseCode());
            exchange.close();
        }
    }

    private int route(HttpExchange exchange, String method, String path) throws IOException {
        Headers h = exchange.getResponseHeaders();
        h.set("X-Content-Type-Options", "nosniff");
        h.set("Referrer-Policy", "no-referrer");
        h.set("X-Frame-Options", "DENY");
        h.set("Content-Security-Policy", config.csp());
        if (path.length() > 2048 || !path.startsWith("/")) throw new HttpError(400, "bad_request", "Bad path.");
        checkHost(exchange);
        checkOrigin(exchange, method);
        if (!path.startsWith("/api/")) return serveStatic(exchange, method, path);
        h.set("Cache-Control", "no-store");
        String ip = clientIp(exchange);
        if (!apiLimit.take(ip)) throw rateLimited();
        if (path.equals("/api/v1/info") && method.equals("GET")) return sendJson(exchange, 200, info());
        if (path.equals("/api/v1/session/challenge")) {
            if (!method.equals("POST")) throw new HttpError(405, "bad_request", "Method not allowed.");
            readBody(exchange);
            if (!challengeLimit.take(ip)) throw rateLimited();
            return sendJson(exchange, 200, challenge());
        }
        if (path.equals("/api/v1/session")) {
            if (method.equals("POST")) {
                if (!sessionLimit.take(ip)) throw rateLimited();
                return sendJson(exchange, 200, createSession(exchange));
            }
            if (method.equals("DELETE")) {
                readBody(exchange);
                session(exchange).ifPresent(this::endSession);
                return sendEmpty(exchange, 204);
            }
            throw new HttpError(405, "bad_request", "Method not allowed.");
        }
        if (!method.equals("GET")) throw new HttpError(405, "bad_request", "Method not allowed.");
        if (path.equals("/api/v1/characters")) return sendJson(exchange, 200, characters(requireSession(exchange)));
        Matcher stream = STREAM.matcher(path);
        if (stream.matches()) return stream(exchange, requireSession(exchange), stream.group(1));
        Matcher tile = TILE.matcher(path);
        if (tile.matches())
            return tile(exchange, requireSession(exchange), tile.group(1), Integer.parseInt(tile.group(2)), Integer.parseInt(tile.group(3)));
        throw new HttpError(404, "not_found", "Not found.");
    }

    private ObjectNode info() {
        ObjectNode out = json.createObjectNode();
        out.put("server", "almerion-companion");
        out.put("api", 1);
        out.put("campaignId", config.campaignId());
        out.put("campaignName", config.campaignName());
        out.put("firebaseProjectId", config.projectId());
        out.put("firebaseDatabaseUrl", config.databaseUrl());
        out.put("firebaseApiKey", config.apiKey());
        out.put("hostKey", config.hostKey());
        return out;
    }

    private ObjectNode challenge() {
        long now = clock.millis();
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        long expiresAt = now + CHALLENGE_MILLIS;
        synchronized (challenges) {
            challenges.values().removeIf(expiry -> expiry <= now);
            if (challenges.size() >= MAX_CHALLENGES) throw rateLimited();
            challenges.put(nonce, expiresAt);
        }
        ObjectNode out = json.createObjectNode();
        out.put("nonce", nonce);
        out.put("expiresAt", expiresAt);
        out.put("campaignId", config.campaignId());
        out.put("hostKey", config.hostKey());
        out.put("loginPath", "almerion-cloud/companionLogins/" + config.campaignId() + "/{accountKey}");
        return out;
    }

    private ObjectNode createSession(HttpExchange exchange) throws IOException {
        if (bearer(exchange).isPresent())
            throw new HttpError(400, "bad_request", "Do not send a sign-in token to the host.");
        JsonNode body;
        try {
            body = json.readTree(readBody(exchange));
        } catch (IOException e) {
            throw new HttpError(400, "bad_request", "Malformed request.");
        }
        if (body == null || !body.isObject() || body.size() != 2 || !body.path("accountKey").isTextual() || !body.path("nonce").isTextual())
            throw new HttpError(400, "bad_request", "Expected {accountKey, nonce}.");
        String accountKey = body.path("accountKey").asText();
        String nonce = body.path("nonce").asText();
        if (!accountKey.matches("[a-z0-9_-]{1,768}") || !nonce.matches("[A-Za-z0-9_-]{43}"))
            throw new HttpError(400, "bad_request", "Expected {accountKey, nonce}.");
        long now = clock.millis();
        Long expiry;
        synchronized (challenges) {
            expiry = challenges.remove(nonce);
        }
        if (expiry == null || expiry <= now) throw new HttpError(401, "invalid_login", "That sign-in attempt expired. Try again.");
        CompanionMembership.Login login;
        try {
            login = membership.consumeLogin(accountKey).orElse(null);
        } catch (CompanionMembership.UnavailableException e) {
            throw new HttpError(503, "unavailable", "The campaign directory can't be reached right now.");
        }
        if (login == null || !MessageDigest.isEqual(login.nonce().getBytes(StandardCharsets.UTF_8), nonce.getBytes(StandardCharsets.UTF_8))
                || !login.hostKey().equals(config.hostKey())
                || login.createdAt() < expiry - CHALLENGE_MILLIS - CLOCK_SKEW_MILLIS || login.createdAt() > now + CLOCK_SKEW_MILLIS)
            throw new HttpError(401, "invalid_login", "That sign-in attempt could not be confirmed. Try again.");
        Member member = currentMember(() -> membership.freshByKey(accountKey));
        if (member == null || member.epoch() < 1)
            throw new HttpError(403, "not_member", "This account is not a member of the hosted campaign.");
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Session session = new Session(member.accountKey(), member.username(), member.epoch(), now + SESSION_MILLIS, now);
        synchronized (sessions) {
            sessions.values().removeIf(s -> s.expired(now) && s.streams.isEmpty());
            List<Map.Entry<String, Session>> mine = sessions.entrySet().stream()
                .filter(e -> e.getValue().accountKey.equals(member.accountKey()))
                .sorted((a, b) -> Long.compare(a.getValue().expiresAt, b.getValue().expiresAt)).toList();
            for (int i = 0; i <= mine.size() - MAX_SESSIONS_PER_ACCOUNT; i++) endSession(mine.get(i).getValue());
            if (sessions.size() >= MAX_SESSIONS) throw rateLimited();
            sessions.put(hash(secret), session);
        }
        ObjectNode out = json.createObjectNode();
        out.put("token", secret);
        out.put("expiresAt", session.expiresAt);
        out.put("accountKey", member.accountKey());
        out.put("username", member.username());
        out.put("campaignId", config.campaignId());
        return out;
    }

    private void endSession(Session session) {
        session.revoked = true;
        sessions.values().remove(session);
        for (Stream s : List.copyOf(session.streams)) s.close("expired");
    }

    private ObjectNode characters(Session session) {
        CompanionWorld current = world.get();
        ObjectNode out = json.createObjectNode();
        out.put("campaignId", config.campaignId());
        ArrayNode list = out.putArray("characters");
        for (String id : assignments.charactersOf(session.accountKey, session.epoch)) {
            String name = current.characterNames().get(id);
            Optional<String> publicId = CompanionWorld.publicId(id);
            if (name == null || publicId.isEmpty()) continue;
            list.addObject().put("characterId", publicId.get()).put("name", StreamProjector.truncate(name, 100))
                .put("available", current.views().get(id) instanceof Frame);
        }
        return out;
    }

    private String assignedCharacter(Session session, String publicId) {
        String id = CompanionWorld.characterId(publicId).orElse(null);
        if (id == null || !world.get().characterNames().containsKey(id)
                || !assignments.allows(session.accountKey, session.epoch, id))
            throw new HttpError(404, "not_assigned", "That character isn't assigned to you.");
        return id;
    }

    private int stream(HttpExchange exchange, Session session, String publicId) throws IOException {
        String characterId = assignedCharacter(session, publicId);
        Stream stream = new Stream(session, characterId, new StreamProjector(json));
        synchronized (streams) {
            if (streams.size() >= MAX_STREAMS || session.streams.size() >= MAX_STREAMS_PER_SESSION) throw rateLimited();
            streams.add(stream);
            session.streams.add(stream);
        }
        try {
            Headers h = exchange.getResponseHeaders();
            h.set("Content-Type", "text/event-stream; charset=utf-8");
            h.set("X-Accel-Buffering", "no");
            exchange.sendResponseHeaders(200, 0);
            OutputStream out = exchange.getResponseBody();
            evaluate(stream);
            while (!stopped) {
                String frame = stream.queue.poll(PING_MILLIS, TimeUnit.MILLISECONDS);
                if (frame == null) frame = ":\n\n";
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
                session.touch(clock.millis());
                if (frame.startsWith("event: closed")) break;
            }
        } catch (IOException | InterruptedException e) {
            // The viewer went away or the server is stopping.
        } finally {
            stream.closed = true;
            streams.remove(stream);
            session.streams.remove(stream);
        }
        return 200;
    }

    private int tile(HttpExchange exchange, Session session, String publicId, int x, int y) throws IOException {
        String characterId = assignedCharacter(session, publicId);
        CompanionWorld current = world.get();
        View view = current.views().get(characterId);
        if (!(view instanceof Frame frame) || !frame.mapKey().equals(current.art().mapKey()))
            throw new HttpError(404, "not_found", "Not visible.");
        CompanionWorld.Cell cell = frame.cell(x, y).orElseThrow(() -> new HttpError(404, "not_found", "Not visible."));
        if (cell.art() == null) throw new HttpError(404, "not_found", "Not visible.");
        byte[] png = tiles.render(current.art(), x, y);
        Headers h = exchange.getResponseHeaders();
        h.set("Content-Type", "image/png");
        h.set("Cache-Control", "private, no-store");
        exchange.sendResponseHeaders(200, png.length);
        exchange.getResponseBody().write(png);
        return 200;
    }

    private Session requireSession(HttpExchange exchange) {
        Session session = session(exchange).orElseThrow(() -> new HttpError(401, "unauthenticated", "Sign in again."));
        Member member = currentMember(() -> membership.byKey(session.accountKey));
        if (member == null || member.epoch() != session.epoch) {
            endSession(session);
            throw new HttpError(403, "not_member", "This account is no longer a member of the hosted campaign.");
        }
        session.touch(clock.millis());
        return session;
    }

    private Optional<Session> session(HttpExchange exchange) {
        Optional<String> token = bearer(exchange);
        if (token.isEmpty() || token.get().length() > 64) return Optional.empty();
        Session session = sessions.get(hash(token.get()));
        if (session == null) return Optional.empty();
        if (session.revoked || session.expired(clock.millis())) {
            if (session.streams.isEmpty()) sessions.values().remove(session);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    private Member currentMember(java.util.function.Supplier<Optional<Member>> lookup) {
        try {
            return lookup.get().orElse(null);
        } catch (CompanionMembership.UnavailableException e) {
            throw new HttpError(503, "unavailable", "The campaign directory can't be reached right now.");
        }
    }

    // ── Hardening helpers ───────────────────────────────────────────────────

    private void checkHost(HttpExchange exchange) {
        String host = Objects.toString(exchange.getRequestHeaders().getFirst("Host"), "").toLowerCase(Locale.ROOT);
        int port = port();
        String origin = publicOrigin;
        boolean ok = host.equals("127.0.0.1:" + port) || host.equals("localhost:" + port)
            || (origin != null && host.equals(origin.substring("https://".length())));
        if (!ok) throw new HttpError(421, "forbidden_origin", "Unknown host.");
    }

    private void checkOrigin(HttpExchange exchange, String method) {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        boolean safe = method.equals("GET") || method.equals("HEAD");
        if (origin == null) {
            if (!safe) throw new HttpError(403, "forbidden_origin", "Requests must come from the companion page.");
            return;
        }
        int port = port();
        String lower = origin.toLowerCase(Locale.ROOT);
        if (!(lower.equals("http://127.0.0.1:" + port) || lower.equals("http://localhost:" + port) || lower.equals(publicOrigin)))
            throw new HttpError(403, "forbidden_origin", "Requests must come from the companion page.");
        String site = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if ("cross-site".equalsIgnoreCase(site)) throw new HttpError(403, "forbidden_origin", "Cross-site request.");
    }

    private static String clientIp(HttpExchange exchange) {
        InetAddress remote = exchange.getRemoteAddress().getAddress();
        String forwarded = exchange.getRequestHeaders().getFirst("CF-Connecting-IP");
        if (remote.isLoopbackAddress() && forwarded != null && forwarded.length() <= 64 && forwarded.matches("[0-9A-Fa-f:.]+"))
            return forwarded;
        return remote.getHostAddress();
    }

    private static Optional<String> bearer(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return Optional.empty();
        String token = header.substring(7).trim();
        return token.isEmpty() ? Optional.empty() : Optional.of(token);
    }

    private static byte[] readBody(HttpExchange exchange) throws IOException {
        String length = exchange.getRequestHeaders().getFirst("Content-Length");
        if (length != null) {
            try {
                if (Long.parseLong(length.trim()) > MAX_BODY) throw new HttpError(413, "payload_too_large", "Request too large.");
            } catch (NumberFormatException e) {
                throw new HttpError(400, "bad_request", "Bad Content-Length.");
            }
        }
        try (InputStream in = exchange.getRequestBody()) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) > 0; ) {
                if (out.size() + n > MAX_BODY) throw new HttpError(413, "payload_too_large", "Request too large.");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static HttpError rateLimited() {
        return new HttpError(429, "rate_limited", "Too many requests. Try again shortly.");
    }

    // ── Static bundle ───────────────────────────────────────────────────────

    private static final Map<String, String> TYPES = Map.ofEntries(
        Map.entry("html", "text/html; charset=utf-8"), Map.entry("js", "text/javascript; charset=utf-8"),
        Map.entry("mjs", "text/javascript; charset=utf-8"), Map.entry("css", "text/css; charset=utf-8"),
        Map.entry("json", "application/json"), Map.entry("webmanifest", "application/manifest+json"),
        Map.entry("png", "image/png"), Map.entry("svg", "image/svg+xml"), Map.entry("ico", "image/x-icon"),
        Map.entry("webp", "image/webp"), Map.entry("jpg", "image/jpeg"), Map.entry("woff2", "font/woff2"),
        Map.entry("woff", "font/woff"), Map.entry("txt", "text/plain; charset=utf-8"), Map.entry("map", "application/json"),
        Map.entry("wasm", "application/wasm"));

    private int serveStatic(HttpExchange exchange, String method, String rawPath) throws IOException {
        if (!method.equals("GET") && !method.equals("HEAD")) throw new HttpError(405, "bad_request", "Method not allowed.");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        String path = exchange.getRequestURI().getPath();
        if (path == null || path.contains("..") || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0 || path.indexOf(':') >= 0
                || rawPath.contains("%2e") || rawPath.contains("%2E") || rawPath.contains("%5c") || rawPath.contains("%5C"))
            throw new HttpError(400, "bad_request", "Bad path.");
        Path root = config.bundleDir();
        if (root == null || !Files.isDirectory(root)) {
            byte[] page = placeholder();
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, method.equals("HEAD") ? -1 : page.length);
            if (method.equals("GET")) exchange.getResponseBody().write(page);
            return 200;
        }
        String relative = path.equals("/") ? "index.html" : path.substring(1);
        Path file = TileRenderer.inside(root, relative);
        String name = relative.substring(relative.lastIndexOf('/') + 1);
        if (file == null && !name.contains(".")) file = TileRenderer.inside(root, "index.html");
        if (file == null) throw new HttpError(404, "not_found", "Not found.");
        String fileName = file.getFileName().toString();
        String ext = fileName.contains(".") ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        exchange.getResponseHeaders().set("Content-Type", TYPES.getOrDefault(ext, "application/octet-stream"));
        long size = Files.size(file);
        exchange.sendResponseHeaders(200, method.equals("HEAD") ? -1 : size);
        if (method.equals("GET")) Files.copy(file, exchange.getResponseBody());
        return 200;
    }

    private byte[] placeholder() {
        String name = config.campaignName().replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return ("<!doctype html><html><head><meta charset=\"utf-8\"><title>Almerion companion</title></head><body>"
            + "<h1>Almerion companion</h1><p>" + name + "</p><p>The web companion page isn't installed on this host yet.</p>"
            + "</body></html>").getBytes(StandardCharsets.UTF_8);
    }

    // ── Responses ───────────────────────────────────────────────────────────

    private int sendJson(HttpExchange exchange, int status, ObjectNode body) throws IOException {
        byte[] bytes = json.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        return status;
    }

    private static int sendEmpty(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        return status;
    }

    private void error(HttpExchange exchange, HttpError e) {
        try {
            if (exchange.getResponseCode() != -1) return;
            if (e.status == 429) exchange.getResponseHeaders().set("Retry-After", "10");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            sendJson(exchange, e.status, json.createObjectNode().put("error", e.code).put("message", e.getMessage()));
        } catch (IOException ignored) {
            // The client is gone.
        }
    }

    private static String sanitize(String path) {
        if (path == null) return "";
        String trimmed = path.length() > 120 ? path.substring(0, 120) : path;
        return trimmed.replaceAll("[^A-Za-z0-9/._-]", "?");
    }

    static String hash(String secret) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    // ── State ───────────────────────────────────────────────────────────────

    static final class HttpError extends RuntimeException {
        final int status;
        final String code;

        HttpError(int status, String code, String message) {
            super(message, null, false, false);
            this.status = status;
            this.code = code;
        }
    }

    private static final class Session {
        final String accountKey;
        final String username;
        final long epoch;
        final long expiresAt;
        final Set<Stream> streams = ConcurrentHashMap.newKeySet();
        volatile long lastSeen;
        volatile boolean revoked;

        Session(String accountKey, String username, long epoch, long expiresAt, long now) {
            this.accountKey = accountKey;
            this.username = username;
            this.epoch = epoch;
            this.expiresAt = expiresAt;
            this.lastSeen = now;
        }

        void touch(long now) { lastSeen = now; }

        boolean expired(long now) {
            return now >= expiresAt || (streams.isEmpty() && now - lastSeen >= SESSION_IDLE_MILLIS);
        }
    }

    private final class Stream {
        final Session session;
        final String characterId;
        final StreamProjector projector;
        final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(256);
        volatile boolean closed;

        Stream(Session session, String characterId, StreamProjector projector) {
            this.session = session;
            this.characterId = characterId;
            this.projector = projector;
        }

        void send(List<StreamProjector.Event> events) {
            for (StreamProjector.Event e : events) {
                if (!queue.offer("event: " + e.name() + "\ndata: " + e.data() + "\n\n")) {
                    // A viewer that can't keep up is dropped; it reconnects and gets a fresh snapshot.
                    close("shutdown");
                    return;
                }
            }
        }

        void close(String reason) {
            if (closed) return;
            closed = true;
            queue.clear();
            queue.offer("event: closed\ndata: " + json.createObjectNode().put("reason", reason) + "\n\n");
        }
    }

    /** Per-address token buckets. */
    static final class RateLimiter {
        private final double capacity;
        private final double perSecond;
        private final Map<String, double[]> buckets = new ConcurrentHashMap<>();

        RateLimiter(double capacity, double perSecond) {
            this.capacity = capacity;
            this.perSecond = perSecond;
        }

        boolean take(String key) {
            long now = System.nanoTime();
            if (buckets.size() > 10_000) buckets.clear();
            double[] bucket = buckets.computeIfAbsent(key, k -> new double[] {capacity, now});
            synchronized (bucket) {
                bucket[0] = Math.min(capacity, bucket[0] + (now - bucket[1]) / 1e9 * perSecond);
                bucket[1] = now;
                if (bucket[0] < 1) return false;
                bucket[0] -= 1;
                return true;
            }
        }
    }

    /** Lists the ids of sessions; tests only. */
    List<String> sessionAccounts() {
        List<String> out = new ArrayList<>();
        sessions.values().forEach(s -> out.add(s.accountKey));
        return out;
    }

    /** Someone currently watching a character. */
    public record Viewer(String accountKey, String username, String characterId) { }

    public List<Viewer> viewers() {
        return streams.stream().filter(s -> !s.closed)
            .map(s -> new Viewer(s.session.accountKey, s.session.username, s.characterId)).toList();
    }

    /** Ends every session of an account; it may sign in again if still a member. */
    public void disconnect(String accountKey) {
        for (Session s : List.copyOf(sessions.values())) if (s.accountKey.equals(accountKey)) endSession(s);
    }

    /** Re-reads membership now, e.g. after the GM removed someone. */
    public void membershipChanged() {
        membership.invalidate();
        requestEvaluation();
    }
}
