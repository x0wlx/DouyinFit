package io.github.x0wlx.douyinfit.hooks;

import io.github.x0wlx.douyinfit.FitMath.VideoSpec;
import io.github.x0wlx.douyinfit.healing.StructureMatcher;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.function.Consumer;

final class EngineBindingStore<V> {
    enum Route { BOUND, PENDING, GLOBAL, STALE }

    static final class Sample {
        final VideoSpec spec;
        final long receivedMs;

        Sample(VideoSpec spec, long receivedMs) {
            this.spec = spec;
            this.receivedMs = receivedMs;
        }
    }

    private static final class Engine<V> extends WeakReference<Object> {
        Endpoint<V> target;
        WeakReference<Object> waitingFor;
        WeakReference<Object> output;
        long order;
        Sample latest;

        Engine(Object engine) {
            super(engine);
        }
    }

    private static final class Endpoint<V> extends WeakReference<V> {
        Engine<V> engine;
        WeakReference<Object> holder;
        WeakReference<Object> surface;

        Endpoint(V view) {
            super(view);
        }
    }

    private final WeakIndex<Engine<V>> engines = new WeakIndex<>();
    private final WeakIndex<Endpoint<V>> views = new WeakIndex<>();
    private final WeakIndex<Endpoint<V>> surfaces = new WeakIndex<>();
    private final WeakIndex<Engine<V>> waiting = new WeakIndex<>();
    private final Consumer<V> onUnbind;
    private long nextOrder;

    EngineBindingStore(Consumer<V> onUnbind) {
        this.onUnbind = onUnbind;
    }

    private Engine<V> engine(Object key) {
        Engine<V> entry = engines.get(key);
        if (entry == null) {
            entry = new Engine<>(key);
            engines.put(key, entry);
        }
        return entry;
    }

    private Endpoint<V> endpoint(V view) {
        Endpoint<V> entry = views.get(view);
        if (entry == null) {
            entry = new Endpoint<>(view);
            views.put(view, entry);
        }
        return entry;
    }

    V viewFor(Object engine) {
        Engine<V> entry = engines.get(engine);
        return entry == null || entry.target == null ? null : entry.target.get();
    }

    Object engineFor(V view) {
        Endpoint<V> entry = views.get(view);
        return entry == null || entry.engine == null ? null : entry.engine.get();
    }

    Sample latest(Object engine) {
        Engine<V> entry = engines.get(engine);
        return entry == null ? null : entry.latest;
    }

    static VideoSpec bindingSize(Object engine, Sample sample) {
        return sample != null ? sample.spec : StructureMatcher.probeControllerVideoSize(engine);
    }

    boolean record(Object engine, VideoSpec spec, long receivedMs) {
        if (engine == null || spec == null || !spec.isValid()) return false;
        Engine<V> entry = engine(engine);
        if (entry.target != null && entry.target.get() == null) disconnect(entry);
        if (entry.latest != null && entry.latest.receivedMs > receivedMs) return false;
        entry.latest = new Sample(spec, receivedMs);
        return true;
    }

    Route route(Object engine, boolean recognized, V mappedBefore, V candidate, VideoSpec spec) {
        if (engine != null) {
            Sample current = latest(engine);
            if (current == null || current.spec != spec || viewFor(engine) != mappedBefore
                    || mappedBefore != null && mappedBefore != candidate) return Route.STALE;
            if (recognized && candidate == null) return Route.PENDING;
            Object owner = engineFor(candidate);
            if (owner != null && owner != engine) return Route.STALE;
        }
        return candidate == null ? Route.GLOBAL : Route.BOUND;
    }

    Object register(V view, Object holder, Object surface) {
        Endpoint<V> target = endpoint(view);
        target.holder = updateToken(target, target.holder, holder);
        target.surface = updateToken(target, target.surface, surface);
        Engine<V> pending = waiting.remove(holder);
        Engine<V> bySurface = waiting.remove(surface);
        if (bySurface != null && (pending == null || bySurface.order > pending.order)) pending = bySurface;
        if (pending == null) return null;
        Object engine = pending.get();
        if (engine == null || target.engine != null && pending.order <= target.engine.order) return null;
        connect(pending, target, pending.waitingFor);
        return engine;
    }

    private WeakReference<Object> updateToken(Endpoint<V> target, WeakReference<Object> previous, Object token) {
        Object old = previous == null ? null : previous.get();
        if (old == token && (token == null || surfaces.get(token) == target)) return previous;
        if (old != null && surfaces.get(old) == target) {
            surfaces.remove(old);
            if (target.engine != null && target.engine.output != null && target.engine.output.get() == old) {
                disconnect(target.engine);
            }
        }
        if (token == null) return null;
        Endpoint<V> displaced = surfaces.get(token);
        if (displaced != null && displaced != target && displaced.engine != null
                && displaced.engine.output != null && displaced.engine.output.get() == token) disconnect(displaced.engine);
        surfaces.put(token, target);
        return new WeakReference<>(token);
    }

    void detach(V view) {
        Endpoint<V> target = views.remove(view);
        if (target == null) return;
        target.clear();
        updateToken(target, target.holder, null);
        updateToken(target, target.surface, null);
        disconnect(target.engine);
    }

    void bindView(Object engine, V view) {
        Engine<V> entry = engine(engine);
        entry.order = ++nextOrder;
        connect(entry, view == null ? null : endpoint(view), null);
        if (view == null) entry.latest = null;
    }

    V bindSurface(Object engine, Object token) {
        Engine<V> entry = engine(engine);
        entry.order = ++nextOrder;
        Endpoint<V> target = surfaces.get(token);
        V view = target == null ? null : target.get();
        connect(entry, view == null ? null : target, view == null ? null : new WeakReference<>(token));
        if (token == null) entry.latest = null;
        if (view == null && token != null) {
            entry.waitingFor = new WeakReference<>(token);
            waiting.put(token, entry);
        }
        return view;
    }

    private void connect(Engine<V> entry, Endpoint<V> target, WeakReference<Object> output) {
        if (entry.waitingFor != null) {
            Object token = entry.waitingFor.get();
            if (waiting.get(token) == entry) waiting.remove(token);
            entry.waitingFor = null;
        }
        if (entry.target == target) {
            entry.output = output;
            return;
        }
        disconnect(entry);
        if (target == null) return;
        disconnect(target.engine);
        entry.target = target;
        entry.output = output;
        target.engine = entry;
    }

    private void disconnect(Engine<V> entry) {
        if (entry == null || entry.target == null) return;
        V view = entry.target.get();
        entry.target.engine = null;
        entry.target = null;
        entry.output = null;
        entry.latest = null;
        if (view != null) onUnbind.accept(view);
    }

    private static final class WeakIndex<T> {
        private final ReferenceQueue<Object> queue = new ReferenceQueue<>();
        private final HashMap<Key, T> entries = new HashMap<>();

        T get(Object key) {
            if (key == null) return null;
            reap();
            return entries.get(new Key(key, null));
        }

        void put(Object key, T value) {
            reap();
            entries.put(new Key(key, queue), value);
        }

        T remove(Object key) {
            return key == null || entries.isEmpty() ? null : entries.remove(new Key(key, null));
        }

        private void reap() {
            Object expired;
            while ((expired = queue.poll()) != null) entries.remove(expired);
        }
    }

    private static final class Key extends WeakReference<Object> {
        private final int hash;

        Key(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            hash = System.identityHashCode(referent);
        }

        @Override public int hashCode() {
            return hash;
        }

        @Override public boolean equals(Object other) {
            Object value = get();
            return this == other || value != null && other instanceof Key key && value == key.get();
        }
    }
}
