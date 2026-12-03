package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.qzrsa.ra3port.Economy;

import java.util.Locale;

/**
 * The commander-power strip on the left edge: one square button per protocol,
 * each carrying its retail tile, its recharge time along the foot and a
 * countdown mask while it charges.
 *
 * <p>The three protocol trees are not parallel lists with different names -
 * they are genuinely different trees. The Allies field five powers (a
 * paradrop, a dive-bomber strike, a cryo satellite, a chrono rift and the
 * Proton Collider), the Soviets six (orbital refuse, the magnetic satellite,
 * a singularity, a desolator bomb, the Iron Curtain and the Vacuum Imploder),
 * the Empire five (balloon bombs, the final squadron, the Emperor's Resolve,
 * the Psionic Decimator and the Nanoswarm Hive). That is why the tables below
 * have different lengths and why the strip is rebuilt from the table rather
 * than from a fixed slot count.
 *
 * <p>Recharge and radius are not hand-tuned: {@code assets/power_defs.json}
 * carries the values decoded out of the {@code SpecialPowerTemplate} records
 * (see {@code tools/power_defs.py}), so this strip runs at the retail cadence.
 *
 * <p>The strip belongs to the player's faction ({@code Player.side()}), not to
 * the open build tab, and five of the sixteen powers are the click of a
 * superweapon building: until that building stands for the player's team the
 * tile is drawn dark with "需铁幕" (or similar) along its foot.
 *
 * <p>Nesting order is the retail one. A protocol is cleared by rank before the
 * structure is even looked at - the commander earns one 防备点数 per rank and
 * spends one per node, top of the tree first - so a fresh commander sees the
 * first tile live and the rest dark with "需2级".."需6级". The superweapon
 * building is the second gate on the deepest tiles, exactly as in the game.
 */
final class AbilityBar extends LinearLayout {

    /** The player picked an ability; the next tap on the map is its target. */
    interface Listener {
        void onArm(int index);

        /**
         * A tap that went nowhere: still charging, no superweapon, no money.
         * The host prints the reason in its status strip, which - unlike a
         * toast - survives a screencap and stays readable.
         */
        default void onRefused(String reason) {
        }
    }

    /**
     * Asks the world whether a structure is standing for a team. Kept as a
     * callback rather than a renderer field so the strip stays a plain view
     * with no GL state of its own.
     */
    interface Gate {
        boolean standing(String type, int team);
    }

    static final int KIND_DROP = 0;      // deliver troops to a point
    static final int KIND_STRIKE = 1;    // damage hostiles in a radius
    static final int KIND_FREEZE = 2;    // stall hostiles in a radius
    static final int KIND_SHIELD = 3;    // temporary invulnerability, own side
    static final int KIND_HEAL = 4;      // repair own units/structures
    static final int KIND_WARP = 5;      // teleport own selection to a point
    static final int KIND_PULL = 6;      // drag hostiles toward a point
    static final int KIND_DOT = 7;       // leave a damaging field behind

    /** One commander power, as the retail data describes it. */
    static final class Power {
        final String tile;      // key into power_tiles.json
        final String name;      // sidebar label
        int cost;               // credits; retail player powers are free
        long cd;                // recharge, ms - filled in from the asset
        final int kind;
        float radius;           // effect radius in METRES, converted at cast
        final float amount;     // damage for strikes, HP for repairs
        final float seconds;    // freeze / shield / field duration
        /** Structure that must stand before this power unlocks, or null. */
        String requires;
        /** Two- or three-character stand-in for the foot strip ("需铁幕"). */
        String needs;

        Power(String tile, String name, int cost, long cd, int kind,
              float radius, float amount, float seconds) {
            this(tile, name, cost, cd, kind, radius, amount, seconds, null, null);
        }

        Power(String tile, String name, int cost, long cd, int kind,
              float radius, float amount, float seconds,
              String requires, String needs) {
            this.tile = tile;
            this.name = name;
            this.cost = cost;
            this.cd = cd;
            this.kind = kind;
            this.radius = radius;
            this.amount = amount;
            this.seconds = seconds;
            this.requires = requires;
            this.needs = needs;
        }
    }

