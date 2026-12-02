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
 * The commander-power strip on the left edge: four square buttons per side,
 * each carrying its retail tile, its recharge time along the foot and a
 * countdown mask while it charges.
 *
 * <p>The four powers are not the same across sides - that is the point of the
 * retail design, and it is why the table below is keyed by side rather than
 * being one shared list. Effects live in {@code TerrainViewerActivity}; this
 * view owns presentation, the cost gate and the cooldown bookkeeping only.
 *
 * <p>Recharge and radius are not hand-tuned: {@code assets/power_defs.json}
 * carries the values decoded out of the {@code SpecialPowerTemplate} records
 * (see {@code tools/power_defs.py}), so this strip runs at the retail cadence.
 */
final class AbilityBar extends LinearLayout {

    /** The player picked an ability; the next tap on the map is its target. */
    interface Listener {
        void onArm(int index);
    }

    static final int KIND_DROP = 0;      // deliver troops to a point
    static final int KIND_STRIKE = 1;    // damage hostiles in a radius
    static final int KIND_FREEZE = 2;    // stall hostiles in a radius
    static final int KIND_SHIELD = 3;    // temporary invulnerability, own side
    static final int KIND_HEAL = 4;      // repair own units/structures

    /** One commander power, as the retail data describes it. */
    static final class Power {
        final String tile;      // key into power_tiles.json
        final String name;      // sidebar label
        int cost;               // credits; retail player powers are free
        long cd;                // recharge, ms - filled in from the asset
        final int kind;
        float radius;           // effect radius in METRES, converted at cast
        final float amount;     // damage for strikes, HP for repairs
        final float seconds;    // freeze / shield duration

        Power(String tile, String name, int cost, long cd, int kind,
              float radius, float amount, float seconds) {
            this.tile = tile;
            this.name = name;
            this.cost = cost;
            this.cd = cd;
            this.kind = kind;
            this.radius = radius;
            this.amount = amount;
            this.seconds = seconds;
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
            new Power("chrono", "时空屏障", 0, 180_000L, KIND_SHIELD,
                    100f, 0f, 15f),
    };

    private static final Power[] SOVIET = {
            new Power("orbital", "轨道空降", 0, 180_000L, KIND_DROP, 0f, 0f, 0f),
            new Power("ironcurtain", "铁幕", 0, 180_000L, KIND_SHIELD,
                    100f, 0f, 18f),
            new Power("magnetic", "磁力卫星", 0, 120_000L, KIND_FREEZE,
                    50f, 0f, 12f),
            new Power("vacuum", "真空弹", 0, 360_000L, KIND_STRIKE,
                    200f, 600f, 0f),
    };

    private static final Power[] JAPAN = {
            new Power("balloon", "气球炸弹", 0, 150_000L, KIND_STRIKE,
                    100f, 260f, 0f),
            new Power("final", "最终中队", 0, 120_000L, KIND_STRIKE,
                    100f, 520f, 0f),
            new Power("emperor", "天皇之怒", 0, 120_000L, KIND_SHIELD,
                    100f, 0f, 15f),
            new Power("nano", "纳米虫群", 0, 180_000L, KIND_HEAL,
                    200f, 500f, 0f),
    };

    private static final int SIZE_DP = 40;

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

    private final ImageView[] icons = new ImageView[4];
    private final TextView[] costLabels = new TextView[4];
    private final TextView[] masks = new TextView[4];
    private final View[] frames = new View[4];
    private final long[] readyAt = new long[4];

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Listener listener;
    private int armed = -1;
    private String side = "allied";
    private Power[] table = ALLIED;

    AbilityBar(Context context) {
        super(context);
        setOrientation(VERTICAL);
        IconSheets.load(context);
        loadDefs(context);
        table = powersFor(side);
        for (int i = 0; i < table.length; ++i) {
            addView(buildCell(i));
            if (i + 1 < table.length) {
                final View gap = new View(context);
                final LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                        dp(SIZE_DP), dp(4));
                addView(gap, gp);
            }
        }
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
                dp(38), dp(38));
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

        cell.setOnClickListener(v -> tap(index));
        cell.setLayoutParams(new LinearLayout.LayoutParams(
                dp(SIZE_DP), dp(SIZE_DP)));
        return cell;
    }

    /** Repaints the whole strip for the open side. */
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
        for (int i = 0; i < table.length; ++i) {
            icons[i].setImageBitmap(IconSheets.power(getContext(), table[i].tile));
            // Foot strip: the retail recharge, not a price. A player power
            // costs no credits - the timer is the whole cost.
            costLabels[i].setText(clock(table[i].cd));
        }
        refreshFrames();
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
        final long left = readyAt[index] - System.currentTimeMillis();
        if (left > 0) {
            toast("冷却中 " + Math.max(1, left / 1000) + "s");
            return;
        }
        if (Economy.get() < p.cost) {
            toast("资金不足 " + p.name);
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

    private void refreshMasks() {
        final long now = System.currentTimeMillis();
        for (int i = 0; i < table.length; ++i) {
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
