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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
 * The build block, laid out like the retail RA3 command panel: a command row
 * (wrench / sell / funds + the live balance), a row of faction tabs beneath
 * it, then the square build tiles in a three-column grid.
 *
 * <p>In the retail HUD these pieces are separate floating blocks stacked under
 * the minimap with the terrain showing between them - not one continuous
 * column. Each block is therefore its own {@link HudPanel}, painted with the
 * brass-on-olive frame from {@link HudSkin}.
 *
 * <p>Every button is one {@code GameObject} carrying a
 * {@code LogicCommand:Command_Construct<Type>} record, so the roster is the
 * game's own buildable set. Cost and build time come from the
 * {@code BuildCost} / {@code BuildTime} fields pinned down in
 * {@code docs/OBJECT_DEFS.md}. Production runs one item at a time; when the
 * timer expires the type goes to
 * {@link TerrainRenderer#requestSpawn(String, int)}.
 */
public class BuildBar extends LinearLayout {
    private static final String[] SIDES = {"allied", "soviet", "japan"};
    private static final String[] SIDE_LABELS = {"盟军", "苏联", "帝国"};
    private static final int TICK_MS = 100;

    /** Faction accent under the active tab. */
    private static final int[] SIDE_ACCENT = {0xFF4F88C8, 0xFFC43B3B, 0xFFB0413E};
    private static final int ORANGE = 0xFFE8912E;

    // Official RA3 command-bar icons, cut from the retail PackedImages_NNN
    // atlases (see tools/build_icons.py). One 106x106 RGBA tile per type.
    private static final int TILE_PX = 106;
    private static Bitmap iconSheet;
    private static final Map<String, int[]> ICON_MAP = new HashMap<>();

    // Retail command-row glyphs (wrench / sell / funds / power), cut from the
    // same atlases - see tools/build_hud_skin.py.
    private static Bitmap hudSheet;
    private static final Map<String, int[]> HUD_MAP = new HashMap<>();

    /** Three columns of square tiles, as the retail grid shows. */
    private static final int GRID_COLS = 3;
    /** Gap between tiles and around the grid, in dp. */
    private static final int GRID_GAP = 3;
    /** Tile edge in dp, derived from the sidebar width so the grid always
     * fills the panel - a fixed 54dp tile was wider than the whole column
     * once the column came down to a phone-sized share of the screen. */
    private final int tileDp;

    private final TerrainRenderer renderer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout items;
    private final TextView creditsText;
    private final View progressFill;
    private final LinearLayout tabs;
    private Runnable settingsListener;

    private String side = SIDES[0];
    private String producing;
    private float produceTotal;
    private float produceLeft;
    private SideListener sideListener;

    /** Notified when the open faction changes, so the emblem plate in the
     * bottom-right corner can follow the sidebar the way the retail one does. */
    public interface SideListener {
        void onSideChanged(String id, int index, String label);
    }

    public void setSideListener(SideListener l) {
        sideListener = l;
        if (l != null) l.onSideChanged(side, 0, SIDE_LABELS[0]);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (producing == null) return;
            produceLeft -= TICK_MS / 1000f;
            if (produceLeft <= 0f) {
                final String done = producing;
                producing = null;
                produceLeft = 0f;
                setProgress(0f);
                // The delivery belongs to the tab it was ordered from, so a
                // Soviet unit built from the Soviet tab fights Allied ones.
                renderer.requestSpawn(done, teamOf(side));
                toastLine("已交付 " + nameOf(done));
            } else {
                setProgress(1f - produceLeft / produceTotal);
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    /** Short centred notice over the battlefield; the status line no longer
     * has a slot in the layout, so events surface as toasts instead. */
    private void toastLine(String text) {
        final android.widget.Toast t = android.widget.Toast.makeText(getContext(),
                text, android.widget.Toast.LENGTH_SHORT);
        t.setGravity(android.view.Gravity.CENTER, 0, dp(90));
        t.show();
    }

    /** Keeps the balance live: harvesters bank loads from the GL thread. */
    private final Runnable creditTick = new Runnable() {
        @Override
        public void run() {
            creditsText.setText(String.format(Locale.US, "%d", Economy.get()));
            handler.postDelayed(this, 500);
        }
    };

    public BuildBar(Context context, TerrainRenderer renderer, int columnDp,
            int gridViewDp) {
        super(context);
        this.renderer = renderer;
        // Grid padding is 4dp a side, each tile carries a 3dp right margin.
        tileDp = Math.max(30, (columnDp - 8 - GRID_COLS * GRID_GAP) / GRID_COLS);
        loadIcons(context);
        setOrientation(VERTICAL);

        // ---- Command row: the widest retail block, directly under the map.
        final HudPanel cmd = new HudPanel(context,
                HudSkin.COMPACT | HudSkin.RIVETS);
        cmd.setOrientation(HORIZONTAL);
        cmd.setGravity(Gravity.CENTER_VERTICAL);
        cmd.setPadding(dp(4), dp(2), dp(3), dp(2));
        cmd.addView(hudIcon("wrench"));
        cmd.addView(hudIcon("sellX"));
        cmd.addView(hudIcon("funds"));
        // Balance: the retail readout is bare digits on the plate, not a
        // prefixed coin line, and the $ glyph to its left already says it.
        creditsText = new TextView(context);
        creditsText.setTextColor(HudSkin.BRASS_LIT);
        creditsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        creditsText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        creditsText.setTypeface(null, android.graphics.Typeface.BOLD);
        cmd.addView(creditsText, new LinearLayout.LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f));
        final TextView gear = new TextView(context);
        gear.setText("⚙");
        gear.setTextColor(HudSkin.BRASS_DIM);
        gear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        gear.setPadding(dp(2), 0, 0, 0);
        gear.setOnClickListener(v -> {
            if (settingsListener != null) settingsListener.run();
        });
        cmd.addView(gear);
        addView(cmd, new LayoutParams(LayoutParams.MATCH_PARENT, dp(28)));

        // ---- Faction tabs.
        tabs = new LinearLayout(context);
        tabs.setOrientation(HORIZONTAL);
        final LayoutParams tabParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(24));
        tabParams.topMargin = dp(3);
        addView(tabs, tabParams);
        buildTabs();

        // ---- Build grid, in its own brass frame like the retail grid block.
        // A fixed-height viewport keeps the measurement deterministic (a
        // weighted height inside a wrap-content parent collapses to zero on
        // some devices, which is how an earlier sidebar lost its tiles).
        final ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        items = new LinearLayout(context);
        items.setOrientation(VERTICAL);
        scroll.addView(items, new ScrollView.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        final HudPanel gridBlock = new HudPanel(context,
                HudSkin.COMPACT | HudSkin.RIVETS);
        gridBlock.setPadding(dp(4), dp(4), dp(4), dp(4));
        gridBlock.addView(scroll, new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(gridViewDp)));
        final LayoutParams gridParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        gridParams.topMargin = dp(3);
        addView(gridBlock, gridParams);

        // ---- Production bar: a thin inlaid strip, the retail orange fill.
        final HudPanel bar = new HudPanel(context, HudSkin.COMPACT);
        bar.setOrientation(HORIZONTAL);
        bar.setPadding(dp(2), dp(2), dp(2), dp(2));
        final FrameLayout track = new FrameLayout(context);
        track.setBackgroundColor(0xFF14170F);
        progressFill = new View(context);
        progressFill.setBackgroundColor(ORANGE);
        track.addView(progressFill, new FrameLayout.LayoutParams(0, dp(4)));
        bar.addView(track, new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(6)));
        final LayoutParams barParams = new LayoutParams(
                LayoutParams.MATCH_PARENT, dp(10));
        barParams.topMargin = dp(2);
        addView(bar, barParams);

        rebuild();
        handler.post(creditTick);
    }

    /** Width of the production fill, as a fraction of its track. */
    private void setProgress(float frac) {
        final View track = (View) progressFill.getParent();
        if (track == null) return;
        final FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) progressFill.getLayoutParams();
        lp.width = (int) (track.getWidth() * Math.max(0f, Math.min(1f, frac)));
        lp.height = dp(4);
        progressFill.setLayoutParams(lp);
    }

    /** One command-row glyph from the retail skin, or a text fallback. */
    private View hudIcon(String name) {
        if (hudSheet != null && HUD_MAP.containsKey(name)) {
            final int[] r = HUD_MAP.get(name);
            final ImageView iv = new ImageView(getContext());
            iv.setImageBitmap(Bitmap.createBitmap(hudSheet,
                    r[0], r[1], r[2], r[3]));
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    dp(22), dp(22));
            lp.rightMargin = dp(2);
            iv.setLayoutParams(lp);
            return iv;
        }
        final TextView t = new TextView(getContext());
        switch (name) {
            case "wrench": t.setText("🔧"); break;
            case "sellX": t.setText("✖"); t.setTextColor(0xFFC43B3B); break;
            case "funds": t.setText("$"); t.setTextColor(HudSkin.BRASS_LIT); break;
            default: t.setText("⚡"); t.setTextColor(0xFF8FB8E8); break;
        }
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        t.setPadding(0, 0, dp(4), 0);
        return t;
    }

    /** Side id as the renderer's team index. */
    private static int teamOf(String id) {
        for (int i = 0; i < SIDES.length; ++i) {
            if (SIDES[i].equals(id)) return i;
        }
        return -1;
    }

    private static String nameOf(String type) {
        return GameData.display(type);
    }

    /**
     * Loads the official icon sheet and HUD glyph sheet from assets. A failure
     * is not fatal - the block falls back to text-only buttons.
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

    public void setSettingsListener(Runnable r) {
        settingsListener = r;
    }

    /**
     * The faction tabs: flat brass tabs with the active one carrying its
     * faction colour as a rule along the bottom edge, the way the retail
     * sidebar marks the open side.
     */
    private void buildTabs() {
        tabs.removeAllViews();
        for (int i = 0; i < SIDES.length; ++i) {
            final String id = SIDES[i];
            final int accent = SIDE_ACCENT[i];
            final boolean active = id.equals(side);

            final FrameLayout cell = new FrameLayout(getContext());
            cell.setBackground(HudSkin.button(dp(42), dp(24), getResources()
                    .getDisplayMetrics().density, 0));

            final TextView label = new TextView(getContext());
            label.setText(SIDE_LABELS[i]);
            label.setGravity(Gravity.CENTER);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            label.setTextColor(active ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
            label.setTypeface(null, android.graphics.Typeface.BOLD);
            cell.addView(label, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

            if (active) {
                final View rule = new View(getContext());
                rule.setBackgroundColor(accent);
                final FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, dp(2));
                rp.gravity = Gravity.BOTTOM;
                rp.bottomMargin = dp(3);
                rp.leftMargin = dp(4);
                rp.rightMargin = dp(4);
                cell.addView(rule, rp);
            }

            final int index = i;
            cell.setOnClickListener(v -> {
                if (id.equals(side)) return;
                side = id;
                buildTabs();
                rebuild();
                if (sideListener != null) {
                    sideListener.onSideChanged(id, index, SIDE_LABELS[index]);
                }
            });
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LayoutParams.MATCH_PARENT, 1f);
            lp.rightMargin = dp(4);
            tabs.addView(cell, lp);
        }
    }

    private void rebuild() {
        creditsText.setText(String.format(Locale.US, "%d", Economy.get()));
        items.removeAllViews();
        final List<GameData.Row> list = GameData.buildList(side);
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
            items.addView(row, new LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        if (list.isEmpty()) {
            final TextView empty = new TextView(getContext());
            empty.setText("（数值表未载入）");
            empty.setTextColor(0xFFC86A5A);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
            items.addView(empty);
        }
    }

    /** Enough empty slots to round the last row out to a full one. */
    private static int minFill(int listSize) {
        return listSize == 0 ? 0
                : ((listSize + GRID_COLS - 1) / GRID_COLS) * GRID_COLS;
    }

    /** An inert slot completing the grid, like the retail empty cells. */
    private View emptySlot() {
        final View v = new View(getContext());
        final GradientDrawable tile = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF2A2E22, 0xFF161A12});
        tile.setCornerRadius(dp(2));
        tile.setStroke(Math.max(1, dp(1)), 0x33D9C88E);
        v.setBackground(tile);
        // LayoutParams takes pixels while tileDp is in dp - converting here is
        // what keeps the tiles square instead of collapsing to a few pixels.
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(tileDp), dp(tileDp));
        lp.rightMargin = dp(GRID_GAP);
        lp.bottomMargin = dp(GRID_GAP);
        v.setLayoutParams(lp);
        return v;
    }

    private View makeButton(final GameData.Row row) {
        final boolean affordable = row.cost <= Economy.get();

        final FrameLayout cell = new FrameLayout(getContext());
        cell.setBackground(HudSkin.button(dp(tileDp), dp(tileDp),
                getResources().getDisplayMetrics().density, 0));

        final Bitmap icon = iconOf(row.type);
        if (icon != null) {
            final ImageView iv = new ImageView(getContext());
            iv.setImageBitmap(icon);
            // The atlas tile is a full cameo with its own rim, so filling the
            // cell and letting the price strip overlay its foot keeps the
            // artwork legible at 54dp - letterboxing it shrinks the subject
            // to a few pixels.
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (!affordable) iv.setAlpha(0.45f);
            cell.addView(iv, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }

        // Price strip along the foot of the tile, as on the retail cameo.
        final TextView price = new TextView(getContext());
        price.setText(String.format(Locale.US, "$%d", (int) row.cost));
        price.setTextSize(TypedValue.COMPLEX_UNIT_SP, tileDp >= 40 ? 9f : 8f);
        price.setGravity(Gravity.CENTER);
        price.setLines(1);
        price.setTypeface(null, android.graphics.Typeface.BOLD);
        price.setTextColor(affordable ? HudSkin.BRASS_LIT : 0xFFB08878);
        price.setBackgroundColor(0xC4080A06);
        final FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, dp(tileDp >= 40 ? 11 : 10));
        pp.gravity = Gravity.BOTTOM;
        cell.addView(price, pp);

        // Ready-to-build marker: a lit brass rule along the top edge.
        if (affordable) {
            final View rule = new View(getContext());
            rule.setBackgroundColor(ORANGE);
            final FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
            cell.addView(rule, rp);
        }

        cell.setOnClickListener(v -> start(row));
        final String tip = GameData.description(row.type);
        cell.setLongClickable(true);
        cell.setOnLongClickListener(v -> {
            android.widget.Toast t = android.widget.Toast.makeText(getContext(),
                    tip.isEmpty() ? nameOf(row.type) : nameOf(row.type) + "\n" + tip,
                    android.widget.Toast.LENGTH_LONG);
            t.setGravity(android.view.Gravity.CENTER, 0, dp(120));
            t.show();
            return true;
        });

        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(tileDp), dp(tileDp));
        lp.rightMargin = dp(GRID_GAP);
        lp.bottomMargin = dp(GRID_GAP);
        cell.setLayoutParams(lp);
        return cell;
    }

    private void start(GameData.Row row) {
        if (producing != null) {
            toastLine("已在生产 " + nameOf(producing));
            return;
        }
        if (!Economy.spend((int) row.cost)) {
            toastLine("资金不足");
            return;
        }
        producing = row.type;
        // A zero BuildTime is real data (the Soviet yard deploys rather than
        // being built); use one second so the bar still shows something.
        produceTotal = Math.max(1f, row.time);
        produceLeft = produceTotal;
        creditsText.setText(String.format(Locale.US, "%d", Economy.get()));
        toastLine("开工 " + nameOf(row.type));
        handler.postDelayed(tick, TICK_MS);
        rebuild();
    }

    /** Releases the production timer; called when the view goes away. */
    public void dispose() {
        handler.removeCallbacksAndMessages(null);
    }
}
