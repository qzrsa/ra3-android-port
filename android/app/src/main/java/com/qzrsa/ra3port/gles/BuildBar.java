package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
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
import com.qzrsa.ra3port.Rank;

import java.util.List;
import java.util.Locale;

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

    // Both retail sheets (unit cameos and command glyphs) come from
    // IconSheets, which the ability bar shares.

    /** Three columns of square tiles, as the retail grid shows. */
    private static final int GRID_COLS = 3;
    /** Gap between tiles and around the grid, in dp. */
    private static final int GRID_GAP = 3;
    /** Tile edge in dp, derived from the sidebar width so the grid always
     * fills the panel - a fixed 54dp tile was wider than the whole column
     * once the column came down to a phone-sized share of the screen. */
    private final int tileDp;
    /** Command-key width in dp: three keys share the row with the balance,
     * so they stretch with the sidebar instead of leaving dead plate. */
    private final int keyDp;

    private final TerrainRenderer renderer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinearLayout items;
    private final TextView creditsText;
    private final View progressFill;
    private final LinearLayout tabs;
    private Runnable settingsListener;
    private PowerBar powerBar;
    /** Last grid reading for the open side, refreshed with the balance. */
    private int powerProvided;
    private int powerConsumed;
    private int lastPowerProvided = -1;
    /** Credits-tick counter, throttling the ledger write to ~5s. */
    private int saveTicks;
    private int lastPowerConsumed = -1;

    /** Open tab. Starts on the player's own faction, which is also where the
     * campaign would put you; the other two are one tap away. */
    private String side = com.qzrsa.ra3port.Player.side();
    private String producing;
    private float produceTotal;
    private float produceLeft;
    private SideListener sideListener;
    private PlayerListener playerListener;

    /** Notified when the open faction changes, so the emblem plate in the
     * bottom-right corner can follow the sidebar the way the retail one does. */
    public interface SideListener {
        void onSideChanged(String id, int index, String label);
    }

    /**
     * Notified when the player's own faction changes (a long press on a tab).
     * That is a different event from opening a tab: the tabs are pages of the
     * shop, this is a change of allegiance.
     */
    public interface PlayerListener {
        void onPlayerSideChanged(String id, String label);
    }

    public void setPlayerListener(PlayerListener l) {
        playerListener = l;
    }

    /**
     * Re-skins the sidebar for the side the map handed us.
     *
     * <p>Called once, when ownership was resolved from the level instead of the
     * launch option: a campaign map ships one army, so the launch default is
     * usually wrong. The open page moves with it - at that point the player has
     * not browsed anywhere yet - and the allegiance pip follows. Browsing the
     * other two pages afterwards still works as a sandbox.
     */
    public void adoptSide(String id, String label) {
        if (id == null) return;
        side = id;
        buildTabs();
        rebuild();
        if (sideListener != null) {
            sideListener.onSideChanged(id, Math.max(0, com.qzrsa.ra3port.Player.indexOf(id)), label);
        }
    }

    /** Hands the power gauge over so the bar follows the standing base. */
    public void setPowerBar(PowerBar p) {
        powerBar = p;
    }

    /** Side id currently open in the tabs: "allied", "soviet" or "japan". */
    public String side() {
        return side;
    }

    /** True while the base draws more than it makes: production crawls. */
    private boolean lowPower() {
        return powerConsumed > powerProvided;
    }

    public void setSideListener(SideListener l) {
        sideListener = l;
        if (l != null) l.onSideChanged(side, 0, SIDE_LABELS[0]);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (producing == null) return;
            // RA3 halves-ish production under a brown-out; 0.6x keeps the
            // penalty visible without stalling the queue.
            produceLeft -= TICK_MS / 1000f * (lowPower() ? 0.6f : 1f);
            if (produceLeft <= 0f) {
                final String done = producing;
                producing = null;
                produceLeft = 0f;
                setProgress(0f);
                // A structure is not delivered, it is placed: the sidebar only
                // runs the clock, and the player picks the cell with the
                // footprint cursor. Anything else - a man, a tank, a ship -
                // drives out of the building that makes it (see spawnUnit).
                //
                // A structure this pack cannot draw must say so now, while the
                // money is still on the table. It used to fall through to a
                // paid delivery, which refunded silently - the order finished,
                // no green footprint ever appeared, and nothing arrived.
                if (GameData.isStructure(done)) {
                    if (!renderer.hasModel(done)) {
                        com.qzrsa.ra3port.Economy.add(Math.round(GameData.cost(done)));
                        toastLine("本图没有 " + nameOf(done) + " 的模型，已退款");
                        Log.w("ra3port", "build: no mesh for " + done + " (refunded)");
                    } else if (!renderer.beginPlacement(done,
                            com.qzrsa.ra3port.Player.team())) {
                        // Already holding a footprint: the second building
                        // cannot be in hand at the same time, so the order is
                        // returned rather than lost behind the first ghost.
                        com.qzrsa.ra3port.Economy.add(Math.round(GameData.cost(done)));
                        toastLine("先把手上的建筑放下，已退回 " + nameOf(done));
                    } else {
                        // The build clock just finished: say "Construction
                        // complete" the way the retail EVA does. The unit
                        // voices below already acknowledge the order itself.
                        renderer.playEva(com.qzrsa.ra3port.Player.team(),
                                "concomplete");
                        toastLine("选个位置放下 " + nameOf(done));
                    }
                } else {
                    // Everything you order is yours: the tab picks a roster,
                    // not an allegiance. Before V64 this read "teamOf(side)",
                    // so browsing the Soviet page produced a Soviet army that
                    // shot back at your own base.
                    renderer.requestSpawn(done, com.qzrsa.ra3port.Player.team());
                    toastLine("已交付 " + nameOf(done));
                }
                // Every finished item is experience for the commander, priced
                // the same way the retail rank bar fills.
                Rank.add(20 + (int) (GameData.cost(done) / 20f));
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
            // The grid is read here rather than on the GL thread: it only has
            // to be as fresh as the balance, and both feed the same plate.
            final int[] grid = renderer.powerOf(com.qzrsa.ra3port.Player.team());
            if (grid != null && grid.length >= 2) {
                powerProvided = grid[0];
                powerConsumed = grid[1];
                if (powerBar != null) powerBar.setGrid(grid[0], grid[1]);
                if (grid[0] != lastPowerProvided || grid[1] != lastPowerConsumed) {
                    // EVA warns the moment the grid tips into deficit. Compare
                    // the PREVIOUS reading so a factory that pushes consumption
                    // over the line is announced once, not on every tick while
                    // the brown-out lasts.
                    final boolean wasShort = lastPowerConsumed > lastPowerProvided;
                    final boolean isShort = grid[1] > grid[0];
                    if (isShort && !wasShort && lastPowerProvided >= 0) {
                        renderer.playEva(com.qzrsa.ra3port.Player.team(), "lowpower");
                    }
                    lastPowerProvided = grid[0];
                    lastPowerConsumed = grid[1];
                    final int[] a = renderer.powerOf(0);
                    final int[] v = renderer.powerOf(1);
                    final int[] j = renderer.powerOf(2);
                    android.util.Log.i("ra3port", "grid allied " + a[1] + "/" + a[0]
                            + "  soviet " + v[1] + "/" + v[0]
                            + "  japan " + j[1] + "/" + j[0]);
                }
            }
            // Write the ledger through every few seconds: a kill or a finished
            // build must survive the app being killed from the recents list,
            // which is the common exit path on a phone and skips onPause.
            if (++saveTicks >= 10) {
                saveTicks = 0;
                com.qzrsa.ra3port.Save.persist();
            }
            handler.postDelayed(this, 500);
        }
    };

    public BuildBar(Context context, TerrainRenderer renderer, int columnDp,
            int gridViewDp) {
        super(context);
        this.renderer = renderer;
        // Grid padding is 4dp a side, each tile carries a 3dp right margin.
        tileDp = Math.max(30, (columnDp - 8 - GRID_COLS * GRID_GAP) / GRID_COLS);
        // 7dp of row padding, two 2dp gaps, ~10dp gear and ~26dp of digits.
        keyDp = Math.max(24, (columnDp - 7 - 2 - 10 - 26) / 3);
        IconSheets.load(context);
        setOrientation(VERTICAL);

        // ---- Command row: the widest retail block, directly under the map.
        final HudPanel cmd = new HudPanel(context,
                HudSkin.COMPACT | HudSkin.RIVETS);
        cmd.setOrientation(HORIZONTAL);
        cmd.setGravity(Gravity.CENTER_VERTICAL);
        cmd.setPadding(dp(4), dp(2), dp(3), dp(2));
        // The retail key row: repair, sell, special power - three matching
        // olive keys with crimson silhouettes, then the bare balance.
        cmd.addView(commandKey(HudSkin.GLYPH_WRENCH));
        cmd.addView(commandKey(HudSkin.GLYPH_DOLLAR));
        cmd.addView(commandKey(HudSkin.GLYPH_RAD));
        // Balance: the retail readout is bare digits on the plate, not a
        // prefixed coin line, and the $ glyph to its left already says it.
        creditsText = new TextView(context);
        creditsText.setTextColor(HudSkin.BRASS_LIT);
        creditsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        creditsText.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        creditsText.setTypeface(null, android.graphics.Typeface.BOLD);
        cmd.addView(creditsText, new LinearLayout.LayoutParams(0,
                LayoutParams.WRAP_CONTENT, 1f));
        final TextView gear = new TextView(context);
        gear.setText("⚙");
        // Kept as the only way into the settings sheet, but dimmed to a worn
        // brass sliver: the retail row is three keys and bare digits, nothing
        // else competing with the balance.
        gear.setTextColor(0xFF7C7A58);
        gear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        gear.setPadding(dp(1), 0, 0, 0);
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

    /**
     * One key from the retail command row.
     *
     * <p>All three are painted by {@link HudSkin#commandButton} rather than
     * sampled: the packaged copies are 31x32 thumbnails, and at this size the
     * wrench jaw, the dollar stroke and the trefoil blades all smear into the
     * plate. Sized a shade wider than tall, as the retail keys are.
     */
    private View commandKey(int glyph) {
        final ImageView iv = new ImageView(getContext());
        final int hPx = dp(22);
        final int wPx = dp(keyDp);
        iv.setImageDrawable(HudSkin.commandButton(wPx, hPx,
                getResources().getDisplayMetrics().density, glyph));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(wPx, hPx);
        // No gap at all: the retail keys butt up, their rounded corners
        // leaving the only seam.
        lp.rightMargin = 0;
        iv.setLayoutParams(lp);
        iv.setOnClickListener(v -> onCommandKey(glyph));
        return iv;
    }

    /**
     * The repair and sell keys act on the current selection; the third key
     * points at the commander power strip, which lives on the other edge of
     * the screen.
     */
    private void onCommandKey(int glyph) {
        String line;
        switch (glyph) {
            // Both keys are permission-checked against the player's own team,
            // not the open tab: browsing the Soviet page must not let you sell
            // an Allied building you happen to have selected.
            case HudSkin.GLYPH_WRENCH:
                line = renderer.repairSelected(com.qzrsa.ra3port.Player.team());
                if (line == null) line = "先点选一座本方建筑";
                break;
            case HudSkin.GLYPH_DOLLAR:
                line = renderer.sellSelected(com.qzrsa.ra3port.Player.team());
                if (line == null) line = "先点选一座本方建筑";
                break;
            default:
                line = "特殊能力：从左侧技能栏使用";
                break;
        }
        android.util.Log.i("ra3port", "cmd key " + glyph + " -> " + line);
        toastLine(line);
        creditsText.setText(String.format(Locale.US, "%d", Economy.get()));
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

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** The official cameo for a type, or null when unmapped. */
    private Bitmap iconOf(String type) {
        return IconSheets.unit(getContext(), type);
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
            final int index = i;

            final FrameLayout cell = new FrameLayout(getContext());
            cell.setBackground(HudSkin.button(dp(42), dp(24), getResources()
                    .getDisplayMetrics().density, 0));

            final TextView label = new TextView(getContext());
            label.setText(SIDE_LABELS[i]);
            label.setGravity(Gravity.CENTER);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            // Dim brass is the *hint* colour: at 11sp bold on the slate face it
            // lands around 4:1 and the two closed tabs read as smudges next to
            // the lit one. Keeping them at full brass leaves the accent bar and
            // the brighter face to do the "which tab is open" job, which is how
            // retail separates them.
            label.setTextColor(active ? HudSkin.BRASS_LIT : HudSkin.BRASS);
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

            // Player-faction pip: a small gem in the faction colour at the top
            // right of the tab. The open tab and the player's own faction are
            // two different things now, so they need two different marks -
            // the bottom rule says "you are shopping here", the pip says
            // "this is your army".
            if (id.equals(com.qzrsa.ra3port.Player.side())) {
                final View pip = new View(getContext());
                final GradientDrawable gem = new GradientDrawable();
                gem.setShape(GradientDrawable.OVAL);
                gem.setColor(accent);
                gem.setStroke(Math.max(1, dp(1)), 0xFFF0D48A);
                pip.setBackground(gem);
                final FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                        dp(6), dp(6));
                pp.gravity = Gravity.TOP | Gravity.END;
                pp.topMargin = dp(2);
                pp.rightMargin = dp(3);
                cell.addView(pip, pp);
            }

            // Long press: swear allegiance to this faction. The build tabs stay
            // open to all three (a sandbox liberty this port keeps), but the
            // commander strip, the credit permission and the superweapon gate
            // all read Player from here on.
            cell.setOnLongClickListener(v -> {
                if (com.qzrsa.ra3port.Player.setSide(id)) {
                    side = id;
                    buildTabs();
                    rebuild();
                }
                if (playerListener != null) {
                    playerListener.onPlayerSideChanged(id, SIDE_LABELS[index]);
                }
                return true;
            });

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
        // One line per repaint so a room with superweapons off can be checked
        // from the log, not just by counting shelves on a screenshot.
        Log.i("ra3port", "build list " + side + ": " + list.size() + " rows"
                + (com.qzrsa.ra3port.GameData.superweaponsAllowed
                ? "" : " (superweapons hidden)"));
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
        // Retail's first rule: a structure needs a construction yard. Until the
        // MCV is unpacked the sidebar runs a clock over an empty field, which
        // is exactly how the base used to look self-assembling.
        if (GameData.isStructure(row.type)
                && !renderer.canBuildStructures(com.qzrsa.ra3port.Player.team())) {
            toastLine("先把基地车展开成建造厂");
            return;
        }
        // One structure in hand at a time: a second order would overwrite the
        // ghost and the first building would never be placed or refunded.
        if (GameData.isStructure(row.type) && renderer.placing()) {
            toastLine("先把手上的建筑放下");
            return;
        }
        if (!Economy.spend((int) row.cost)) {
            renderer.playEva(com.qzrsa.ra3port.Player.team(), "insufficfunds");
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
