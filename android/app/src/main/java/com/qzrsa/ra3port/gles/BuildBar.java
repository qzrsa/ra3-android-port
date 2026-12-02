package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.qzrsa.ra3port.Economy;
import com.qzrsa.ra3port.GameData;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
 * mesh on the map next to the camera target. Credits live in {@link Economy}:
 * the balance starts fixed and only grows when a miner banks a load at a
 * refinery (the harvest loop runs in the renderer).
 */
public class BuildBar extends LinearLayout {
    private static final String[] SIDES = {"allied", "soviet", "japan"};
    private static final String[] SIDE_LABELS = {"盟军", "苏联", "帝国"};
    private static final int TICK_MS = 100;

    // RA3 sidebar palette: near-black steel, a warm gold hairline for
    // structure and text, and one accent colour per faction.
    private static final int STEEL_LIGHT = 0x2A3A4350;
    private static final int GOLD = 0xFFC8A55A;
    private static final int GOLD_TEXT = 0xFFFFD873;
    private static final int INK = 0xFF171310;
    private static final int[] SIDE_ACCENT = {0xFF4F88C8, 0xFFC43B3B, 0xFFB0413E};

    // Official RA3 command-bar icons, cut from the retail PackedImages_NNN
    // atlases (see tools/build_icons.py). The sheet packs one 106x106 RGBA
    // tile per buildable type; the JSON maps type -> [col, row].
    private static final int TILE_PX = 106;
    private static Bitmap iconSheet;
    private static final Map<String, int[]> ICON_MAP = new HashMap<>();

    private final TerrainRenderer renderer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout items;
    private final TextView creditsText;
    private final TextView status;
    private final ProgressBar progress;
    private final LinearLayout tabs;

