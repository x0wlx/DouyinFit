package io.github.x0wlx.douyinfit.hooks;

import io.github.x0wlx.douyinfit.ImageGate.ImageDecision;

/** One scale slot. Record only successful module writes, never a host's own FIT_CENTER. */
final class ScaleOverride {
    private Object original;

    boolean active() {
        return original != null;
    }

    Object target(ImageDecision decision, Object current, Object crop, Object fit) {
        if (current == null) return null; // A transient getter failure cannot prove a host change.
        if (current != fit) clear();
        if (decision == ImageDecision.ALLOW && current == crop) return fit;
        if (decision == ImageDecision.DENY) return original;
        return null;
    }

    void committed(ImageDecision decision, Object previous) {
        original = decision == ImageDecision.ALLOW ? previous : null;
    }

    void clear() {
        original = null;
    }
}
