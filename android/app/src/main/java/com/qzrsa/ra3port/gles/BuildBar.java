package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.qzrsa.ra3port.GameData;

import java.util.List;
import java.util.Locale;

/**
 * The build sidebar, driven entirely by the decoded object table.
 *
 * <p>Every button is one {@code GameObject} that carries a
 * {@code LogicCommand:Command_Construct<Type>} record, so the list is the
 * game's own buildable set - not a hand written unit roster. Cost and build
 * time are the {@code BuildCost} / {@code BuildTime} fields pinned down in
 * {@code docs/OBJECT_DEFS.md}; side and kind come from the type name.
 *
 * <p>Production runs one item at a time. When the timer expires the type is
 * handed to {@link TerrainRenderer#requestSpawn(String, int)}, which stands a real
 * mesh on the map next to the camera target. There is no ore economy yet, so
 * credits start at a fixed balance and are only ever spent.
 */
public class BuildBar extends LinearLayout {
    private static final String[] SIDES = {"allied", "soviet", "japan"};
    private static final String[] SIDE_LABELS = {"盟军", "苏联", "旭日"};
    private static final int START_CREDITS = 10000;
    private static final int TICK_MS = 100;

    private final TerrainRenderer renderer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout items;
    private final TextView creditsText;
    private final TextView status;
    private final ProgressBar progress;
    private final LinearLayout tabs;

    private String side = SIDES[0];
    private int credits = START_CREDITS;
    private String producing;
    private float produceTotal;
    private float produceLeft;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (producing == null) return;
            produceLeft -= TICK_MS / 1000f;
            if (produceLeft <= 0f) {
                final String done = producing;
                producing = null;
                produceLeft = 0f;
                progress.setProgress(0);
                // The delivery belongs to the tab it was ordered from, so a
                // Soviet unit built from the Soviet tab fights Allied ones.
                renderer.requestSpawn(done, teamOf(side));
                status.setText("已交付 " + nameOf(done) + "，右键拖动框选后点地面即可下令");
            } else {
                progress.setProgress((int) (100f * (1f - produceLeft / produceTotal)));
                status.setText(String.format(Locale.US, "生产中 %s  %.1fs",
                        nameOf(producing), produceLeft));
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    public BuildBar(Context context, TerrainRenderer renderer) {
        super(context);
        this.renderer = renderer;
        setOrientation(VERTICAL);
        setBackgroundColor(0xC8101418);
        setPadding(8, 4, 8, 6);

        final LinearLayout head = new LinearLayout(context);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        tabs = new LinearLayout(context);
        tabs.setOrientation(HORIZONTAL);
        head.addView(tabs, new LinearLayout.LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f));
        creditsText = new TextView(context);
        creditsText.setTextColor(0xffffd479);
        creditsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        head.addView(creditsText);
        addView(head, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        final HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        items = new LinearLayout(context);
        items.setOrientation(HORIZONTAL);
        scroll.addView(items, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, dp(64)));

        final LinearLayout foot = new LinearLayout(context);
        foot.setOrientation(HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        foot.addView(progress, new LinearLayout.LayoutParams(0, dp(10), 1f));
        status = new TextView(context);
        status.setTextColor(0xffc8d2dc);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        status.setPadding(dp(8), 0, 0, 0);
        foot.addView(status, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(foot, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        buildTabs();
        rebuild();
    }

    /** Side id of the active tab as the renderer's team index. */
    private static int teamOf(String id) {
        for (int i = 0; i < SIDES.length; ++i) {
            if (SIDES[i].equals(id)) return i;
        }
        return -1;
    }

    /** Display name of a type, from the table's label column. */
    private static String nameOf(String type) {
        final GameData.Row r = GameData.row(type);
        return r == null ? type : r.label;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void buildTabs() {
        tabs.removeAllViews();
        for (int i = 0; i < SIDES.length; ++i) {
            final String id = SIDES[i];
            final TextView tab = new TextView(getContext());
            tab.setText(SIDE_LABELS[i]);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(10), dp(3), dp(10), dp(3));
            tab.setTextColor(id.equals(side) ? 0xff101418 : 0xffffffff);
            tab.setBackground(plate(id.equals(side) ? 0xffd8b45a : 0x30ffffff, 4));
            tab.setOnClickListener(v -> {
                if (id.equals(side)) return;
                side = id;
                buildTabs();
                rebuild();
            });
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            tabs.addView(tab, lp);
        }
    }

    private GradientDrawable plate(int color, int radiusDp) {
        final GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(1, 0x60ffffff);
        return d;
    }

    private void rebuild() {
        creditsText.setText("$" + credits);
        items.removeAllViews();
        final List<GameData.Row> list = GameData.buildList(side);
        for (GameData.Row row : list) {
            items.addView(makeButton(row));
        }
        if (list.isEmpty()) {
            final TextView empty = new TextView(getContext());
            empty.setText("（数值表未载入，无法列出可建造项）");
            empty.setTextColor(0xffff8080);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            items.addView(empty);
        }
    }

    private View makeButton(final GameData.Row row) {
        final TextView b = new TextView(getContext());
        final String name = row.label;
        b.setText(String.format(Locale.US, "%s\n$%d · %.0fs", name,
                (int) row.cost, row.time));
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        b.setGravity(Gravity.CENTER);
        // Three lines: two for a long name such as "Anti Infantry Infantry",
        // one for the price. Two clipped the price off the tall names.
        b.setLines(3);
        b.setPadding(dp(8), dp(2), dp(8), dp(2));
        final boolean affordable = row.cost <= credits;
        b.setTextColor(affordable ? 0xffe8eef4 : 0xff7a828a);
        b.setBackground(plate(affordable ? 0x33ffffff : 0x18ffffff, 5));
        b.setOnClickListener(v -> start(row));
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(88), LayoutParams.MATCH_PARENT);
        lp.rightMargin = dp(5);
        b.setLayoutParams(lp);
        return b;
    }

    private void start(GameData.Row row) {
        if (producing != null) {
            status.setText("已在生产 " + nameOf(producing));
            return;
        }
        if (row.cost > credits) {
            status.setText("资金不足：" + row.label + " 需要 $" + (int) row.cost);
            return;
        }
        credits -= (int) row.cost;
        producing = row.type;
        // A zero BuildTime is real data (the Soviet yard deploys instead of
        // being built); use one second so the queue still shows something.
        produceTotal = Math.max(1f, row.time);
        produceLeft = produceTotal;
        creditsText.setText("$" + credits);
        status.setText("开工 " + row.label);
        handler.postDelayed(tick, TICK_MS);
        rebuild();
    }

    /** Releases the production timer; called when the view goes away. */
    public void dispose() {
        handler.removeCallbacksAndMessages(null);
    }
}
