package com.dnd.model.world.map;

import com.dnd.model.character.PlayerCharacter;

import java.util.List;

/**
 * How far a character sees right now, in squares. The base is the character's own sight range;
 * race, class, equipped items and active effects add to it. At night the range halves, or drops to
 * three quarters when the character carries a light (a lit item or an effect that gives light).
 */
public final class SightRanges {
    private SightRanges() { }

    public record Result(int range, int dayRange, boolean night, boolean light) { }

    /** Range from what the token carries itself: its own base and its active effects. */
    public static Result of(GameMap map, PlayerToken token) {
        return of(map, token, 0, false);
    }

    /** {@code extraBonus} and {@code extraLight} come from catalog lookups (race, class, items). */
    public static Result of(GameMap map, PlayerToken token, int extraBonus, boolean extraLight) {
        int base = token.getCharacter() == null ? PlayerCharacter.DEFAULT_SIGHT_RANGE : token.getCharacter().getSightRange();
        int bonus = extraBonus;
        boolean light = extraLight;
        for (ActiveEffect effect : effects(token)) {
            bonus += effect.getSightBonus();
            light |= effect.isLightSource();
        }
        return compute(base, bonus, map != null && map.isNight(), light);
    }

    public static Result compute(int base, int bonus, boolean night, boolean light) {
        int day = clamp(base + bonus);
        int range = !night ? day : light ? day * 3 / 4 : day / 2;
        return new Result(clamp(range), day, night, light);
    }

    private static List<ActiveEffect> effects(PlayerToken token) {
        if (token.getCombat() != null && token.getCombat().getActiveEffects() != null
                && !token.getCombat().getActiveEffects().isEmpty()) {
            return token.getCombat().getActiveEffects();
        }
        if (token.getCharacter() != null && token.getCharacter().getActiveEffects() != null) {
            return token.getCharacter().getActiveEffects();
        }
        return List.of();
    }

    private static int clamp(int value) {
        return Math.max(1, Math.min(PlayerCharacter.MAX_SIGHT_RANGE, value));
    }
}
