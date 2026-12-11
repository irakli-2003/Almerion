package com.dnd.sync;

import com.dnd.github.GitHubAccount;
import com.dnd.github.GitHubLink;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Runs campaign syncing in the background, one job at a time, and reports a status per campaign.
 *
 * <ul>
 *   <li>Opening a synced campaign pulls first ({@link #syncNow}).</li>
 *   <li>While it is open, changes are committed and pushed every {@link #AUTOSAVE_SECONDS} seconds
 *       (files on disk are never rewritten while the GM is working in them).</li>
 *   <li>Closing it checks for local changes and syncs if needed.</li>
 *   <li>When GitHub can't be reached, the work is retried every {@link #RETRY_SECONDS} seconds.</li>
 * </ul>
 */
public final class CampaignSyncService {
    private static final Logger LOGGER = Logger.getLogger(CampaignSyncService.class.getName());
    static final long AUTOSAVE_SECONDS = 90;
    static final long RETRY_SECONDS = 120;
    /** During a battle the board changes constantly; uploading it this rarely keeps the fight smooth. */
    static final long BATTLE_AUTOSAVE_SECONDS = 600;

    public enum State { SYNCING, SYNCED, OFFLINE, CONFLICT, ERROR, WAITING }

    public record Status(State state, String message) {
    }

    public record Progress(String phase, String task, long completed, int total, long lastActivityNanos) {
        public double fraction() {
            return total > 0 ? Math.min(1.0, (double) completed / total) : -1;
        }
    }

    private static final CampaignSyncService SHARED = new CampaignSyncService(GitHubLink.shared());

    private final GitHubLink link;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "campaign-sync");
        t.setDaemon(true);
        return t;
    });
    private final Map<Path, Status> statuses = new ConcurrentHashMap<>();
    private final Map<Path, SyncProgress> activeProgress = new ConcurrentHashMap<>();
    private final Map<Path, Integer> queued = new ConcurrentHashMap<>();
    private final Map<Path, ScheduledFuture<?>> retries = new ConcurrentHashMap<>();
    private final List<BiConsumer<Path, Status>> listeners = new CopyOnWriteArrayList<>();
    private volatile Path open;
    private volatile ScheduledFuture<?> autosave;
    private final java.util.concurrent.atomic.AtomicInteger battles = new java.util.concurrent.atomic.AtomicInteger();
    private volatile long lastAutosaveMillis = System.currentTimeMillis();

    CampaignSyncService(GitHubLink link) {
        this.link = link;
    }

    public static CampaignSyncService shared() {
        return SHARED;
    }

    public Optional<Status> status(Path folder) {
        return folder == null ? Optional.empty() : Optional.ofNullable(statuses.get(key(folder)));
    }

    public Optional<Progress> progress(Path folder) {
        SyncProgress active = activeProgress.get(key(folder));
        return active == null ? Optional.empty() : Optional.of(active.snapshot());
    }

    public boolean isQueued(Path folder) {
        return queued.containsKey(key(folder));
    }

    /** Listeners are called on the sync thread; UI code must hop to the FX thread itself. */
    public void addListener(BiConsumer<Path, Status> listener) {
        listeners.add(listener);
    }

    public void removeListener(BiConsumer<Path, Status> listener) {
        listeners.remove(listener);
    }

    /** Full sync (commit, pull, push) in the background. Completes with the outcome; never fails. */
    public CompletableFuture<CampaignRepo.Result> syncNow(Path folder) {
        return submit(folder, CampaignRepo::sync);
    }

    public CompletableFuture<CampaignRepo.Result> syncBeforeClose(Path folder) {
        return submit(folder, CampaignRepo::syncBeforeClose);
    }

    /** User-confirmed leftover-lock recovery, serialized with all other sync operations. */
    public CompletableFuture<CampaignRepo.Result> recoverIndexLock(Path folder) {
        return submit(folder, CampaignRepo::recoverIndexLock);
    }

    public CompletableFuture<CampaignRepo.Result> repairOversizedHistory(Path folder) {
        return submit(folder, CampaignRepo::repairOversizedHistory);
    }

    /** File transfers share the sync queue, so Git cannot scan a campaign halfway through an import. */
    public <T> CompletableFuture<T> localFiles(java.util.concurrent.Callable<T> operation) {
        return CompletableFuture.supplyAsync(() -> {
            try { return operation.call(); }
            catch (Exception e) { throw new java.util.concurrent.CompletionException(e); }
        }, executor);
    }

    /** Full sync using the GM's file paths or revision-bound catalogue field choice keys. */
    public CompletableFuture<CampaignRepo.Result> resolve(Path folder, Map<String, CampaignRepo.Choice> choices) {
        Map<String, CampaignRepo.Choice> copy = Map.copyOf(choices);
        return submit(folder, repo -> repo.resolve(copy));
    }

    /** Links {@code folder} to {@code remoteUrl} and pushes / merges it. */
    public CompletableFuture<CampaignRepo.Result> connect(Path folder, String remoteUrl) {
        return submit(folder, repo -> repo.connect(remoteUrl));
    }

    /** Clones {@code remoteUrl} into {@code target}. */
    public CompletableFuture<CampaignRepo.Result> download(String remoteUrl, Path target) {
        CompletableFuture<CampaignRepo.Result> future = new CompletableFuture<>();
        executor.execute(() -> {
            Optional<GitHubAccount> account = link.account();
            future.complete(account.isEmpty() ? notLinked()
                : CampaignRepo.cloneInto(remoteUrl, target, credentials(account.get()), identity(account.get())));
        });
        return future;
    }

    /** The GM entered a campaign: keep pushing its changes while it stays open. */
    public synchronized void opened(Path folder) {
        Path key = key(folder);
        if (key.equals(open)) return;
        closed();
        if (!CampaignRepo.isSynced(folder)) return;
        open = key;
        lastAutosaveMillis = System.currentTimeMillis();
        autosave = executor.scheduleWithFixedDelay(() -> {
            if (battles.get() > 0
                    && System.currentTimeMillis() - lastAutosaveMillis < BATTLE_AUTOSAVE_SECONDS * 1000) {
                return;
            }
            lastAutosaveMillis = System.currentTimeMillis();
            run(key, CampaignRepo::commitAndPush, false);
        }, AUTOSAVE_SECONDS, AUTOSAVE_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * A battle map opened ({@code true}) or closed ({@code false}). While one is open, changes
     * are uploaded only every {@link #BATTLE_AUTOSAVE_SECONDS} seconds instead of every
     * {@link #AUTOSAVE_SECONDS}; nothing is lost: the normal pace resumes when the battle closes,
     * and everything is uploaded when the campaign is closed.
     */
    public void battle(boolean open) {
        if (open) battles.incrementAndGet();
        else battles.updateAndGet(n -> Math.max(0, n - 1));
    }

    /** The GM left the open campaign (if any): stop autosaving and check for unsynced changes. */
    public synchronized void closed() {
        Path previous = open;
        stopAutosave();
        if (previous != null) syncBeforeClose(previous);
    }

    /** The UI has already completed the final full sync while the campaign was still open. */
    public synchronized void closedAfterSync(Path folder) {
        if (key(folder).equals(open)) stopAutosave();
    }

    private void stopAutosave() {
        open = null;
        if (autosave != null) autosave.cancel(false);
        autosave = null;
    }

    /** Called when the app quits: check for unsynced changes, waiting at most {@code timeoutMillis}. */
    public void shutdown(long timeoutMillis) {
        Path previous = open;
        synchronized (this) {
            open = null;
            if (autosave != null) autosave.cancel(false);
        }
        if (previous == null) return;
        try {
            syncBeforeClose(previous).get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            LOGGER.log(Level.INFO, "Final campaign sync didn't finish before exit", e);
        }
    }

    private CompletableFuture<CampaignRepo.Result> submit(Path folder, Function<CampaignRepo, CampaignRepo.Result> job) {
        Path key = key(folder);
        CompletableFuture<CampaignRepo.Result> future = new CompletableFuture<>();
        queued.merge(key, 1, Integer::sum);
        update(key, new Status(State.SYNCING, "Syncing with GitHub..."));
        executor.execute(() -> future.complete(run(key, job, true)));
        return future;
    }

    private CampaignRepo.Result run(Path folder, Function<CampaignRepo, CampaignRepo.Result> job, boolean submitted) {
        if (submitted) queued.computeIfPresent(folder, (key, count) -> count == 1 ? null : count - 1);
        if (com.dnd.data.LiveMapDrafts.hasOpen(folder)) return waitForMaps(folder);
        SyncProgress progress = new SyncProgress();
        progress.phase("Preparing sync");
        activeProgress.put(folder, progress);
        update(folder, new Status(State.SYNCING, "Syncing with GitHub..."));
        try {
            return runJob(folder, job, progress);
        } finally {
            activeProgress.remove(folder);
        }
    }

    /**
     * Sync skips its turn while maps are open (a battle, the Map Editor or live web maps hold them on
     * purpose) or were left with unsaved changes, instead of reporting an error. Automatic sync tries
     * again on the next tick; the badge names the maps and lets the GM discard abandoned changes.
     */
    private CampaignRepo.Result waitForMaps(Path folder) {
        String message = "Sync is waiting for these maps to be saved and closed:\n"
            + String.join("\n", com.dnd.data.LiveMapDrafts.describe(folder));
        Status current = statuses.get(folder);
        if (current == null || current.state() != State.CONFLICT) update(folder, new Status(State.WAITING, message));
        return CampaignRepo.Result.of(CampaignRepo.Outcome.FAILED, message);
    }

    private CampaignRepo.Result runJob(Path folder, Function<CampaignRepo, CampaignRepo.Result> job, SyncProgress progress) {
        CampaignRepo.Result result;
        try {
            Optional<GitHubAccount> account = link.account();
            if (account.isEmpty()) {
                result = notLinked();
            } else {
                result = guardedByMaps(folder, () -> job.apply(new CampaignRepo(folder,
                    credentials(account.get()), identity(account.get()), java.time.Clock.systemDefaultZone(), progress)));
            }
        } catch (com.dnd.data.LiveMapDrafts.MapsOpenException mapsOpen) {
            return waitForMaps(folder);
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "Campaign sync failed", e);
            result = CampaignRepo.Result.of(CampaignRepo.Outcome.FAILED, String.valueOf(e.getMessage()));
        }
        update(folder, toStatus(result));
        ScheduledFuture<?> pending = retries.remove(folder);
        if (pending != null) pending.cancel(false);
        if (result.outcome() == CampaignRepo.Outcome.OFFLINE) {
            retries.put(folder, executor.schedule(() -> run(folder, folder.equals(open)
                ? CampaignRepo::commitAndPush : CampaignRepo::sync, false), RETRY_SECONDS, TimeUnit.SECONDS));
        }
        return result;
    }

    static CampaignRepo.Result withCampaignLock(Path folder, java.util.function.Supplier<CampaignRepo.Result> job) {
        try {
            return guardedByMaps(folder, job);
        } catch (com.dnd.data.LiveMapDrafts.MapsOpenException mapsOpen) {
            return CampaignRepo.Result.of(CampaignRepo.Outcome.FAILED, mapsOpen.getMessage());
        }
    }

    /** Like {@link #withCampaignLock} but lets a map hold surface, so callers can wait instead of failing. */
    private static CampaignRepo.Result guardedByMaps(Path folder, java.util.function.Supplier<CampaignRepo.Result> job) {
        try (var writer = com.dnd.data.LiveMapDrafts.beginWrite(folder)) {
            return withCampaignFileLock(folder, job);
        } catch (com.dnd.data.LiveMapDrafts.MapsOpenException mapsOpen) {
            throw mapsOpen;
        } catch (IllegalStateException conflict) {
            return CampaignRepo.Result.of(CampaignRepo.Outcome.FAILED, conflict.getMessage());
        }
    }

    private static CampaignRepo.Result withCampaignFileLock(Path folder, java.util.function.Supplier<CampaignRepo.Result> job) {
        if (!CampaignRepo.isRepository(folder)) return job.get();
        Path lockFile = folder.resolve(".git/almerion-sync.lock");
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                java.nio.file.LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock != null) return job.get();
        } catch (OverlappingFileLockException e) {
            // Another service in this JVM already holds the same OS lock.
        } catch (IOException e) {
            return CampaignRepo.Result.of(CampaignRepo.Outcome.FAILED,
                "Could not open the campaign sync guard. Check whether the campaign folder is writable.");
        }
        return CampaignRepo.Result.of(CampaignRepo.Outcome.FAILED,
            "Another Almerion instance is syncing this campaign. Wait for it to finish, then try again.");
    }

    static Status toStatus(CampaignRepo.Result result) {
        return switch (result.outcome()) {
            case SYNCED -> new Status(State.SYNCED, "Synced with GitHub");
            case CONFLICT -> new Status(State.CONFLICT, result.message());
            case REMOTE_AHEAD -> new Status(State.SYNCED, result.message());
            case OFFLINE -> new Status(State.OFFLINE, result.message());
            case AUTH_FAILED, HISTORY_REPAIR_REQUIRED, FAILED -> new Status(State.ERROR, result.message());
        };
    }

    private void update(Path folder, Status status) {
        statuses.put(folder, status);
        for (BiConsumer<Path, Status> listener : listeners) {
            try {
                listener.accept(folder, status);
            } catch (RuntimeException e) {
                LOGGER.log(Level.WARNING, "Sync status listener failed", e);
            }
        }
    }

    private static CampaignRepo.Result notLinked() {
        return CampaignRepo.Result.of(CampaignRepo.Outcome.AUTH_FAILED,
            "Link your GitHub account (Campaign Selection > GitHub) to sync this campaign.");
    }

    static UsernamePasswordCredentialsProvider credentials(GitHubAccount account) {
        return new UsernamePasswordCredentialsProvider("x-access-token", account.token());
    }

    static CampaignRepo.Identity identity(GitHubAccount account) {
        return new CampaignRepo.Identity(account.login(), account.noreplyEmail());
    }

    /** The normalized path statuses are keyed by (and listeners are called with). */
    public static Path key(Path folder) {
        return folder.toAbsolutePath().normalize();
    }
}
