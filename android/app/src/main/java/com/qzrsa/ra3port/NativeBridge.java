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

    /**
     * Guards the native terrain cache, which is one global in C++.
     *
     * The battle parses terrain on a loader thread and the room parses it again
     * to draw a thumbnail; both would otherwise write the same global. Callers
     * hold this around every terrain call they make, including the release.
     */
    public static final Object TERRAIN_LOCK = new Object();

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

    /**
     * Second texture of every blend cell, as a tile value to feed back into the
     * UV table, and its weight 0..255. Both are area-sized and null when the
     * map has no blend table.
     */
    public static native short[] nativeTerrainBlendTiles(String mapBig, String mapName, String terrainBig);

    public static native byte[] nativeTerrainBlendWeights(String mapBig, String mapName, String terrainBig);

    public static native byte[] nativeTerrainBlendDirs(String mapBig, String mapName, String terrainBig);

    /**
     * The map's terrain texture names, in atlas order. Tile values are
     * {@code textureIndex * 64 + subCell}, so a name is what lets the renderer
     * say "this steep cell should use the gravel texture" without hardcoding a
     * tile number that differs from map to map.
     */
    public static native String[] nativeTerrainTextureNames(String mapBig, String mapName, String terrainBig);

    public static native int[] nativeTerrainAtlasSize(String mapBig, String mapName, String terrainBig);

    public static native byte[] nativeTerrainAtlas(String mapBig, String mapName, String terrainBig);

    public static native float[] nativeTerrainTileUV(String mapBig, String mapName, String terrainBig);

    /**
     * Mission objectives from the map's MissionObjectives chunk, one line per
     * objective: {@code name\u0001titleKey\u0001descKey\u0001isBonus\u0001type}.
     * The title/desc keys are CSF labels that {@link #nativeCsfStrings} can
     * resolve; the label match must ignore case because the map stores mixed
     * case while the string table is upper case.
     */
    public static native String nativeMissionObjectives(String mapBig, String mapName, String terrainBig);

    /**
     * Every label of a {@code gamestrings.csf} inside a .big, one
     * {@code "LABEL\u0001text"} per element. The text is decoded from the
     * complemented UTF-16 the CSF format stores.
     */
    public static native String[] nativeCsfStrings(String csfBig, String entryName);

    /**
     * Trigger area polygons from the map's TriggerAreas chunk, packed as
     * {@code [count, then per area: pointCount, flag, unk, x,y pairs]}.
     * Coordinates are SAGE world units (10 per heightmap cell); null when
     * the map has no chunk or the parse failed.
     */
    public static native float[] nativeTriggerAreas(String mapBig, String mapName, String terrainBig);

    /** Editor captions of the trigger areas, aligned with {@link #nativeTriggerAreas}. */
    public static native String[] nativeTriggerAreaNames(String mapBig, String mapName, String terrainBig);

    /**
     * The map's PlayerScriptsList as one tab-separated line per node, pre-order:
     * {@code P/player/bytes/groups/scripts/conditions/actions} for each player
     * slot, then {@code G|S/depth/name} for groups and scripts and
     * {@code C/depth/type} and {@code A/depth/type/do|false} for the steps.
     * The type is the map's own name for the action (SET_FLAG, TEAM_DELETE...),
     * so no enum table is involved. Null when the map has no scripts.
     */
    public static native String nativeScripts(String mapBig, String mapName);

    public static native String[] nativeMapObjects(String mapBig, String mapName);

    /**
     * Waypoints from the map's ObjectsList, one {@code "name|x|y|angle"} per
     * named marker; the spawn points are the ones called {@code Player_1_Start}.
     * Coordinates are world units, the same space as {@link #nativeMapObjects}.
     */
    public static native String[] nativeMapWaypoints(String mapBig, String mapName);

    /** ambient rgb, diffuse rgb, sun xyz, water flag, water height, fog flag, fog far. */
    public static native float[] nativeTerrainEnvironment(String mapBig, String mapName);

    /**
     * Water polygons from StandingWaterAreas, as a flat description per area:
     * {@code [height, pointCount, x0, z0, x1, z1, ..., typeName]}, all in map
     * world units. Returns null when the map has no standing water areas.
     *
     * <p>The polygon is not closed - the last point does not repeat the first -
     * and a map may carry more than one.
     */
    public static native Object[][] nativeWaterAreas(String mapBig, String mapName);

    public static native void nativeTerrainRelease();

    /**
     * Loads a W3DMesh record payload plus its companion DDS payload.
     *
     * Returns a four element Object[]:
     *   [0] float[]  vertices, 8 floats each: px py pz nx ny nz u v
     *   [1] int[]    triangle indices
     *   [2] int[]    texture size {width, height}, {0, 0} when absent
     *   [3] byte[]   RGBA8 pixels, empty when absent
     * When parsing fails the vertex array is null and [2] carries the reason by
     * way of a fifth element; callers should use nativeMeshSummary() to report.
     */
    public static native Object[] nativeMeshLoad(String meshPath, String ddsPath);

    /** Human readable dump of a mesh payload header, for logging. */
    public static native String nativeMeshSummary(String meshPath);

    /**
     * Lists the object type names inside a model pack (see the modelpack probe
     * command). Order matches the index accepted by nativeModelPackMesh().
     */
    public static native String[] nativeModelPackInfo(String packPath);

    /**
     * Decodes one model pack entry.
     *
     * Returns a four element Object[]:
     *   [0] float[]  vertices, 8 floats each, already converted to Y-up
     *   [1] short[]  triangle indices
     *   [2] int[]    texture size {width, height}, {0, 0} when absent
     *   [3] byte[]   RGBA8 pixels, empty when absent
     * Any element is null when the entry cannot be decoded.
     */
    public static native Object[] nativeModelPackMesh(String packPath, int index);

    /**
     * True when the pack entry carries an animation blob, read straight from the
     * pack table. Cheap: it does not decode anything.
     */
    public static native boolean nativeModelPackHasAnim(String packPath, int index);

    /**
     * Decodes every animated entry up front. Call this off the GL thread; the
     * first decode of a building is slow enough to drop frames.
     */
    public static native int nativeModelPackPrepare(String packPath);

    /**
     * Clip names carried by one model pack entry, in pack order.
     *
     * Null when the entry has no clip (RA3MPK02 packs never do). The index into
     * this array is what nativeModelPackClipInfo() and nativeModelPackSkin()
     * expect.
     */
    public static native String[] nativeModelPackClips(String packPath, int index);

    /**
     * One clip's shape: {frames, fps, loop}.
     *
     * `loop` is 0 for construction animations, which play once and then hand
     * over to whatever the entry lists next.
     */
    public static native int[] nativeModelPackClipInfo(String packPath, int index, int clip);

    /**
     * Poses one frame of one clip straight into a direct buffer.
     *
     * The buffer must hold exactly the vertex array nativeModelPackMesh()
     * returned for the same entry (8 floats per vertex, Y-up). A negative clip
     * or frame restores the bind pose. Returns the vertex count, or -1.
     */
    public static native int nativeModelPackSkin(String packPath, int index, int clip, int frame,
                                                 java.nio.ByteBuffer dst);

    /** Debug switch for translation tracks: 0 off, 1 add, 2 replace, 3 parent space. */
    public static native void nativeTranslationMode(int mode);
}
