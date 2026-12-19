package com.dnd.model.world.map;

import com.dnd.model.interfaces.Printable;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * A rectangular grid of {@link GridCell} boxes belonging to a {@link com.dnd.model.world.Place}.
 * Coordinates follow {@link Position}'s convention: {@code (0, 0)} is the
 * top-left box, {@code x} grows rightward, {@code y} grows downward.
 */
public class GameMap implements Printable {
    public static final int MIN_DIMENSION = 1;
    public static final int MAX_DIMENSION = 1000;

    private String id;
    private String name;
    private int width;
    private int height;
    private List<List<GridCell>> grid = new ArrayList<>();
    private List<MapLayer> layers = new ArrayList<>();
    private List<Drawing> drawings = new ArrayList<>();
    private List<MapObjectGroup> groups = new ArrayList<>();
    /** Squares that lead to other maps, when this is a region or world map. */
    private List<MapPin> mapLinks = new ArrayList<>();
    /** Where the party is on this (world) map right now; null = not shown. */
    private Position partyPosition;
    /** True for world/region maps managed from the GM page's World Map panel. */
    private boolean worldMap;
    /** Music playlist (from the campaign's music.json) that starts when this map is opened; null = none. */
    private String musicPlaylistId;
    private InitiativePosition initiativePosition;
    @JsonIgnore
    private transient volatile VisibilityGuard visibilityMutationGuard;
    @JsonIgnore
    private transient List<List<GridCell>> guardedGrid;
    @JsonIgnore
    private transient List<MapLayer> guardedLayers;
    @JsonIgnore
    private transient List<Drawing> guardedDrawings;
    @JsonIgnore
    private transient List<MapObjectGroup> guardedGroups;
    @JsonIgnore
    private transient List<MapPin> guardedMapLinks;

    static final class VisibilityGuard {
        private volatile Runnable check;
        private final Map<GuardedMapObject, Integer> objects = new IdentityHashMap<>();
        private final Map<Position, Integer> positions = new IdentityHashMap<>();
        private final Map<MapLayer, Integer> layers = new IdentityHashMap<>();
        private final Map<Drawing, Integer> drawings = new IdentityHashMap<>();
        private final Map<Drawing, Boolean> drawingRollbacks = new IdentityHashMap<>();
        private final Map<MapObjectGroup, Integer> groups = new IdentityHashMap<>();
        private final Map<MapObjectGroup, Boolean> groupRollbacks = new IdentityHashMap<>();
        private final Map<MapPin, Integer> pins = new IdentityHashMap<>();
        private final Map<GuardedMapObject, Boolean> rollbacks = new IdentityHashMap<>();
        private boolean mutating;

        VisibilityGuard(Runnable check) { this.check = check; }
        boolean active() { return check != null; }
        void requireMutation() {
            Runnable current = check;
            if (current != null) current.run();
        }
        void release() { check = null; }

        synchronized void beginMutation() { mutating = true; }

        synchronized void endMutation() {
            mutating = false;
            List<GuardedMapObject> removed = new ArrayList<>();
            for (var entry : objects.entrySet())
                if (entry.getValue() == 0) removed.add(entry.getKey());
            for (GuardedMapObject object : removed) {
                if (Integer.valueOf(0).equals(objects.get(object))) {
                    objects.remove(object);
                    object.detachVisibilityGuard(this, rollbacks.remove(object) != null);
                }
            }
            commitAttachments();
            var drawingIterator = drawings.entrySet().iterator();
            while (drawingIterator.hasNext()) {
                var entry = drawingIterator.next();
                Drawing drawing = entry.getKey();
                if (entry.getValue() == 0) {
                    drawingIterator.remove();
                    drawing.detachVisibilityGuard(this, drawingRollbacks.remove(drawing) != null);
                } else drawing.commitAttachment();
            }
            var groupIterator = groups.entrySet().iterator();
            while (groupIterator.hasNext()) {
                var entry = groupIterator.next();
                MapObjectGroup group = entry.getKey();
                if (entry.getValue() == 0) {
                    groupIterator.remove();
                    group.detachVisibilityGuard(this, groupRollbacks.remove(group) != null);
                } else group.commitAttachment();
            }
            var pinIterator = pins.entrySet().iterator();
            while (pinIterator.hasNext()) {
                var entry = pinIterator.next();
                if (entry.getValue() == 0) {
                    MapPin pin = entry.getKey();
                    pinIterator.remove();
                    pin.detachVisibilityGuard(this);
                }
            }
            var layerIterator = layers.entrySet().iterator();
            while (layerIterator.hasNext()) {
                var entry = layerIterator.next();
                if (entry.getValue() == 0) {
                    MapLayer layer = entry.getKey();
                    layerIterator.remove();
                    layer.detachVisibilityGuard(this);
                }
            }
            var positionIterator = positions.entrySet().iterator();
            while (positionIterator.hasNext()) {
                var entry = positionIterator.next();
                if (entry.getValue() == 0) {
                    Position position = entry.getKey();
                    positionIterator.remove();
                    position.detachVisibilityGuard(this);
                }
            }
        }

