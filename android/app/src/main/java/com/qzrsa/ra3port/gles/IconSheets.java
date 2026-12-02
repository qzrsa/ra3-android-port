package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * The two retail icon sheets, decoded once and shared by every panel.
 *
 * <ul>
 *   <li>{@code button_icons.png} - one 106px cameo per buildable type, cut by
 *       {@code tools/build_icons.py} out of the PackedImages atlases.</li>
 *   <li>{@code hud_tiles.png} - the command-row glyphs and commander-power
 *       tiles, cut by {@code tools/build_hud_skin.py}.</li>
 *   <li>{@code power_tiles.png} - the twelve retail commander-power tiles the
 *       ability bar ships, cut by {@code tools/power_icons.py} out of the 82px
 *       nine-up atlases 43-48.</li>
 * </ul>
 *
 * <p>Both loaders used to live inside {@code BuildBar}; the ability bar needs
 * the same sheets, so they moved here rather than being copied.
 */
final class IconSheets {
    private static final int TILE_PX = 106;

    private static Bitmap unitSheet;
    private static Bitmap hudSheet;
    private static Bitmap powerSheet;
    private static final Map<String, int[]> UNITS = new HashMap<>();
    private static final Map<String, int[]> HUD = new HashMap<>();
    private static final Map<String, int[]> POWERS = new HashMap<>();

    private IconSheets() {
    }

    static synchronized void load(Context context) {
        if (unitSheet == null) {
            try (InputStream in = context.getAssets().open("button_icons.png")) {
                unitSheet = BitmapFactory.decodeStream(in);
                final JSONObject j = new JSONObject(
                        readAll(context.getAssets().open("button_icons.json")));
                final Iterator<String> it = j.keys();
                while (it.hasNext()) {
                    final String k = it.next();
                    UNITS.put(k.toLowerCase(Locale.US), new int[]{
                            j.getJSONArray(k).getInt(0), j.getJSONArray(k).getInt(1)});
                }
            } catch (Exception e) {
                unitSheet = null;
            }
        }
        if (hudSheet == null) {
            try (InputStream in = context.getAssets().open("hud_tiles.png")) {
                hudSheet = BitmapFactory.decodeStream(in);
                final JSONObject j = new JSONObject(
                        readAll(context.getAssets().open("hud_tiles.json")));
                final Iterator<String> it = j.keys();
                while (it.hasNext()) {
                    final String k = it.next();
                    HUD.put(k, new int[]{j.getJSONArray(k).getInt(0),
                            j.getJSONArray(k).getInt(1),
                            j.getJSONArray(k).getInt(2),
                            j.getJSONArray(k).getInt(3)});
                }
            } catch (Exception e) {
                hudSheet = null;
            }
        }
        if (powerSheet == null) {
            try (InputStream in = context.getAssets().open("power_tiles.png")) {
                powerSheet = BitmapFactory.decodeStream(in);
                final JSONObject j = new JSONObject(
                        readAll(context.getAssets().open("power_tiles.json")));
                final Iterator<String> it = j.keys();
                while (it.hasNext()) {
                    final String k = it.next();
                    POWERS.put(k, new int[]{j.getJSONArray(k).getInt(0),
                            j.getJSONArray(k).getInt(1),
                            j.getJSONArray(k).getInt(2),
                            j.getJSONArray(k).getInt(3)});
                }
            } catch (Exception e) {
                powerSheet = null;
            }
        }
    }

    /** One cameo tile for a type, or null when the sheet has no entry. */
    static synchronized Bitmap unit(Context context, String type) {
        load(context);
        if (unitSheet == null || type == null) return null;
        final int[] cr = UNITS.get(type.toLowerCase(Locale.US));
        if (cr == null) return null;
        return Bitmap.createBitmap(unitSheet, cr[0] * TILE_PX, cr[1] * TILE_PX,
                TILE_PX, TILE_PX);
    }

    /** One glyph/tile at its native size, or null. */
    static synchronized Bitmap hud(Context context, String name) {
        load(context);
        if (hudSheet == null) return null;
        final int[] r = HUD.get(name);
        if (r == null) return null;
        return Bitmap.createBitmap(hudSheet, r[0], r[1], r[2], r[3]);
    }

    /** One commander-power tile, keyed by role ("paradrop", "cryo", ...). */
    static synchronized Bitmap power(Context context, String key) {
        load(context);
        if (powerSheet == null) return null;
        final int[] r = POWERS.get(key);
        if (r == null) return null;
        return Bitmap.createBitmap(powerSheet, r[0], r[1], r[2], r[3]);
    }

    private static String readAll(InputStream in) throws Exception {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }
}
