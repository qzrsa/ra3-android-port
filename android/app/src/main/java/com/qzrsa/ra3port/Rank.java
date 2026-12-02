package com.qzrsa.ra3port;

import java.util.Locale;

/**
 * The commander's experience and rank, behind the gauge in the bottom-left
 * corner.
 *
 * <p>Retail RA3 levels the player through five ranks and the corner badge shows
 * the current one with a segmented bar for the progress to the next. No decoded
 * table carries those thresholds, so they are set here as a flat curve: every
 * rank costs roughly twice the previous one. Experience itself is real - it
 * comes from what actually happens on the map (kills credited to the
 * commander's units, and completed production), not from a timer.
 */
public final class Rank {
    /** Cumulative experience needed to *hold* rank 1..5. */
    private static final int[] NEED = {0, 600, 1800, 4000, 8000};

    public static final int MAX = NEED.length;

    private static int xp;

    private Rank() {
    }

    public static synchronized void add(int amount) {
        if (amount <= 0) return;
        xp += amount;
    }

    public static synchronized void reset() {
        xp = 0;
    }

    /** Restores banked experience (see {@link Save}). */
    public static synchronized void set(int amount) {
        xp = Math.max(0, amount);
    }

    public static synchronized int xp() {
        return xp;
    }

    /** Current rank, 1-based. */
    public static synchronized int level() {
        int lv = 1;
        for (int i = 1; i < NEED.length; ++i) {
            if (xp >= NEED[i]) lv = i + 1;
        }
        return lv;
    }

    /** Experience banked inside the current rank. */
    public static synchronized int intoLevel() {
        final int lv = level();
        return xp - NEED[lv - 1];
    }

    /** Experience the current rank needs in total, 0 once maxed. */
    public static synchronized int levelSpan() {
        final int lv = level();
        return lv >= NEED.length ? 0 : NEED[lv] - NEED[lv - 1];
    }

    /** Progress to the next rank, 0..1 (1 when maxed). */
    public static synchronized float progress() {
        final int lv = level();
        if (lv >= NEED.length) return 1f;
        final int span = NEED[lv] - NEED[lv - 1];
        if (span <= 0) return 1f;
        return Math.max(0f, Math.min(1f, (xp - NEED[lv - 1]) / (float) span));
    }

    /** "1200 / 1800" for the gauge, or "满级" at the top rank. */
    public static synchronized String readout() {
        final int lv = level();
        if (lv >= NEED.length) return String.format(Locale.US, "%d · 满级", xp);
        return String.format(Locale.US, "%d / %d", xp - NEED[lv - 1],
                NEED[lv] - NEED[lv - 1]);
    }
}
