package com.qzrsa.ra3port;

/**
 * Which faction the player is commanding.
 *
 * <p>Up to now there was no single answer: the sidebar had three build tabs and
 * a tap on one of them quietly redefined "my side" for everything downstream
 * (credit spending, repair and sell permission, the commander strip, the
 * paradrop roster). That worked as a sandbox but it made three of the twelve
 * commander powers impossible to gate - a power that needs a superweapon cannot
 * ask "whose superweapon" when the answer changes with the open tab.
 *
 * <p>So: one static side, set once at launch (or by long-pressing a faction
 * tab) and read by everything that means "the player". The three build tabs
 * remain three build tabs - the player may still place the other factions'
 * hardware on the map, the same way a sandbox cheat would - but only the
 * player's own faction unlocks powers, and only the player's own team owns the
 * structures the powers check for.
 *
 * <p>The team index is the same 0/1/2 the renderer uses for allegiance
 * (see {@code unitTeam}): 0 Allied, 1 Soviet, 2 Japan.
 */
public final class Player {

    public static final String[] SIDES = {"allied", "soviet", "japan"};
    public static final String[] LABELS = {"盟军", "苏联", "帝国"};

    /**
     * The house colours the room offers (颜色).
     *
     * <p>Retail lets a host pick a colour per seat; this engine merges a
     * faction into one force, so the choice belongs to the player's own side.
     * Kept here because both the lobby (which paints the swatches) and the
     * battle (which tints the models) need the same table, and two copies of a
     * palette is how a lobby ends up offering a colour the shader never gets.
     */
    public static final String[] HOUSE_LABELS = {"蓝", "红", "绿", "黄", "紫", "青"};
    public static final float[][] HOUSE_RGB = {
            {0.36f, 0.55f, 0.88f},
            {0.86f, 0.26f, 0.22f},
            {0.42f, 0.78f, 0.44f},
            {0.92f, 0.76f, 0.26f},
            {0.66f, 0.44f, 0.90f},
            {0.34f, 0.80f, 0.84f},
    };

    private static String side = SIDES[0];

    private Player() {
    }

    public static String side() {
        return side;
    }

    /** 0 Allied, 1 Soviet, 2 Japan - the renderer's own allegiance index. */
    public static int team() {
        return Math.max(0, indexOf(side));
    }

    public static String label() {
        return LABELS[team()];
    }

    /** @return the array index of a side id, or -1 when it is not one. */
    public static int indexOf(String id) {
        for (int i = 0; i < SIDES.length; ++i) {
            if (SIDES[i].equals(id)) return i;
        }
        return -1;
    }

    /**
     * @return true when the side actually moved; false for an unknown id or a
     *         no-op so callers can skip the repaint
     */
    public static boolean setSide(String id) {
        final int i = indexOf(id);
        if (i < 0) return false;
        if (SIDES[i].equals(side)) return false;
        side = SIDES[i];
        return true;
    }
}
