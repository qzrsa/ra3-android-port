package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Battlefield sound effects, played from the retail WAVs the packer wrote into
 * {@code <externalFiles>/sfx}.
 *
 * <p>Retail file names are {@code <stem>_<action><variant>}, where the stem is
 * two faction/kind letters plus an abbreviation of the object ("SUHammer" or
 * "SUHamme" for the Soviet hammer tank, "ABConst" for the allied construction
 * yard) and the action says what the sound is: {@code VoiSelecta} (selection
 * voice), {@code VoiAttacka} (attack acknowledgement), {@code cannonA} or
 * {@code wea1FireA} (weapon report), {@code diea} (structure collapse).
 *
 * <p>Two things make routing awkward and both are handled here rather than by
 * renaming files. The abbreviation length is not fixed - "Hamme" and "Hammer"
 * both ship - so stems are matched by longest common prefix and a sound kind
 * falls back to the shorter stem when the longer one has no such action. And
 * maps name objects by role ({@code SovietAntiVehicleVehicleTech1}) while audio
 * is named after the unit, so the roles whose unit is known are aliased.
 *
 * <p>Everything is best-effort. A missing sound is silent, not an error: the
 * port shipped without audio at all, so partial coverage is an improvement and
 * must never break a frame.
 */
final class Sfx {

    private static final String TAG = "ra3port";

    /** Two shots of the same kind inside this window collapse into one. */
    private static final long SAME_SOUND_MS = 70L;

    /** Shots allowed per second across all units; a 60-unit scrap would
     * otherwise saturate the mixer and stall the audio thread. */
    private static final int SHOTS_PER_SECOND = 18;

    /** EVA lines are one to two seconds long. A shorter gap lets two alerts
     * talk over each other, so broadcasts get their own (longer) throttle. */
    private static final long EVA_GAP_MS = 2500L;

    private static final float MASTER = 0.55f;

    /** EVA broadcasts are whole-faction: the same event is spoken by Aeva
     * (Allied), Seva (Soviet) or Ieva (Empire), indexed by the team number. */
    private static final String[] EVA_PREFIX = {"aeva", "seva", "ieva"};

    /**
     * Maps the role names maps actually use onto the retail stems.
     *
     * <p>RA3 maps and weapon tables do not name units after themselves: an
     * object is {@code SovietAntiVehicleVehicleTech1}, not
     * {@code SovietHammerTank}. Only roles whose unit is certain are listed -
     * the first carries a cannon plus the Hammer's leech beam, the conscript an
     * AK47, the peacekeeper a shotgun - and everything else falls through to
     * the name match rather than guessing.
     */
    private static final String[][] ROLE_ALIAS = {
            {"sovietantiinfantryinfantry", "suconsc"},
            {"sovietantivehicleinfantry", "suflakt"},
            {"sovietantivehiclevehicletech1", "suhammer"},
            {"sovietantivehiclevehicletech3", "suapoca"},
            {"sovietscoutvehicle", "susickl"},
            {"sovietantiairship", "subullf"},
            {"sovietantistructureship", "sudread"},
            {"sovietcommandotech1", "sunatas"},
            {"alliedantiinfantryinfantry", "aupeace"},
            {"alliedantivehiclevehicletech1", "auguard"},
            {"alliedantivehiclevehicletech3", "auathen"},
            {"alliedcommandotech1", "autanya"},
            {"alliedantiairship", "auhydro"},
            {"japanantivehiclevehicletech1", "jutsuna"},
            {"japanantivehicleinfantry", "jutankb"},
            {"japanantistructureship", "jushogu"},
    };

    /** Selection voice: units say "VoiSelect", structures only "select". */
    private static final String[] ACT_SELECT = {"voiselect", "selecta", "select"};

    /** Attack acknowledgement, played sparsely so a squad does not shout. */
    private static final String[] ACT_ATTACK = {"voiattack", "voiatt"};

    /** Death: infantry cry out, structures collapse. */
    private static final String[] ACT_DIE = {"voidie", "diea", "die"};

    /** Weapon reports, in the order a caller should prefer them. No bare
     * "fire": it would match a voice line such as "VoiDieFirea". */
    private static final String[] ACT_FIRE = {
            "cannon", "weafire", "wea1fire", "weapfire",
            "mgfire", "rocketfire", "torpedofire", "beamend"};

    /** One audio stem: the two-letter prefix, the name abbreviation, and the
     * sound ids that belong to it grouped by action string. */
    private static final class Stem {
        final String key;               // lowercase, e.g. "suhammer"
        final char side;                // 'a' | 's' | 'j'
        final String namePart;          // lowercase, e.g. "hammer"
        final Map<String, List<Integer>> actions = new LinkedHashMap<>();

