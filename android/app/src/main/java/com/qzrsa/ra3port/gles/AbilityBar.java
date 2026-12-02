package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Bitmap;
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
 * The commander-power strip: three square buttons stacked on the left edge,
 * each carrying a retail tile, its credit cost and a cooldown mask.
 *
 * <p>The abilities themselves live in {@code TerrainViewerActivity} - this view
 * only owns the presentation and the cooldown/money bookkeeping, so the effects
 * can be swapped without touching the layout.
 */
final class AbilityBar extends LinearLayout {

    /** The player picked an ability; the next tap on the map is its target. */
    interface Listener {
        void onArm(int index);
    }

    static final String[] NAMES = {"空降", "轰炸", "维修"};
    static final int[] COST = {500, 800, 300};
    static final long[] COOLDOWN_MS = {60_000L, 90_000L, 45_000L};
    /** Tile keys in {@code hud_tiles.png}; slot 0 uses the side's infantry cameo. */
    private static final String[] TILES = {null, "bombard", "wrench"};

    private static final int SIZE_DP = 40;

    private final ImageView[] icons = new ImageView[NAMES.length];
    private final TextView[] costLabels = new TextView[NAMES.length];
    private final TextView[] masks = new TextView[NAMES.length];
    private final View[] frames = new View[NAMES.length];
    private final long[] readyAt = new long[NAMES.length];

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Listener listener;
    private int armed = -1;
    private String side = "allied";

    AbilityBar(Context context) {
        super(context);
        setOrientation(VERTICAL);
        IconSheets.load(context);
        for (int i = 0; i < NAMES.length; ++i) {
            addView(buildCell(i));
            if (i + 1 < NAMES.length) {
                final View gap = new View(context);
                final LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                        dp(SIZE_DP), dp(4));
                addView(gap, gp);
            }
        }
        setSide("allied");
        handler.postDelayed(ticker, 250);
    }

    private View buildCell(final int index) {
        final FrameLayout cell = new FrameLayout(getContext());
        cell.setBackground(HudSkin.button(dp(SIZE_DP), dp(SIZE_DP),
                getResources().getDisplayMetrics().density, 0));

        final ImageView icon = new ImageView(getContext());
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // Slot 0 carries the side's rifleman cameo and is repainted by
        // setSide(); the other two are fixed retail ability tiles.
        final String tile = TILES[index];
        if (tile != null) icon.setImageBitmap(IconSheets.hud(getContext(), tile));
        final FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                dp(34), dp(34));
        ip.gravity = Gravity.CENTER;
        cell.addView(icon, ip);
        icons[index] = icon;

        // Cost along the foot, on a dark strip like the build tiles.
        final TextView cost = new TextView(getContext());
        cost.setText(String.format(Locale.US, "$%d", COST[index]));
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
        mask.setBackgroundColor(0xB3000000);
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
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(SIZE_DP), dp(SIZE_DP));
        cell.setLayoutParams(lp);
        return cell;
    }

    /** Repaints slot 0's cameo for the open side. */
    void setSide(String id) {
        if (id == null) return;
        side = id;
        icons[0].setImageBitmap(IconSheets.unit(getContext(), paraUnit(id)));
    }

    /**
     * Infantry the paradrop can deliver, own side first and then the others:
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
        if (index < 0 || index >= NAMES.length) return false;
        if (!Economy.spend(COST[index])) return false;
        readyAt[index] = System.currentTimeMillis() + COOLDOWN_MS[index];
        armed = -1;
        refreshFrames();
        refreshMasks();
        return true;
    }

    void dispose() {
        handler.removeCallbacksAndMessages(null);
    }

    private void tap(int index) {
        if (armed == index) {
            clearArmed();
            return;
        }
        final long left = readyAt[index] - System.currentTimeMillis();
        if (left > 0) {
            toast("冷却中 " + Math.max(1, left / 1000) + "s");
            return;
        }
        if (Economy.get() < COST[index]) {
            toast("资金不足 " + NAMES[index]);
            return;
        }
        armed = index;
        refreshFrames();
        if (listener != null) listener.onArm(index);
    }

    private void refreshFrames() {
        for (int i = 0; i < NAMES.length; ++i) {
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
        for (int i = 0; i < NAMES.length; ++i) {
            final long left = readyAt[i] - now;
            if (left > 0) {
                masks[i].setVisibility(View.VISIBLE);
                masks[i].setText(String.format(Locale.US, "%d", (left + 999) / 1000));
                icons[i].setAlpha(0.35f);
            } else {
                masks[i].setVisibility(View.GONE);
                icons[i].setAlpha(1f);
            }
            final boolean poor = Economy.get() < COST[i];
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
