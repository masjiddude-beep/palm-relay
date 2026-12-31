package com.palmrelay.mobile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Pure geometry for gestures in the active, verified target window. */
final class GesturePathPolicy {
    private static final double EPS = 1e-9;

    static final class Box {
        final int left, top, right, bottom;
        Box(int left, int top, int right, int bottom) {
            if (right <= left || bottom <= top) throw new IllegalArgumentException("Empty region");
            this.left=left; this.top=top; this.right=right; this.bottom=bottom;
        }
    }

    static final class Window {
        final int id, layer;
        final boolean verifiedTarget;
        final List<Box> region;
        Window(int id, int layer, boolean verifiedTarget, List<Box> region) {
            this.id=id; this.layer=layer; this.verifiedTarget=verifiedTarget; this.region=region;
        }
    }

    enum Decision { ALLOWED, TARGET_UNAVAILABLE, OUTSIDE_TARGET, BLOCKED }

    /** Clip a straight segment to the rectangle in parameter space [0,1]. */
    private static double[] clip(Box box, double x, double y, double x2, double y2,
                                 boolean blocker) {
        double right = blocker ? box.right : Math.nextDown((double) box.right);
        double bottom = blocker ? box.bottom : Math.nextDown((double) box.bottom);
        double[] interval = {0d, 1d};
        if (!clipAxis(x, x2-x, box.left, right, interval)
                || !clipAxis(y, y2-y, box.top, bottom, interval)) return null;
        return interval;
    }

    private static boolean clipAxis(double start, double delta, double low, double high,
                                    double[] interval) {
        if (delta == 0d) return start >= low && start <= high;
        double a=(low-start)/delta, b=(high-start)/delta;
        interval[0]=Math.max(interval[0], Math.min(a,b));
        interval[1]=Math.min(interval[1], Math.max(a,b));
        return interval[0] <= interval[1];
    }

    private static boolean covered(List<Box> region, double x, double y, double x2, double y2) {
        List<double[]> intervals=new ArrayList<>();
        for (Box box:region) {
            double[] interval=clip(box,x,y,x2,y2,false);
            if (interval!=null) intervals.add(interval);
        }
        intervals.sort(Comparator.comparingDouble(a->a[0]));
        double end=0;
        if(intervals.isEmpty() || intervals.get(0)[0] > 0d) return false;
        for(double[] interval:intervals) {
            if(interval[0] > end+EPS) return false;
            end=Math.max(end, interval[1]);
            if(end>=1d) return true;
        }
        return false;
    }

    /**
     * Require the entire gesture to be in the active root and its actual touchable
     * window region. Only a window above (or at the same unknown layer as) the
     * verified target can intercept it. No blanket exemptions for system windows,
     * keyboards, accessibility overlays, or other apps.
     */
    static Decision check(int targetId, Box root, List<Window> windows,
                          double x, double y, double x2, double y2) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(x2)
                || !Double.isFinite(y2)) return Decision.OUTSIDE_TARGET;
        Window target=null;
        for(Window window:windows) if(window.id==targetId) {
            if(target!=null || !window.verifiedTarget) return Decision.TARGET_UNAVAILABLE;
            target=window;
        }
        if(target==null || target.region.isEmpty()) return Decision.TARGET_UNAVAILABLE;
        List<Box> rootRegion=new ArrayList<>(1);
        rootRegion.add(root);
        if(!covered(rootRegion,x,y,x2,y2)||!covered(target.region,x,y,x2,y2))
            return Decision.OUTSIDE_TARGET;
        for(Window window:windows) {
            if(window==target || window.layer<target.layer) continue;
            for(Box box:window.region)
                if(clip(box,x,y,x2,y2,true)!=null) return Decision.BLOCKED;
        }
        return Decision.ALLOWED;
    }
}
