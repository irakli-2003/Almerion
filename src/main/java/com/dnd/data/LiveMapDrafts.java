package com.dnd.data;

import com.dnd.model.world.map.GameMap;
import com.dnd.model.world.map.PlayerToken;
import com.dnd.model.world.map.CharacterVisibilityLifecycle;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.application.Platform;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * In-process ownership of maps open in desktop editors. Callers must mutate a draft on the
 * JavaFX thread; the registry also coordinates background campaign writers.
 */
public final class LiveMapDrafts {
    private static final Map<Path, Map<String, Draft>> DRAFTS = new HashMap<>();
    private static final Map<Path, Integer> WRITERS = new HashMap<>();
    private static final ThreadLocal<SavePermit> SAVING = new ThreadLocal<>();

    private static final class SavePermit {
        private final Draft draft;
        private boolean used;

        private SavePermit(Draft draft) { this.draft = draft; }
    }

    private LiveMapDrafts() { }

    private static Path key(Path root) {
        return root.toAbsolutePath().normalize();
    }

    public static synchronized Draft acquire(CampaignRepositories repos, String id) {
        return acquire(repos, id, "a map window");
    }

    /** As {@link #acquire(CampaignRepositories, String)}; {@code holder} names the window for messages. */
    public static synchronized Draft acquire(CampaignRepositories repos, String id, String holder) {
        Path root = key(repos.campaignRoot());
        if (WRITERS.containsKey(root)) throw new IllegalStateException("Campaign files are being changed. Wait and try again.");
        MapRepository repository = repos.maps();
        Map<String, Draft> maps = DRAFTS.computeIfAbsent(root, unused -> new HashMap<>());
        Draft draft = maps.get(id);
        if (draft == null) {
            try {
                MapRepository.LoadedMap loaded = repository.loadForEditing(id);
                if (loaded == null) {
                    if (maps.isEmpty()) DRAFTS.remove(root);
                    return null;
                }
                draft = new Draft(root, repos, loaded.map(), loaded.revision());
                maps.put(id, draft);
            } catch (RuntimeException failure) {
                if (maps.isEmpty()) DRAFTS.remove(root);
                throw failure;
            }
        } else draft.requireCurrent();
        draft.references++;
        draft.holders.add(holder == null || holder.isBlank() ? "a map window" : holder);
        draft.discardOnRelease = false;
        return draft;
    }

    /** Thrown when campaign files can't change because maps are open; the message names them. */
    public static final class MapsOpenException extends IllegalStateException {
        private MapsOpenException(String message) { super(message); }
    }

    /** A campaign writer must hold this guard for its entire read/modify/write operation. */
    public static synchronized Writer beginWrite(Path root) {
        Path key = key(root);
        if (DRAFTS.containsKey(key)) {
            throw new MapsOpenException("Campaign files can't change while these maps are open:\n"
                + String.join("\n", describe(key)) + "\nSave and close them, then try again.");
        }

        WRITERS.merge(key, 1, Integer::sum);
        return new Writer(key, true);
    }

    /** One line per open or retained map: its name and where it is open, or that it has unsaved changes. */
    public static synchronized java.util.List<String> describe(Path root) {
        Map<String, Draft> maps = DRAFTS.getOrDefault(key(root), Map.of());
        return maps.values().stream()
            .sorted(java.util.Comparator.comparing(d -> Objects.toString(d.map.getName(), ""), String.CASE_INSENSITIVE_ORDER))
            .map(d -> "• \"" + (d.map.getName() == null || d.map.getName().isBlank() ? d.map.getId() : d.map.getName())
                + "\" — " + (d.holders.isEmpty()
                    ? "closed with unsaved changes"
                    : "open in " + String.join(", ", new java.util.LinkedHashSet<>(d.holders))
                        + (d.dirty() ? " (unsaved changes)" : "")))
            .toList();
    }

