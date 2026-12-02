package com.qzrsa.ra3port;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.HashMap;

/**
 * Per-unit weapon damage and armour multipliers, decoded from the same compiled
 * payloads {@link GameData} reads.
 *
 * <p>Two tables, both written by {@code tools/object_defs.py}:
 *
 * <ul>
 *   <li>{@code weapondata.txt} - one row per (unit, weapon):
 *       {@code type weapon range damage radius dtype death source}. A warhead
 *       can list several damage entries; the table already carries the largest.</li>
 *   <li>{@code armordata.txt} - {@code type dtype:mult,dtype:mult,...}, the
 *       {@code <type>Armor} multiplier table keyed by damage type id.</li>
 * </ul>
 *
 * <p>A unit usually has more than one weapon row (a Riptide carries a chaingun
 * and a torpedo), so the loader keeps the strongest one: damage is compared
 * before the armour multiplier, which is what decides a fight in practice.
 *
 * <p>Nothing here is a balance guess. Damage comes from the warhead nugget
 * ({@code 0x7C33E4E9}), the multiplier from the target's own ArmorTemplate, and
 * both use the same damage-type id space, so the product is the number the game
 * would apply. The reload time could not be found in the binary payloads and is
 * paced per damage type instead - see {@link #cadence}.
 */
public final class WeaponData {
    private static final String TAG = "ra3port";

    /**
     * Seconds between shots. The reload is not in the weapon payload: every
     * field that differs between a fast rifle and a slow cannon is accounted
     * for by range, speed and damage, and no root slot carries a duration
     * (verified again in V44: root floats, sub-object nuggets and warheads
     * all lack a cadence-shaped field).
     *
     * <p>What replaces the old uniform placeholder is a per-damage-type
     * pacing table approximated from public encounter data (community unit
     * stats): rifles chatter, tank cannons take ~2s to reload, torpedoes and
     * energy weapons are slow. The exact numbers are provisional - the class
     * pacing is what matters for the feel of a fight.
     */
    public static float cadence(Weapon w) {
        if (w == null) return 1.5f;
        switch (w.damageType) {
            case 0x15: return 0.6f;  // small arms (conscript, peacekeeper)
            case 0x1D: return 0.8f;  // rapid cannon (flak, multigunner)
            case 0x1C: return 0.8f;  // melee bites and claws
            case 0x25: return 1.2f;  // toxin sprays
            case 0x21: return 1.5f;  // fragmentation launchers
            case 0x16: return 2.0f;  // tank cannons
            case 0x22: return 2.0f;  // spectrum/prism beams
            case 0x1E: return 2.0f;  // unnamed prism-like type
            case 0x1F: return 2.2f;  // high explosive bombs
            case 0x18: return 2.2f;  // sniper rifles
            case 0x14: return 2.5f;  // rockets
            case 0x23: return 2.5f;  // electric discharges
            case 0x0D: return 2.5f;  // sonic
            case 0x20: return 3.0f;  // torpedoes
            default:   return 1.5f;
        }
    }

    /** One firing solution for a unit type. */
    public static final class Weapon {
        public String name = "";
        public float range;
        public float damage;
        public float radius;
        public int damageType;
        public int deathType;
        /** "inline" / "warhead" when the damage was found, "" when it was not. */
        public String source = "";
        /** Two-letter tag for the damage type, e.g. "gun" / "cannon". */
        public String typeName = "?";
    }

    private static final HashMap<String, Weapon> BEST = new HashMap<>();
    private static final HashMap<String, float[]> ARMOR = new HashMap<>();

    private WeaponData() {
    }

    /** Damage-type ids as `object_defs.py` names them. */
    public static String typeName(int id) {
        switch (id) {
            case 0x01: return "crush";
            case 0x05: return "repair";
            case 0x06: return "suicide";
            case 0x0D: return "sonic";
            case 0x0E: return "none";
            case 0x14: return "rocket";
            case 0x15: return "small arms";
            case 0x16: return "cannon";
            case 0x17: return "detonate";
            case 0x18: return "sniper";
            case 0x1C: return "melee";
            case 0x1D: return "gun";
            case 0x1E: return "0x1e";
            case 0x1F: return "high explosive";
            case 0x20: return "torpedo";
            case 0x21: return "fragment";
            case 0x22: return "spectrum";
            case 0x23: return "electric";
            case 0x25: return "toxin";
            default: return "?";
        }
    }

