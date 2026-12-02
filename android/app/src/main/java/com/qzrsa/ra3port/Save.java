package com.qzrsa.ra3port;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persistence for the two numbers the commander actually owns: the credit
 * balance and banked experience.
 *
 * <p>Both used to be plain static fields, so killing the app reset a session's
 * progress to the starting 10000 / rank 1 - which is wrong the moment a match
 * lasts longer than the process does. They are written on pause and every few
 * seconds while playing, and read back before the HUD is built so the corner
 * gauge and the credit readout come up already correct.
 *
 * <p>Deliberately narrow: this is not a save-game. Unit positions, the build
 * queue and power state all derive from the live map, and restoring a balance
 * without the army that earned it would be a lie; only the commander's own
 * ledger survives.
 */
public final class Save {

    private static final String PREFS = "ra3port.progress";
    private static final String KEY_CREDITS = "credits";
    private static final String KEY_XP = "xp";

    private static SharedPreferences prefs;

    private Save() {
    }

    public static void bind(Context ctx) {
        if (ctx == null) return;
        prefs = ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Reads the stored ledger into {@link Economy} and {@link Rank}. */
    public static void restore() {
        if (prefs == null) return;
        Economy.set(prefs.getInt(KEY_CREDITS, Economy.START_CREDITS));
        Rank.set(prefs.getInt(KEY_XP, 0));
    }

    /** Writes the current ledger. Cheap enough to call a few times a second. */
    public static void persist() {
        if (prefs == null) return;
        prefs.edit()
                .putInt(KEY_CREDITS, Economy.get())
                .putInt(KEY_XP, Rank.xp())
                .apply();
    }

    /** Wipes stored progress - used when a fresh match starts. */
    public static void clear() {
        if (prefs == null) return;
        prefs.edit().clear().apply();
        Economy.set(Economy.START_CREDITS);
        Rank.set(0);
    }
}
