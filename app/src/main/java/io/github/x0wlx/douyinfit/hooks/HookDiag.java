package io.github.x0wlx.douyinfit.hooks;

import io.github.x0wlx.douyinfit.DiagLog;
import io.github.x0wlx.douyinfit.ImageGate.ImageDecision;
import io.github.x0wlx.douyinfit.SceneGate.ImageGateDetail;

final class HookDiag {
    private HookDiag() {}

    static void trace(String category, Object view, String fields) {
        if (!DiagLog.isEnabled()) return;
        String id = DiagLog.viewId(view);
        String group = switch (category) {
            case "L1_APPLY", "L1_NO_TARGET", "YIELD_HOST_LP", "YIELD_HOST_LAYOUT", "VIDEO_GATE" -> "L1_STATE";
            case "TX_PASS", "TX_RESET" -> "TX_STATE";
            case "L2_OVERRIDE", "L2_YIELD" -> "L2_STATE";
            default -> category;
        };
        DiagLog.eventThrottled(category, group, id, fields, 1000L, id + " " + fields);
    }

    static String scale(float horizontal, float vertical) {
        if (!Float.isFinite(horizontal) || !Float.isFinite(vertical)
                || Math.abs(horizontal) > 9999f || Math.abs(vertical) > 9999f) return "unknown";
        return Math.round(horizontal * 1000f) / 1000f + "/" + Math.round(vertical * 1000f) / 1000f;
    }

    static boolean identity(float[] values) {
        return values[0] == 1f && values[1] == 0f && values[2] == 0f
                && values[3] == 0f && values[4] == 1f && values[5] == 0f
                && values[6] == 0f && values[7] == 0f && values[8] == 1f;
    }

    static String imageCategory(ImageDecision decision, boolean committed) {
        if (!committed) return decision == ImageDecision.ALLOW ? null : "IMG_SKIP";
        if (decision == ImageDecision.ALLOW) return "IMG_FIT";
        return decision == ImageDecision.DENY ? "IMG_RESTORE" : null;
    }

    static void image(Object view, boolean fresco, ImageGateDetail detail, boolean committed) {
        if (detail == null || !DiagLog.isEnabled()) return;
        String category = imageCategory(detail.decision, committed);
        if (category == null) return;
        String id = DiagLog.viewId(view);
        String kind = fresco ? "fresco" : "std";
        String fields = "cls=" + DiagLog.shortClass(view.getClass()) + " kind=" + kind
                + " dec=" + detail.decision.name() + " reason=" + detail.reason
                + " detail=" + (detail.detail.isEmpty() ? "none" : detail.detail)
                + " view=" + detail.viewW + "x" + detail.viewH + " lp=" + detail.lpW + "x" + detail.lpH
                + " parent=" + detail.parentW + "x" + detail.parentH + " screen=" + detail.screenW + "x" + detail.screenH
                + " carousel=" + detail.carousel;
        DiagLog.eventThrottled(category, "IMG_STATE", id + kind, category + fields, 1000L, id + " " + fields);
    }
}
