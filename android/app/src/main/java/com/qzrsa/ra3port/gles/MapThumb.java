package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;

import com.qzrsa.ra3port.NativeBridge;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * A small picture of a map for the room screen.
 *
 * <p>The native terrain parser already builds a shaded, texture-averaged
 * preview of every cell ({@code TerrainData::rgba}); the battle throws that
 * away because it draws the real terrain instead. Here it is the whole point,
 * so the room asks for it, shrinks it and keeps the small copy.
 *
 * <p>Parsing a map costs a second or two (it decodes every blend tile the map
 * embeds), which is why this is never called from the UI thread, why the
 * result is cached twice - once in memory for the session, once as a PNG in
 * the cache directory so the next launch is instant - and why the room shows a
 * placeholder until the bitmap lands.
 *
 * <p>The native terrain cache is a single global, so every call that touches it
 * holds {@link NativeBridge#TERRAIN_LOCK}: a room that is still rendering a
 * preview when the battle starts must not pull the terrain out from under the
 * battle's own parse.
 */
final class MapThumb {

    private static final String TAG = "ra3port";
    /** Longest edge of the stored bitmap, in pixels. */
    private static final int MAX_PX = 320;
    /** Bumped when the way the picture is built changes, to orphan old PNGs. */
    private static final String DISK_PREFIX = "v1-";

    private static final LruCache<String, Bitmap> MEMORY = new LruCache<>(6);

    private MapThumb() {}

    static Bitmap cached(String key) {
        return MEMORY.get(key);
    }

    /**
     * Builds (or reloads) the preview for one map. Blocking: call from a
     * background thread.
     *
     * @param terrainBig {@code Terrain.big}, or null to shade with the
     *                   built-in palette instead of the map's own textures
     * @return the bitmap, or null when the map cannot be parsed
     */
    static Bitmap load(Context context, String key, File mapBig, String entry, File terrainBig) {
        final Bitmap hit = MEMORY.get(key);
        if (hit != null) return hit;

        final File disk = new File(diskDir(context), DISK_PREFIX + hash(key) + ".png");
        if (disk.isFile()) {
            final Bitmap saved = BitmapFactory.decodeFile(disk.getAbsolutePath());
            if (saved != null) {
                MEMORY.put(key, saved);
                Log.i(TAG, "map thumb " + key + " from cache " + saved.getWidth()
                        + "x" + saved.getHeight());
                return saved;
            }
        }

        final long started = android.os.SystemClock.uptimeMillis();
        final String big = mapBig.getAbsolutePath();
        final String tex = terrainBig == null ? "" : terrainBig.getAbsolutePath();
        int[] size = null;
        byte[] rgba = null;
        try {
            synchronized (NativeBridge.TERRAIN_LOCK) {
                size = NativeBridge.nativeTerrainSize(big, entry, tex);
                rgba = NativeBridge.nativeTerrainPixels(big, entry, tex);
                // The room is done with the full-resolution copy: the battle
                // parses its own when it needs it, and holding a second atlas
                // for a thumbnail would be several megabytes of nothing.
                NativeBridge.nativeTerrainRelease();
            }
        } catch (Throwable error) {
            // A library that failed to load or a map that broke the parser is
            // not worth taking the room screen down for: no picture it is.
            Log.w(TAG, "map thumb " + entry + ": " + error);
            return null;
        }
        if (size == null || size.length < 2 || rgba == null
                || size[0] <= 0 || size[1] <= 0
                || rgba.length < size[0] * size[1] * 4) {
            Log.w(TAG, "map thumb " + entry + ": no preview (" + (rgba == null
                    ? "decode failed" : "short buffer") + ")");
            return null;
        }

        final int w = size[0];
        final int h = size[1];
        final int[] argb = new int[w * h];
        for (int i = 0; i < argb.length; ++i) {
            final int r = rgba[i * 4] & 0xff;
            final int g = rgba[i * 4 + 1] & 0xff;
            final int b = rgba[i * 4 + 2] & 0xff;
            argb[i] = 0xff000000 | (r << 16) | (g << 8) | b;
        }
        Bitmap full = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
        final int longest = Math.max(w, h);
        if (longest > MAX_PX) {
            final float scale = MAX_PX / (float) longest;
            final int tw = Math.max(1, Math.round(w * scale));
            final int th = Math.max(1, Math.round(h * scale));
            final Bitmap small = Bitmap.createScaledBitmap(full, tw, th, true);
            if (small != full) full.recycle();
            full = small;
        }
        MEMORY.put(key, full);
        Log.i(TAG, String.format(Locale.US, "map thumb %s %dx%d -> %dx%d in %d ms",
                key, w, h, full.getWidth(), full.getHeight(),
                android.os.SystemClock.uptimeMillis() - started));
        writePng(disk, full);
        return full;
    }

    private static File diskDir(Context context) {
        final File dir = new File(context.getCacheDir(), "mapthumb");
        if (!dir.isDirectory() && !dir.mkdirs()) return context.getCacheDir();
        return dir;
    }

    private static void writePng(File target, Bitmap bitmap) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(target);
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (Exception error) {
            Log.w(TAG, "map thumb: cannot cache " + error.getMessage());
            target.delete();
        } finally {
            if (out != null) try { out.close(); } catch (Exception ignored) { }
        }
    }

    /** Stable, filename-safe hash - the entry name alone can be 80 characters. */
    private static String hash(String key) {
        long h = 1125899906842597L;
        for (int i = 0; i < key.length(); ++i) h = 31 * h + key.charAt(i);
        return Long.toHexString(h);
    }
}
