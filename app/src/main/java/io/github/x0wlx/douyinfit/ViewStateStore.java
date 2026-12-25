package io.github.x0wlx.douyinfit;

import android.view.View;

import java.util.WeakHashMap;

/**
 * Per-view state store backed by WeakHashMap to prevent cross-talk across recycled views
 * and avoid leaking detached View instances.
 */
public final class ViewStateStore {

    public static final class ViewState {
        public FitMath.VideoSpec videoSpec;
        public String sizeSource;
        public int lastTargetW;
        public int lastTargetH;
        public boolean parentListenerAttached;
        public boolean applyingLayoutParams;
        public long lastApplyTimeMs;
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
        ViewState state = getOrCreate(view);
        state.videoSpec = spec;
        state.sizeSource = source;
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