    public static synchronized int loadWeapons(String path) {
        BEST.clear();
        final BufferedReader in = open(path);
        if (in == null) return 0;
        int rows = 0;
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                final String[] p = line.split("\t");
                if (p.length < 8) continue;
                final String type = p[0].trim().toLowerCase();
                final Weapon w = new Weapon();
                w.name = p[1].trim();
                w.range = parse(p[2]);
                w.damage = parse(p[3]);
                w.radius = parse(p[4]);
                w.damageType = (int) parse(p[5]);
                w.deathType = (int) parse(p[6]);
                w.source = p[7].trim();
                w.typeName = typeName(w.damageType);
                if (w.damage <= 0f) continue;
                final Weapon old = BEST.get(type);
                if (old == null || better(w, old)) BEST.put(type, w);
                ++rows;
            }
            in.close();
        } catch (Exception e) {
            Log.w(TAG, "weapondata unreadable: " + path + " (" + e.getMessage() + ")");
            return 0;
        }
        Log.i(TAG, "weapondata: " + BEST.size() + " armed types from " + rows + " rows");
        return BEST.size();
    }

    /**
     * Picks the unit's primary weapon. A unit can carry several rows that hit
     * for the same damage, because a support ability shares the main gun's
     * warhead (`...Tech1TargetPainter` next to `...Tech1Cannon`), so the shorter
     * name wins the tie: shipped primaries are named `<unit><Role>`, abilities
     * always add a word.
     */
    private static boolean better(Weapon a, Weapon b) {
        if (a.damage != b.damage) return a.damage > b.damage;
        if (a.radius != b.radius) return a.radius > b.radius;
        if (a.name.length() != b.name.length()) return a.name.length() < b.name.length();
        return a.range > b.range;
    }

    public static synchronized int loadArmor(String path) {
        ARMOR.clear();
        final BufferedReader in = open(path);
        if (in == null) return 0;
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                final String[] p = line.split("\t");
                if (p.length < 2) continue;
                final float[] m = new float[64];
                java.util.Arrays.fill(m, 1f);
                for (String cell : p[1].split(",")) {
                    final int colon = cell.indexOf(':');
                    if (colon <= 0) continue;
                    final int id = (int) parse(cell.substring(0, colon));
                    if (id >= 0 && id < m.length) m[id] = parse(cell.substring(colon + 1));
                }
                ARMOR.put(p[0].trim().toLowerCase(), m);
            }
            in.close();
        } catch (Exception e) {
            Log.w(TAG, "armordata unreadable: " + path + " (" + e.getMessage() + ")");
            return 0;
        }
        Log.i(TAG, "armordata: " + ARMOR.size() + " armour tables");
        return ARMOR.size();
    }

    /** The strongest weapon of a unit type, or null when it has none. */
    public static synchronized Weapon weapon(String type) {
        return type == null ? null : BEST.get(type.toLowerCase());
    }

    /** Multiplier for one damage type against a target type, 1.0 when unknown. */
    public static synchronized float multiplier(String targetType, int damageType) {
        final float[] m = targetType == null ? null : ARMOR.get(targetType.toLowerCase());
        if (m == null || damageType < 0 || damageType >= m.length) return 1f;
        return m[damageType];
    }

    /**
     * Damage {@code attackerType} does to {@code targetType} in one hit, already
     * multiplied by the target's armour. 0 when either side has no definition.
     */
    public static synchronized float hitDamage(String attackerType, String targetType) {
        final Weapon w = weapon(attackerType);
        if (w == null) return 0f;
        return w.damage * multiplier(targetType, w.damageType);
    }

    /** Attack range in map units (1 cell = 10), or 0 when unarmed. */
    public static float range(String type) {
        final Weapon w = weapon(type);
        return w == null ? 0f : w.range;
    }

    private static float parse(String s) {
        try {
            return Float.parseFloat(s.trim());
        } catch (NumberFormatException e) {
            return 0f;
        }
    }

    private static BufferedReader open(String path) {
        if (path == null || path.isEmpty()) return null;
        final File f = new File(path);
        if (!f.isFile()) {
            Log.w(TAG, "missing table: " + path);
            return null;
        }
        try {
            return new BufferedReader(new FileReader(f));
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + path + " (" + e.getMessage() + ")");
            return null;
        }
    }
}