        synchronized void attachOccupant(MapObject occupant) {
            if (occupant == null) return;
            if (!(occupant instanceof GuardedMapObject object))
                throw new IllegalStateException("Unsupported map object cannot be attached to a live draft.");
            Integer count = objects.get(object);
            if (count == null) {
                object.attachVisibilityGuard(this);
                objects.put(object, 1);
            } else {
                if (count == 0) rollbacks.remove(object);
                objects.put(object, count + 1);
            }
        }

        synchronized void detachOccupant(MapObject occupant) {
            detachOccupant(occupant, false);
        }

        synchronized void rollbackOccupant(MapObject occupant) {
            detachOccupant(occupant, true);
        }

        private void detachOccupant(MapObject occupant, boolean rollback) {
            if (occupant == null) return;
            if (!(occupant instanceof GuardedMapObject object))
                throw new IllegalStateException("Unsupported map object cannot be attached to a live draft.");
            Integer count = objects.get(object);
            if (count == null || count <= 0) throw new IllegalStateException("Map object ownership is inconsistent.");
            if (count == 1) {
                if (mutating) {
                    objects.put(object, 0);
                    if (rollback) rollbacks.put(object, Boolean.TRUE);
                    else rollbacks.remove(object);
                }
                else {
                    objects.remove(object);
                    object.detachVisibilityGuard(this, rollback);
                }
            } else objects.put(object, count - 1);
        }

        synchronized void commitAttachments() {
            for (GuardedMapObject object : objects.keySet()) object.commitAttachment();
        }

        synchronized void attachLayer(MapLayer layer) {
            if (layer == null) return;
            Integer count = layers.get(layer);
            if (count == null) {
                layer.attachVisibilityGuard(this);
                layers.put(layer, 1);
            } else layers.put(layer, count + 1);
        }

        synchronized void detachLayer(MapLayer layer) {
            if (layer == null) return;
            Integer count = layers.get(layer);
            if (count == null || count <= 0) throw new IllegalStateException("Layer ownership is inconsistent.");
            if (count == 1) {
                if (mutating) layers.put(layer, 0);
                else {
                    layers.remove(layer);
                    layer.detachVisibilityGuard(this);
                }
            } else layers.put(layer, count - 1);
        }

        synchronized void attachDrawing(Drawing drawing) {
            if (drawing == null) return;
            Integer count = drawings.get(drawing);
            if (count == null) {
                drawing.attachVisibilityGuard(this);
                drawings.put(drawing, 1);
            } else {
                if (count == 0) drawingRollbacks.remove(drawing);
                drawings.put(drawing, count + 1);
            }
        }

        synchronized void detachDrawing(Drawing drawing, boolean rollback) {
            if (drawing == null) return;
            Integer count = drawings.get(drawing);
            if (count == null || count <= 0) throw new IllegalStateException("Drawing ownership is inconsistent.");
            if (count == 1) {
                if (mutating) {
                    drawings.put(drawing, 0);
                    if (rollback) drawingRollbacks.put(drawing, Boolean.TRUE);
                    else drawingRollbacks.remove(drawing);
                } else {
                    drawings.remove(drawing);
                    drawing.detachVisibilityGuard(this, rollback);
                }
            } else drawings.put(drawing, count - 1);
        }

        synchronized void commitDrawings() {
            for (Drawing drawing : drawings.keySet()) drawing.commitAttachment();
        }

        synchronized void attachGroup(MapObjectGroup group) {
            if (group == null) return;
            Integer count = groups.get(group);
            if (count == null) {
                group.attachVisibilityGuard(this);
                groups.put(group, 1);
            } else {
                if (count == 0) groupRollbacks.remove(group);
                groups.put(group, count + 1);
            }
        }