    /*
     * The numbers below are only the fallback: `assets/power_defs.json` (built
     * by tools/power_defs.py out of the SpecialPowerTemplate payloads) carries
     * the retail recharge in seconds and the effect radius in metres, and
     * replaces both at load. Costs are 0 because a retail player power costs no
     * credits - the money gate is the superweapon structure, not the cast.
     *
     * Radii in the table are metres: the renderer already knows how many world
     * units a metre is (`modelScale`), so a power keeps its real footprint on
     * any map size instead of a hardcoded slice of the screen.
     */
    private static final Power[] ALLIED = {
            new Power("paradrop", "空降", 0, 120_000L, KIND_DROP, 0f, 0f, 0f),
            new Power("precision", "精确打击", 0, 120_000L, KIND_STRIKE,
                    50f, 350f, 0f),
            new Power("cryo", "冷冻卫星", 0, 120_000L, KIND_FREEZE,
                    75f, 0f, 14f),
            // Chrono Rift: two-stage select/teleport in retail (the template
            // pair is ChronoRiftSelect + ChronoRiftTeleport); here one tap
            // warps whatever is selected to the marker.
            new Power("chronorift", "时空裂隙", 0, 120_000L, KIND_WARP,
                    100f, 0f, 0f),
            // The Allies' superweapon is the Proton Collider, so its click is
            // the building's own power - the structure is the gate.
            new Power("particle", "质子撞击炮", 0, 360_000L, KIND_STRIKE,
                    300f, 1400f, 0f, "alliedsuperweapon", "质子炮"),
    };

    private static final Power[] SOVIET = {
            new Power("orbital", "轨道空降", 0, 180_000L, KIND_DROP, 75f, 0f, 0f),
            new Power("magnetic", "磁力卫星", 0, 120_000L, KIND_FREEZE,
                    50f, 0f, 12f),
            // Gravity well: pulls armour off a position rather than killing it
            // outright, which is what separates it from the vacuum bomb.
            new Power("singularity", "磁力奇点", 0, 120_000L, KIND_PULL,
                    200f, 60f, 0f),
            // Desolator bomb: the field outlives the cast, so a column that
            // walks through it keeps taking damage.
            new Power("desolator", "辐射炸弹", 0, 180_000L, KIND_DOT,
                    150f, 45f, 12f),
            new Power("ironcurtain", "铁幕", 0, 180_000L, KIND_SHIELD,
                    100f, 0f, 18f, "sovietsuperweaponadvanced", "铁幕"),
            new Power("vacuum", "真空弹", 0, 360_000L, KIND_STRIKE,
                    200f, 700f, 0f, "sovietsuperweapon", "真空弹"),
    };

    private static final Power[] JAPAN = {
            new Power("balloon", "气球炸弹", 0, 150_000L, KIND_STRIKE,
                    100f, 260f, 0f),
            new Power("final", "最终中队", 0, 120_000L, KIND_STRIKE,
                    100f, 520f, 0f),
            new Power("emperor", "天皇之怒", 0, 120_000L, KIND_SHIELD,
                    100f, 0f, 15f),
            new Power("psionic", "超能波毁灭装置", 0, 360_000L, KIND_STRIKE,
                    300f, 900f, 0f, "japansuperweapon", "超能波"),
            new Power("nano", "纳米虫群", 0, 180_000L, KIND_HEAL,
                    200f, 500f, 0f, "japansuperweaponadvanced", "虫巢"),
    };

    private static final int SIZE_DP = 36;

    /** Retail recharge (seconds) and radius (metres), keyed by role. */
    private static boolean defsLoaded;
    private static final java.util.Map<String, float[]> DEFS =
            new java.util.HashMap<>();

