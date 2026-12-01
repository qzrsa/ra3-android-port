package com.qzrsa.ra3port;

/** JNI bridge to the C++ BIG reader (prebuilt arm64 library). */
public final class NativeBridge {
    static {
        try {
            System.loadLibrary("ra3native");
        } catch (UnsatisfiedLinkError ignored) {
            // The app still works with the Java parser if the library is absent.
        }
    }

    private NativeBridge() {}

    public static native String nativeInfo(String path);

    public static native String nativeSelftest(String path, String name, String expectedCrcHex);

    public static native String nativeTexture(String path, String name, String expectedCrcHex);

    public static native int[] nativeTextureSize(String path, String name);

    public static native byte[] nativeTexturePixels(String path, String name);

    public static native String nativeMapInfo(String path, String name);

    public static native String nativeTerrainInfo(String mapBig, String mapName, String terrainBig);

    public static native int[] nativeTerrainSize(String mapBig, String mapName, String terrainBig);

    public static native short[] nativeTerrainHeights(String mapBig, String mapName, String terrainBig);

    public static native byte[] nativeTerrainPixels(String mapBig, String mapName, String terrainBig);
}