        synchronized void detachGroup(MapObjectGroup group, boolean rollback) {
            if (group == null) return;
            Integer count = groups.get(group);
            if (count == null || count <= 0) throw new IllegalStateException("Group ownership is inconsistent.");
            if (count == 1) {
                if (mutating) {
                    groups.put(group, 0);
                    if (rollback) groupRollbacks.put(group, Boolean.TRUE);
                    else groupRollbacks.remove(group);
                } else {
                    groups.remove(group);
                    group.detachVisibilityGuard(this, rollback);
                }
            } else groups.put(group, count - 1);
        }

        synchronized void commitGroups() {
            for (MapObjectGroup group : groups.keySet()) group.commitAttachment();
        }

        synchronized void attachPin(MapPin pin) {
            if (pin == null) return;
            Integer count = pins.get(pin);
            if (count == null) {
                pin.attachVisibilityGuard(this);
                pins.put(pin, 1);
            } else pins.put(pin, count + 1);
        }

        synchronized void detachPin(MapPin pin) {
            if (pin == null) return;
            Integer count = pins.get(pin);
            if (count == null || count <= 0) throw new IllegalStateException("Map pin ownership is inconsistent.");
            if (count == 1) {
                if (mutating) pins.put(pin, 0);
                else {
                    pins.remove(pin);
                    pin.detachVisibilityGuard(this);
                }
            } else pins.put(pin, count - 1);
        }

        synchronized void attachPosition(Position position) {
            if (position == null) return;
            Integer count = positions.get(position);
            if (count == null) {
                position.attachVisibilityGuard(this);
                positions.put(position, 1);
            } else positions.put(position, count + 1);
        }

        synchronized void detachPosition(Position position) {
            if (position == null) return;
            Integer count = positions.get(position);
            if (count == null || count <= 0) throw new IllegalStateException("Position ownership is inconsistent.");
            if (count == 1) {
                if (mutating) positions.put(position, 0);
                else {
                    positions.remove(position);
                    position.detachVisibilityGuard(this);
                }
            } else positions.put(position, count - 1);
        }

        synchronized void replacePosition(Position previous, Position next) {
            if (previous == next) return;
            attachPosition(next);
            detachPosition(previous);
        }
    }

    public record InitiativePosition(String actorId, int round) { }

    public InitiativePosition getInitiativePosition() { return initiativePosition; }
    public void setInitiativePosition(InitiativePosition value) { requireVisibilityMutation(); initiativePosition = value; }

    public String getMusicPlaylistId() {
        return musicPlaylistId;
    }

    public void setMusicPlaylistId(String musicPlaylistId) {
        this.musicPlaylistId = musicPlaylistId;
    }

    public GameMap() {
    }

    public GameMap(String id, String name, int width, int height) {
        this.id = id;
        this.name = name;
        setWidth(width);
        setHeight(height);
        this.grid = buildGrid(width, height);
    }

    private static List<List<GridCell>> buildGrid(int width, int height) {
        List<List<GridCell>> rows = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            List<GridCell> row = new ArrayList<>();
            for (int x = 0; x < width; x++) {
                row.add(new GridCell());
            }
            rows.add(row);
        }
        return rows;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        requireVisibilityMutation();
        if (visibilityMutationGuard != null && !Objects.equals(this.id, id))
            throw new IllegalStateException("A live map draft's identity cannot be changed.");
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getWidth() {
        return width;
    }

    public void setWidth(int width) {
        requireVisibilityMutation();
        if (width < MIN_DIMENSION || width > MAX_DIMENSION) {
            throw new IllegalArgumentException("Map width must be between " + MIN_DIMENSION + " and " + MAX_DIMENSION + " but was " + width);
        }
        this.width = width;
    }

    public int getHeight() {
        return height;
    }

    public void setHeight(int height) {
        requireVisibilityMutation();
        if (height < MIN_DIMENSION || height > MAX_DIMENSION) {
            throw new IllegalArgumentException("Map height must be between " + MIN_DIMENSION + " and " + MAX_DIMENSION + " but was " + height);
        }
        this.height = height;
    }

