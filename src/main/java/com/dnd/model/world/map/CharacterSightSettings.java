package com.dnd.model.world.map;

import java.util.Collections;
import java.util.Set;

/** Persistent GM settings for one placed player token on one map, not an authorization grant. */
public record CharacterSightSettings(Integer radius, Set<CharacterVisibility.Cell> reveal,
                                     Set<CharacterVisibility.Cell> hide) {
    public CharacterSightSettings {
        if (radius == null || radius < 0 || radius > CharacterVisibility.MAX_RADIUS) {
            throw new IllegalArgumentException("Sight radius must be between 0 and " + CharacterVisibility.MAX_RADIUS + ".");
        }
        reveal = Set.copyOf(reveal);
        hide = Set.copyOf(hide);
        if (!Collections.disjoint(reveal, hide)) {
            throw new IllegalArgumentException("A cell cannot be both revealed and hidden.");
        }
        for (var cell : reveal) validate(cell);
        for (var cell : hide) validate(cell);
    }

    private static void validate(CharacterVisibility.Cell cell) {
        if (cell.x() < 0 || cell.y() < 0 || cell.x() >= GameMap.MAX_DIMENSION || cell.y() >= GameMap.MAX_DIMENSION) {
            throw new IllegalArgumentException("Override coordinate is outside supported map dimensions.");
        }
    }

    public static CharacterSightSettings initial() {
        return new CharacterSightSettings(0, Set.of(), Set.of());
    }
}
