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
 * each carrying its retail tile, its credit cost and a cooldown mask.
 *
 * <p>The four powers are not the same across sides - that is the point of the
 * retail design, and it is why the table below is keyed by side rather than
 * being one shared list. Effects live in {@code TerrainViewerActivity}; this
 * view owns presentation, the cost gate and the cooldown bookkeeping only.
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

    /** One commander power, as the retail data would describe it. */
    static final class Power {
        final String tile;      // key into power_tiles.json
        final String name;      // sidebar label
        final int cost;
        final long cd;
        final int kind;
        final float radius;     // world units, same scale as weapon ranges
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
     * Costs and cooldowns follow the retail cadence bands ($400-1000, 45-100s)
     * rather than the exact SuperweaponTemplate payloads, which are not
     * decoded yet. Radii are in world units: 0.10 is about one structure wide.
     */
    private static final Power[] ALLIED = {
            new Power("paradrop", "空降", 500, 60_000L, KIND_DROP, 0f, 0f, 0f),
            new Power("precision", "精确打击", 700, 75_000L, KIND_STRIKE,
                    0.10f, 350f, 0f),
            new Power("cryo", "冷冻卫星", 600, 80_000L, KIND_FREEZE,
                    0.18f, 0f, 14f),
            new Power("chrono", "时空屏障", 800, 90_000L, KIND_SHIELD,
                    0.16f, 0f, 15f),
    };

    private static final Power[] SOVIET = {
            new Power("orbital", "轨道空降", 550, 70_000L, KIND_DROP, 0f, 0f, 0f),
            new Power("ironcurtain", "铁幕", 700, 85_000L, KIND_SHIELD,
                    0.16f, 0f, 18f),
            new Power("magnetic", "磁力卫星", 650, 80_000L, KIND_FREEZE,
                    0.20f, 0f, 12f),
            new Power("vacuum", "真空弹", 900, 100_000L, KIND_STRIKE,
                    0.13f, 600f, 0f),
    };

    private static final Power[] JAPAN = {
            new Power("balloon", "气球炸弹", 450, 55_000L, KIND_STRIKE,
                    0.11f, 260f, 0f),
            new Power("final", "最终中队", 800, 90_000L, KIND_STRIKE,
                    0.12f, 520f, 0f),
            new Power("emperor", "天皇之怒", 700, 85_000L, KIND_SHIELD,
                    0.16f, 0f, 15f),
            new Power("nano", "纳米虫群", 500, 60_000L, KIND_HEAL,
                    0.16f, 500f, 0f),
    };

    private static final int SIZE_DP = 40;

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
            costLabels[i].setText(String.format(Locale.US, "$%d", table[i].cost));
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
                masks[i].setText(String.format(Locale.US, "%d", (left + 999) / 1000));
                icons[i].setAlpha(0.55f);
            } else {
                masks[i].setVisibility(View.GONE);
                icons[i].setAlpha(1f);
            }
            final boolean poor = Economy.get() < table[i].cost;
            costLabels[i].setTextColor(poor ? 0xFFB08878 : HudSkin.BRASS_LIT);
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
