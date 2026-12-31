package io.github.x0wlx.douyinfit;

import android.os.SystemClock;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.WeakHashMap;

/**
 * Per-view state store backed by WeakHashMap to prevent cross-talk across recycled views
 * and avoid leaking detached View instances.
 */
public final class ViewStateStore {

    public static final class ViewState extends VideoBinding {
        public boolean applyingLayoutParams;
        public WeakReference<View> attachedParentRef;
        public View.OnLayoutChangeListener parentLayoutListener;
        public boolean parentListenerAttached;
        public boolean viewListenersAttached;
    }

    private final WeakHashMap<View, ViewState> store = new WeakHashMap<>();

    public synchronized ViewState getOrCreate(View view) {
        if (view == null) {
            return null;
        }
        ViewState state = store.get(view);
        if (state == null) {
            state = new ViewState();
            store.put(view, state);
        }
        return state;
    }

    public synchronized ViewState get(View view) {
        if (view == null) {
            return null;
        }
        return store.get(view);
    }

    public synchronized void updateVideoSpec(View view, FitMath.VideoSpec spec, String source) {
        if (view == null || spec == null || !spec.isValid()) {
            return;
        }
        getOrCreate(view).setVideoSpec(spec, source, SystemClock.elapsedRealtime());
    }

    public synchronized void updatePendingS1Spec(View view, FitMath.VideoSpec spec) {
        if (view == null || spec == null || !spec.isValid()) {
            return;
        }
        ViewState state = getOrCreate(view);
        state.pendingS1Spec = spec;
        state.pendingS1TimestampMs = SystemClock.elapsedRealtime();
    }

    public synchronized void clearVideoBinding(View view) {
        ViewState state = get(view);
        if (state == null) {
            return;
        }
        state.reset(SystemClock.elapsedRealtime());
    }

    public synchronized void clearActiveOverride(View view) {
        ViewState state = get(view);
        if (state != null) {
            state.clearActiveOverride();
        }
    }

    public static boolean isSpecFresh(ViewState state, long nowMs, long ttlMs) {
        return state != null && state.isSpecFresh(nowMs, ttlMs);
    }

    public synchronized void remove(View view) {
        if (view != null) {
            store.remove(view);
        }
    }

    public synchronized int size() {
        return store.size();
    }
}
