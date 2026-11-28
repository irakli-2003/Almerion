package com.dnd.data;

import com.dnd.model.world.map.GameMap;
import com.fasterxml.jackson.databind.JsonNode;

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
        return draft;
    }

    /** A campaign writer must hold this guard for its entire read/modify/write operation. */
    public static synchronized Writer beginWrite(Path root) {
        Path key = key(root);
        if (DRAFTS.containsKey(key)) {
            throw new IllegalStateException("A live map or unsaved map draft is open. Save and close it before changing campaign files.");
        }

        WRITERS.merge(key, 1, Integer::sum);
        return new Writer(key, true);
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
        private JsonNode baseline;
        private JsonNode expected;
        private int references;

        private Draft(Path root, CampaignRepositories repos, GameMap map, JsonNode revision) {
            this.root = root;
            this.repos = repos;
            this.map = map;
            baseline = JsonMappers.create().valueToTree(map);
            expected = revision;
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
        }

        public void beforeSave(Object owner, Runnable hook) {
            saveHooks.put(Objects.requireNonNull(owner), Objects.requireNonNull(hook));
        }

        public void changed(Object source) {
            for (var entry : new ArrayList<>(listeners.entrySet())) {
                if (entry.getKey() != source) entry.getValue().run();
            }
        }

        /** Saves the complete shared draft, refusing changes made outside this draft. */
        public void save() {
            requireCurrent();
            for (Runnable hook : new ArrayList<>(saveHooks.values())) hook.run();
            if (SAVING.get() != null) throw new IllegalStateException("A shared map save is already in progress.");
            SAVING.set(new SavePermit(this));
            try {
                expected = repos.maps().saveDraft(map, expected);
            } finally {
                SAVING.remove();
            }
            baseline = JsonMappers.create().valueToTree(map);
        }

        public GameMap saveCopy(String name) {
            if (SAVING.get() != null) throw new IllegalStateException("A shared map save is already in progress.");
            SAVING.set(new SavePermit(this));
            try {
                return repos.maps().saveDraftCopy(map, name);
            } finally {
                SAVING.remove();
            }
        }

        public void requireCurrent() {
            if (!java.nio.file.Files.isRegularFile(new CampaignPaths(root).mapsFile(),
                    java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("The saved map catalogue is missing or inaccessible. The draft is retained.");
            }

            if (!repos.maps().isCurrent(map.getId(), expected)) {
                throw new IllegalStateException("The saved map changed outside this window. The draft is retained; restore the previous saved map before saving, or copy your edits elsewhere.");
            }
        }

        /** Writes a separate recovery copy without replacing an existing file. */
        public void export(Path destination) throws java.io.IOException {
            java.nio.file.Files.write(destination, JsonMappers.create().writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(map), java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE);
        }

        /** Dirty drafts remain available to reopen rather than disappearing on navigation. */
        public void release() {
            synchronized (LiveMapDrafts.class) {
                if (references <= 0) throw new IllegalStateException("Map draft was already released.");
                references--;
                if (references == 0 && !dirty()) {
                    Map<String, Draft> maps = DRAFTS.get(root);
                    if (maps != null && maps.get(map.getId()) == this) {
                        maps.remove(map.getId());
                        if (maps.isEmpty()) DRAFTS.remove(root);
                    }
                }
            }
        }

    }
}