    /**
     * Forgets unsaved edits of maps that no window has open any more, so campaign files can change
     * again. Returns the names of the discarded maps.
     */
    public static synchronized java.util.List<String> discardClosed(Path root) {
        Path key = key(root);
        Map<String, Draft> maps = DRAFTS.get(key);
        if (maps == null) return java.util.List.of();
        java.util.List<String> discarded = new ArrayList<>();
        for (Draft draft : new ArrayList<>(maps.values())) {
            if (draft.references > 0) continue;
            maps.remove(draft.map.getId());
            draft.mapMutationGuard.release();
            discarded.add(draft.map.getName() == null ? draft.map.getId() : draft.map.getName());
        }
        if (maps.isEmpty()) DRAFTS.remove(key);
        return discarded;
    }

    static synchronized Writer beginCatalogueWrite(Path root) {
        Path key = key(root);
        SavePermit permit = SAVING.get();
        Draft saving = permit == null ? null : permit.draft;
        if (saving != null && !permit.used && saving.root.equals(key)
                && DRAFTS.getOrDefault(key, Map.of()).get(saving.map.getId()) == saving) {
            permit.used = true;
            return new Writer(key, false);
        }
        return beginWrite(key);
    }

    public static synchronized boolean hasDirty(Path root) {
        Map<String, Draft> maps = DRAFTS.get(key(root));
        return maps != null && maps.values().stream().anyMatch(Draft::dirty);
    }

    public static synchronized boolean hasOpen(Path root) {
        return DRAFTS.containsKey(key(root));
    }

    public static final class Writer implements AutoCloseable {
        private final Path root;
        private final boolean registered;
        private boolean closed;

        private Writer(Path root, boolean registered) {
            this.root = root;
            this.registered = registered;
        }

        @Override public void close() {
            synchronized (LiveMapDrafts.class) {
                if (closed) return;
                closed = true;
                if (registered) WRITERS.computeIfPresent(root, (key, count) -> count == 1 ? null : count - 1);
            }
        }
    }

    public static final class Draft {
        private final Path root;
        private final CampaignRepositories repos;
        private final GameMap map;
        private final Map<Object, Runnable> listeners = new IdentityHashMap<>();
        private final Map<Object, Runnable> saveHooks = new IdentityHashMap<>();
        private final Map<Object, Runnable> visibilityInvalidators = new IdentityHashMap<>();
        private final Object visibilityLock = new Object();
        private final CharacterVisibilityLifecycle visibility = new CharacterVisibilityLifecycle(visibilityLock);
        private final GameMap.MutationGuard mapMutationGuard;
        private boolean visibilityActive;
        private boolean visibilityOperation;
        private boolean visibilityMutation;
        private boolean savePreparation;
        private JsonNode baseline;
        private JsonNode expected;
        private int references;
        private final java.util.List<String> holders = new ArrayList<>();
        private boolean discardOnRelease;

        private Draft(Path root, CampaignRepositories repos, GameMap map, JsonNode revision) {
            this.root = root;
            this.repos = repos;
            this.map = map;
            baseline = JsonMappers.create().valueToTree(map);
            expected = revision;
            mapMutationGuard = map.guardVisibilityMutations(this::requireMapMutation);
        }

        public GameMap map() { return map; }

        public boolean dirty() {
            return !baseline.equals(JsonMappers.create().valueToTree(map));
        }

        public void listen(Object owner, Runnable listener) {
            listeners.put(Objects.requireNonNull(owner), Objects.requireNonNull(listener));
        }

        public void unlisten(Object owner) {
            listeners.remove(owner);
            saveHooks.remove(owner);
            synchronized (visibilityLock) {
                visibilityInvalidators.remove(owner);
            }
        }

        public void beforeSave(Object owner, Runnable hook) {
            saveHooks.put(Objects.requireNonNull(owner), Objects.requireNonNull(hook));
        }

        public void changed(Object source) {
            if (!Platform.isFxApplicationThread()) {
                invalidateVisibility();
                throw new IllegalStateException("Shared map changes must be reported on the JavaFX thread.");
            }
            invalidateVisibility();
            for (var entry : new ArrayList<>(listeners.entrySet())) {
                if (entry.getKey() != source) entry.getValue().run();
            }
        }