    public List<List<GridCell>> getGrid() {
        VisibilityGuard guard = visibilityMutationGuard;
        if (guard != null && guard.active()) return guardedGrid;
        return grid;
    }

    public void setGrid(List<List<GridCell>> grid) {
        requireVisibilityMutation();
        replaceGrid(grid != null ? grid : new ArrayList<>());
    }

    /**
     * Installs a live draft's guard and returns its exclusive removal handle.
     * Ordinary repository-loaded maps have no guard.
     */
    public interface MutationGuard {
        void begin();
        void end();
        void release();
    }

    public synchronized MutationGuard guardVisibilityMutations(Runnable guard) {
        Objects.requireNonNull(guard);
        if (visibilityMutationGuard != null) throw new IllegalStateException("Map mutations are already guarded.");
        VisibilityGuard installed = new VisibilityGuard(guard);
        List<List<GridCell>> ownedGrid = copyGrid(grid);
        List<MapLayer> ownedLayers = new ArrayList<>(layers);
        List<Drawing> ownedDrawings = new ArrayList<>(drawings);
        List<MapObjectGroup> ownedGroups = new ArrayList<>(groups);
        List<MapPin> ownedPins = new ArrayList<>(mapLinks);
        attachPins(ownedPins, installed);
        try {
            attachGroups(ownedGroups, installed);
            try {
                attachDrawings(ownedDrawings, installed);
                try {
                    attachLayers(ownedLayers, installed);
                    try {
                        attachCells(ownedGrid, installed);
                    } catch (RuntimeException | Error failure) {
                        for (MapLayer layer : ownedLayers) installed.detachLayer(layer);
                        throw failure;
                    }
                } catch (RuntimeException | Error failure) {
                    for (Drawing drawing : ownedDrawings) installed.detachDrawing(drawing, true);
                    throw failure;
                }
            } catch (RuntimeException | Error failure) {
                for (MapObjectGroup group : ownedGroups) installed.detachGroup(group, true);
                throw failure;
            }
        } catch (RuntimeException | Error failure) {
            for (MapPin pin : ownedPins) installed.detachPin(pin);
            throw failure;
        }
        installed.commitAttachments();
        installed.commitDrawings();
        installed.commitGroups();
        grid = ownedGrid;
        layers = ownedLayers;
        drawings = ownedDrawings;
        groups = ownedGroups;
        mapLinks = ownedPins;
        guardedGrid = guardedGrid(ownedGrid, installed);
        guardedLayers = new LayerView(ownedLayers, installed);
        guardedDrawings = new DrawingView(ownedDrawings, installed);
        guardedGroups = new GroupView(ownedGroups, installed);
        guardedMapLinks = new PinView(ownedPins, installed);
        visibilityMutationGuard = installed;
        return new MutationGuard() {
            @Override public void begin() { installed.beginMutation(); }
            @Override public void end() { installed.endMutation(); }
            @Override public void release() {
                synchronized (GameMap.this) {
                    if (visibilityMutationGuard == installed) {
                        installed.release();
                        visibilityMutationGuard = null;
                        guardedGrid = null;
                        guardedLayers = null;
                        guardedDrawings = null;
                        guardedGroups = null;
                        guardedMapLinks = null;
                        for (List<GridCell> row : grid)
                            if (row != null) for (GridCell cell : row)
                                if (cell != null) cell.detachVisibilityGuard(installed);
                        for (MapLayer layer : layers) installed.detachLayer(layer);
                        for (Drawing drawing : drawings) installed.detachDrawing(drawing, false);
                        for (MapObjectGroup group : groups) installed.detachGroup(group, false);
                        for (MapPin pin : mapLinks) installed.detachPin(pin);
                    }
                }
            }
        };
    }

    /** Checks the guard before an operation that also changes non-map state. */
    public void requireVisibilityMutation() {
        VisibilityGuard guard = visibilityMutationGuard;
        if (guard != null) guard.requireMutation();
    }

    private static Map<GridCell, Boolean> cells(List<List<GridCell>> rows) {
        Map<GridCell, Boolean> result = new IdentityHashMap<>();
        for (List<GridCell> row : rows)
            if (row != null) for (GridCell cell : row) if (cell != null) result.put(cell, Boolean.TRUE);
        return result;
    }

    private static List<List<GridCell>> copyGrid(List<List<GridCell>> rows) {
        List<List<GridCell>> copy = new ArrayList<>(rows.size());
        for (List<GridCell> row : rows) copy.add(row == null ? null : new ArrayList<>(row));
        return copy;
    }

