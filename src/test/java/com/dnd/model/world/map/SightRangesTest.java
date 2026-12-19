package com.dnd.model.world.map;

import com.dnd.model.character.PlayerCharacter;
import org.junit.Test;

import static org.junit.Assert.*;

public class SightRangesTest {
    @Test
    public void dayAndNightRanges() {
        assertEquals(8, SightRanges.compute(8, 0, false, false).range());
        assertEquals(4, SightRanges.compute(8, 0, true, false).range());
        assertEquals(6, SightRanges.compute(8, 0, true, true).range());
        assertEquals(8, SightRanges.compute(8, 0, false, true).range());
        SightRanges.Result night = SightRanges.compute(8, 0, true, true);
        assertEquals(8, night.dayRange());
        assertTrue(night.night());
        assertTrue(night.light());
    }

    @Test
    public void bonusesAddBeforeTheNightPenaltyAndTheResultIsClamped() {
        assertEquals(11, SightRanges.compute(8, 3, false, false).range());
        assertEquals(5, SightRanges.compute(8, 2, true, false).range());
        assertEquals(1, SightRanges.compute(1, 0, true, false).range());
        assertEquals(1, SightRanges.compute(2, -10, false, false).range());
        assertEquals(PlayerCharacter.MAX_SIGHT_RANGE, SightRanges.compute(30, 10, false, false).range());
    }

    @Test
    public void tokenRangeUsesItsCharacterEffectsAndTheMapsNight() {
        GameMap map = new GameMap("map", "Map", 3, 3);
        PlayerToken bare = new PlayerToken();
        assertEquals(PlayerCharacter.DEFAULT_SIGHT_RANGE, SightRanges.of(map, bare).range());
        PlayerCharacter character = new PlayerCharacter();
        character.setSightRange(6);
        PlayerToken token = new PlayerToken(character);
        ActiveEffect lantern = new ActiveEffect();
        lantern.setSightBonus(2);
        lantern.setLightSource(true);
        character.addEffect(lantern);
        assertEquals(8, SightRanges.of(map, token).range());
        map.setNight(true);
        SightRanges.Result night = SightRanges.of(map, token);
        assertEquals(6, night.range());
        assertTrue(night.light());
        assertEquals(7, SightRanges.of(map, token, 2, false).range());
    }
}