    /**
     * Folds {@code assets/power_defs.json} into the three tables. Built by
     * {@code tools/power_defs.py} from the SpecialPowerTemplate payloads: the
     * recharge is the struct's ReloadTime, the radius its effect radius. The
     * baked numbers above stay as the fallback when the asset is missing.
     */
    private static synchronized void loadDefs(android.content.Context c) {
        if (defsLoaded) return;
        defsLoaded = true;
        try (java.io.InputStream in = c.getAssets().open("power_defs.json")) {
            final java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream();
            final byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            final org.json.JSONObject j =
                    new org.json.JSONObject(out.toString("UTF-8"));
            final java.util.Iterator<String> it = j.keys();
            while (it.hasNext()) {
                final String key = it.next();
                final org.json.JSONObject e = j.getJSONObject(key);
                DEFS.put(key, new float[]{(float) e.optDouble("reload", 0d),
                        (float) e.optDouble("radius", 0d)});
            }
            for (Power[] table : new Power[][]{ALLIED, SOVIET, JAPAN}) {
                for (Power p : table) {
                    final float[] d = DEFS.get(p.tile);
                    if (d == null) continue;
                    if (d[0] > 0f) p.cd = Math.round(d[0] * 1000f);
                    if (d[1] > 0f) p.radius = d[1];
                }
            }
        } catch (Exception e) {
            // No asset: the fallback table already carries a sane cadence.
        }
    }

    /** 120000 ms -> "2:00": the recharge, as the retail button foot shows it. */
    private static String clock(long ms) {
        final long s = Math.max(0L, (ms + 999L) / 1000L);
        return String.format(Locale.US, "%d:%02d", s / 60L, s % 60L);
    }

    /** Largest protocol tree of the three (the Soviets field six). */
    private static final int MAX_POWERS = 6;

    private final ImageView[] icons = new ImageView[MAX_POWERS];
    private final TextView[] costLabels = new TextView[MAX_POWERS];
    private final TextView[] masks = new TextView[MAX_POWERS];
    private final View[] frames = new View[MAX_POWERS];
    private final View[] cells = new View[MAX_POWERS];
    private final long[] readyAt = new long[MAX_POWERS];

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Listener listener;
    private Gate gate;
    private int armed = -1;
    /**
     * Lobby rule "超级武器". Off means the four superweapon-tied protocols are
     * not castable at all, which is what retail's switch does - the strip keeps
     * the tiles visible and dark with 禁用 on the foot, so the player can see
     * the rule rather than wonder where a power went.
     */
    private boolean superweaponsAllowed = true;
    private String side = "allied";
    private Power[] table = ALLIED;
    private TextView header;

    AbilityBar(Context context) {
        super(context);
        setOrientation(VERTICAL);
        IconSheets.load(context);
        loadDefs(context);
        table = powersFor(side);
        // Header: how many protocols the commander's rank has cleared, over
        // how many the tree holds. Read from Rank, so it is the same number the
        // gates below use - not a second, drifting counter.
        header = new TextView(context);
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        header.setGravity(Gravity.CENTER);
        header.setTypeface(null, android.graphics.Typeface.BOLD);
        header.setTextColor(HudSkin.BRASS_LIT);
        header.setBackgroundColor(0xC4080A06);
        addView(header, new LinearLayout.LayoutParams(
                dp(SIZE_DP), dp(11)));
        // One cell per slot the largest tree needs; a shorter tree hides the
        // surplus (GONE costs no layout space), so switching side never has to
        // rebuild the view tree.
        for (int i = 0; i < MAX_POWERS; ++i) addView(buildCell(i));
        setSide(side);
        handler.postDelayed(ticker, 250);
    }

    static Power[] powersFor(String id) {
        if ("soviet".equals(id)) return SOVIET;
        if ("japan".equals(id)) return JAPAN;
        return ALLIED;
    }

    int count() {
        return table.length;
    }

    Power power(int index) {
        if (index < 0 || index >= table.length) return null;
        return table[index];
    }

