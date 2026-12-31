package io.github.x0wlx.douyinfit.hooks;

import io.github.x0wlx.douyinfit.hooks.ImageClassCache.HierarchyAccess;
import io.github.x0wlx.douyinfit.hooks.ImageClassCache.ViewAccess;

import org.junit.Test;

import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

import static io.github.x0wlx.douyinfit.ImageGate.ImageDecision.ALLOW;
import static io.github.x0wlx.douyinfit.ImageGate.ImageDecision.DEFER;
import static io.github.x0wlx.douyinfit.ImageGate.ImageDecision.DENY;
import static org.junit.Assert.*;

/** No Android, Xposed or Fresco classes required. */
public class ImageFitHookTest {
    public interface Scale {
        Scale CENTER_CROP = new Scale() {};
        Scale FIT_CENTER = new Scale() {};
        Scale OTHER = new Scale() {};
    }

    public static class Hierarchy {
        Scale value = Scale.CENTER_CROP;
        boolean failWrite;
        int writes;

        public Scale getActualImageScaleType() { return value; }
        public void setActualImageScaleType(Scale value) {
            if (failWrite) throw new IllegalStateException();
            this.value = value;
            writes++;
        }
    }

    public static class Drawee {
        Object hierarchy = new Hierarchy();
        public Object getHierarchy() {
            if (hierarchy == null) throw new IllegalStateException();
            return hierarchy;
        }
    }

    private enum OtherScale { CENTER_CROP, FIT_CENTER, MATRIX }

    private static class OtherHierarchy {
        OtherScale value = OtherScale.CENTER_CROP;
        public Object getActualImageScaleType() { return value; }
        public void setActualImageScaleType(OtherScale value) { this.value = value; }
    }

    private static class IncompleteHierarchy {
        public Scale getActualImageScaleType() { return Scale.CENTER_CROP; }
        public void setActualImageScaleType(String value) { fail("incompatible setter"); }
    }

    private static class PlainImage {
        public void setScaleType(OtherScale value) {}
    }

    private static class PlainChild extends PlainImage {}

    private static class PhotoView extends PlainImage {
        @Override public void setScaleType(OtherScale value) { super.setScaleType(OtherScale.MATRIX); }
    }

    private static class PhotoChild extends PhotoView {}

    private final List<Class<?>> seenViews = new ArrayList<>();
    private final List<Method> setters = new ArrayList<>();
    private final ImageClassCache cache = new ImageClassCache(getClass().getClassLoader(),
            seenViews::add, setters::add);

