package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.qzrsa.ra3port.BigArchive;
import com.qzrsa.ra3port.Player;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Match setup - the screen retail puts in front of a skirmish.
 *
 * <p>Why this exists: the port used to start a battle straight from an intent,
 * so "which side am I" was a launch extra with an arbitrary default, and the
 * renderer had to guess when that extra was missing (see V70-V72 in
 * {@code docs/REVERSE_LOG.md}). Retail has no such guess: the faction is picked
 * when the match is set up, and a campaign mission ships its side with the
 * level. This screen is that step, so {@code pinPlayerTeam} receives a decision
 * the player actually made.
 *
 * <p>Two modes, because RA3 has two:
 * <ul>
 *   <li><b>战役</b> - the level decides the side. Campaign maps are named
 *       {@code camp_a##} / {@code camp_s##} / {@code camp_j##}, so the side can
 *       be read off the map instead of asked for; the picker is disabled and
 *       says so.</li>
 *   <li><b>遭遇战</b> - the player picks the side, as in a skirmish lobby.</li>
 * </ul>
 *
 * <p>The map list is whatever is installed in the app's external files
 * directory: every {@code *.big} holding a {@code .map} entry, paired with the
 * model pack whose name matches the map (and {@code Terrain.big}, {@code
 * gamedata.txt} when present). Nothing is hard-coded to the test rig's paths.
 */
public class MatchSetupActivity extends Activity {

    private static final String TAG = "ra3port";
    private static final String PREFS = "match_setup";
    private static final String PREF_SIDE = "side";
    private static final String PREF_MAP = "map";
    private static final String PREF_CAMPAIGN = "campaign";
    /** Archive names that never hold a playable map. */
    private static final String[] NOT_A_MAP = {"terrain.big", "english.big", "audio.big",
            "apt.big", "global.big", "maps.big"};

    /**
     * Retail display names for the levels this port can actually load. The
     * folder inside the archive is the authority; this table only spares the
     * player from reading {@code camp_s01_leningradcanals_rao}.
     */
    private static final String[][] KNOWN_MAPS = {
            {"tutorial_controls_smith", "教程 · 操作训练", "-1"},
            {"tutorial_advanced_smith", "教程 · 高级操作", "-1"},
            {"tutorial_aicommander_smith", "教程 · AI 指挥官", "-1"},
            {"tutorial_basebuilding_smith", "教程 · 基地建造", "-1"},
            {"tutorial_protocols_smith", "教程 · 协议", "-1"},
            {"tutorial_unitfunctions_smith", "教程 · 单位操作", "-1"},
            {"camp_a02_cannes_smith", "盟军 02 · 戛纳", "0"},
            {"camp_s01_leningradcanals_rao", "苏联 01 · 列宁格勒运河", "1"},
    };

    /** One loadable match: a map inside an archive plus the packs it needs. */
    static final class MatchMap {
        File big;
        String entry;
        String label;
        /** Side the level itself fixes, -1 when the level does not say. */
        int sideHint = -1;
        File pack;
        File terrain;
        File gamedata;
        long bytes;

        String key() {
            return big.getAbsolutePath() + "!" + entry;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<MatchMap> maps = new ArrayList<>();
    private final List<TextView[]> sideCards = new ArrayList<>();
    private final List<View> mapRows = new ArrayList<>();
    private final List<View> modeButtons = new ArrayList<>();

    private LinearLayout mapColumn;
    private ScrollView mapScroll;
    /** Row the list was last scrolled to, so a refresh does not fight the finger. */
    private MatchMap scrolledFor;
    private TextView status;
    private TextView selection;
    private TextView startLabel;
    private View startPlate;

    private String side = Player.side();
    private boolean campaign = true;
    private MatchMap selected;
    /** Archive key of the last match, applied once the scan lands. */
    private String rememberedKey;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Same fullscreen treatment as the battlefield: this is a game screen,
        // not a settings page, and the status bar would push the console off
        // centre on a 16:9 device.
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        final SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        side = p.getString(PREF_SIDE, Player.side());
        campaign = p.getBoolean(PREF_CAMPAIGN, true);
        rememberedKey = p.getString(PREF_MAP, null);
        buildUi();
        scanAsync();
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- layout

    private void buildUi() {
        final float d = getResources().getDisplayMetrics().density;
        final int sw = getResources().getDisplayMetrics().widthPixels;
        final int sh = getResources().getDisplayMetrics().heightPixels;

        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B0C08);

        final int cw = (int) (sw * 0.94f);
        final int ch = (int) (sh * 0.90f);
        final LinearLayout console = new LinearLayout(this);
        console.setOrientation(LinearLayout.VERTICAL);
        final int pad = px(20);
        console.setPadding(pad, pad, pad, pad);
        console.setBackground(HudSkin.panel(cw, ch, d, HudSkin.STRIPES_LEFT | HudSkin.RIVETS));
        final FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cw, ch);
        clp.gravity = Gravity.CENTER;
        root.addView(console, clp);

        // Header: title on the left, the discovery state on the right.
        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setText("红警 3 · 开战设置");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(HudSkin.BRASS_LIT);
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        status = new TextView(this);
        status.setText("正在扫描资源…");
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        status.setTextColor(HudSkin.BRASS_DIM);
        status.setGravity(Gravity.END);
        status.setMaxLines(1);
        status.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        header.addView(status);
        console.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final View rule = new View(this);
        rule.setBackgroundColor(0x66DCC98C);
        final LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, px(1)));
        rlp.topMargin = px(8);
        rlp.bottomMargin = px(10);
        console.addView(rule, rlp);

        // Body: sides on the left, maps on the right - the same split the
        // lobby uses, and the same order the player thinks in.
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        console.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 0.36f);
        llp.rightMargin = px(14);
        body.addView(left, llp);

        left.addView(sectionLabel("你的阵营"));
        for (int t = 0; t < Player.LABELS.length; ++t) {
            left.addView(sideCard(t), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        final TextView note = new TextView(this);
        note.setText("战役关卡由地图决定阵营，不能改；遭遇战可以。");
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        note.setTextColor(HudSkin.BRASS_DIM);
        note.setPadding(0, px(6), 0, 0);
        left.addView(note);

        final LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        body.addView(right, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 0.64f));
        right.addView(sectionLabel("地图"));
        mapScroll = new ScrollView(this);
        mapColumn = new LinearLayout(this);
        mapColumn.setOrientation(LinearLayout.VERTICAL);
        mapScroll.addView(mapColumn);
        right.addView(mapScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Footer: mode on the left, the one action that matters on the right.
        final LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = px(12);
        console.addView(footer, flp);

        final LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        footer.addView(modes, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        modes.addView(modeChip("战役", true));
        modes.addView(modeChip("遭遇战", false));
        final TextView dev = new TextView(this);
        dev.setText("开发工具");
        dev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        dev.setTextColor(0xFF6F6A52);
        dev.setPadding(px(10), px(7), px(10), px(7));
        dev.setOnClickListener(v -> startActivity(
                new Intent(this, com.qzrsa.ra3port.MainActivity.class)));
        modes.addView(dev);

        selection = new TextView(this);
        selection.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        selection.setTextColor(HudSkin.BRASS_DIM);
        selection.setGravity(Gravity.CENTER_VERTICAL);
        footer.addView(selection, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        startPlate = startButton();
        footer.addView(startPlate, new LinearLayout.LayoutParams(px(190), px(42)));

        setContentView(root);
        refresh();
    }

    private TextView sectionLabel(String text) {
        final TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        v.setTypeface(null, android.graphics.Typeface.BOLD);
        v.setTextColor(HudSkin.BRASS);
        v.setPadding(px(2), 0, 0, px(5));
        return v;
    }

    /**
     * One faction card. Selected state is a lit label plus a faction-coloured
     * rule, the same two marks the build tabs use - one language for "this is
     * the active one" across the whole HUD.
     */
    private View sideCard(final int team) {
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(px(12), px(6), px(10), px(6));

        final TextView name = new TextView(this);
        name.setText(Player.LABELS[team]);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        card.addView(name);

        final TextView sub = new TextView(this);
        sub.setText(TEAM_TAG[team]);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        card.addView(sub);

        final View accent = new View(this);
        final GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(px(2));
        g.setColor(TEAM_COLOR[team]);
        accent.setBackground(g);
        final LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(2, px(2)));
        alp.topMargin = px(3);
        card.addView(accent, alp);

        card.setOnClickListener(v -> {
            if (campaign) {
                status.setText("战役模式下阵营由关卡决定，切到「遭遇战」才可选");
                return;
            }
            side = Player.SIDES[team];
            refresh();
        });
        sideCards.add(new TextView[]{name, sub});
        return card;
    }

    private View modeChip(final String text, final boolean isCampaign) {
        final TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        chip.setTypeface(null, android.graphics.Typeface.BOLD);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(px(16), px(7), px(16), px(7));
        chip.setOnClickListener(v -> {
            campaign = isCampaign;
            refresh();
        });
        modeButtons.add(chip);
        return chip;
    }

    private View startButton() {
        final FrameLayout plate = new FrameLayout(this);
        plate.setBackground(HudSkin.button(px(190), px(42),
                getResources().getDisplayMetrics().density, HudSkin.STRIPES_TOP));
        startLabel = new TextView(this);
        startLabel.setText("开 战");
        startLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        startLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        startLabel.setGravity(Gravity.CENTER);
        plate.addView(startLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        plate.setOnClickListener(v -> startMatch());
        return plate;
    }

    // ------------------------------------------------------------------ scan

    /**
     * Walks the app's files directory for archives that hold a map. Runs off
     * the UI thread: opening a BIG reads its whole index, and the terrain
     * archive alone is over a hundred megabytes of index to walk past.
     */
    private void scanAsync() {
        final File dir = getExternalFilesDir(null);
        status.setText("正在扫描 " + (dir == null ? "资源目录" : dir.getAbsolutePath()));
        io.execute(() -> {
            final List<MatchMap> found = new ArrayList<>();
            if (dir != null) {
                final File[] files = dir.listFiles();
                if (files != null) {
                    for (File f : files) {
                        final String n = f.getName().toLowerCase(Locale.US);
                        if (!n.endsWith(".big") || isKnownNonMap(n)) continue;
                        for (String entry : mapEntries(f)) {
                            found.add(makeMatch(dir, f, entry));
                        }
                    }
                }
            }
            Collections.sort(found, (a, b) -> a.label.compareTo(b.label));
            ui.post(() -> applyScan(dir, found));
        });
    }

    private static boolean isKnownNonMap(String name) {
        for (String s : NOT_A_MAP) {
            if (s.equals(name)) return true;
        }
        return false;
    }

    private List<String> mapEntries(File big) {
        final List<String> out = new ArrayList<>();
        BigArchive a = null;
        try {
            a = new BigArchive(big);
            for (BigArchive.Entry e : a.entries) {
                if (e.name.toLowerCase(Locale.US).endsWith(".map")) out.add(e.name);
            }
        } catch (Exception exc) {
            Log.i(TAG, "scan skip " + big.getName() + ": " + exc.getMessage());
        } finally {
            if (a != null) {
                try {
                    a.close();
                } catch (Exception ignored) {
                    // nothing to do about a failing close on a read-only file
                }
            }
        }
        return out;
    }

    private MatchMap makeMatch(File dir, File big, String entry) {
        final MatchMap m = new MatchMap();
        m.big = big;
        m.entry = entry;
        m.bytes = big.length();
        final String folder = folderOf(entry);
        m.label = labelFor(folder);
        m.sideHint = sideHintOf(folder);
        m.pack = findPack(dir, folder);
        final File terrain = new File(dir, "Terrain.big");
        if (terrain.isFile()) m.terrain = terrain;
        final File gd = new File(dir, "gamedata.txt");
        if (gd.isFile()) m.gamedata = gd;
        Log.i(TAG, "match map " + m.label + " <- " + big.getName() + "!" + entry
                + " hint " + m.sideHint + " pack " + (m.pack == null ? "none" : m.pack.getName()));
        return m;
    }

    /** {@code data\maps\official\camp_s01_...\camp_s01_....map} -> the folder. */
    private static String folderOf(String entry) {
        final String[] parts = entry.split("[\\\\/]");
        return parts.length >= 2 ? parts[parts.length - 2] : entry;
    }

    private static String labelFor(String folder) {
        for (String[] k : KNOWN_MAPS) {
            if (k[0].equals(folder)) return k[1];
        }
        String s = folder.replace("camp_", "").replace("_smith", "").replace("_rao", "");
        s = s.replace('_', ' ');
        return s.isEmpty() ? folder : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static int sideHintOf(String folder) {
        for (String[] k : KNOWN_MAPS) {
            if (k[0].equals(folder)) return Integer.parseInt(k[2]);
        }
        // The campaign's own naming: camp_a## Allied, camp_s## Soviet,
        // camp_j## Japan. A tutorial map names no side and stays "auto".
        if (folder.startsWith("camp_a")) return 0;
        if (folder.startsWith("camp_s")) return 1;
        if (folder.startsWith("camp_j")) return 2;
        return -1;
    }

    /**
     * A map archive is the map only; the models live in a separate pack. The
     * pairs here are named after the map ({@code tutorial.pak} for
     * {@code tutorial_controls_smith}), so match by containment and fall back
     * to the largest non-animation pack.
     */
    private File findPack(File dir, String folder) {
        final File[] files = dir.listFiles();
        if (files == null) return null;
        final String needle = folder.toLowerCase(Locale.US);
        File best = null;
        int bestScore = 0;
        File largest = null;
        for (File f : files) {
            final String n = f.getName().toLowerCase(Locale.US);
            if (!n.endsWith(".pak")) continue;
            final boolean anim = n.endsWith("_anim.pak");
            if (!anim && (largest == null || f.length() > largest.length())) largest = f;
            // `X_anim.pak` is X rebuilt with its clips attached (tools/anim_pack.py),
            // so it is a superset, not a supplement: prefer it. The plain pack
            // would load models that cannot walk - s01.pak has 0 of 188 units
            // with a travel clip, s01_anim.pak has them all.
            final String base = n.substring(0, n.length() - 4)
                    .replace("_anim", "");
            if (needle.contains(base)) {
                // Longer name = more specific match, plus a bonus for the
                // animated build of the same pack.
                final int score = base.length() + (anim ? 1000 : 0);
                if (score > bestScore) {
                    bestScore = score;
                    best = f;
                }
            }
        }
        if (best != null) return best;
        // Tutorial maps ship in MapsTutorial.big with a pack named for the
        // lesson rather than the map; anything is better than no models.
        for (File f : files) {
            final String n = f.getName().toLowerCase(Locale.US);
            if (n.startsWith("tutorial") && n.endsWith(".pak") && !n.endsWith("_anim.pak")) {
                return f;
            }
        }
        return largest;
    }

    private void applyScan(File dir, List<MatchMap> found) {
        maps.clear();
        maps.addAll(found);
        mapColumn.removeAllViews();
        mapRows.clear();
        for (MatchMap m : maps) {
            mapColumn.addView(mapRow(m), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        if (maps.isEmpty()) {
            final TextView empty = new TextView(this);
            empty.setText("没有找到可用的地图。\n\n把 Maps*.big（或别的含 .map 的 .big）、Terrain.big、\n"
                    + "模型包 *.pak 和 gamedata.txt 放进：\n"
                    + (dir == null ? "（无外部目录）" : dir.getAbsolutePath()));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            empty.setTextColor(0xFFC86A5A);
            empty.setPadding(px(6), px(6), px(6), px(6));
            mapColumn.addView(empty);
            status.setText("未找到地图");
        } else {
            status.setText(String.format(Locale.US, "本机 %d 张地图 · %s",
                    maps.size(), dir == null ? "" : dir.getName()));
        }
        if (rememberedKey != null) {
            markRemembered(rememberedKey);
            rememberedKey = null;
        }
        if (selected == null) selected = maps.isEmpty() ? null : maps.get(0);
        refresh();
    }

    private View mapRow(final MatchMap m) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(px(10), px(6), px(10), px(6));

        final TextView name = new TextView(this);
        name.setText(m.label);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        row.addView(name);

        final TextView meta = new TextView(this);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        meta.setText(String.format(Locale.US, "%s · %s · %.1f MB · %s",
                m.sideHint >= 0 ? Player.LABELS[m.sideHint] + "（关卡）" : "阵营未指定",
                m.big.getName(), m.bytes / 1048576f,
                m.pack == null ? "无模型包" : m.pack.getName()));
        row.addView(meta);

        row.setOnClickListener(v -> {
            selected = m;
            refresh();
        });
        mapRows.add(row);
        return row;
    }

    private void markRemembered(String remembered) {
        if (remembered == null) return;
        for (MatchMap m : maps) {
            if (m.key().equals(remembered)) {
                selected = m;
                return;
            }
        }
    }

    // ----------------------------------------------------------------- state

    private void refresh() {
        // Which side this match will hand the renderer: the level's own in
        // campaign mode, the player's pick otherwise.
        final int team;
        if (campaign && selected != null && selected.sideHint >= 0) {
            team = selected.sideHint;
        } else {
            team = Math.max(0, Player.indexOf(side));
        }

        for (int t = 0; t < sideCards.size(); ++t) {
            final boolean on = t == team;
            final TextView name = sideCards.get(t)[0];
            final TextView sub = sideCards.get(t)[1];
            name.setTextColor(on ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
            name.setText(on ? Player.LABELS[t] + " · 你的军队" : Player.LABELS[t]);
            sub.setTextColor(on ? HudSkin.BRASS : 0xFF6F6A52);
            // Campaign locks the picker without hiding it: the player should
            // still see which side the mission gives them.
            final View card = (View) name.getParent();
            final boolean dimmed = campaign && card != null;
            card.setAlpha(dimmed ? 0.72f : 1f);
        }

        for (int i = 0; i < mapRows.size(); ++i) {
            final View row = mapRows.get(i);
            final boolean on = maps.get(i) == selected;
            final TextView name = (TextView) ((ViewGroup) row).getChildAt(0);
            name.setTextColor(on ? HudSkin.BRASS_LIT : HudSkin.BRASS);
            row.setBackground(on ? plate(0x33FFE9AE, 0x66FFE9AE) : null);
        }

        for (int i = 0; i < modeButtons.size(); ++i) {
            final TextView chip = (TextView) modeButtons.get(i);
            final boolean on = (i == 0) == campaign;
            chip.setTextColor(on ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
            chip.setBackground(on ? plate(0x2EFFE9AE, 0x88FFE9AE) : null);
        }

        if (selected != null && selected != scrolledFor) {
            scrolledFor = selected;
            final int idx = maps.indexOf(selected);
            if (idx >= 0 && idx < mapRows.size()) {
                final View row = mapRows.get(idx);
                mapScroll.post(() -> mapScroll.smoothScrollTo(0,
                        Math.max(0, row.getTop() - px(10))));
            }
        }

        if (selection != null) {
            if (selected == null) {
                selection.setText("先选一张地图");
            } else {
                selection.setText(String.format(Locale.US, "%s · %s · %s",
                        campaign ? "战役" : "遭遇战", Player.LABELS[team], selected.label));
            }
        }
        if (startPlate != null) {
            final boolean ready = selected != null;
            startPlate.setAlpha(ready ? 1f : 0.5f);
            startPlate.setEnabled(ready);
            startLabel.setTextColor(ready ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
        }
    }

    private void startMatch() {
        if (selected == null) return;
        final int team = campaign && selected.sideHint >= 0
                ? selected.sideHint
                : Math.max(0, Player.indexOf(side));
        final Intent i = new Intent(this, TerrainViewerActivity.class);
        i.putExtra(TerrainViewerActivity.EXTRA_BIGPATH, selected.big.getAbsolutePath());
        i.putExtra(TerrainViewerActivity.EXTRA_MAPNAME, selected.entry.replace('\\', '/'));
        if (selected.terrain != null) {
            i.putExtra(TerrainViewerActivity.EXTRA_TERRAINBIG, selected.terrain.getAbsolutePath());
        }
        if (selected.pack != null) {
            i.putExtra(TerrainViewerActivity.EXTRA_MODELPACK, selected.pack.getAbsolutePath());
        }
        if (selected.gamedata != null) {
            i.putExtra(TerrainViewerActivity.EXTRA_GAMEDATA, selected.gamedata.getAbsolutePath());
        }
        // The decision the battle will use. Passing it explicitly is the whole
        // point of this screen: nothing downstream has to infer the side.
        i.putExtra("player", Player.SIDES[team]);
        Player.setSide(Player.SIDES[team]);

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(PREF_SIDE, Player.SIDES[team])
                .putString(PREF_MAP, selected.key())
                .putBoolean(PREF_CAMPAIGN, campaign)
                .apply();

        Log.i(TAG, String.format(Locale.US,
                "match start: %s, %s side %s (hint %d), pack %s, terrain %s",
                campaign ? "campaign" : "skirmish", selected.label, Player.SIDES[team],
                selected.sideHint, selected.pack == null ? "-" : selected.pack.getName(),
                selected.terrain == null ? "-" : selected.terrain.getName()));
        startActivity(i);
    }

    // ------------------------------------------------------------------ misc

    private static final int[] TEAM_COLOR = {0xFF6FA8D6, 0xFFD66A5A, 0xFFD9B45A};
    /** One-line character sketch per side, so the cards are not just labels. */
    private static final String[] TEAM_TAG = {"科技与空军", "重装与磁暴", "机甲与波动"};

    /** A flat rounded plate: cheaper and crisper than a stretched brass bitmap. */
    private GradientDrawable plate(int fill, int stroke) {
        final GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(px(3));
        g.setStroke(Math.max(1, px(1)), stroke);
        return g;
    }

    private int px(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
