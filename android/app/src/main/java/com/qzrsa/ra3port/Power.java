package com.qzrsa.ra3port;

import java.util.Locale;

/**
 * Power supply and demand of one structure type.
 *
 * <p>The compiled {@code GameObject} payloads carry cost, health and build time
 * in fields whose key hashes are solved, but the power numbers are not among
 * them: a dump of {@code AlliedPowerPlant} against {@code AlliedBarracks}
 * shares almost every key, and no scalar distinguishes a plant from a consumer.
 * The values below are therefore the retail guide's own table (power plant 100,
 * super reactor 500, construction yard 50, barracks 25, every production and
 * tech structure 50-75) rather than bytes read out of the stream. They are
 * still the game's balance figures, not invented ones, and the *model* is real:
 * the bar reads the structures actually standing on the map.
 *
 * <p>Positive supplies, negative draws, zero means "not on the grid".
 */
public final class Power {

    private Power() {
    }

    public static int of(String type) {
        if (type == null) return 0;
        final String t = type.toLowerCase(Locale.US);
        final GameData.Row row = GameData.row(t);
        // Units, projectiles and scenery never appear on the grid; the kind
        // column already says which types are buildings.
        if (row == null || !"structure".equals(row.kind)) return 0;
        // Sub-objects the engine spawns with a structure - the collapsed
        // husk, debris, a plant's turbine, an Empire core shell - must not be
        // summed or every plant would count twice.
        if (t.contains("collapse") || t.contains("debris") || t.contains("effect")
                || t.contains("projectile") || t.contains("turbine")
                || t.contains("drone") || t.contains("platform")
                || t.contains("segment") || t.endsWith("egg")) {
            return 0;
        }
        // Order matters: "superweaponadvanced" also contains "superweapon", and
        // "basedefenseadvanced" also contains "basedefense".
        if (t.contains("powerplantadvanced") || t.contains("superreactor")) return 500;
        if (t.contains("powerplant")) return 100;
        if (t.contains("constructionyard")) return 50;
        if (t.contains("superweapon")) return -75;
        if (t.contains("techstructure")) return -75;
        if (t.contains("basedefenseadvanced")) return -75;
        if (t.contains("basedefense")) return -25;
        if (t.contains("barrack")) return -25;      // also covers "barracksegg"
        if (t.contains("refinery")) return -50;
        if (t.contains("warfactory")) return -50;
        if (t.contains("navalyard")) return -50;
        if (t.contains("airfield")) return -50;
        if (t.contains("crane")) return -50;
        if (t.contains("bunker")) return 0;
        if (t.contains("outpost")) return 0;        // the retail hub takes none
        if (t.contains("wall")) return 0;
        // Any other standing structure still draws a token amount, so a base
        // can never look free.
        return -25;
    }

    /** True when the type feeds the grid rather than draining it. */
    public static boolean supplies(String type) {
        return of(type) > 0;
    }
}