    private static List<List<GridCell>> guardedGrid(List<List<GridCell>> rows, VisibilityGuard guard) {
        List<List<GridCell>> views = new ArrayList<>(rows.size());
        for (List<GridCell> row : rows) views.add(row == null ? null : new VisibilityListView<>(row, guard));
        return new VisibilityListView<>(views, guard);
    }

    private static void attachCells(List<List<GridCell>> rows, VisibilityGuard guard) {
        record Attached(GridCell cell, List<MapObject> previous) { }
        List<Attached> attached = new ArrayList<>();
        try {
            for (List<GridCell> row : rows)
                if (row != null) for (GridCell cell : row)
                    if (cell != null) {
                        List<MapObject> previous = cell.rawOccupants();
                        if (cell.attachVisibilityGuard(guard)) attached.add(new Attached(cell, previous));
                    }
        } catch (RuntimeException | Error failure) {
            for (Attached cell : attached) cell.cell().rollbackVisibilityGuard(guard, cell.previous());
            throw failure;
        }
    }

    private void replaceGrid(List<List<GridCell>> replacement) {
        VisibilityGuard guard = visibilityMutationGuard;
        if (guard != null) {
            replacement = copyGrid(replacement);
            Map<GridCell, Boolean> next = cells(replacement);
            attachCells(replacement, guard);
            for (List<GridCell> row : grid)
                if (row != null) for (GridCell cell : row)
                    if (cell != null && !next.containsKey(cell)) cell.detachVisibilityGuard(guard);
            guardedGrid = guardedGrid(replacement, guard);
        }
        grid = replacement;
    }

    public List<MapLayer> getLayers() {
        VisibilityGuard guard = visibilityMutationGuard;
        return guard != null && guard.active() ? guardedLayers : layers;
    }

    public void setLayers(List<MapLayer> layers) {
        requireVisibilityMutation();
        VisibilityGuard guard = visibilityMutationGuard;
        List<MapLayer> replacement = layers == null ? new ArrayList<>()
            : guard == null ? layers : new ArrayList<>(layers);
        if (guard != null) {
            attachLayers(replacement, guard);
            for (MapLayer layer : this.layers) guard.detachLayer(layer);
            guardedLayers = new LayerView(replacement, guard);
        }
        this.layers = replacement;
    }

    private static void attachLayers(List<MapLayer> layers, VisibilityGuard guard) {
        int attached = 0;
        try {
            for (MapLayer layer : layers) {
                guard.attachLayer(layer);
                attached++;
            }
        } catch (RuntimeException | Error failure) {
            for (int i = 0; i < attached; i++) guard.detachLayer(layers.get(i));
            throw failure;
        }
    }

    private final class LayerView extends AbstractList<MapLayer> implements RandomAccess {
        private final List<MapLayer> layers;
        private final VisibilityGuard guard;

        LayerView(List<MapLayer> layers, VisibilityGuard guard) {
            this.layers = layers;
            this.guard = guard;
        }
        @Override public MapLayer get(int index) { return layers.get(index); }
        @Override public int size() { return layers.size(); }
        private void requireCurrent() {
            guard.requireMutation();
            if (guard.active() && GameMap.this.layers != layers)
                throw new IllegalStateException("Layer list view has been replaced.");
        }
        @Override public void add(int index, MapLayer layer) {
            requireCurrent();
            if (guard.active()) guard.attachLayer(layer);
            try {
                layers.add(index, layer);
                modCount++;
            } catch (RuntimeException | Error failure) {
                if (guard.active()) guard.detachLayer(layer);
                throw failure;
            }
        }
        @Override public MapLayer set(int index, MapLayer layer) {
            requireCurrent();
            MapLayer previous = layers.get(index);
            if (guard.active()) guard.attachLayer(layer);
            layers.set(index, layer);
            if (guard.active()) guard.detachLayer(previous);
            return previous;
        }
        @Override public MapLayer remove(int index) {
            requireCurrent();
            MapLayer previous = layers.remove(index);
            modCount++;
            if (guard.active()) guard.detachLayer(previous);
            return previous;
        }
    }

    public List<Drawing> getDrawings() {
        VisibilityGuard guard = visibilityMutationGuard;
        return guard != null && guard.active() ? guardedDrawings : drawings;
    }

