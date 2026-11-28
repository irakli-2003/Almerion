package com.dnd.model.world.map;

import com.dnd.model.combat.Effect;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;

/**
 * A single grid box on a {@link GameMap}. A box is either passable or
 * impassable, may hold an {@link Effect} (e.g. a hazard covering that
 * square), and stores every {@link MapObject} currently positioned on it.
 */
public class GridCell {
    private boolean passable = true;
    /** Null means sight has not been classified; it is not transparent. */
    private Boolean sightBlocking;
    private TerrainType terrain = TerrainType.NORMAL;
    private Effect effect;
    private List<MapObject> occupants = new ArrayList<>();
    @JsonIgnore
    private transient volatile GameMap.VisibilityGuard visibilityGuard;

    public GridCell() {
    }

    public GridCell(boolean passable) {
        this.passable = passable;
    }

    public boolean isPassable() {
        return passable;
    }

    public void setPassable(boolean passable) {
        this.passable = passable;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public Boolean getSightBlocking() {
        return sightBlocking;
    }

    public void setSightBlocking(Boolean sightBlocking) {
        requireVisibilityMutation();
        this.sightBlocking = sightBlocking;
    }

    public TerrainType getTerrain() {
        return terrain;
    }

    /** Null-tolerant so maps saved before terrain existed still load as normal ground. */
    public void setTerrain(TerrainType terrain) {
        this.terrain = terrain != null ? terrain : TerrainType.NORMAL;
    }

    public Effect getEffect() {
        return effect;
    }

    public void setEffect(Effect effect) {
        this.effect = effect;
    }

    public List<MapObject> getOccupants() {
        return occupants;
    }

    public void setOccupants(List<MapObject> occupants) {
        requireVisibilityMutation();
        this.occupants = occupants != null ? occupants : new ArrayList<>();
    }

    public void addOccupant(MapObject object) {
        requireVisibilityMutation();
        occupants.add(object);
    }

    public boolean removeOccupant(MapObject object) {
        requireVisibilityMutation();
        return occupants.remove(object);
    }

    synchronized boolean attachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard == guard) return false;
        if (visibilityGuard != null && visibilityGuard.active())
            throw new IllegalStateException("A grid cell already belongs to another live map draft.");
        visibilityGuard = guard;
        return true;
    }

    synchronized void detachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard == guard) visibilityGuard = null;
    }

    private void requireVisibilityMutation() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null) guard.requireMutation();
    }

    /**
     * {@code @JsonIgnore} for the same reason as {@link #getDisplaySymbol()}:
     * derived from {@link #occupants}, not independent persisted state.
     */
    @JsonIgnore
    public boolean isEmpty() {
        return occupants.isEmpty();
    }

    /**
     * Symbol shown for this box when {@link GameMap#print()} renders the grid:
     * the most recently placed occupant's symbol takes priority, then an
     * impassable marker, then an effect marker, then an empty passable box.
     *
     * <p>{@code @JsonIgnore} because this is a derived/computed value, not
     * persisted state - it must be recomputed from {@link #occupants},
     * {@link #passable}, and {@link #effect} on every render instead of being
     * (potentially stale) round-tripped through the JSON file.</p>
     */
    @JsonIgnore
    public String getDisplaySymbol() {
        if (!occupants.isEmpty()) {
            return occupants.get(occupants.size() - 1).getSymbol();
        }
        if (!passable) {
            return "#";
        }
        if (effect != null) {
            return "*";
        }
        switch (terrain) {
            case WATER: return "~";
            case CLIMB: return "^";
            case DIFFICULT: return ":";
            default: return ".";
        }
    }
}




