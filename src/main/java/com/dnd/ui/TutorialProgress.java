package com.dnd.ui;

import com.dnd.data.AppHome;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Which tutorial chapters each account has finished on this computer, in {@code data/tutorial.json}. */
final class TutorialProgress {
    private static final Logger LOGGER = Logger.getLogger(TutorialProgress.class.getName());

    private final Path file;
    private Map<String, Set<String>> seen;

    TutorialProgress(Path file) {
        this.file = file;
    }

    static TutorialProgress load() {
        return new TutorialProgress(AppHome.resolve("data", "tutorial.json"));
    }

    boolean isSeen(String username, String chapter) {
        return read().getOrDefault(key(username), Set.of()).contains(chapter);
    }

    void markSeen(String username, Collection<String> chapters) {
        read().computeIfAbsent(key(username), k -> new TreeSet<>()).addAll(chapters);
        save();
    }

    void reset(String username) {
        if (read().remove(key(username)) != null) save();
    }

    private static String key(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }

    private Map<String, Set<String>> read() {
        if (seen != null) return seen;
        seen = new TreeMap<>();
        if (Files.isRegularFile(file)) {
            try {
                Map<String, Set<String>> stored = new ObjectMapper().readValue(file.toFile(), new TypeReference<>() { });
                if (stored != null) stored.forEach((user, chapters) -> {
                    if (chapters != null) seen.put(user, new TreeSet<>(chapters));
                });
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Ignoring unreadable tutorial progress " + file, e);
            }
        }
        return seen;
    }

    private void save() {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(file.toFile(), seen);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Could not save tutorial progress to " + file, e);
        }
    }
}