    private String side = SIDES[0];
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
                status.setText("已交付 " + nameOf(done) + "，长按拖动框选部队，点地面移动 / 点敌人攻击");
            } else {
                progress.setProgress((int) (100f * (1f - produceLeft / produceTotal)));
                status.setText(String.format(Locale.US, "生产中 %s  %.1fs",
                        nameOf(producing), produceLeft));
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    /** Keeps the balance live: harvesters bank their loads from the GL thread. */
    private final Runnable creditTick = new Runnable() {
        @Override
        public void run() {
            creditsText.setText("$" + Economy.get());
            handler.postDelayed(this, 500);
        }
    };

    public BuildBar(Context context, TerrainRenderer renderer) {
        super(context);
        this.renderer = renderer;
        loadIcons(context);
        setOrientation(VERTICAL);
        // RA3 sidebar look: dark steel plate, gold hairline rim. The gradient
        // goes in via steelPlate() so the strip reads as one metal piece.
        GradientDrawable steel = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF21C2229, 0xF00E1216});
        steel.setStroke(1, GOLD);
        setBackground(steel);
        setPadding(dp(10), dp(5), dp(10), dp(6));

        final LinearLayout head = new LinearLayout(context);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        tabs = new LinearLayout(context);
        tabs.setOrientation(HORIZONTAL);
        head.addView(tabs, new LinearLayout.LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f));
        creditsText = new TextView(context);
        creditsText.setTextColor(GOLD_TEXT);
        creditsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        creditsText.setPadding(dp(10), 0, 0, 0);
        head.addView(creditsText);
        addView(head, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        final HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        items = new LinearLayout(context);
        items.setOrientation(HORIZONTAL);
        scroll.addView(items, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, dp(88)));

        final LinearLayout foot = new LinearLayout(context);
        foot.setOrientation(HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.getProgressDrawable().setColorFilter(GOLD,
                android.graphics.PorterDuff.Mode.SRC_IN);
        foot.addView(progress, new LinearLayout.LayoutParams(0, dp(10), 1f));
        status = new TextView(context);
        status.setTextColor(0xffd9cdb0);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        status.setPadding(dp(8), 0, 0, 0);
        foot.addView(status, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(foot, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        buildTabs();
        rebuild();
        handler.post(creditTick);
    }

    /** Side id of the active tab as the renderer's team index. */
    private static int teamOf(String id) {
        for (int i = 0; i < SIDES.length; ++i) {
            if (SIDES[i].equals(id)) return i;
        }
        return -1;
    }

    /** Display name of a type: the game's localised name when we have one. */
    private static String nameOf(String type) {
        return GameData.display(type);
    }

    /**
     * Loads the official button icon sheet + tile index from assets. A
     * failure here is not fatal - the bar falls back to text-only buttons,
     * exactly as it looked before the icons were recovered.
     */
    private static void loadIcons(Context context) {
        if (iconSheet != null) return;
        try (InputStream in = context.getAssets().open("button_icons.png")) {
            iconSheet = BitmapFactory.decodeStream(in);
            JSONObject j = new JSONObject(
                    readAll(context.getAssets().open("button_icons.json")));
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                final String k = it.next();
                ICON_MAP.put(k, new int[]{j.getJSONArray(k).getInt(0),
                        j.getJSONArray(k).getInt(1)});
            }
        } catch (Exception e) {
            iconSheet = null;
        }
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    /** The official icon tile for a type, or null when unmapped. */
    private static Bitmap iconOf(String type) {
        if (iconSheet == null) return null;
        final int[] cr = ICON_MAP.get(type);
        if (cr == null) return null;
        return Bitmap.createBitmap(iconSheet,
                cr[0] * TILE_PX, cr[1] * TILE_PX, TILE_PX, TILE_PX);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void buildTabs() {
        tabs.removeAllViews();
        for (int i = 0; i < SIDES.length; ++i) {
            final String id = SIDES[i];
            final int accent = SIDE_ACCENT[i];
            final boolean active = id.equals(side);
            final TextView tab = new TextView(getContext());
            tab.setText(SIDE_LABELS[i]);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(14), dp(4), dp(14), dp(4));
            tab.setTextColor(active ? INK : GOLD_TEXT);
            // Active tab: the faction accent plate with a gold rim; idle tabs
            // sit recessed into the steel with a thin gold hairline.
            final GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(3));
            d.setColor(active ? accent : STEEL_LIGHT);
            d.setStroke(active ? 2 : 1, active ? GOLD : 0x66C8A55A);
            tab.setBackground(d);
            tab.setOnClickListener(v -> {
                if (id.equals(side)) return;
                side = id;
                buildTabs();
                rebuild();
            });
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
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
        creditsText.setText("$" + Economy.get());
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
        // Vertical tile: official 106x106 icon on top, name + price below.
        final LinearLayout b = new LinearLayout(getContext());
        b.setOrientation(VERTICAL);
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.setPadding(dp(3), dp(3), dp(3), dp(2));

        final Bitmap icon = iconOf(row.type);
        if (icon != null) {
            final ImageView iv = new ImageView(getContext());
            iv.setImageBitmap(icon);
            b.addView(iv, new LinearLayout.LayoutParams(dp(40), dp(40)));
        }

        final TextView label = new TextView(getContext());
        label.setText(String.format(Locale.US, "%s\n$%d · %.0fs",
                nameOf(row.type), (int) row.cost, row.time));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        label.setGravity(Gravity.CENTER);
        // Three lines: two for a long name such as "Anti Infantry Infantry",
        // one for the price. Two clipped the price off the tall names.
        label.setLines(3);
        final boolean affordable = row.cost <= Economy.get();
        label.setTextColor(affordable ? 0xffe8e2d0 : 0xff7a8086);
        b.addView(label, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // RA3 command buttons: square steel tiles with a gold rim; the active
        // faction's accent tints the rim, and unaffordable tiles dim out.
        final GradientDrawable tile = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{affordable ? 0x443A4450 : 0x222C333C,
                          affordable ? 0x33182028 : 0x18111418});
        tile.setCornerRadius(dp(3));
        tile.setStroke(affordable ? 2 : 1,
                affordable ? GOLD : 0x55C8A55A);
        b.setBackground(tile);
        b.setOnClickListener(v -> start(row));
        // Long-press: the game's own flavour text (CSF DESC:<TYPE>), the
        // same line the selection info shows on the battlefield.
        final String tip = GameData.description(row.type);
        b.setLongClickable(true);
        b.setOnLongClickListener(v -> {
            android.widget.Toast t = android.widget.Toast.makeText(getContext(),
                    tip.isEmpty() ? nameOf(row.type) : nameOf(row.type) + "\n" + tip,
                    android.widget.Toast.LENGTH_LONG);
            t.setGravity(android.view.Gravity.CENTER, 0, dp(120));
            t.show();
            return true;
        });
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(88), LayoutParams.MATCH_PARENT);
        lp.rightMargin = dp(6);
        b.setLayoutParams(lp);
        return b;
    }

    private void start(GameData.Row row) {
        if (producing != null) {
            status.setText("已在生产 " + nameOf(producing));
            return;
        }
        if (!Economy.spend((int) row.cost)) {
            status.setText("资金不足：" + nameOf(row.type) + " 需要 $" + (int) row.cost);
            return;
        }
        producing = row.type;
        // A zero BuildTime is real data (the Soviet yard deploys instead of
        // being built); use one second so the queue still shows something.
        produceTotal = Math.max(1f, row.time);
        produceLeft = produceTotal;
        creditsText.setText("$" + Economy.get());
        status.setText("开工 " + nameOf(row.type));
        handler.postDelayed(tick, TICK_MS);
        rebuild();
    }

    /** Releases the production timer; called when the view goes away. */
    public void dispose() {
        handler.removeCallbacksAndMessages(null);
    }
}
