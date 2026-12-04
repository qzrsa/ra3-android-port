package com.qzrsa.ra3port;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

/**
 * Per-object gameplay stats decoded from {@code static.manifest}.
 *
 * <p>The table is produced by {@code tools/object_defs.py --stats} from the
 * compiled {@code GameObject} payloads, so the numbers are the game's own and
 * not a hand-typed approximation: MaxHealth, BuildCost and BuildTime, plus the
 * side/kind/tech columns and the weapon names the same manifest carries. Every
 * other field in those payloads is still anonymous (the property-name hash is
 * unsolved), which is why this table is deliberately so small.
 *
 * <p>Lines are tab separated:
 * {@code type hp cost time constructible side kind tech weapons}, where
 * weapons is a comma separated list of {@code WeaponTemplate} names. Older
 * four or five column tables still load - the extra fields simply stay empty.
 * Keys are lowercased on load because the model pack names object types in
 * lower case.
 */
public final class GameData {
    private static final String TAG = "ra3port";

    /** One object definition. */
    public static final class Row {
        public final String type;
        public float hp;
        public float cost;
        public float time;
        public boolean constructible;
        public String side = "neutral";
        public String kind = "other";
        public int tech;
        public String weapons = "";
        /** Type name with the side dropped and the camel case opened up. */
        public String label = "";
        /**
         * Localised display name from {@code gamestrings.csf}, empty when the
         * object has no {@code NAME:} label (debris, upgrades, scripted props).
         */
        public String zh = "";
        /** Localised flavour text from the {@code DESC:} label, empty if absent. */
        public String desc = "";

        Row(String type) {
            this.type = type;
        }
    }

    private static final HashMap<String, Row> ROWS = new HashMap<>();

    /**
     * Lobby rule "超级武器". Off hides the superweapon structures from the
     * build lists, which is the other half of what the switch means: the
     * commander strip already refuses the four gated protocols, and a building
     * nobody can use has no business taking up a shelf slot.
     */
    public static boolean superweaponsAllowed = true;

    /** True for the buildings the four gated protocols hang off. */
    public static boolean isSuperweapon(String type) {
        return type != null && type.toLowerCase(java.util.Locale.US).contains("superweapon");
    }

    private GameData() {
    }

    /** Loads the table, returning how many rows were accepted. */
    public static synchronized int load(String path) {
        ROWS.clear();
        if (path == null || path.isEmpty()) return 0;
        final File f = new File(path);
        if (!f.isFile()) return 0;
        int rows = 0;
        try (BufferedReader in = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                final String[] parts = line.split("\t");
                if (parts.length < 4) continue;
                try {
                    final Row row = new Row(parts[0].trim().toLowerCase());
                    row.hp = Float.parseFloat(parts[1]);
                    row.cost = Float.parseFloat(parts[2]);
                    row.time = Float.parseFloat(parts[3]);
                    if (parts.length > 4) row.constructible = "1".equals(parts[4].trim());
                    if (parts.length > 5 && !parts[5].trim().isEmpty()) {
                        row.side = parts[5].trim();
                    }
                    if (parts.length > 6 && !parts[6].trim().isEmpty()) {
                        row.kind = parts[6].trim();
                    }
                    if (parts.length > 7) {
                        try {
                            row.tech = Integer.parseInt(parts[7].trim());
                        } catch (NumberFormatException ignored) {
                            row.tech = 0;
                        }
                    }
                    if (parts.length > 8) row.weapons = parts[8].trim();
                    row.label = parts.length > 9 && !parts[9].trim().isEmpty()
                            ? parts[9].trim() : row.type;
                    if (parts.length > 10) row.zh = parts[10].trim();
                    if (parts.length > 11) row.desc = parts[11].trim();
                    ROWS.put(row.type, row);
                    ++rows;
                } catch (NumberFormatException ignored) {
                    // A malformed row is skipped rather than dropping the table.
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "gamedata unreadable: " + path + " (" + e.getMessage() + ")");
            return 0;
        }
        Log.i(TAG, "gamedata: " + rows + " objects from " + path);
        return rows;
    }

    public static Row row(String type) {
        return type == null ? null : ROWS.get(type.toLowerCase());
    }

    /**
     * Name to show for a type: the game's own localised string when
     * {@code gamestrings.csf} provided one, otherwise the de-camel-cased type
     * name from the table. Never null.
     */
    public static String display(String type) {
        final Row r = row(type);
        if (r == null) return type == null ? "" : type;
        return r.zh.isEmpty() ? r.label : r.zh;
    }

    /**
     * Flavour text to show under a selection, from the {@code DESC:} label.
     * Empty when the type has none, so callers can skip the line entirely.
     */
    public static String description(String type) {
        final Row r = row(type);
        return r == null ? "" : r.desc;
    }

