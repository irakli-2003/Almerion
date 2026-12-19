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
    /** Explicit GM override: true opaque, false transparent. Null follows passability. */
    private Boolean sightBlocking;
    private TerrainType terrain = TerrainType.NORMAL;
    private Effect effect;
    private List<MapObject> occupants = new ArrayList<>();
    @JsonIgnore
    private transient volatile GameMap.VisibilityGuard visibilityGuard;
    @JsonIgnore
    private transient List<MapObject> guardedOccupants;

    public GridCell() {
    }

    public GridCell(boolean passable) {
        this.passable = passable;
    }

    public boolean isPassable() {
        return passable;
    }

    public void setPassable(boolean passable) {
        requireVisibilityMutation();
        this.passable = passable;
    }

    /** Whether the ground itself blocks sight: the GM override if set, else impassable cells block. Tokens are not counted. */
    @JsonIgnore
    public boolean isOpaque() {
        return sightBlocking != null ? sightBlocking : !passable;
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
        requireVisibilityMutation();
        this.terrain = terrain != null ? terrain : TerrainType.NORMAL;
    }

    public Effect getEffect() {
        return effect;
    }

    public void setEffect(Effect effect) {
        requireVisibilityMutation();
        this.effect = effect;
    }

    public List<MapObject> getOccupants() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null && guard.active()) return guardedOccupants;
        return occupants;
    }

    public void setOccupants(List<MapObject> occupants) {
        requireVisibilityMutation();
        GameMap.VisibilityGuard guard = visibilityGuard;
        List<MapObject> replacement = occupants == null ? new ArrayList<>()
            : guard != null && guard.active() ? new ArrayList<>(occupants) : occupants;
        if (guard != null && guard.active()) {
            attachOccupants(guard, replacement);
            List<MapObject> previous = this.occupants;
            this.occupants = replacement;
            guardedOccupants = new VisibilityListView<>(replacement, guard);
            for (MapObject occupant : previous) guard.detachOccupant(occupant);
        } else this.occupants = replacement;
    }

    public void addOccupant(MapObject object) {
        requireVisibilityMutation();
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null && guard.active()) guard.attachOccupant(object);
        try {
            occupants.add(object);
        } catch (RuntimeException | Error failure) {
            if (guard != null && guard.active()) guard.rollbackOccupant(object);
            throw failure;
        }
    }

    public boolean removeOccupant(MapObject object) {
        requireVisibilityMutation();
        int index = occupants.indexOf(object);
        if (index < 0) return false;
        MapObject removed = occupants.remove(index);
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null && guard.active()) guard.detachOccupant(removed);
        return true;
    }

    synchronized boolean attachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard == guard) return false;
        if (visibilityGuard != null && visibilityGuard.active())
            throw new IllegalStateException("A grid cell already belongs to another live map draft.");
        List<MapObject> owned = new ArrayList<>(occupants);
        attachOccupants(guard, owned);
        occupants = owned;
        guardedOccupants = new VisibilityListView<>(owned, guard);
        visibilityGuard = guard;
        return true;
    }

    synchronized void detachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard == guard) {
            for (MapObject occupant : occupants) guard.detachOccupant(occupant);
            visibilityGuard = null;
            guardedOccupants = null;
        }
    }

    List<MapObject> rawOccupants() { return occupants; }

    synchronized void rollbackVisibilityGuard(GameMap.VisibilityGuard guard, List<MapObject> previous) {
        if (visibilityGuard == guard) {
            for (MapObject occupant : occupants) guard.rollbackOccupant(occupant);
            visibilityGuard = null;
            guardedOccupants = null;
            occupants = previous;
        }
    }

    private void requireVisibilityMutation() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null) guard.requireMutation();
    }

    private static void attachOccupants(GameMap.VisibilityGuard guard, List<MapObject> occupants) {
        int attached = 0;
        try {
            for (MapObject occupant : occupants) {
                guard.attachOccupant(occupant);
                attached++;
            }
        } catch (RuntimeException | Error failure) {
            for (int i = 0; i < attached; i++) guard.rollbackOccupant(occupants.get(i));
            throw failure;
        }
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