        /** GM preview only. Results must be consumed immediately on the JavaFX thread. */
        public CharacterVisibilityLifecycle.Event previewVisibility(String sceneId, PlayerToken token) {
            requireVisibilityThread();
            beginVisibilityOperation();
            try {
                invalidateVisibility();
                requireAttached();
                requireCurrent();
                synchronized (visibilityLock) {
                    var result = visibility.activate(sceneId, map, token);
                    visibilityActive = result instanceof CharacterVisibilityLifecycle.Change;
                    return result;
                }
            } finally {
                endVisibilityOperation();
            }
        }

        /** Runs a covered in-memory mutation after revoking the current GM preview. */
        public void mutateVisibility(Runnable mutation) {
            requireVisibilityThread();
            beginVisibilityOperation();
            try {
                invalidateVisibility();
                requireAttached();
                requireCurrent();
                synchronized (visibilityLock) {
                    visibilityMutation = true;
                    mapMutationGuard.begin();
                    try {
                        Objects.requireNonNull(mutation).run();
                    } finally {
                        try {
                            mapMutationGuard.end();
                        } finally {
                            visibilityMutation = false;
                        }
                    }
                }
            } finally {
                endVisibilityOperation();
            }
        }

        /** Runs a guarded save-hook update without starting a nested draft operation. */
        public void mutateDuringSave(Runnable mutation) {
            requireVisibilityThread();
            synchronized (visibilityLock) {
                if (!savePreparation || visibilityMutation)
                    throw new IllegalStateException("A save-time mutation requires an active save preparation.");
                visibilityMutation = true;
                mapMutationGuard.begin();
                try {
                    Objects.requireNonNull(mutation).run();
                } finally {
                    try {
                        mapMutationGuard.end();
                    } finally {
                        visibilityMutation = false;
                    }
                }
            }
        }

        private void beginVisibilityOperation() {
            synchronized (visibilityLock) {
                if (visibilityOperation)
                    throw new IllegalStateException("A shared map visibility operation is already in progress.");
                visibilityOperation = true;
            }
        }

        private void endVisibilityOperation() {
            synchronized (visibilityLock) {
                visibilityOperation = false;
            }
        }

        private void requireMapMutation() {
            synchronized (visibilityLock) {
                if (Platform.isFxApplicationThread() && visibilityMutation) return;
            }
            invalidateVisibility();
            throw new IllegalStateException("Live map changes must use the shared visibility mutation boundary.");
        }

        public void listenVisibilityInvalidation(Object owner, Runnable invalidator) {
            requireVisibilityThread();
            synchronized (visibilityLock) {
                visibilityInvalidators.put(Objects.requireNonNull(owner), Objects.requireNonNull(invalidator));
            }
        }

        private void invalidateVisibility() {
            Map<Object, Runnable> callbacks;
            synchronized (visibilityLock) {
                if (!visibilityActive) return;
                visibility.invalidate("The shared map changed or became unavailable.");
                visibilityActive = false;
                callbacks = new IdentityHashMap<>(visibilityInvalidators);
            }
            Runnable notify = () -> dispatchInvalidators(callbacks);
            if (Platform.isFxApplicationThread() && !Thread.holdsLock(LiveMapDrafts.class))
                notify.run();
            else Platform.runLater(notify);
        }

        private void dispatchInvalidators(Map<Object, Runnable> callbacks) {
            Throwable failure = null;
            for (var entry : callbacks.entrySet()) {
                synchronized (visibilityLock) {
                    if (visibilityInvalidators.get(entry.getKey()) != entry.getValue()) continue;
                }
                try {
                    entry.getValue().run();
                } catch (RuntimeException | Error error) {
                    if (failure == null) failure = error;
                    else if (failure != error) failure.addSuppressed(error);
                }
            }
            if (failure instanceof RuntimeException error) throw error;
            if (failure instanceof Error error) throw error;
        }

