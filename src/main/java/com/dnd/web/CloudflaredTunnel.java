package com.dnd.web;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs a Cloudflare quick tunnel ({@code cloudflared tunnel --url http://127.0.0.1:<port>}) that
 * the GM installed on the hosting machine, and reports its public address. Nothing is installed or
 * started unless the GM asks for it; the process ends with hosting.
 */
public final class CloudflaredTunnel {
    public static final String DOWNLOAD_PAGE =
        "https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/downloads/";
    static final Pattern QUICK_URL = Pattern.compile("https://[a-z0-9-]+\\.trycloudflare\\.com");
    private final Path executable;
    private Process process;

    public CloudflaredTunnel(Path executable) { this.executable = executable; }

    /** The configured executable if it exists, otherwise cloudflared on the PATH. */
    public static Optional<Path> locate(String configured) {
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured.trim());
            return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
        }
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String name = windows ? "cloudflared.exe" : "cloudflared";
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return Optional.empty();
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) continue;
            try {
                Path candidate = Path.of(dir.trim()).resolve(name);
                if (Files.isRegularFile(candidate)) return Optional.of(candidate);
            } catch (RuntimeException ignored) {
                // Unusable PATH entry.
            }
        }
        return Optional.empty();
    }

    /** Pulls a quick-tunnel address out of a cloudflared log line. */
    static Optional<String> quickUrl(String line) {
        Matcher m = QUICK_URL.matcher(line == null ? "" : line);
        return m.find() ? Optional.of(m.group()) : Optional.empty();
    }

    /**
     * Starts the tunnel. {@code onUrl} receives the public origin once known; {@code onExit} runs
     * when the process ends for any reason.
     */
    public synchronized void start(int port, Consumer<String> onUrl, Runnable onExit) throws IOException {
        if (process != null && process.isAlive()) throw new IllegalStateException("The tunnel is already running.");
        ProcessBuilder builder = new ProcessBuilder(List.of(executable.toString(), "tunnel", "--no-autoupdate",
            "--url", "http://127.0.0.1:" + port)).redirectErrorStream(true);
        Process started = builder.start();
        process = started;
        Thread reader = new Thread(() -> {
            boolean reported = false;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) {
                    if (reported) continue;
                    Optional<String> url = quickUrl(line);
                    if (url.isPresent()) {
                        reported = true;
                        onUrl.accept(url.get());
                    }
                }
            } catch (IOException ignored) {
                // The process ended.
            } finally {
                try {
                    started.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                onExit.run();
            }
        }, "almerion-cloudflared");
        reader.setDaemon(true);
        reader.start();
    }

    public synchronized boolean running() { return process != null && process.isAlive(); }

    public synchronized void stop() {
        Process p = process;
        process = null;
        if (p == null) return;
        p.descendants().forEach(ProcessHandle::destroy);
        p.destroy();
        try {
            if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
