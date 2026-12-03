package com.qzrsa.ra3port;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.HashMap;

/**
 * Unit veterancy: the four ranks a unit can earn, and what each one is worth.
 *
 * <p>Two separate halves of the retail data meet here.
 *
 * <p><b>The economy</b> comes from the {@code ExperienceLevelTemplate} records -
 * four per object, {@code <Type>ExperienceLevel_1..4}. The port reads them with
 * {@code tools/veteran_defs.py}, which found a closed form across 66 objects:
 * a unit is worth {@code N x V} to whoever kills it and needs {@code 3 x V}
 * more experience per rank, where {@code V} is the type's rank-1 value. So a
 * Peacekeeper-class soldier ({@code V} = 200) turns veteran after 600, elite
 * after 1200 and heroic after 1800 - nine equal-value kills in total.
 *
 * <p><b>The bonus</b> is <em>not</em> in that record: {@code 0x34/0x38/0x3c}
 * read 1.0 at every rank of every unit. It lives in three
 * {@code AttributeModifier} assets, {@code Unit_Veteran}, {@code Unit_Elite}
 * and {@code Unit_Heroic}, each a list of {@code (attribute id, multiplier)}
 * pairs:
 *
 * <pre>
 *   Unit_Veteran   3 x1.25
 *   Unit_Elite    16 x1.25
 *   Unit_Heroic    7 x1.25   17 x1.25   21 x1.25   22 x1.20   29 x3
 * </pre>
 *
 * <p>The ids are anonymous in the compiled payload - the enum has no strings -
 * so they are pinned by the assets that use them, which is why the table below
 * is documented instead of guessed: {@code 3} is outgoing damage
 * ({@code AlliedPrismAttackBoost} 1.5, {@code AlliedTeslaBoost} 2.0,
 * {@code ShrinkRay} 0.25), {@code 16} is max health
 * ({@code AlliedAirPowerAttribute} 1.25, the {@code HandicapPercent*} ladder
 * scales it down as the AI is weakened), {@code 7} is weapon range
 * ({@code Garrisoned} doubles it), {@code 17} is sight
 * (five {@code ...VisionBonus} assets), {@code 21} is movement speed and
 * {@code 22} is rate of fire ({@code CryoBeam} walks it down to 0 as the target
 * freezes). {@code 29} is still unnamed and is not simulated.
 *
 * <p>Ranks stack: heroic carries its own five plus everything the two lower
 * ranks granted.
 */
public final class Veteran {
    private static final String TAG = "ra3port";

    public static final int MAX_RANK = 4;

    /** Damage dealt, id 3, from rank 2 up. */
    public static final float DAMAGE = 1.25f;
    /** Max health, id 16, from rank 3 up. */
    public static final float HEALTH = 1.25f;
    /** Weapon range, id 7, heroic only. */
    public static final float RANGE = 1.25f;
    /** Movement speed, id 21, heroic only. */
    public static final float SPEED = 1.25f;
    /** Rate of fire, id 22, heroic only. */
    public static final float ROF = 1.2f;

    /** Chinese names, as the retail unit tooltips call them. */
    private static final String[] NAME = {"新兵", "老兵", "精锐", "英雄"};

    /** Type (lower case) to {V, need2, need3, need4}. */
    private static final HashMap<String, int[]> TABLE = new HashMap<>();

    private Veteran() {
    }

    public static synchronized int loadFromAssets(InputStream in) {
        TABLE.clear();
        if (in == null) return 0;
        try {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return parse(out.toString("UTF-8"));
        } catch (Exception e) {
            Log.w(TAG, "veteran table unreadable (" + e.getMessage() + ")");
            return 0;
        }
    }

    /** Reads the same table from a file, for the debug path. */
    public static synchronized int load(String path) {
        TABLE.clear();
        if (path == null || path.isEmpty()) return 0;
        final File f = new File(path);
        if (!f.isFile()) return 0;
        try (InputStream in = new FileInputStream(f)) {
            return loadFromAssets(in);
        } catch (Exception e) {
            Log.w(TAG, "veteran table unreadable: " + path);
            return 0;
        }
    }

    private static int parse(String json) throws Exception {
        final org.json.JSONObject j = new org.json.JSONObject(json);
        final java.util.Iterator<String> it = j.keys();
        while (it.hasNext()) {
            final String key = it.next();
            final org.json.JSONArray a = j.getJSONArray(key);
            final int[] row = new int[4];
            for (int i = 0; i < 4 && i < a.length(); ++i) row[i] = a.getInt(i);
            TABLE.put(key.toLowerCase(), row);
        }
        Log.i(TAG, "veteran: " + TABLE.size() + " unit types");
        return TABLE.size();
    }

    /** Rank-1 experience value of a type, or 0 when it cannot be promoted. */
    public static int value(String type) {
        final int[] row = type == null ? null : TABLE.get(type.toLowerCase());
        return row == null ? 0 : row[0];
    }

    /**
     * Cumulative experience needed to hold {@code rank}. Rank 1 is free; the
     * three thresholds are the game's own where the record supplied them.
     */
    public static int need(String type, int rank) {
        if (rank <= 1) return 0;
        final int[] row = type == null ? null : TABLE.get(type.toLowerCase());
        if (row == null) return Integer.MAX_VALUE;
        return row[Math.min(rank, MAX_RANK) - 1];
    }

    /**
     * Experience this unit hands to its killer: {@code N x V} for a rank-N
     * unit, which is why killing a promoted enemy is worth more.
     */
    public static int worth(String type, int rank) {
        final int v = value(type);
        if (v <= 0) return 0;
        return v * Math.max(1, Math.min(rank, MAX_RANK));
    }

    /** Display name of a rank, 新兵 at 1 through 英雄 at 4. */
    public static String name(int rank) {
        return NAME[Math.max(1, Math.min(rank, MAX_RANK)) - 1];
    }

    public static float damageMul(int rank) {
        return rank >= 2 ? DAMAGE : 1f;
    }

    public static float healthMul(int rank) {
        return rank >= 3 ? HEALTH : 1f;
    }

    public static float rangeMul(int rank) {
        return rank >= MAX_RANK ? RANGE : 1f;
    }

    public static float speedMul(int rank) {
        return rank >= MAX_RANK ? SPEED : 1f;
    }

    public static float rofMul(int rank) {
        return rank >= MAX_RANK ? ROF : 1f;
    }
}