    /** Max health, or 0 when this type has no definition. */
    public static float hp(String type) {
        final Row r = row(type);
        return r == null ? 0f : r.hp;
    }

    /** Build cost in credits, or 0. */
    public static float cost(String type) {
        final Row r = row(type);
        return r == null ? 0f : r.cost;
    }

    /** Build time in seconds, or 0 (the Soviet yard genuinely reports 0). */
    public static float buildTime(String type) {
        final Row r = row(type);
        return r == null ? 0f : r.time;
    }

    public static boolean known(String type) {
        return row(type) != null;
    }

    /** The table's {@code kind} column: "structure", "infantry", "vehicle"… */
    public static String kind(String type) {
        final Row r = row(type);
        return r == null ? "" : r.kind;
    }

    /**
     * True for the three naval yards - Allied Seaport, Soviet Naval Yard,
     * Imperial Docks - and nothing else.
     *
     * <p>Retail has exactly one kind of structure that may stand on water, and
     * it is this one: its model is a floating dock with its own pontoon. A
     * barracks ordered onto a canal is refused by the placement cursor, not
     * quietly given a concrete pad - which is what the port used to do, and why
     * the base ended up looking like it was built on manhole covers.
     */
    public static boolean isWaterStructure(String type) {
        if (!isStructure(type)) return false;
        final String t = type.toLowerCase(java.util.Locale.US);
        return t.contains("navalyard") || t.contains("seaport") || t.contains("shipyard");
    }

    /**
     * True when {@code type} is a building, not a unit, aircraft or scenery.
     *
     * <p>The {@code kind} column the manifest carries is the authority. The
     * pieces a structure spawns with it - its collapsed husk, its debris, a
     * reactor's turbine, a core shell - are filed as structures as well, and
     * counting them would make one destroyed building look alive again (every
     * husk is a separate instance with its own name). They are filtered out
     * here so that "how many buildings does this side still have" has exactly
     * one answer, shared by the power grid and by the victory arbiter.
     */
    public static boolean isStructure(String type) {
        if (type == null) return false;
        final Row r = row(type);
        if (r == null || !"structure".equals(r.kind)) return false;
        final String t = type.toLowerCase(java.util.Locale.US);
        return !(t.contains("collapse") || t.contains("debris") || t.contains("effect")
                || t.contains("projectile") || t.contains("turbine")
                || t.contains("drone") || t.contains("platform")
                || t.contains("segment") || t.endsWith("egg"));
    }

    /**
     * True for the three construction yards, which is what the 斩首 victory
     * condition targets. The Soviets build theirs as {@code sovietcrane}
     * (1500 HP, the deployable one) as well as {@code sovietconstructionyard},
     * so both names count.
     */
    public static boolean isConstructionYard(String type) {
        if (type == null) return false;
        final String t = type.toLowerCase(java.util.Locale.US);
        return t.contains("constructionyard") || t.equals("sovietcrane");
    }

    /**
     * True when a {@code Command_Construct<Type>} exists, i.e. the player can
     * build this type. Kept here so the build UI and the stats table cannot
     * disagree about what exists.
     */
    public static boolean constructible(String type) {
        final Row r = row(type);
        return r != null && r.constructible;
    }

    /** Comma separated weapon template names for this type, or "". */
    public static String weapons(String type) {
        final Row r = row(type);
        return r == null ? "" : r.weapons;
    }

    /**
     * Types of one side that a sidebar can offer, in the order the game's own
     * naming implies: structures, then infantry, vehicles, aircraft, ships,
     * each by tech level and then price.
     */
    public static List<Row> buildList(String side) {
        final List<Row> out = new ArrayList<>();
        for (Row r : ROWS.values()) {
            if (!r.constructible) continue;
            if (side != null && !side.equals(r.side)) continue;
            if (!superweaponsAllowed && isSuperweapon(r.type)) continue;
            out.add(r);
        }
        Collections.sort(out, (a, b) -> {
            final int ka = kindRank(a.kind), kb = kindRank(b.kind);
            if (ka != kb) return ka - kb;
            if (a.tech != b.tech) return a.tech - b.tech;
            if (a.cost != b.cost) return Float.compare(a.cost, b.cost);
            return a.type.compareTo(b.type);
        });
        return out;
    }

    private static int kindRank(String kind) {
        switch (kind) {
            case "structure": return 0;
            case "infantry": return 1;
            case "vehicle": return 2;
            case "aircraft": return 3;
            case "naval": return 4;
            default: return 5;
        }
    }

    public static int size() {
        return ROWS.size();
    }
}
