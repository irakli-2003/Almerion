package com.dnd.model.world.map;

import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;

/** Read-only while its owning draft is attached; edits must use the model methods. */
final class VisibilityListView<E> extends AbstractList<E> implements RandomAccess {
    private final List<E> values;
    private final GameMap.VisibilityGuard guard;

    VisibilityListView(List<E> values, GameMap.VisibilityGuard guard) {
        this.values = values;
        this.guard = guard;
    }

    @Override public E get(int index) { return values.get(index); }
    @Override public int size() { return values.size(); }

    private void check() {
        if (guard.active()) {
            guard.requireMutation();
            throw new UnsupportedOperationException("Use the guarded map or cell mutation methods.");
        }
    }

    @Override public E set(int index, E value) {
        check();
        return values.set(index, value);
    }

    @Override public void add(int index, E value) {
        check();
        values.add(index, value);
        modCount++;
    }

    @Override public E remove(int index) {
        check();
        E removed = values.remove(index);
        modCount++;
        return removed;
    }
}