        Stem(String key) {
            this.key = key;
            this.side = key.charAt(0);
            this.namePart = key.length() > 2 ? key.substring(2) : "";
        }

        void add(String action, int id) {
            actions.computeIfAbsent(action, k -> new ArrayList<>()).add(id);
        }

        /** Ids for the first action fragment this stem actually has. */
        List<Integer> idsFor(String[] fragments) {
            for (String frag : fragments) {
                for (Map.Entry<String, List<Integer>> e : actions.entrySet()) {
                    if (e.getKey().contains(frag)) return e.getValue();
                }
            }
            return null;
        }
    }

    private final SoundPool pool;
    private final Random rnd = new Random(20261208L);

    /** Lowercase stem -> its sounds, for prefix search. */
    private final Map<String, Stem> stems = new LinkedHashMap<>();

    /** Ids the pool has finished decoding; playing before this is a no-op. */
    private final Set<Integer> readyIds =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private final Map<String, Long> lastAt = new HashMap<>();
    private long lastEvaAt;

    private long budgetSecond;
    private int budgetLeft;

    /** Distinct resolution outcomes already logged; keeps logcat readable while
     * still showing every type/action pair once. */
    private final Set<String> resolveSeen = new java.util.HashSet<>();
    private int loadFailures;
    private int playRejected;
    private boolean playConfirmed;

    private Sfx() {
        pool = new SoundPool.Builder()
                .setMaxStreams(12)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .build();
        pool.setOnLoadCompleteListener((p, id, status) -> {
            if (status == 0) {
                readyIds.add(id);
            } else if (++loadFailures <= 5) {
                Log.w(TAG, "sfx: decode failed for id " + id + " status " + status);
            }
        });
    }

    /** Scans the sfx directory and loads every WAV in it. Returns null when the
     * folder is absent, which keeps the rest of the port unchanged. */
    static Sfx load(Context context) {
        File dir = new File(context.getExternalFilesDir(null), "sfx");
        File[] files = dir.listFiles((d, n) -> n.toLowerCase(Locale.US).endsWith(".wav"));
        if (files == null || files.length == 0) {
            Log.i(TAG, "sfx: no WAVs in " + dir + ", running silent");
            return null;
        }
        Sfx sfx = new Sfx();
        for (File f : files) {
            final String name = f.getName().substring(0, f.getName().length() - 4)
                    .toLowerCase(Locale.US);
            final int id = sfx.pool.load(f.getAbsolutePath(), 1);
            sfx.remember(name, id);
        }
        int aliased = 0;
        for (String[] a : ROLE_ALIAS) {
            if (sfx.stems.containsKey(a[1])) ++aliased;
        }
        Log.i(TAG, String.format(Locale.US,
                "sfx: loading %d sounds, %d stems, %d/%d role aliases from %s",
                files.length, sfx.stems.size(), aliased, ROLE_ALIAS.length,
                dir.getAbsolutePath()));
        return sfx;
    }

    private void remember(String key, int id) {
        int us = key.indexOf('_');
        if (us <= 0) return;
        final String stemKey = key.substring(0, us);
        Stem stem = stems.get(stemKey);
        if (stem == null) {
            stem = new Stem(stemKey);
            stems.put(stemKey, stem);
        }
        stem.add(key.substring(us + 1), id);
    }

    /** Selection voice for a type. */
    void selectVoice(String type, float gain) {
        playAny(type, ACT_SELECT, gain);
    }

    /** Attack acknowledgement, quieter and rarer than the weapon report. */
    void attackVoice(String type, float gain) {
        playAny(type, ACT_ATTACK, gain * 0.7f);
    }

    /** Death cry or structure collapse. */
    void die(String type, float gain) {
        playAny(type, ACT_DIE, gain);
    }

    /**
     * Weapon report. {@code preferred} is tried first so a machine gun and a
     * tank cannon do not share a sound; when the unit ships no report for that
     * weapon the remaining fragments in {@link #ACT_FIRE} are tried in order.
     */
    void fire(String type, String preferred, float gain) {
        String[] frags = preferred == null ? ACT_FIRE : new String[ACT_FIRE.length + 1];
        if (preferred != null) {
            frags[0] = preferred;
            System.arraycopy(ACT_FIRE, 0, frags, 1, ACT_FIRE.length);
        }
        playAny(type, frags, gain);
    }

