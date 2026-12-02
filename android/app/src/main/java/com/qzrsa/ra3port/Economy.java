package com.qzrsa.ra3port;

/**
 * The shared credit pool.
 *
 * <p>Ownership is deliberately split: the build bar UI spends (it used to hold
 * its own balance, which meant money built nothing back), and the renderer's
 * harvester AI earns. Both sides go through these synchronized methods so the
 * balance stays consistent no matter which thread touches it.
 */
public final class Economy {
    public static final int START_CREDITS = 10000;

    private static int credits = START_CREDITS;

    private Economy() {
    }

    public static synchronized int get() {
        return credits;
    }

    /** Credits delivered by a harvester dump. */
    public static synchronized void add(int amount) {
        credits += amount;
    }

    /** Restores a stored balance (see {@link Save}). */
    public static synchronized void set(int amount) {
        credits = Math.max(0, amount);
    }

    /** @return false when the balance cannot cover the cost. */
    public static synchronized boolean spend(int amount) {
        if (amount > credits) return false;
        credits -= amount;
        return true;
    }
}