    public void setDrawings(List<Drawing> drawings) {
        requireVisibilityMutation();
        VisibilityGuard guard = visibilityMutationGuard;
        List<Drawing> replacement = drawings == null ? new ArrayList<>()
            : guard == null ? drawings : new ArrayList<>(drawings);
        if (guard != null) {
            attachDrawings(replacement, guard);
            for (Drawing drawing : this.drawings) guard.detachDrawing(drawing, false);
            guardedDrawings = new DrawingView(replacement, guard);
        }
        this.drawings = replacement;
    }

    private static void attachDrawings(List<Drawing> drawings, VisibilityGuard guard) {
        int attached = 0;
        try {
            for (Drawing drawing : drawings) {
                guard.attachDrawing(drawing);
                attached++;
            }
        } catch (RuntimeException | Error failure) {
            for (int i = 0; i < attached; i++) guard.detachDrawing(drawings.get(i), true);
            throw failure;
        }
    }

    private final class DrawingView extends AbstractList<Drawing> implements RandomAccess {
        private final List<Drawing> drawings;
        private final VisibilityGuard guard;
        DrawingView(List<Drawing> drawings, VisibilityGuard guard) {
            this.drawings = drawings;
            this.guard = guard;
        }
        @Override public Drawing get(int index) { return drawings.get(index); }
        @Override public int size() { return drawings.size(); }
        private void requireCurrent() {
            guard.requireMutation();
            if (guard.active() && GameMap.this.drawings != drawings)
                throw new IllegalStateException("Drawing list view has been replaced.");
        }
        @Override public void add(int index, Drawing drawing) {
            requireCurrent();
            if (guard.active()) guard.attachDrawing(drawing);
            try {
                drawings.add(index, drawing);
                modCount++;
            } catch (RuntimeException | Error failure) {
                if (guard.active()) guard.detachDrawing(drawing, true);
                throw failure;
            }
        }
        @Override public Drawing set(int index, Drawing drawing) {
            requireCurrent();
            Drawing previous = drawings.get(index);
            if (guard.active()) guard.attachDrawing(drawing);
            drawings.set(index, drawing);
            if (guard.active()) guard.detachDrawing(previous, false);
            return previous;
        }
        @Override public Drawing remove(int index) {
            requireCurrent();
            Drawing previous = drawings.remove(index);
            modCount++;
            if (guard.active()) guard.detachDrawing(previous, false);
            return previous;
        }
    }

    public List<MapPin> getMapLinks() {
        VisibilityGuard guard = visibilityMutationGuard;
        return guard != null && guard.active() ? guardedMapLinks : mapLinks;
    }

    public void setMapLinks(List<MapPin> mapLinks) {
        requireVisibilityMutation();
        VisibilityGuard guard = visibilityMutationGuard;
        List<MapPin> replacement = mapLinks == null ? new ArrayList<>()
            : guard == null ? mapLinks : new ArrayList<>(mapLinks);
        if (guard != null) {
            attachPins(replacement, guard);
            for (MapPin pin : this.mapLinks) guard.detachPin(pin);
            guardedMapLinks = new PinView(replacement, guard);
        }
        this.mapLinks = replacement;
    }

    private static void attachPins(List<MapPin> pins, VisibilityGuard guard) {
        int attached = 0;
        try {
            for (MapPin pin : pins) {
                guard.attachPin(pin);
                attached++;
            }
        } catch (RuntimeException | Error failure) {
            for (int i = 0; i < attached; i++) guard.detachPin(pins.get(i));
            throw failure;
        }
    }

    private final class PinView extends AbstractList<MapPin> implements RandomAccess {
        private final List<MapPin> pins;
        private final VisibilityGuard guard;
        PinView(List<MapPin> pins, VisibilityGuard guard) { this.pins = pins; this.guard = guard; }
        @Override public MapPin get(int index) { return pins.get(index); }
        @Override public int size() { return pins.size(); }
        private void requireCurrent() {
            guard.requireMutation();
            if (guard.active() && GameMap.this.mapLinks != pins)
                throw new IllegalStateException("Map pin list view has been replaced.");
        }
        @Override public void add(int index, MapPin pin) {
            requireCurrent();
            if (guard.active()) guard.attachPin(pin);
            try {
                pins.add(index, pin);
                modCount++;
            } catch (RuntimeException | Error failure) {
                if (guard.active()) guard.detachPin(pin);
                throw failure;
            }
        }
        @Override public MapPin set(int index, MapPin pin) {
            requireCurrent();
            MapPin previous = pins.get(index);
            if (guard.active()) guard.attachPin(pin);
            pins.set(index, pin);
            if (guard.active()) guard.detachPin(previous);
            return previous;
        }
        @Override public MapPin remove(int index) {
            requireCurrent();
            MapPin previous = pins.remove(index);
            modCount++;
            if (guard.active()) guard.detachPin(previous);
            return previous;
        }
    }

