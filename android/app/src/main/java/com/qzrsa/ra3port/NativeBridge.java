package com.qzrsa.ra3port;

/** JNI bridge to the C++ BIG reader (prebuilt arm64 library). */
public final class NativeBridge {
    static {
        try {
            System.loadLibrary("ra3native");
        } catch (UnsatisfiedLinkError error) {
            android.util.Log.e("ra3port", "native library load failed: " + error.getMessage());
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

    public static native short[] nativeTerrainTiles(String mapBig, String mapName, String terrainBig);

    public static native int[] nativeTerrainAtlasSize(String mapBig, String mapName, String terrainBig);

    public static native byte[] nativeTerrainAtlas(String mapBig, String mapName, String terrainBig);

    public static native float[] nativeTerrainTileUV(String mapBig, String mapName, String terrainBig);

    public static native String[] nativeMapObjects(String mapBig, String mapName);

    /** ambient rgb, diffuse rgb, sun xyz, water flag, water height, fog flag, fog far. */
    public static native float[] nativeTerrainEnvironment(String mapBig, String mapName);

    public static native void nativeTerrainRelease();
}
