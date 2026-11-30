package com.dnd.model.world.map;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.RandomAccess;

/** Draft ownership for an actor's carried map-item tokens. */
public abstract class GuardedMapActor extends GuardedMapObject implements MapActor {
    private List<MapItemToken> inventory = new ArrayList<>();
    @JsonIgnore
    private transient List<MapItemToken> guardedInventory;
    @JsonIgnore
    private transient List<MapItemToken> priorInventory;

    @Override public final List<MapItemToken> getInventory() {
        return activeVisibilityGuard() == null ? inventory : guardedInventory;
    }

    public final void setInventory(List<MapItemToken> inventory) {
        requireVisibilityMutation();
        GameMap.VisibilityGuard guard = activeVisibilityGuard();
        List<MapItemToken> replacement = inventory == null ? new ArrayList<>()
            : guard == null ? inventory : new ArrayList<>(inventory);
        if (guard != null) {
            attachItems(guard, replacement);
            List<MapItemToken> previous = this.inventory;
            this.inventory = replacement;
            guardedInventory = new InventoryView(replacement, guard);
            for (MapItemToken item : previous) guard.detachOccupant(item);
        } else this.inventory = replacement;
    }

    @Override void attachChildren(GameMap.VisibilityGuard guard) {
        List<MapItemToken> owned = new ArrayList<>(inventory);
        attachItems(guard, owned);
        priorInventory = inventory;
        inventory = owned;
        guardedInventory = new InventoryView(owned, guard);
    }

    @Override void detachChildren(GameMap.VisibilityGuard guard, boolean rollback) {
        for (MapItemToken item : inventory) guard.detachOccupant(item);
        if (rollback && priorInventory != null) inventory = priorInventory;
        priorInventory = null;
        guardedInventory = null;
    }

    @Override void commitAttachment() { priorInventory = null; }

    private static void attachItems(GameMap.VisibilityGuard guard, List<MapItemToken> items) {
        int attached = 0;
        try {
            for (MapItemToken item : items) {
                guard.attachOccupant(item);
                attached++;
            }
        } catch (RuntimeException | Error failure) {
            for (int i = 0; i < attached; i++) guard.detachOccupant(items.get(i));
            throw failure;
        }
    }

    private final class InventoryView extends AbstractList<MapItemToken> implements RandomAccess {
        private final List<MapItemToken> items;
        private final GameMap.VisibilityGuard guard;

        InventoryView(List<MapItemToken> items, GameMap.VisibilityGuard guard) {
            this.items = items;
            this.guard = guard;
        }

        @Override public MapItemToken get(int index) { return items.get(index); }
        @Override public int size() { return items.size(); }
        private void requireCurrent() {
            guard.requireMutation();
            if (guard.active() && GuardedMapActor.this.inventory != items)
                throw new IllegalStateException("Inventory view has been replaced.");
        }

        @Override public void add(int index, MapItemToken item) {
            requireCurrent();
            if (guard.active()) guard.attachOccupant(item);
            try {
                items.add(index, item);
                modCount++;
            } catch (RuntimeException | Error failure) {
                if (guard.active()) guard.detachOccupant(item);
                throw failure;
            }
        }

        @Override public MapItemToken set(int index, MapItemToken item) {
            requireCurrent();
            MapItemToken previous = items.get(index);
            if (guard.active()) guard.attachOccupant(item);
            items.set(index, item);
            if (guard.active()) guard.detachOccupant(previous);
            return previous;
        }

        @Override public MapItemToken remove(int index) {
            requireCurrent();
            MapItemToken previous = items.remove(index);
            modCount++;
            if (guard.active()) guard.detachOccupant(previous);
            return previous;
        }
    }
}