    public Position getPartyPosition() { return partyPosition; }
    public void setPartyPosition(Position partyPosition) { this.partyPosition = partyPosition; }

    public boolean isWorldMap() { return worldMap; }
    public void setWorldMap(boolean worldMap) { this.worldMap = worldMap; }

    private boolean night;

    /** True when the GM has set the map to darkness; characters then see less far. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
    public boolean isNight() { return night; }
    public void setNight(boolean night) { requireVisibilityMutation(); this.night = night; }

    /** The link on square {@code (x, y)}, or null. */
    public MapPin linkAt(int x, int y) {
        for (MapPin link : mapLinks) {
            if (link.getX() == x && link.getY() == y) return link;
        }
        return null;
    }

    /** Links square {@code (x, y)} to {@code mapId}, replacing any link already there. */
    public MapPin linkMap(String mapId, String name, int x, int y) {
        requireVisibilityMutation();
        requireInBounds(x, y);
        if (mapId == null || mapId.isBlank()) throw new IllegalArgumentException("Choose a map to link to.");
        if (mapId.equals(id)) throw new IllegalArgumentException("A map can't lead to itself.");
        getMapLinks().removeIf(link -> link.getX() == x && link.getY() == y);
        MapPin link = new MapPin(mapId, name, x, y);
        getMapLinks().add(link);
        return link;
    }

    public boolean unlinkAt(int x, int y) {
        requireVisibilityMutation();
        return getMapLinks().removeIf(link -> link.getX() == x && link.getY() == y);
    }

    /** Puts the party marker on square {@code (x, y)}. */
    public void moveParty(int x, int y) {
        requireInBounds(x, y);
        partyPosition = new Position(x, y);
    }

    public List<MapObjectGroup> getGroups() {
        VisibilityGuard guard = visibilityMutationGuard;
        return guard != null && guard.active() ? guardedGroups : groups;
    }

    public void setGroups(List<MapObjectGroup> groups) {
        requireVisibilityMutation();
        VisibilityGuard guard = visibilityMutationGuard;
        List<MapObjectGroup> replacement = groups == null ? new ArrayList<>()
            : guard == null ? groups : new ArrayList<>(groups);
        if (guard != null) {
            attachGroups(replacement, guard);
            for (MapObjectGroup group : this.groups) guard.detachGroup(group, false);
            guardedGroups = new GroupView(replacement, guard);
        }
        this.groups = replacement;
    }

    private static void attachGroups(List<MapObjectGroup> groups, VisibilityGuard guard) {
        int attached = 0;
        try {
            for (MapObjectGroup group : groups) {
                guard.attachGroup(group);
                attached++;
            }
        } catch (RuntimeException | Error failure) {
            for (int i = 0; i < attached; i++) guard.detachGroup(groups.get(i), true);
            throw failure;
        }
    }

    private final class GroupView extends AbstractList<MapObjectGroup> implements RandomAccess {
        private final List<MapObjectGroup> groups;
        private final VisibilityGuard guard;
        GroupView(List<MapObjectGroup> groups, VisibilityGuard guard) {
            this.groups = groups;
            this.guard = guard;
        }
        @Override public MapObjectGroup get(int index) { return groups.get(index); }
        @Override public int size() { return groups.size(); }
        private void requireCurrent() {
            guard.requireMutation();
            if (guard.active() && GameMap.this.groups != groups)
                throw new IllegalStateException("Group list view has been replaced.");
        }
        @Override public void add(int index, MapObjectGroup group) {
            requireCurrent();
            if (guard.active()) guard.attachGroup(group);
            try {
                groups.add(index, group);
                modCount++;
            } catch (RuntimeException | Error failure) {
                if (guard.active()) guard.detachGroup(group, true);
                throw failure;
            }
        }
        @Override public MapObjectGroup set(int index, MapObjectGroup group) {
            requireCurrent();
            MapObjectGroup previous = groups.get(index);
            if (guard.active()) guard.attachGroup(group);
            groups.set(index, group);
            if (guard.active()) guard.detachGroup(previous, false);
            return previous;
        }
        @Override public MapObjectGroup remove(int index) {
            requireCurrent();
            MapObjectGroup previous = groups.remove(index);
            modCount++;
            if (guard.active()) guard.detachGroup(previous, false);
            return previous;
        }
    }

