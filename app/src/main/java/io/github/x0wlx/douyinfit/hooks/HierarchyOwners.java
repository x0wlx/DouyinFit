package io.github.x0wlx.douyinfit.hooks;

import io.github.x0wlx.douyinfit.hooks.ImageClassCache.HierarchyAccess;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/** A correction belongs to the hierarchy, which can outlive a particular view binding. */
final class HierarchyOwners<V> {
    static final class Owner<V> extends WeakReference<V> {
        final HierarchyAccess access;
        final ScaleOverride scale;

        private Owner(V view, HierarchyAccess access, ScaleOverride scale) {
            super(view);
            this.access = access;
            this.scale = scale;
        }
    }

    private final WeakHashMap<Object, Owner<V>> owners = new WeakHashMap<>();

    synchronized Owner<V> get(Object hierarchy) {
        return owners.get(hierarchy);
    }

    synchronized Owner<V> bind(V view, Object hierarchy, HierarchyAccess access) {
        Owner<V> owner = owners.get(hierarchy);
        if (owner == null || owner.get() != view) {
            owner = new Owner<>(view, access, owner == null ? new ScaleOverride() : owner.scale);
            owners.put(hierarchy, owner);
        }
        return owner;
    }
}
