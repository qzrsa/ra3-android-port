package com.qzrsa.ra3port;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.HashMap;

/**
 * Per-object gameplay stats decoded from {@code static.manifest}.
 *
 * <p>The table is produced by {@code tools/object_defs.py --stats} from the
 * compiled {@code GameObject} payloads, so the numbers are the game's own and
 * not a hand-typed approximation: MaxHealth, BuildCost and BuildTime. Every
 * other field in those payloads is still anonymous (the property-name hash is
 * unsolved), which is why this table is deliberately so small.
 *
 * <p>Lines are {@code type<TAB>hp<TAB>cost<TAB>time}; keys are lowercased on
 * load because the model pack names object types in lower case.
 */
public final class GameData {
    private static final String TAG = "ra3port";

    private static final HashMap<String, float[]> ROWS = new HashMap<>();
    private static final HashMap<String, Boolean> BUILDABLE = new HashMap<>();

    private GameData() {
    }

    /** Loads the table, returning how many rows were accepted. */
    public static synchronized int load(String path) {
        ROWS.clear();
        BUILDABLE.clear();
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
                    final String type = parts[0].trim().toLowerCase();
                    ROWS.put(type, new float[]{Float.parseFloat(parts[1]),
                            Float.parseFloat(parts[2]),
                            Float.parseFloat(parts[3])});
                    if (parts.length > 4) {
                        BUILDABLE.put(type, "1".equals(parts[4].trim()));
                    }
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

    private static float[] row(String type) {
        return type == null ? null : ROWS.get(type.toLowerCase());
    }

    /** Max health, or 0 when this type has no definition. */
    public static float hp(String type) {
        final float[] r = row(type);
        return r == null ? 0f : r[0];
    }

    /** Build cost in credits, or 0. */
    public static float cost(String type) {
        final float[] r = row(type);
        return r == null ? 0f : r[1];
    }

    /** Build time in seconds, or 0 (the Soviet yard genuinely reports 0). */
    public static float buildTime(String type) {
        final float[] r = row(type);
        return r == null ? 0f : r[2];
    }

    public static boolean known(String type) {
        return row(type) != null;
    }

    /**
     * True when a {@code Command_Construct<Type>} exists, i.e. the player can
     * build this type. Kept here so the build UI and the stats table cannot
     * disagree about what exists.
     */
    public static boolean constructible(String type) {
        if (type == null) return false;
        final Boolean flag = BUILDABLE.get(type.toLowerCase());
        return flag != null && flag;
    }

    public static int size() {
        return ROWS.size();
    }
}
