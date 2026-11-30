package com.dnd.model.world.map;

import com.dnd.model.character.PlayerCharacter;

/**
 * A live {@link PlayerCharacter} placed on a {@link GameMap}.
 *
 * <p>Implements {@link MapActor} so the player can
 * {@link #moveTo move}, {@link #pickUp pick up items}, and {@link #drop drop items}.</p>
 */
public class PlayerToken extends GuardedMapActor {

    /** Discriminator for {@link MapObject} polymorphic (de)serialization. */
    private String kind = "player";
    private PlayerCharacter character;
    private CombatState combat;
    private CharacterSightSettings sightSettings;
    private String instanceId = java.util.UUID.randomUUID().toString();
    @Override public String getInstanceId() { return instanceId; }
    @Override public void setInstanceId(String value) { requireVisibilityMutation(); instanceId = value; }

    public PlayerToken() {
    }

    public PlayerToken(PlayerCharacter character) {
        this.character = character;
    }

    // ── Accessors ───────────────────────────────────────────────────────────

    public String getKind() {
        return kind;
    }

    public void setKind(String kind) {
        requireVisibilityMutation();
        this.kind = kind;
    }

    public PlayerCharacter getCharacter() {
        return character;
    }

    public void setCharacter(PlayerCharacter character) {
        this.character = character;
    }

    public CombatState getCombat() {
        return combat;
    }

    public void setCombat(CombatState combat) {
        this.combat = combat;
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public CharacterSightSettings getSightSettings() { return sightSettings; }
    public void setSightSettings(CharacterSightSettings sightSettings) {
        requireVisibilityMutation();
        this.sightSettings = sightSettings;
    }

    // ── MapObject / Printable ───────────────────────────────────────────────

    @Override
    public String getSymbol() {
        return "P";
    }

    @Override
    public String toString() {
        String label = character != null ? character.getName() : "Player";
        return label + " [P]" + (getPosition() != null ? " @ " + getPosition() : "");
    }
}

