package com.dnd.model.world.map;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * A square of a bigger map (a region or world map) that leads to another map of the campaign:
 * a town, a dungeon, a forest. Double-clicking it on the map opens that map.
 */
public class MapPin {
    private String mapId;
    /** The linked map's name when the link was made, drawn under the pin. */
    private String name;
    private int x;
    private int y;
    @JsonIgnore
    private transient volatile GameMap.VisibilityGuard visibilityGuard;

    public MapPin() {
    }

    public MapPin(String mapId, String name, int x, int y) {
        this.mapId = mapId;
        this.name = name;
        this.x = x;
        this.y = y;
    }

    public String getMapId() { return mapId; }
    public void setMapId(String mapId) { requireMutation(); this.mapId = mapId; }
    public String getName() { return name; }
    public void setName(String name) { requireMutation(); this.name = name; }
    public int getX() { return x; }
    public void setX(int x) { requireMutation(); this.x = x; }
    public int getY() { return y; }
    public void setY(int y) { requireMutation(); this.y = y; }

    synchronized void attachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard != null && visibilityGuard != guard && visibilityGuard.active())
            throw new IllegalStateException("A map pin already belongs to another live map draft.");
        visibilityGuard = guard;
    }

    synchronized void detachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard == guard) visibilityGuard = null;
    }

    private void requireMutation() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null) guard.requireMutation();
    }
}