    @Test
    public void discoverUntouchedHierarchyAndAdjustOnce() {
        Drawee view = new Drawee();
        ViewAccess viewAccess = cache.view(view.getClass());
        Hierarchy hierarchy = (Hierarchy) viewAccess.get(view);
        HierarchyAccess access = cache.hierarchy(hierarchy.getClass());
        assertSame(Scale.CENTER_CROP, access.read(hierarchy));
        assertSame(Scale.FIT_CENTER, access.fit);
        assertSame(viewAccess, cache.view(view.getClass()));
        assertSame(access, cache.hierarchy(hierarchy.getClass()));
        assertEquals(1, seenViews.size());
        assertEquals(1, setters.size());
        assertEquals(access.setter, setters.get(0));

        ScaleOverride scale = new ScaleOverride();
        access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW);
        assertSame(Scale.FIT_CENTER, access.read(hierarchy));
        access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW);
        assertEquals(1, hierarchy.writes);
    }

    @Test
    public void negativesAreCachedAndNeverHookedAsHierarchies() {
        for (int i = 0; i < 5; i++) {
            assertSame(ViewAccess.NONE, cache.view(PlainImage.class));
            assertNull(cache.view(PlainImage.class).get(new PlainImage()));
            assertSame(HierarchyAccess.NONE, cache.hierarchy(IncompleteHierarchy.class));
            assertSame(HierarchyAccess.NONE, cache.hierarchy(Object.class));
        }
        assertEquals(1, seenViews.size());
        assertTrue(setters.isEmpty());
    }

    @Test
    public void missingInstanceDuringConstructionDoesNotPoisonClassCache() {
        Drawee view = new Drawee();
        view.hierarchy = null;
        ViewAccess access = cache.view(Drawee.class);
        assertNull(access.get(view));
        view.hierarchy = new Hierarchy();
        assertSame(view.hierarchy, cache.view(Drawee.class).get(view));
        view.hierarchy = new OtherHierarchy();
        assertSame(view.hierarchy, access.get(view));
    }

    @Test
    public void distinctVersionsUseTheirOwnConstantsIncludingErasedGetters() {
        Hierarchy first = new Hierarchy();
        OtherHierarchy second = new OtherHierarchy();
        HierarchyAccess a = cache.hierarchy(first.getClass());
        HierarchyAccess b = cache.hierarchy(second.getClass());
        assertNotSame(a, b);
        assertSame(a.crop, a.read(first));
        assertSame(OtherScale.CENTER_CROP, b.read(second));
        assertFalse(b.write(second, a.fit));
        assertTrue(b.write(second, b.fit));
        assertSame(OtherScale.FIT_CENTER, b.read(second));
        assertSame(Scale.CENTER_CROP, a.read(first));
        assertEquals(2, setters.size());
    }

    @Test
    public void identicalBinaryNamesInIndependentLoadersStayIsolated() throws Exception {
        URL classes = getClass().getProtectionDomain().getCodeSource().getLocation();
        try (URLClassLoader first = new URLClassLoader(new URL[]{classes}, null);
             URLClassLoader second = new URLClassLoader(new URL[]{classes}, null)) {
            Object viewA = first.loadClass(Drawee.class.getName()).getConstructor().newInstance();
            Object viewB = second.loadClass(Drawee.class.getName()).getConstructor().newInstance();
            Object a = cache.view(viewA.getClass()).get(viewA);
            Object b = cache.view(viewB.getClass()).get(viewB);
            assertEquals(a.getClass().getName(), b.getClass().getName());
            assertNotSame(a.getClass(), b.getClass());
            HierarchyAccess accessA = cache.hierarchy(a.getClass());
            HierarchyAccess accessB = cache.hierarchy(b.getClass());
            assertSame(first, accessA.fit.getClass().getClassLoader());
            assertSame(second, accessB.fit.getClass().getClassLoader());
            assertNotSame(accessA.crop, accessB.crop);
            assertFalse(accessB.write(b, accessA.fit));
            assertTrue(accessA.write(a, accessA.fit));
            assertSame(accessA.fit, accessA.read(a));
            assertSame(accessB.crop, accessB.read(b));
            assertTrue(accessB.write(b, accessB.fit));
            assertSame(accessB.fit, accessB.read(b));
            assertEquals(2, seenViews.size());
            assertEquals(2, setters.size());
        }
    }

    @Test
    public void deferThenAllowThenDenyRestoresOnlyOurOwnWrite() {
        Hierarchy hierarchy = new Hierarchy();
        HierarchyAccess access = cache.hierarchy(Hierarchy.class);
        ScaleOverride scale = new ScaleOverride();
        access.reconcile(hierarchy, access.read(hierarchy), scale, DEFER);
        assertFalse(scale.active());
        assertEquals(0, hierarchy.writes);
        access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW);
        assertTrue(scale.active());
        access.reconcile(hierarchy, access.read(hierarchy), scale, DEFER);
        assertTrue(scale.active());
        access.reconcile(hierarchy, access.read(hierarchy), scale, DENY);
        assertSame(Scale.CENTER_CROP, hierarchy.value);
        assertFalse(scale.active());
        hierarchy.value = Scale.FIT_CENTER;
        access.reconcile(hierarchy, access.read(hierarchy), scale, DENY);
        assertSame(Scale.FIT_CENTER, hierarchy.value);
        assertEquals(2, hierarchy.writes);
    }

    @Test
    public void recheckRepairsBypassedSetterButRespectsOtherHostChoices() {
        Hierarchy hierarchy = new Hierarchy();
        HierarchyAccess access = cache.hierarchy(Hierarchy.class);
        ScaleOverride scale = new ScaleOverride();
        access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW);
        hierarchy.value = Scale.CENTER_CROP; // No setter hook fired.
        access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW);
        assertSame(Scale.FIT_CENTER, hierarchy.value);
        assertEquals(2, hierarchy.writes);
        hierarchy.value = Scale.OTHER;
        access.reconcile(hierarchy, access.read(hierarchy), scale, DENY);
        assertSame(Scale.OTHER, hierarchy.value);
        assertFalse(scale.active());
    }

    @Test
    public void failedWritesDoNotClaimOrLoseRestoreOwnership() {
        Hierarchy hierarchy = new Hierarchy();
        HierarchyAccess access = cache.hierarchy(Hierarchy.class);
        ScaleOverride scale = new ScaleOverride();
        hierarchy.failWrite = true;
        assertFalse(access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW));
        assertFalse(scale.active());
        hierarchy.failWrite = false;
        assertTrue(access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW));
        hierarchy.failWrite = true;
        assertFalse(access.reconcile(hierarchy, access.read(hierarchy), scale, DENY));
        assertTrue(scale.active());
        assertFalse(access.reconcile(hierarchy, null, scale, DENY));
        assertTrue(scale.active());
        hierarchy.failWrite = false;
        assertTrue(access.reconcile(hierarchy, access.read(hierarchy), scale, DENY));
        assertFalse(scale.active());
        assertSame(Scale.CENTER_CROP, hierarchy.value);
    }

    @Test
    public void skipFitAndRestoreSignalsDistinguishCandidateAndCommittedWrite() {
        assertEquals("IMG_SKIP", HookDiag.imageCategory(DEFER, false));
        assertEquals("IMG_SKIP", HookDiag.imageCategory(DENY, false));
        assertNull(HookDiag.imageCategory(ALLOW, false));
        assertEquals("IMG_FIT", HookDiag.imageCategory(ALLOW, true));
        assertEquals("IMG_RESTORE", HookDiag.imageCategory(DENY, true));
        assertNull(HookDiag.imageCategory(DEFER, true));
    }

    @Test
    public void hierarchyNoOpDoesNotReportASecondSuccessfulWrite() {
        Hierarchy hierarchy = new Hierarchy();
        HierarchyAccess access = cache.hierarchy(Hierarchy.class);
        ScaleOverride scale = new ScaleOverride();
        assertFalse(access.reconcile(hierarchy, access.read(hierarchy), scale, DEFER));
        assertTrue(access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW));
        assertFalse(access.reconcile(hierarchy, access.read(hierarchy), scale, ALLOW));
        assertTrue(access.reconcile(hierarchy, access.read(hierarchy), scale, DENY));
        assertFalse(access.reconcile(hierarchy, access.read(hierarchy), scale, DENY));
        assertEquals(2, hierarchy.writes);
    }

    @Test
    public void transformPassIgnoresOnlyExactIdentityIncludingNegativeZero() {
        float[] identity = {1f, -0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};
        assertTrue(HookDiag.identity(identity));
        for (int index = 0; index < identity.length; index++) {
            float[] changed = identity.clone();
            changed[index] += 0.001f;
            assertFalse(HookDiag.identity(changed));
        }
    }

    @Test
    public void diagnosticScaleIsBoundedAndLocaleIndependent() {
        assertEquals("1.0/1.125", HookDiag.scale(1f, 1.1251f));
        assertEquals("-1.0/0.333", HookDiag.scale(-1f, 1f / 3f));
        assertEquals("unknown", HookDiag.scale(Float.NaN, 1f));
        assertEquals("unknown", HookDiag.scale(1f, Float.POSITIVE_INFINITY));
        assertEquals("unknown", HookDiag.scale(Float.MAX_VALUE, 1f));
    }

    @Test
    public void standardAndHierarchyCorrectionsAreIndependent() {
        ScaleOverride standard = new ScaleOverride();
        ScaleOverride actual = new ScaleOverride();
        standard.committed(ALLOW, OtherScale.CENTER_CROP);
        actual.committed(ALLOW, Scale.CENTER_CROP);
        standard.clear(); // Host explicitly requested FIT_CENTER.
        assertNull(standard.target(DENY, OtherScale.FIT_CENTER, OtherScale.CENTER_CROP, OtherScale.FIT_CENTER));
        assertSame(Scale.CENTER_CROP, actual.target(DENY, Scale.FIT_CENTER, Scale.CENTER_CROP, Scale.FIT_CENTER));
        assertNull(new ScaleOverride().target(DENY, Scale.FIT_CENTER, Scale.CENTER_CROP, Scale.FIT_CENTER));
    }

    @Test
    public void swappingHierarchiesDoesNotTransferAnUnrelatedCorrection() {
        HierarchyOwners<Drawee> owners = new HierarchyOwners<>();
        Drawee view = new Drawee();
        Hierarchy first = (Hierarchy) view.hierarchy;
        HierarchyAccess access = cache.hierarchy(Hierarchy.class);
        HierarchyOwners.Owner<Drawee> original = owners.bind(view, first, access);
        access.reconcile(first, access.read(first), original.scale, ALLOW);
        assertSame(original, owners.bind(view, first, access));

        Hierarchy replacement = new Hierarchy();
        replacement.value = Scale.FIT_CENTER;
        view.hierarchy = replacement;
        HierarchyOwners.Owner<Drawee> next = owners.bind(view, replacement, access);
        access.reconcile(replacement, access.read(replacement), next.scale, DENY);
        assertNotSame(original.scale, next.scale);
        assertSame(Scale.FIT_CENTER, replacement.value);
        assertEquals(0, replacement.writes);
        assertTrue(original.scale.active());
    }

    @Test
    public void correctingHierarchyFollowsItToARecycledOwner() {
        HierarchyOwners<Drawee> owners = new HierarchyOwners<>();
        Drawee first = new Drawee();
        Hierarchy hierarchy = (Hierarchy) first.hierarchy;
        HierarchyAccess access = cache.hierarchy(Hierarchy.class);
        HierarchyOwners.Owner<Drawee> original = owners.bind(first, hierarchy, access);
        access.reconcile(hierarchy, access.read(hierarchy), original.scale, ALLOW);
        first.hierarchy = null;
        original.clear(); // Simulate collection of the old view without forcing GC.
        Drawee second = new Drawee();
        second.hierarchy = hierarchy;
        HierarchyOwners.Owner<Drawee> rebound = owners.bind(second, hierarchy, access);
        assertSame(second, owners.get(hierarchy).get());
        assertSame(original.scale, rebound.scale);
        access.reconcile(hierarchy, access.read(hierarchy), rebound.scale, DENY);
        assertSame(Scale.CENTER_CROP, hierarchy.value);
        assertFalse(rebound.scale.active());
    }

    @Test
    public void inheritedPhotoViewOverrideResolvesToOneConcreteSetter() throws Exception {
        assertNull(ImageClassCache.scaleSetter(PlainChild.class, PlainImage.class, OtherScale.class));
        Method override = ImageClassCache.scaleSetter(PhotoView.class, PlainImage.class, OtherScale.class);
        assertEquals(PhotoView.class, override.getDeclaringClass());
        assertEquals(override, ImageClassCache.scaleSetter(PhotoChild.class, PlainImage.class, OtherScale.class));
        assertEquals(PlainImage.class, ImageClassCache.scaleSetter(PlainImage.class,
                PlainImage.class, OtherScale.class).getDeclaringClass());
    }
}
