package com.dnd.web;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Which campaign member may watch which character in the web companion, stored with the campaign
 * ({@code web-companion/assignments.json}). Each grant is bound to the member's durable membership
 * epoch, so it lapses for good when the member leaves: a re-joined member has a larger epoch and
 * needs a fresh grant. Grants for characters that no longer exist are pruned, so a later character
 * reusing the id does not inherit them.
 */
public final class CharacterAssignments {
    public static final int MAX_PER_ACCOUNT = 16;
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Grant(String accountKey, long epoch, String characterId, String grantedBy, long grantedAtMillis) {
        public Grant {
            Objects.requireNonNull(accountKey);
            Objects.requireNonNull(characterId);
            if (epoch < 1) throw new IllegalArgumentException("A membership epoch is required.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Stored(int version, List<Grant> grants) { }

    private final Path file;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private List<Grant> grants = List.of();
    private FileTime loaded;

    public CharacterAssignments(Path file) {
        this.file = Objects.requireNonNull(file);
        reloadIfChanged();
    }

    public static Path defaultFile(Path campaignRoot) {
        return campaignRoot.resolve("web-companion").resolve("assignments.json");
    }

    private static final java.util.Map<Path, CharacterAssignments> SHARED = new java.util.HashMap<>();

    /** The one instance for a campaign, so every window and the server see changes at once. */
    public static synchronized CharacterAssignments of(Path campaignRoot) {
        Path file = defaultFile(campaignRoot).toAbsolutePath().normalize();
        return SHARED.computeIfAbsent(file, CharacterAssignments::new);
    }

    public void listen(Runnable listener) { listeners.add(listener); }

    public void unlisten(Runnable listener) { listeners.remove(listener); }

    public synchronized List<Grant> all() {
        reloadIfChanged();
        return grants;
    }

    /** Characters this member may watch under its current epoch. */
    public synchronized List<String> charactersOf(String accountKey, long epoch) {
        reloadIfChanged();
        return grants.stream().filter(g -> g.accountKey().equals(accountKey) && g.epoch() == epoch)
            .map(Grant::characterId).distinct().toList();
    }

    public synchronized boolean allows(String accountKey, long epoch, String characterId) {
        return charactersOf(accountKey, epoch).contains(characterId);
    }

    public void grant(String accountKey, long epoch, String characterId, String grantedBy) {
        synchronized (this) {
            reloadIfChanged();
            List<Grant> next = new ArrayList<>();
            for (Grant g : grants) {
                // Grants from an older membership of this account can never be revived; drop them.
                if (g.accountKey().equals(accountKey) && g.epoch() != epoch) continue;
                if (g.accountKey().equals(accountKey) && g.characterId().equals(characterId)) continue;
                next.add(g);
            }
            if (next.stream().filter(g -> g.accountKey().equals(accountKey)).count() >= MAX_PER_ACCOUNT)
                throw new IllegalStateException("A member can watch at most " + MAX_PER_ACCOUNT + " characters.");
            next.add(new Grant(accountKey, epoch, characterId, grantedBy, System.currentTimeMillis()));
            write(next);
        }
        notifyListeners();
    }

    public void revoke(String accountKey, String characterId) {
        boolean changed;
        synchronized (this) {
            reloadIfChanged();
            List<Grant> next = grants.stream()
                .filter(g -> !(g.accountKey().equals(accountKey) && g.characterId().equals(characterId))).toList();
            changed = next.size() != grants.size();
            if (changed) write(next);
        }
        if (changed) notifyListeners();
    }

    /**
     * Makes the grants match the campaign's character links exactly: each member (by account key,
     * with its current epoch) may watch the characters linked to it, and nothing else. Unchanged
     * grants keep their original timestamps. True when the grants changed.
     */
    public boolean matchLinks(java.util.Map<String, Long> epochs, java.util.Map<String, ? extends Collection<String>> links,
                              String grantedBy) {
        boolean changed;
        synchronized (this) {
            reloadIfChanged();
            List<Grant> next = new ArrayList<>();
            links.forEach((accountKey, characters) -> {
                Long epoch = epochs.get(accountKey);
                if (epoch == null || epoch < 1) return;
                characters.stream().filter(Objects::nonNull).distinct().limit(MAX_PER_ACCOUNT).forEach(id -> next.add(
                    grants.stream().filter(g -> g.accountKey().equals(accountKey) && g.epoch() == epoch
                            && g.characterId().equals(id)).findFirst()
                        .orElseGet(() -> new Grant(accountKey, epoch, id, grantedBy, System.currentTimeMillis()))));
            });
            changed = !Set.copyOf(next).equals(Set.copyOf(grants));
            if (changed) write(next);
        }
        if (changed) notifyListeners();
        return changed;
    }

    /** Drops grants whose character is gone from a successfully loaded character list. */
    public void retainCharacters(Collection<String> existing) {
        Set<String> keep = Set.copyOf(existing);
        boolean changed;
        synchronized (this) {
            reloadIfChanged();
            List<Grant> next = grants.stream().filter(g -> keep.contains(g.characterId())).toList();
            changed = next.size() != grants.size();
            if (changed) write(next);
        }
        if (changed) notifyListeners();
    }

    /** Picks up edits from other GMs' synced campaign copies; true when the grants changed. */
    public boolean refresh() {
        boolean changed;
        synchronized (this) {
            List<Grant> before = grants;
            reloadIfChanged();
            changed = !before.equals(grants);
        }
        if (changed) notifyListeners();
        return changed;
    }

    private void reloadIfChanged() {
        try {
            if (!Files.exists(file)) {
                grants = List.of();
                loaded = null;
                return;
            }
            FileTime modified = Files.getLastModifiedTime(file);
            if (modified.equals(loaded)) return;
            Stored stored = JSON.readValue(file.toFile(), Stored.class);
            grants = stored == null || stored.grants() == null ? List.of()
                : stored.grants().stream().filter(Objects::nonNull).toList();
            loaded = modified;
        } catch (IOException | RuntimeException e) {
            // A damaged file must never widen access.
            grants = List.of();
            loaded = null;
        }
    }

    private void write(List<Grant> next) {
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "assignments", ".tmp");
            JSON.writeValue(temp.toFile(), new Stored(1, next));
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            grants = List.copyOf(next);
            loaded = Files.getLastModifiedTime(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Couldn't save web companion assignments.", e);
        }
    }

    private void notifyListeners() {
        for (Runnable listener : listeners) listener.run();
    }
}