    private View buildCell(final int index) {
        final FrameLayout cell = new FrameLayout(getContext());
        cell.setBackground(HudSkin.button(dp(SIZE_DP), dp(SIZE_DP),
                getResources().getDisplayMetrics().density, 0));

        final ImageView icon = new ImageView(getContext());
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        final FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                dp(SIZE_DP - 2), dp(SIZE_DP - 2));
        ip.gravity = Gravity.CENTER;
        cell.addView(icon, ip);
        icons[index] = icon;

        // Cost along the foot, on a dark strip like the build tiles.
        final TextView cost = new TextView(getContext());
        cost.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        cost.setGravity(Gravity.CENTER);
        cost.setTypeface(null, android.graphics.Typeface.BOLD);
        cost.setTextColor(HudSkin.BRASS_LIT);
        cost.setBackgroundColor(0xC4080A06);
        final FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(10));
        cp.gravity = Gravity.BOTTOM;
        cell.addView(cost, cp);
        costLabels[index] = cost;

        // Cooldown mask: covers the tile and counts the seconds down.
        final TextView mask = new TextView(getContext());
        mask.setGravity(Gravity.CENTER);
        mask.setTextColor(0xFFFFE9AE);
        mask.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mask.setTypeface(null, android.graphics.Typeface.BOLD);
        mask.setBackgroundColor(0x99000000);
        mask.setVisibility(View.GONE);
        cell.addView(mask, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        masks[index] = mask;

        // Armed marker: a gold ring the button wears until a target is tapped.
        final View frame = new View(getContext());
        frame.setVisibility(View.GONE);
        cell.addView(frame, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        frames[index] = frame;

        cells[index] = cell;
        cell.setOnClickListener(v -> tap(index));
        // The gap lives in the cell's own margin so hiding a surplus slot for
        // a shorter protocol tree also hides its spacing.
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(SIZE_DP), dp(SIZE_DP));
        lp.bottomMargin = index + 1 < MAX_POWERS ? dp(4) : 0;
        cell.setLayoutParams(lp);
        return cell;
    }

    /**
     * Repaints the whole strip for one side. Called with the player's faction,
     * not with whichever build tab happens to be open: the retail strip is a
     * property of the commander, not of the shop page.
     */
    void setSide(String id) {
        if (id == null) return;
        final boolean changed = !id.equals(side);
        side = id;
        table = powersFor(id);
        // Cooldowns belong to the power that was cast, not to the slot, so a
        // side switch starts from ready rather than inheriting a timer.
        if (changed) {
            for (int i = 0; i < readyAt.length; ++i) readyAt[i] = 0L;
            armed = -1;
        }
        for (int i = 0; i < MAX_POWERS; ++i) {
            // The three trees have different lengths (5 / 6 / 5), so the
            // surplus slots simply disappear rather than sitting empty.
            final boolean used = i < table.length;
            cells[i].setVisibility(used ? View.VISIBLE : View.GONE);
            if (used) {
                icons[i].setImageBitmap(IconSheets.power(getContext(),
                        table[i].tile));
            }
        }
        refreshFrames();
        // Owns the foot strip too: recharge normally, "需<building>" when the
        // superweapon is missing.
        refreshMasks();
    }

    String side() {
        return side;
    }

    /**
     * Infantry a paradrop can deliver, own side first and then the others:
     * a campaign model pack often carries only one side's soldiers, and a drop
     * that lands nothing because the mesh is missing is worse than a drop of
     * the local garrison's type.
     */
    static String[] paraCandidates(String side) {
        if ("soviet".equals(side)) {
            return new String[]{"sovietantiinfantryinfantry", "sovietantivehicleinfantry",
                    "sovietscoutinfantry", "sovietengineer",
                    "alliedantiinfantryinfantry", "japanantiinfantryinfantry"};
        }
        if ("japan".equals(side)) {
            return new String[]{"japanantiinfantryinfantry", "japanantivehicleinfantry",
                    "japanscoutinfantry", "japanengineer",
                    "alliedantiinfantryinfantry", "sovietantiinfantryinfantry"};
        }
        return new String[]{"alliedantiinfantryinfantry", "alliedantivehicleinfantry",
                "alliedscoutinfantry", "alliedengineer",
                "sovietantiinfantryinfantry", "japanantiinfantryinfantry"};
    }

    static String paraUnit(String side) {
        if ("soviet".equals(side)) return "sovietantiinfantryinfantry";
        if ("japan".equals(side)) return "japanantiinfantryinfantry";
        return "alliedantiinfantryinfantry";
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setGate(Gate g) {
        gate = g;
        refreshMasks();
    }

    /** Repaints the gates on demand (a rank jump, a side switch from a test). */
    void refresh() {
        refreshFrames();
        refreshMasks();
    }

    /**
     * Debug only ({@code --es gatetype alliedbarracks}): points one slot's
     * superweapon requirement at another structure type.
     *
     * <p>The gate itself cannot be exercised on the tutorial map - its model
     * pack carries the barracks and the war factory but not the superweapon -
     * so this hook swaps in a building the map can actually draw. It changes
     * nothing about the check being tested: the tile flips between "需…" and
     * its recharge the moment that building is built or sold.
     */
    void debugRequire(int index, String type) {
        final Power p = power(index);
        if (p == null || type == null || type.isEmpty()) return;
        p.requires = type.toLowerCase(java.util.Locale.US);
        p.needs = com.qzrsa.ra3port.GameData.display(p.requires);
        if (p.needs != null && p.needs.length() > 3) {
            p.needs = p.needs.substring(0, 2);
        }
        refreshMasks();
    }

    /**
     * True when the power is still waiting on its superweapon. A missing gate
     * counts as unlocked: the strip is usable standalone (the icon gallery,
     * a preview harness) and refusing every cast there would be worse.
     */
    private boolean locked(int index) {
        final Power p = index >= 0 && index < table.length ? table[index] : null;
        if (p == null || p.requires == null) return false;
        // A match that turned superweapons off has no gate to satisfy: the
        // power is out for the whole match, even if the building stands.
        if (!superweaponsAllowed) return true;
        return gate != null && !gate.standing(p.requires, com.qzrsa.ra3port.Player.team());
    }

    /** Lobby rule "超级武器"; repaints the strip so the change is immediate. */
    void setSuperweaponsAllowed(boolean on) {
        superweaponsAllowed = on;
        refresh();
    }

    /**
     * Rank the slot needs before its protocol is cleared for use.
     *
     * <p>Retail hands out one 防备点数 per rank and charges one per protocol,
     * and the tree must be worked top-down ("若要使用列表较下方的协议，你必须
     * 先使用上方的协议"). Our strip is that tree flattened into one column, so
     * slot {@code i} is the {@code i+1}-th node and is cleared at rank
     * {@code i+1}: the first protocol is live from the start, the sixth needs
     * the sixth rank - which is also the deepest tree in the game, so the
     * ladder and the strip run out together.
     */
    static int requiredRank(int index) {
        return index + 1;
    }

    /** True while the commander has not ranked up to this slot's protocol. */
    private boolean rankLocked(int index) {
        return com.qzrsa.ra3port.Rank.level() < requiredRank(index);
    }

    /**
     * Why the power cannot be cast right now, as a line for the status strip,
     * or null when it can. Checked again at release time because the arming
     * ring stays on while the player pans the camera.
     */
    String blockedReason(int index) {
        final Power p = power(index);
        if (p == null) return null;
        if (rankLocked(index)) {
            return "军衔不足：" + p.name + " 需 " + requiredRank(index)
                    + " 级（当前 " + com.qzrsa.ra3port.Rank.level() + " 级）";
        }
        if (locked(index)) {
            return superweaponsAllowed
                    ? "需先建造 " + com.qzrsa.ra3port.GameData.display(p.requires)
                    : "本局禁用超级武器：" + p.name;
        }
        final long left = readyAt[index] - System.currentTimeMillis();
        if (left > 0) return "冷却中 " + Math.max(1, left / 1000) + "s";
        if (com.qzrsa.ra3port.Economy.get() < p.cost) return "资金不足 " + p.name;
        return null;
    }

    /** Index the player armed, or -1. */
    int armed() {
        return armed;
    }

    void clearArmed() {
        armed = -1;
        refreshFrames();
    }

    /**
     * Pays for and starts the cooldown of one ability. Called once the target
     * has been placed; returns false when the money went away in the meantime.
     */
    boolean fire(int index) {
        if (index < 0 || index >= table.length) return false;
        if (rankLocked(index)) return false;
        if (locked(index)) return false;
        if (!Economy.spend(table[index].cost)) return false;
        readyAt[index] = System.currentTimeMillis() + table[index].cd;
        armed = -1;
        refreshFrames();
        refreshMasks();
        return true;
    }

    void dispose() {
        handler.removeCallbacksAndMessages(null);
    }

    private void tap(int index) {
        final Power p = power(index);
        if (p == null) return;
        if (armed == index) {
            clearArmed();
            return;
        }
        final String why = blockedReason(index);
        if (why != null) {
            toast(why);
            if (listener != null) listener.onRefused(why);
            return;
        }
        armed = index;
        refreshFrames();
        if (listener != null) listener.onArm(index);
    }

    private void refreshFrames() {
        for (int i = 0; i < frames.length; ++i) {
            final boolean on = i == armed;
            frames[i].setVisibility(on ? View.VISIBLE : View.GONE);
            if (on) {
                final GradientDrawable ring = new GradientDrawable();
                ring.setShape(GradientDrawable.RECTANGLE);
                ring.setCornerRadius(dp(3));
                ring.setStroke(Math.max(2, dp(2)), 0xFFFFD873);
                frames[i].setBackground(ring);
            }
        }
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshMasks();
            handler.postDelayed(this, 250);
        }
    };

    /**
     * Repaints the countdown mask and the foot strip. Runs four times a second
     * so a superweapon going up (or being sold) flips the gate within a blink
     * without the renderer having to call back into the UI.
     */
    private void refreshMasks() {
        final long now = System.currentTimeMillis();
        int cleared = 0;
        for (int i = 0; i < table.length; ++i) {
            if (!rankLocked(i)) ++cleared;
        }
        if (header != null) {
            header.setText("协议 " + cleared + "/" + table.length);
        }
        for (int i = 0; i < table.length; ++i) {
            if (rankLocked(i)) {
                // Not yet cleared by rank: "需4级". The tile is dark and the
                // foot names the rank, so the strip reads as a ladder instead
                // of a row of identical buttons.
                masks[i].setVisibility(View.GONE);
                icons[i].setAlpha(0.26f);
                costLabels[i].setText("需" + requiredRank(i) + "级");
                costLabels[i].setTextColor(0xFFB08878);
                if (armed == i) clearArmed();
                continue;
            }
            if (locked(i)) {
                // Dark tile, foot names the missing building: "需铁幕". The
                // cooldown is irrelevant while locked, so no mask - a 0:00
                // ring over a locked tile reads as "ready".
                masks[i].setVisibility(View.GONE);
                icons[i].setAlpha(0.26f);
                costLabels[i].setText(superweaponsAllowed
                        ? "需" + table[i].needs : "禁用");
                costLabels[i].setTextColor(0xFFB08878);
                if (armed == i) clearArmed();
                continue;
            }
            costLabels[i].setText(clock(table[i].cd));
            costLabels[i].setTextColor(HudSkin.BRASS_LIT);
            final long left = readyAt[i] - now;
            if (left > 0) {
                masks[i].setVisibility(View.VISIBLE);
                masks[i].setText(clock(left));
                icons[i].setAlpha(0.55f);
            } else {
                masks[i].setVisibility(View.GONE);
                icons[i].setAlpha(1f);
            }
        }
    }

    private void toast(String text) {
        final android.widget.Toast t = android.widget.Toast.makeText(getContext(),
                text, android.widget.Toast.LENGTH_SHORT);
        t.setGravity(Gravity.CENTER, 0, dp(60));
        t.show();
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
