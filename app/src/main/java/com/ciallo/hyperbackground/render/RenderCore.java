package com.ciallo.hyperbackground.render;

/** Optional ARM64 acceleration. Never load or wait for the linker in a drawing callback. */
public final class RenderCore {
    private RenderCore() {}
    private static volatile boolean ready;
    private static boolean attempted;

    public static synchronized boolean prepare() {
        if (!attempted) {
            attempted = true;
            try {
                System.loadLibrary("hyperbg_render");
                ready = true;
            } catch (LinkageError | SecurityException unavailable) {
                ready = false;
            }
        }
        return ready;
    }

    public static boolean isReady() { return ready; }

    public static int nameFlags(String name) {
        if (!ready) return -1;
        try { return nameNative(name); }
        catch (LinkageError unavailable) { ready = false; return -1; }
    }

    public static float[] glass(float[] values, boolean highlight) {
        if (!ready) return null;
        try { return glassNative(values, highlight); }
        catch (LinkageError unavailable) { ready = false; return null; }
    }

    public static boolean copy(int source, int destination, long bytes) {
        if (!prepare()) return false;
        try { return copyNative(source, destination, bytes); }
        catch (LinkageError unavailable) { ready = false; return false; }
    }

    private static native int nameNative(String name);
    private static native float[] glassNative(float[] values, boolean highlight);
    private static native boolean copyNative(int source, int destination, long bytes);
}