        private void requireAttached() {
            synchronized (LiveMapDrafts.class) {
                if (references <= 0 || DRAFTS.getOrDefault(root, Map.of()).get(map.getId()) != this)
                    throw new IllegalStateException("The map draft is no longer attached to a window.");
            }
        }

        private static void requireVisibilityThread() {
            if (!Platform.isFxApplicationThread())
                throw new IllegalStateException("Shared map visibility requires the JavaFX thread.");
        }

        /** Saves the complete shared draft, refusing changes made outside this draft. */
        public void save() {
            beginVisibilityOperation();
            try {
                invalidateVisibility();
                requireCurrent();
                synchronized (visibilityLock) { savePreparation = true; }
                try {
                    for (Runnable hook : new ArrayList<>(saveHooks.values())) hook.run();
                    if (map.isWorldMap()) {
                        var names = repos.maps().names();
                        if (repos.maps().pinNamesNeedRefresh(map, names))
                            mutateDuringSave(() -> repos.maps().refreshPinNames(map, names));
                    }
                } finally {
                    synchronized (visibilityLock) { savePreparation = false; }
                }
                if (SAVING.get() != null) throw new IllegalStateException("A shared map save is already in progress.");
                SAVING.set(new SavePermit(this));
                try {
                    expected = repos.maps().saveDraft(map, expected);
                } finally {
                    SAVING.remove();
                }
                baseline = JsonMappers.create().valueToTree(map);
            } finally {
                endVisibilityOperation();
            }
        }

        public GameMap saveCopy(String name) {
            beginVisibilityOperation();
            try {
                if (SAVING.get() != null) throw new IllegalStateException("A shared map save is already in progress.");
                SAVING.set(new SavePermit(this));
                try {
                    return repos.maps().saveDraftCopy(map, name);
                } finally {
                    SAVING.remove();
                }
            } finally {
                endVisibilityOperation();
            }
        }

        public void requireCurrent() {
            try {
                if (!java.nio.file.Files.isRegularFile(new CampaignPaths(root).mapsFile(),
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalStateException("The saved map catalogue is missing or inaccessible. The draft is retained.");
                }
                if (!repos.maps().isCurrent(map.getId(), expected)) {
                    throw new IllegalStateException("The saved map changed outside this window. The draft is retained; restore the previous saved map before saving, or copy your edits elsewhere.");
                }
            } catch (RuntimeException error) {
                invalidateVisibility();
                throw error;
            }
        }

        /** Writes a separate recovery copy without replacing an existing file. */
        public void export(Path destination) throws java.io.IOException {
            beginVisibilityOperation();
            try {
                java.nio.file.Files.write(destination, JsonMappers.create().writerWithDefaultPrettyPrinter()
                    .writeValueAsBytes(map), java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE);
            } finally {
                endVisibilityOperation();
            }
        }

        /** Drop this draft's unsaved edits once the last window holding it closes. */
        public void discardOnRelease() {
            synchronized (LiveMapDrafts.class) {
                discardOnRelease = true;
            }
        }

        /** Dirty drafts remain available to reopen rather than disappearing on navigation. */
        public void release() {
            release(null);
        }

        /** Releases one hold taken by {@code holder} (the name passed to acquire). */
        public void release(String holder) {
            beginVisibilityOperation();
            try {
                invalidateVisibility();
                synchronized (LiveMapDrafts.class) {
                    if (references <= 0) throw new IllegalStateException("Map draft was already released.");
                    references--;
                    if (holder == null || !holders.remove(holder)) {
                        if (!holders.isEmpty()) holders.remove(holders.size() - 1);
                    }
                    if (references == 0 && (discardOnRelease || !dirty())) {
                        Map<String, Draft> maps = DRAFTS.get(root);
                        if (maps != null && maps.get(map.getId()) == this) {
                            maps.remove(map.getId());
                            if (maps.isEmpty()) DRAFTS.remove(root);
                            mapMutationGuard.release();
                        }
                    }
                }
            } finally {
                endVisibilityOperation();
            }
        }

    }
}