    /**
     * Resizes {@link #grid} to exactly {@code width} x {@code height}, padding any missing
     * rows/columns with fresh {@link GridCell}s and trimming any extra ones, while preserving
     * existing cells (and their occupants) wherever the old and new dimensions overlap.
     *
     * <p>Needed because {@link #setWidth(int)}/{@link #setHeight(int)} only validate and store
     * the new dimensions - they don't touch {@link #grid} - so a map created via the no-arg
     * constructor (whose grid starts empty) or resized after creation would otherwise end up
     * with a {@code grid} that doesn't match its declared {@code width}/{@code height}, causing
     * {@link #getCell(int, int)} to throw {@link IndexOutOfBoundsException} the moment anything
     * tries to render or edit it.</p>
     */
    public void ensureGridSize() {
        requireVisibilityMutation();
        List<List<GridCell>> resized = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            List<GridCell> oldRow = y < grid.size() ? grid.get(y) : null;
            List<GridCell> newRow = new ArrayList<>();
            for (int x = 0; x < width; x++) {
                GridCell existing = (oldRow != null && x < oldRow.size()) ? oldRow.get(x) : null;
                newRow.add(existing != null ? existing : new GridCell());
            }
            resized.add(newRow);
        }
        replaceGrid(resized);
    }

    public GridCell getCell(int x, int y) {
        requireInBounds(x, y);
        return grid.get(y).get(x);
    }

    private void requireInBounds(int x, int y) {
        if (y < 0 || y >= grid.size() || x < 0 || x >= grid.get(y).size()) {
            throw new IndexOutOfBoundsException(
                "Position (" + x + ", " + y + ") is outside the " + width + "x" + height + " map.");
        }
    }

    /**
     * Places {@code object} at {@code (x, y)}, updating its {@link Position}
     * and registering it as an occupant of that box.
     *
     * @throws IndexOutOfBoundsException if the position is outside the grid
     * @throws IllegalStateException     if the box at that position is impassable
     */
    public void placeObject(MapObject object, int x, int y) {
        requireVisibilityMutation();
        requireInBounds(x, y);
        GridCell cell = getCell(x, y);
        if (!cell.isPassable()) {
            throw new IllegalStateException("Cannot place an object on an impassable box at (" + x + ", " + y + ").");
        }
        object.setPosition(new Position(x, y));
        cell.addOccupant(object);
    }

    /**
     * Removes {@code object} from whichever box its current {@link Position} points to.
     *
     * @return true if the object was found and removed
     */
    public boolean removeObject(MapObject object) {
        requireVisibilityMutation();
        Position position = object.getPosition();
        if (position == null) {
            return false;
        }
        int x = position.getX();
        int y = position.getY();
        if (y < 0 || y >= grid.size() || x < 0 || x >= grid.get(y).size()) {
            return false;
        }
        return getCell(x, y).removeOccupant(object);
    }

    /**
     * Moves {@code object} to {@code (newX, newY)}, removing it from its
     * current box first. If placement at the new position fails, the object
     * is left un-positioned (removed from the old box) rather than silently
     * staying put, so callers can detect the failure via the thrown exception.
     */
    public void moveObject(MapObject object, int newX, int newY) {
        requireVisibilityMutation();
        removeObject(object);
        placeObject(object, newX, newY);
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        if (name != null && !name.isEmpty()) {
            sb.append(name).append(System.lineSeparator());
        }
        for (int y = 0; y < grid.size(); y++) {
            List<GridCell> row = grid.get(y);
            for (GridCell cell : row) {
                sb.append(cell.getDisplaySymbol());
            }
            if (y < grid.size() - 1) {
                sb.append(System.lineSeparator());
            }
        }
        return sb.toString();
    }
}