    /**
     * Speak an EVA line for a faction. {@code event} is the lowercase retail
     * suffix, e.g. "concomplete" or "baseundattack". Broadcasts deliberately
     * bypass the per-second shot budget: a busy battle must not cut the
     * announcement off, and the 2.5 s gap already stops lines overlapping.
     */
    void eva(int team, String event) {
        if (event == null || team < 0 || team >= EVA_PREFIX.length) return;
        final String prefix = EVA_PREFIX[team];
        final Stem stem = stems.get(prefix);
        if (stem == null) return;
        final String ev = event.toLowerCase(Locale.US);
        final List<Integer> ids = stem.idsFor(new String[]{ev});
        if (ids == null || ids.isEmpty()) return;
        final long now = System.currentTimeMillis();
        if (now - lastEvaAt < EVA_GAP_MS) return;
        final int id = ids.get(rnd.nextInt(ids.size()));
        if (id <= 0 || !readyIds.contains(id)) return;
        lastEvaAt = now;
        pool.play(id, MASTER, MASTER, 1, 0, 1f);
        if (resolveSeen.add("eva|" + prefix + "|" + ev)) {
            Log.i(TAG, "sfx: eva " + prefix + "|" + ev + " playing");
        }
    }

    private void playAny(String type, String[] fragments, float gain) {
        if (type == null || gain <= 0.02f) return;
        final String tag = type + "|" + fragments[0];
        for (Stem stem : candidates(type)) {
            List<Integer> ids = stem.idsFor(fragments);
            if (ids == null || ids.isEmpty()) continue;
            if (resolveSeen.add(tag)) {
                Log.i(TAG, "sfx: " + tag + " -> " + stem.key + " x" + ids.size());
            }
            playId(ids.get(rnd.nextInt(ids.size())), stem.key + "|" + fragments[0], gain);
            return;
        }
        if (resolveSeen.add(tag)) Log.i(TAG, "sfx: " + tag + " -> none");
    }

    /**
     * Stems that could belong to a type, longest name first so the exact
     * spelling wins over a truncated one. The role alias contributes its stem
     * even though the type name does not contain it.
     */
    private List<Stem> candidates(String type) {
        final char side;
        final String tail;
        if (type.startsWith("Allied")) {
            side = 'a';
            tail = type.substring(6);
        } else if (type.startsWith("Soviet")) {
            side = 's';
            tail = type.substring(6);
        } else if (type.startsWith("Japan")) {
            side = 'j';
            tail = type.substring(5);
        } else {
            return java.util.Collections.emptyList();
        }
        final String low = tail.toLowerCase(Locale.US);
        final List<Stem> out = new ArrayList<>(4);
        final String full = type.toLowerCase(Locale.US);
        for (String[] a : ROLE_ALIAS) {
            if (!a[0].equals(full)) continue;
            // The alias names the unit, and retail spells that unit under more
            // than one stem ("SUHamme" for voice, "SUHammer" for the cannon),
            // so take every stem sharing the first six letters.
            final String trunk = a[1].length() > 6 ? a[1].substring(0, 6) : a[1];
            for (Stem s : stems.values()) {
                if (s.key.startsWith(trunk)) out.add(s);
            }
            break;
        }
        for (Stem s : stems.values()) {
            if (s.side != side || s.namePart.isEmpty()) continue;
            if (low.startsWith(s.namePart)) out.add(s);
        }
        out.sort((a, b) -> b.namePart.length() - a.namePart.length());
        return out;
    }

    private void playId(int id, String key, float gain) {
        if (id <= 0 || !readyIds.contains(id)) return;
        final long now = System.currentTimeMillis();
        Long prev = lastAt.get(key);
        if (prev != null && now - prev < SAME_SOUND_MS) return;

        final long second = now / 1000L;
        if (second != budgetSecond) {
            budgetSecond = second;
            budgetLeft = SHOTS_PER_SECOND;
        }
        if (budgetLeft <= 0) return;
        --budgetLeft;
        lastAt.put(key, now);

        final int stream = pool.play(id, MASTER * gain, MASTER * gain, 1, 0, 1f);
        if (stream == 0) {
            if (playRejected++ < 3) Log.w(TAG, "sfx: play rejected for " + key);
        } else if (!playConfirmed) {
            playConfirmed = true;
            Log.i(TAG, "sfx: first stream playing (" + key + ")");
        }
    }
    /** Distance attenuation for a world position, given the camera target and
     * view span. Quiet past the far edge rather than fading to nothing, since a
     * battle off-screen is still information. */
    static float gainAt(float x, float z, float cx, float cz, float span) {
        final float dx = x - cx;
        final float dz = z - cz;
        final float d = (float) Math.sqrt(dx * dx + dz * dz) / Math.max(span, 0.001f);
        if (d <= 0.25f) return 1f;
        if (d >= 2.5f) return 0.08f;
        return 1f - 0.92f * (d - 0.25f) / 2.25f;
    }

    void close() {
        pool.release();
    }
}
