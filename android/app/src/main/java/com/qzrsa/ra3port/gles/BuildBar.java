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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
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
 * The build sidebar, driven entirely by the decoded object table - laid out
 * and styled like the retail RA3 right-hand sidebar: the minimap lives above
 * (owned by the activity), then a command row (wrench / sell / credits /
 * power / settings glyphs and the live balance), the faction tabs, a
 * three-column grid of square build tiles (incomplete rows are padded with
 * empty metal slots, exactly like the retail grid), and the faction plate
 * with the orange production progress at the bottom.
 *
 * <p>Every button is one {@code GameObject} that carries a
 * {@code LogicCommand:Command_Construct<Type>} record, so the list is the
 * game's own buildable set - not a hand written unit roster. Cost and build
 * time are the {@code BuildCost} / {@code BuildTime} fields pinned down in
 * {@code docs/OBJECT_DEFS.md}; side and kind come from the type name.
 *
 * <p>Production runs one item at a time. When the timer expires the type is
 * handed to {@link TerrainRenderer#requestSpawn(String, int)}, which stands a
 * real mesh on the map next to the camera target. Credits live in
 * {@link Economy}: the balance starts fixed and only grows when a miner banks
 * a load at a refinery (the harvest loop runs in the renderer).
 */
public class BuildBar extends LinearLayout {
    private static final String[] SIDES = {"allied", "soviet", "japan"};
    private static final String[] SIDE_LABELS = {"盟军", "苏联", "帝国"};
    private static final int TICK_MS = 100;

    // Retail RA3 sidebar palette (pixel-sampled from original screenshot):
    // steel blue-gray panels (R~34 G~47 B~53), orange command accents,
    // gold text for credits, faction-coloured tabs.
    private static final int STEEL = 0xFF22303D;
    private static final int STEEL_LIGHT = 0x33455260;
    private static final int ORANGE = 0xFFE8912E;
    private static final int GOLD = 0xFFC8A55A;
    private static final int GOLD_TEXT = 0xFFFFD873;
    private static final int INK = 0xFF0D0F14;
    private static final int[] SIDE_ACCENT = {0xFF4F88C8, 0xFFC43B3B, 0xFFB0413E};

    // Official RA3 command-bar icons, cut from the retail PackedImages_NNN
    // atlases (see tools/build_icons.py). The sheet packs one 106x106 RGBA
    // tile per buildable type; the JSON maps type -> [col, row].
    private static final int TILE_PX = 106;
    private static Bitmap iconSheet;
    private static final Map<String, int[]> ICON_MAP = new HashMap<>();

    // Retail command-row glyphs (wrench / sell / funds / power), cut from the
    // same PackedImages atlases - see tools/build_hud_skin.py for the verified
    // tile coordinates.
    private static Bitmap hudSheet;
    private static final Map<String, int[]> HUD_MAP = new HashMap<>();

    /** Columns of the build grid - the retail sidebar shows four, which a
     * phone-width column fits only at a tiny tile size; three keeps the
     * grid look while the icons stay recognisable. */
    private static final int GRID_COLS = 3;
    private static final int TILE_DP = 82;

    private final TerrainRenderer renderer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout items;
    private final TextView creditsText;
    private final TextView status;
    private final ProgressBar progress;
    private final LinearLayout tabs;
    private final TextView emblem;
    private Runnable settingsListener;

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
                status.setText("已交付 " + nameOf(done));
            } else {
                progress.setProgress((int) (100f * (1f - produceLeft / produceTotal)));
                status.setText(String.format(Locale.US, "生产中 %s %.1fs",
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
        // The steel plate itself is drawn by the activity's sidebar wrapper;
        // this view just fills it top to bottom.
        setPadding(dp(10), dp(8), dp(10), dp(8));

        // Command row under the minimap, like the retail sidebar: wrench,
        // sell, funds, power glyphs (retail art), the settings gear, and the
        // live balance at the right.
        final LinearLayout funds = new LinearLayout(context);
        funds.setOrientation(HORIZONTAL);
        funds.setGravity(Gravity.CENTER_VERTICAL);
        final android.graphics.drawable.GradientDrawable cmdBg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0xFF2A3845, 0xFF1A2530});
        cmdBg.setStroke(1, 0x66C8A55A);
        funds.setBackground(cmdBg);
        funds.setPadding(dp(4), dp(4), dp(4), dp(4));
        funds.addView(hudIcon("wrench"));
        funds.addView(hudIcon("sellX"));
        funds.addView(hudIcon("funds"));
        funds.addView(hudIcon("power"));
        creditsText = new TextView(context);
        creditsText.setTextColor(GOLD_TEXT);
        creditsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        creditsText.setPadding(dp(4), 0, 0, 0);
        funds.addView(creditsText, new LinearLayout.LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f));
        final TextView gear = glyph("⚙", 0xFFB0B8C4);
        gear.setPadding(dp(6), 0, 0, 0);
        gear.setOnClickListener(v -> {
            if (settingsListener != null) settingsListener.run();
        });
        funds.addView(gear);
        addView(funds, new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        tabs = new LinearLayout(context);
        tabs.setOrientation(HORIZONTAL);
        addView(tabs, new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        // The build grid scrolls vertically: the sidebar is one phone-height
        // column, so only a couple of rows show at a time.
        items = new LinearLayout(context);
        items.setOrientation(VERTICAL);
        addView(items, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // Faction plate at the sidebar's foot, mirroring the retail emblem
        // panel that sits in the bottom-right corner.
        emblem = new TextView(context);
        emblem.setGravity(Gravity.CENTER);
        emblem.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        emblem.setTypeface(null, android.graphics.Typeface.BOLD);
        emblem.setPadding(dp(4), dp(5), dp(4), dp(5));
        addView(emblem, new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        progress = new ProgressBar(context, null,
                android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.getProgressDrawable().setColorFilter(ORANGE,
                android.graphics.PorterDuff.Mode.SRC_IN);
        addView(progress, new LayoutParams(LayoutParams.MATCH_PARENT, dp(7)));

        status = new TextView(context);
        status.setTextColor(0xffd9cdb0);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        status.setMaxLines(2);
        addView(status, new LayoutParams(LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT));

        buildTabs();
        rebuild();
        handler.post(creditTick);
    }

    /** One glyph cell of the command row. */
    private TextView glyph(String s, int color) {
        final TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setPadding(dp(4), 0, dp(2), 0);
        return t;
    }

    /** The retail command-row glyph for a name, or null when the skin is
     * missing (the caller then falls back to a text glyph). */
    private View hudIcon(String name) {
        if (hudSheet != null && HUD_MAP.containsKey(name)) {
            final int[] r = HUD_MAP.get(name);
            final ImageView iv = new ImageView(getContext());
            iv.setImageBitmap(Bitmap.createBitmap(hudSheet,
                    r[0], r[1], r[2], r[3]));
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    dp(22), dp(22));
            lp.leftMargin = dp(2);
            lp.rightMargin = dp(2);
            iv.setLayoutParams(lp);
            return iv;
        }
        // Text fallbacks keep the row readable without the skin asset.
        switch (name) {
            case "wrench": return glyph("🔧", 0xFFB0B8C4);
            case "sellX": return glyph("✖", 0xFFC43B3B);
            case "funds": return glyph("$", 0xFFFFD873);
            default: return glyph("⚡", 0xFF8FB8E8);
        }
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
        try (InputStream in = context.getAssets().open("hud_tiles.png")) {
            hudSheet = BitmapFactory.decodeStream(in);
            JSONObject j = new JSONObject(
                    readAll(context.getAssets().open("hud_tiles.json")));
            Iterator<String> it = j.keys();
            while (it.hasNext()) {
                final String k = it.next();
                HUD_MAP.put(k, new int[]{j.getJSONArray(k).getInt(0),
                        j.getJSONArray(k).getInt(1),
                        j.getJSONArray(k).getInt(2),
                        j.getJSONArray(k).getInt(3)});
            }
        } catch (Exception e) {
            hudSheet = null;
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

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** The official icon tile for a type, or null when unmapped. */
    private static Bitmap iconOf(String type) {
        if (iconSheet == null) return null;
        final int[] cr = ICON_MAP.get(type);
        if (cr == null) return null;
        return Bitmap.createBitmap(iconSheet,
                cr[0] * TILE_PX, cr[1] * TILE_PX, TILE_PX, TILE_PX);
    }

    /** Registers the handler for the command-row settings gear. */
    public void setSettingsListener(Runnable r) {
        settingsListener = r;
    }

    private void buildTabs() {
        int active = 0;
        tabs.removeAllViews();
        for (int i = 0; i < SIDES.length; ++i) {
            final String id = SIDES[i];
            final int accent = SIDE_ACCENT[i];
            final boolean isActive = id.equals(side);
            if (isActive) active = i;
            final TextView tab = new TextView(getContext());
            tab.setText(SIDE_LABELS[i]);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(12), dp(5), dp(12), dp(5));
            tab.setTextColor(isActive ? 0xFFFFFFFF : GOLD_TEXT);
            // Active tab: the faction accent plate with a gold rim; idle tabs
            // sit recessed into the steel with a thin gold hairline.
            final GradientDrawable d = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{isActive ? accent : 0xFF2A3845,
                              isActive ? accent : 0xFF1A2530});
            d.setCornerRadius(dp(4));
            d.setStroke(isActive ? 2 : 1, isActive ? GOLD : 0x66C8A55A);
            tab.setBackground(d);
            tab.setOnClickListener(v -> {
                if (id.equals(side)) return;
                side = id;
                buildTabs();
                rebuild();
            });
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(4);
            tabs.addView(tab, lp);
        }
        // The emblem plate echoes the active faction's colour, like the
        // retail bottom-right panel swapping sides.
        emblem.setText(SIDE_LABELS[active]);
        emblem.setTextColor(GOLD_TEXT);
        emblem.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        final GradientDrawable plate = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF2A3845, 0xFF1A2530});
        plate.setCornerRadius(dp(5));
        plate.setStroke(2, SIDE_ACCENT[active]);
        emblem.setBackground(plate);
    }

    private void rebuild() {
        creditsText.setText("$" + Economy.get());
        items.removeAllViews();
        final List<GameData.Row> list = GameData.buildList(side);
        // Rows of GRID_COLS square tiles; the last row is padded with empty
        // metal slots so the grid always reads complete, like the retail one.
        for (int i = 0; i < minFill(list.size()); i += GRID_COLS) {
            final LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(HORIZONTAL);
            for (int c = 0; c < GRID_COLS; ++c) {
                if (i + c < list.size()) {
                    row.addView(makeButton(list.get(i + c)));
                } else {
                    row.addView(emptySlot());
                }
            }
            items.addView(row, new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        if (list.isEmpty()) {
            final TextView empty = new TextView(getContext());
            empty.setText("（数值表未载入，无法列出可建造项）");
            empty.setTextColor(0xffff8080);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            items.addView(empty);
        }
    }

    /** Enough empty slots to round the last row out to a full one. */
    private static int minFill(int listSize) {
        return listSize == 0 ? 0
                : ((listSize + GRID_COLS - 1) / GRID_COLS) * GRID_COLS;
    }

    /** An inert dark slot completing the grid row, like the retail empty cells. */
    private View emptySlot() {
        final View v = new View(getContext());
        final GradientDrawable tile = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF2A3340, 0xFF1A2228});
        tile.setCornerRadius(dp(3));
        tile.setStroke(1, 0x33FFFFFF);
        v.setBackground(tile);
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                TILE_DP, TILE_DP);
        lp.rightMargin = dp(4);
        lp.bottomMargin = dp(4);
        v.setLayoutParams(lp);
        return v;
    }

    private View makeButton(final GameData.Row row) {
        // Square retail tile: the icon sits on a metal plate, price line
        // under it; the name is the long-press toast (retail shows the name
        // on hover, a touch screen has no hover).
        final LinearLayout b = new LinearLayout(getContext());
        b.setOrientation(VERTICAL);
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.setPadding(dp(4), dp(4), dp(4), dp(2));

        final Bitmap icon = iconOf(row.type);
        if (icon != null) {
            final ImageView iv = new ImageView(getContext());
            iv.setImageBitmap(icon);
            b.addView(iv, new LinearLayout.LayoutParams(dp(56), dp(56)));
        }

        final TextView label = new TextView(getContext());
        label.setText(String.format(Locale.US, "$%d", (int) row.cost));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        label.setGravity(Gravity.CENTER);
        label.setLines(1);
        final boolean affordable = row.cost <= Economy.get();
        label.setTextColor(affordable ? 0xFFE8E2D0 : 0xFF7A8086);
        b.addView(label, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Retail build tiles: bright metallic plate with beveled edge;
        // buildable carries an orange rim, unaffordable dims out.
        final GradientDrawable tile = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{affordable ? 0xFF8090A8 : 0xFF4A5462,
                          affordable ? 0xFF506070 : 0xFF36404C});
        tile.setCornerRadius(dp(3));
        tile.setStroke(affordable ? 3 : 1,
                affordable ? ORANGE : 0x80FFFFFF);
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
                TILE_DP, TILE_DP);
        lp.rightMargin = dp(4);
        lp.bottomMargin = dp(4);
        b.setLayoutParams(lp);
        return b;
    }

    private void start(GameData.Row row) {
        if (producing != null) {
            status.setText("已在生产 " + nameOf(producing));
            return;
        }
        if (!Economy.spend((int) row.cost)) {
            status.setText("资金不足 " + nameOf(row.type));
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
