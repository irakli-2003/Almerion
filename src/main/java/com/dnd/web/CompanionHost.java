package com.dnd.web;

import com.dnd.cloud.CloudStore;

import java.io.IOException;
import java.net.BindException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * One hosting run: checks the hosting gate, starts the server, optionally the tunnel, publishes
 * the link players discover, and undoes all of it on stop. Never started automatically.
 */
public final class CompanionHost {
    public enum State { STOPPED, STARTING, RUNNING, FAILED }

    /** How players reach the server. */
    public enum TunnelMode { QUICK_TUNNEL, OWN_ADDRESS, LOCAL_ONLY }

    public record Options(int port, Path bundleDir, TunnelMode mode, String cloudflaredPath, String ownAddress) { }

    public record Status(State server, State tunnel, String link, String message, List<CompanionServer.Viewer> viewers) { }

    /** Everything that comes from the signed-in GM and the open campaign. */
    public record Context(CloudStore store, BooleanSupplier offline, String campaignId, String campaignName,
                          String hostKey, String projectId, Path campaignRoot, String databaseUrl, String apiKey) { }

    private static volatile CompanionHost current;
    private static final int MAX_TUNNEL_RESTARTS = 5;

    private final Context context;
    private final Options options;
    private final Consumer<Status> listener;
    private final CharacterAssignments assignments;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "almerion-companion-host");
        t.setDaemon(true);
        return t;
    });
    private CompanionServer server;
    private CloudflaredTunnel tunnel;
    private final Thread shutdownHook = new Thread(this::stop, "almerion-companion-stop");
    private volatile State serverState = State.STOPPED;
    private volatile State tunnelState = State.STOPPED;
    private volatile String link;
    private volatile String message = "";
    private volatile boolean stopping;
    private int tunnelRestarts;

    private CompanionHost(Context context, Options options, Consumer<Status> listener) {
        this.context = context;
        this.options = options;
        this.listener = listener;
        this.assignments = CharacterAssignments.of(context.campaignRoot());
    }

    public static CompanionHost current() { return current; }

    /** Hosting serves one campaign; switching campaigns (or closing one) ends it. */
    public static void stopUnlessFor(Path campaignRoot) {
        CompanionHost host = current;
        if (host == null) return;
        Path hosted = host.context.campaignRoot().toAbsolutePath().normalize();
        if (campaignRoot == null || !hosted.equals(campaignRoot.toAbsolutePath().normalize())) host.stop();
    }

    /** Starts hosting, or explains in plain words why it can't. */
    public static synchronized CompanionHost start(Context context, Options options, Consumer<Status> listener) {
        if (current != null) throw new IllegalStateException("Live maps are already being hosted.");
        if (context.offline().getAsBoolean())
            throw new IllegalStateException("You're offline. Hosting needs the campaign directory to check who may watch.");
        CompanionHosting.requireMayHost(context.store(), context.campaignId(), context.hostKey());
        CompanionHost host = new CompanionHost(context, options, listener);
        host.begin();
        current = host;
        return host;
    }

    public CharacterAssignments assignments() { return assignments; }

    public Optional<CompanionServer> server() { return Optional.ofNullable(server); }

    public Context context() { return context; }

    public void publish(CompanionWorld world) {
        CompanionServer s = server;
        if (s != null) s.publish(world);
    }

    public Status status() {
        CompanionServer s = server;
        return new Status(serverState, tunnelState, link, message, s == null ? List.of() : s.viewers());
    }

    private void begin() {
        Clock clock = Clock.systemUTC();
        FirebaseIdTokenVerifier verifier = new FirebaseIdTokenVerifier(context.projectId(),
            new FirebaseIdTokenVerifier.GoogleKeys(clock), clock);
        CompanionMembership membership = new CompanionMembership(context.store(), context.campaignId(), context.offline(), clock, 5_000);
        server = new CompanionServer(new CompanionServer.Config(options.port(), context.campaignId(), context.campaignName(),
            context.hostKey(), options.bundleDir(), context.databaseUrl(), context.apiKey()), verifier, membership, assignments, clock);
        serverState = State.STARTING;
        try {
            server.start();
        } catch (BindException e) {
            serverState = State.FAILED;
            throw new IllegalStateException("Port " + options.port() + " is busy. Close the other program or pick another port.");
        } catch (IOException e) {
            serverState = State.FAILED;
            throw new IllegalStateException("The live map server couldn't start: " + e.getMessage());
        }
        serverState = State.RUNNING;
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        switch (options.mode()) {
            case LOCAL_ONLY -> {
                link = "http://127.0.0.1:" + server.port();
                message = "Only this computer can open the link. Choose a tunnel to share it with players.";
            }
            case OWN_ADDRESS -> announce(options.ownAddress());
            case QUICK_TUNNEL -> startTunnel();
        }
        notifyListener();
        timer.scheduleWithFixedDelay(this::notifyListener, 3, 3, TimeUnit.SECONDS);
    }

    private void startTunnel() {
        Optional<Path> exe = CloudflaredTunnel.locate(options.cloudflaredPath());
        if (exe.isEmpty()) {
            tunnelState = State.FAILED;
            message = "cloudflared isn't installed on this computer. Install it, or choose where it is, then try again.";
            return;
        }
        tunnel = new CloudflaredTunnel(exe.get());
        tunnelState = State.STARTING;
        message = "Opening the tunnel…";
        try {
            tunnel.start(server.port(), this::announce, this::tunnelEnded);
        } catch (IOException e) {
            tunnelState = State.FAILED;
            message = "cloudflared couldn't start. Check that it's allowed to run on this computer.";
        }
    }

    private void announce(String url) {
        if (stopping) return;
        try {
            String origin = CompanionHosting.normalizeOrigin(url);
            server.setPublicOrigin(origin);
            CompanionHosting.publish(context.store(), context.campaignId(), context.hostKey(), origin);
            link = origin;
            tunnelRestarts = 0;
            if (options.mode() == TunnelMode.QUICK_TUNNEL) tunnelState = State.RUNNING;
            message = "Players can join from the campaign page or with this link.";
        } catch (CompanionHosting.NotAllowedException e) {
            message = e.getMessage();
            timer.execute(this::stop);
        } catch (RuntimeException e) {
            message = "The link couldn't be shared with players: " + Objects.toString(e.getMessage(), "directory error");
            if (options.mode() == TunnelMode.OWN_ADDRESS) tunnelState = State.FAILED;
        }
        notifyListener();
    }

    private void tunnelEnded() {
        if (stopping) return;
        tunnelState = State.FAILED;
        link = null;
        CompanionServer s = server;
        if (s != null) s.setPublicOrigin(null);
        try {
            CompanionHosting.withdraw(context.store(), context.campaignId());
        } catch (RuntimeException ignored) {
            // Players will see the host as unreachable until the next link is published.
        }
        if (++tunnelRestarts > MAX_TUNNEL_RESTARTS) {
            message = "The tunnel keeps dropping. Check this computer's internet connection, then start hosting again.";
        } else {
            message = "The tunnel dropped. Reconnecting…";
            timer.schedule(() -> { if (!stopping) startTunnel(); notifyListener(); }, 5L * tunnelRestarts, TimeUnit.SECONDS);
        }
        notifyListener();
    }

    /** Stops the tunnel and server and withdraws the shared link. Safe to call more than once. */
    public void stop() {
        synchronized (CompanionHost.class) {
            if (stopping) return;
            stopping = true;
            if (current == this) current = null;
        }
        try {
            CompanionHosting.withdraw(context.store(), context.campaignId());
        } catch (RuntimeException ignored) {
            // Offline: the record stays until the next start replaces it; players then find no server.
        }
        if (tunnel != null) tunnel.stop();
        if (server != null) server.stop();
        serverState = State.STOPPED;
        tunnelState = State.STOPPED;
        link = null;
        timer.shutdownNow();
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException ignored) {
            // Already shutting down.
        }
        notifyListener();
    }

    private void notifyListener() {
        try {
            listener.accept(status());
        } catch (RuntimeException ignored) {
            // A broken listener must not stop hosting.
        }
    }

    /** Firebase project id from the Realtime Database URL, unless overridden by -Ddnd.cloud.projectId. */
    public static String projectIdOf(String databaseUrl) {
        String override = System.getProperty("dnd.cloud.projectId");
        if (override != null && !override.isBlank()) return override.trim();
        String host = databaseUrl == null ? "" : Objects.toString(URI.create(databaseUrl.trim()).getHost(), "");
        String first = host.contains(".") ? host.substring(0, host.indexOf('.')) : host;
        if (first.endsWith("-default-rtdb")) first = first.substring(0, first.length() - "-default-rtdb".length());
        if (!first.matches("[a-z0-9-]{4,64}"))
            throw new IllegalStateException("The Firebase project id can't be worked out; set -Ddnd.cloud.projectId.");
        return first;
    }
}
