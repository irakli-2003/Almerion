package com.dnd.model.world.map;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;

/**
 * A named grouping of map objects in the Map Editor's object tree - {@link MapLayer}s,
 * {@link Drawing}s, and/or other {@code MapObjectGroup}s - so the DM can move, select, or edit
 * several related objects together (e.g. all the shapes making up one room outline).
 *
 * <p>{@link #memberKeys} references members by a prefixed key rather than embedding them
 * directly, since a member can be any of three different sibling lists on {@link GameMap}
 * ({@code layers}, {@code drawings}, {@code groups}):</p>
 * <ul>
 *   <li>{@code "layer:<layerId>"}</li>
 *   <li>{@code "drawing:<drawingId>"}</li>
 *   <li>{@code "group:<groupId>"} (nested group)</li>
 * </ul>
 */
public class MapObjectGroup {
    private String id;
    private String label;
    private List<String> memberKeys = new ArrayList<>();
    /** Stacking order shared with {@link MapLayer}/{@link Drawing}; higher draws on top. */
    private int zOrder = 0;
    @JsonIgnore
    private transient volatile GameMap.VisibilityGuard visibilityGuard;
    @JsonIgnore
    private transient List<String> guardedMembers;
    @JsonIgnore
    private transient List<String> priorMembers;

    public MapObjectGroup() {
    }

    public MapObjectGroup(String id, String label, List<String> memberKeys) {
        this.id = id;
        this.label = label;
        this.memberKeys = memberKeys != null ? memberKeys : new ArrayList<>();
    }

    public String getId() { return id; }
    public void setId(String id) { requireMutation(); this.id = id; }

    public String getLabel() { return label; }
    public void setLabel(String label) { requireMutation(); this.label = label; }

    public List<String> getMemberKeys() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        return guard != null && guard.active() ? guardedMembers : memberKeys;
    }
    public void setMemberKeys(List<String> memberKeys) {
        requireMutation();
        GameMap.VisibilityGuard guard = visibilityGuard;
        this.memberKeys = memberKeys == null ? new ArrayList<>()
            : guard != null && guard.active() ? new ArrayList<>(memberKeys) : memberKeys;
        if (guard != null && guard.active()) guardedMembers = new MembersView(this.memberKeys, guard);
    }

    public int getZOrder() { return zOrder; }
    public void setZOrder(int zOrder) { requireMutation(); this.zOrder = zOrder; }

    synchronized void attachVisibilityGuard(GameMap.VisibilityGuard guard) {
        if (visibilityGuard != null && visibilityGuard != guard && visibilityGuard.active())
            throw new IllegalStateException("A group already belongs to another live map draft.");
        priorMembers = memberKeys;
        memberKeys = new ArrayList<>(memberKeys);
        guardedMembers = new MembersView(memberKeys, guard);
        visibilityGuard = guard;
    }

    synchronized void detachVisibilityGuard(GameMap.VisibilityGuard guard, boolean rollback) {
        if (visibilityGuard == guard) {
            if (rollback && priorMembers != null) memberKeys = priorMembers;
            priorMembers = null;
            guardedMembers = null;
            visibilityGuard = null;
        }
    }

    void commitAttachment() { priorMembers = null; }

    private void requireMutation() {
        GameMap.VisibilityGuard guard = visibilityGuard;
        if (guard != null) guard.requireMutation();
    }

    private final class MembersView extends AbstractList<String> {
        private final List<String> members;
        private final GameMap.VisibilityGuard guard;
        MembersView(List<String> members, GameMap.VisibilityGuard guard) {
            this.members = members;
            this.guard = guard;
        }
        @Override public String get(int index) { return members.get(index); }
        @Override public int size() { return members.size(); }
        private void requireCurrent() {
            guard.requireMutation();
            if (guard.active() && MapObjectGroup.this.memberKeys != members)
                throw new IllegalStateException("Group member view has been replaced.");
        }
        @Override public String set(int index, String member) {
            requireCurrent();
            return members.set(index, member);
        }
        @Override public void add(int index, String member) {
            requireCurrent();
            members.add(index, member);
            modCount++;
        }
        @Override public String remove(int index) {
            requireCurrent();
            String removed = members.remove(index);
            modCount++;
            return removed;
        }
    }
}
