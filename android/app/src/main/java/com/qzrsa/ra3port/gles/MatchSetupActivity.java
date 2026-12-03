package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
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
import android.widget.ImageView;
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
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Match setup - the room screen retail puts in front of a skirmish.
 *
 * <p>Why this exists: the port used to start a battle straight from an intent,
 * so "which side am I" was a launch extra with an arbitrary default, and the
 * renderer had to guess when that extra was missing (see V70-V72 in
 * {@code docs/REVERSE_LOG.md}). Retail has no such guess: the faction is picked
 * when the match is set up, and a campaign mission ships its side with the
 * level. This screen is that step.
 *
 * <p>What a room contains. The labels are the game's own strings
 * ({@code gamestrings.csf}: 参战者 / 队伍 / 颜色 / AI挑战性 / 初始资源 /
 * 游戏速度 / 超级武器), so the screen speaks the same language as the original:
 * <ul>
 *   <li><b>参战者</b> - six seats. Seat 1 is you; the rest are computers or
 *       empty. Every computer carries a faction, a team and a difficulty - the
 *       three columns a retail host sets per seat.</li>
 *   <li><b>初始资源</b> - 5000 / 10000 / 20000 / 40000.</li>
 *   <li><b>游戏速度</b> - slow / normal / fast / fastest, applied as a
 *       simulation time scale rather than by skipping frames.</li>
 *   <li><b>超级武器</b> - on/off. Off removes the superweapon buildings from
 *       the build lists and darkens the four gated protocols with 禁用.</li>
 *   <li><b>队伍</b> - no team or 1..3. Two sides on one team stop being
 *       hostile to each other, the same rule the original applies.</li>
 *   <li><b>战役 / 遭遇战</b> - a campaign level fixes the side and hides the
 *       opponent list; a skirmish lets the host build one.</li>
 * </ul>
 *
 * <p>The table is the interaction: each chip cycles its own field, so there is
 * no second screen to keep in sync with the first. On a 640x360dp landscape
 * display a separate editor panel would not fit anyway, and a hidden panel is
 * how a room ends up showing one thing and starting another.
 *
 * <p><b>颜色</b> and <b>胜利条件</b> are here too, and neither is a switch
 * that only paints a label. Colour is a per-draw multiplier against the
 * faction palette colour (the sheets are baked, so the hue moves and the
 * shading stays); the victory condition is read by an arbiter in the battle
 * that counts what each side still holds every half second. The one thing this
 * room still cannot offer is a per-seat colour, because a faction is one force
 * in this engine - the swatches therefore belong to the player's own side.
 */
public class MatchSetupActivity extends Activity {

    private static final String TAG = "ra3port";
    private static final String PREFS = "match_setup";
    private static final String PREF_STATE = "state";
    // Old keys, still read so a player who set up a match before V74 keeps it.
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

    // ------------------------------------------------------------- the room

    static final int MAX_SLOTS = 6;
    static final int SLOT_EMPTY = 0;
    static final int SLOT_HUMAN = 1;
    static final int SLOT_AI = 2;
    static final int FACTION_RANDOM = 3;

    static final String[] FACTION_LABEL = {"盟军", "苏联", "帝国", "随机"};
    static final int[] FACTION_COLOR = {0xFF6FA8D6, 0xFFD66A5A, 0xFFD9B45A, 0xFF8C8570};
    static final String[] DIFFICULTY_LABEL = {"简单", "中等", "困难", "残酷"};
    /** Damage the computers deal to us, per difficulty. */
    static final float[] DIFFICULTY_DAMAGE = {0.75f, 1f, 1.25f, 1.5f};
    /** Units in one computer's opening squad, per difficulty. */
    static final int[] DIFFICULTY_SQUAD = {2, 3, 4, 5};
    static final int[] CREDITS = {5000, 10000, 20000, 40000};
    static final String[] CREDITS_LABEL = {"5千", "1万", "2万", "4万"};
    static final float[] SPEED_MUL = {0.75f, 1f, 1.25f, 1.5f};
    static final String[] SPEED_LABEL = {"慢", "正常", "快", "极快"};
    static final String[] TEAM_LABEL = {"无队", "队伍1", "队伍2", "队伍3"};
    /** Chip labels, then the full name the briefing spells out. */
    static final String[] VICTORY_LABEL = {"基地", "全歼", "斩首"};
    static final String[] VICTORY_FULL = {"摧毁基地", "全歼敌军", "斩首行动"};

    /** One seat at the table. Seat 1 is always the player. */
    static final class Slot {
        int kind = SLOT_EMPTY;
        int faction = FACTION_RANDOM;
        int team;          // 0 = no team, 1..3 = team number
        int difficulty = 1;

        boolean ai() {
            return kind == SLOT_AI;
        }

        boolean human() {
            return kind == SLOT_HUMAN;
        }
    }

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

        boolean campaignMap() {
            return sideHint >= 0;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<MatchMap> maps = new ArrayList<>();
    private final List<View> mapRows = new ArrayList<>();
    private final List<MatchMap> mapOrder = new ArrayList<>();
    private final List<View> modeButtons = new ArrayList<>();

    private LinearLayout slotBox;
    private LinearLayout rulesBox;
    private TextView infoBox;
    private TextView rulesLabel;
    private ImageView thumbView;
    private TextView thumbNote;
    /** Map the picture on screen belongs to; guards against a late answer. */
    private MatchMap thumbFor;
    private LinearLayout mapColumn;
    private ScrollView mapScroll;
    private TextView status;
    private TextView selection;
    private TextView startLabel;
    private View startPlate;

    /** Row the list was last scrolled to, so a refresh does not fight the finger. */
    private MatchMap scrolledFor;
    private MatchMap selected;
    /** Archive key of the last match, applied once the scan lands. */
    private String rememberedKey;

    private final Slot[] slots = new Slot[MAX_SLOTS];
    private boolean campaign = true;
    private int creditsIdx = 1;    // 10000
    private int speedIdx = 1;      // normal
    private boolean superweapons = true;
    /** 0 摧毁基地, 1 全歼, 2 斩首. */
    private int victoryIdx;
    /** 颜色 index into {@link Player#HOUSE_RGB}; -1 = the faction's own. */
    private int houseIdx = -1;

    // ------------------------------------------------------------------ life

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
        for (int i = 0; i < MAX_SLOTS; ++i) slots[i] = new Slot();
        slots[0].kind = SLOT_HUMAN;
        slots[0].faction = Math.max(0, Player.indexOf(Player.side()));
        restoreState();
        buildUi();
        scanAsync();
    }

    @Override
    protected void onPause() {
        saveState();
        super.onPause();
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

        final int cw = (int) (sw * 0.95f);
        // 0.86 rather than 0.92: the test rig draws its own CPU/FPS overlay
        // over the top-left corner of the screen, and at 0.94 the room title
        // sat underneath it. A centred console at 0.86 clears it and still
        // leaves the table room to breathe.
        final int ch = (int) (sh * 0.86f);
        final LinearLayout console = new LinearLayout(this);
        console.setOrientation(LinearLayout.VERTICAL);
        console.setPadding(px(16), px(10), px(16), px(10));
        console.setBackground(HudSkin.panel(cw, ch, d, HudSkin.STRIPES_LEFT | HudSkin.RIVETS));
        final FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cw, ch);
        clp.gravity = Gravity.CENTER;
        root.addView(console, clp);

        // Header: title on the left, the discovery state on the right.
        final LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setText("红警 3 · 战斗设置");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(HudSkin.BRASS_LIT);
        header.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        status = new TextView(this);
        status.setText("正在扫描资源…");
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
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
        rlp.topMargin = px(5);
        rlp.bottomMargin = px(6);
        console.addView(rule, rlp);

        // Body: the table on the left, the map and the rules on the right -
        // the same split the original lobby uses.
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        console.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 0.50f);
        llp.rightMargin = px(12);
        body.addView(left, llp);

        left.addView(sectionLabel("参战者"));
        slotBox = new LinearLayout(this);
        slotBox.setOrientation(LinearLayout.VERTICAL);
        left.addView(slotBox);

        final LinearLayout seatActions = new LinearLayout(this);
        seatActions.setOrientation(LinearLayout.HORIZONTAL);
        final LinearLayout.LayoutParams salp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(22));
        salp.topMargin = px(3);
        left.addView(seatActions, salp);
        seatActions.addView(smallButton("+ 电脑", v -> addAi()),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        final TextView del = smallButton("− 移除", v -> removeLastAi());
        final LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        dlp.leftMargin = px(4);
        seatActions.addView(del, dlp);

        final TextView hint = new TextView(this);
        hint.setText("点阵营 / 难度 / 队伍标签切换。战役关卡由地图决定阵营。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        hint.setTextColor(0xFF6F6A52);
        hint.setPadding(px(2), px(4), 0, 0);
        left.addView(hint);

        // (The briefing block lives in the right column, above the rules:
        // the seat table needs every pixel it can get, and a two-line panel
        // under six seats was being squeezed to one clipped line.)

        final LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        body.addView(right, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 0.50f));
        right.addView(sectionLabel("地图"));
        mapScroll = new ScrollView(this);
        mapColumn = new LinearLayout(this);
        mapColumn.setOrientation(LinearLayout.VERTICAL);
        // Height is set by rebuildMapList to one row per line of chips; the
        // weight-1 spacer at the end of the column takes what is left, so the
        // rules stay at the bottom instead of a hole opening under the chips.
        mapScroll.addView(mapColumn);
        right.addView(mapScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, px(40)));

        // The room's own briefing: what the match will actually be, built
        // from the same state the intent is, so the two cannot disagree.
        // Beside it sits the map's picture - a list of names cannot tell you
        // whether the ground is a canal or an open square.
        final LinearLayout briefRow = new LinearLayout(this);
        briefRow.setOrientation(LinearLayout.HORIZONTAL);
        briefRow.setGravity(Gravity.CENTER_VERTICAL);

        infoBox = new TextView(this);
        infoBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        infoBox.setTextColor(HudSkin.BRASS_DIM);
        infoBox.setLineSpacing(px(1), 1f);
        infoBox.setPadding(px(7), px(5), px(7), px(5));
        infoBox.setBackground(plate(0x10000000, 0x2EDCC98C));
        briefRow.addView(infoBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // Square, because RTS maps are: a wide plate would letterbox a square
        // map into two thirds of the width and waste the rest.
        briefRow.addView(thumbFrame(), new LinearLayout.LayoutParams(px(50), px(50)));
        final LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = px(5);
        ilp.leftMargin = px(4);
        ilp.bottomMargin = px(4);
        right.addView(briefRow, ilp);

        // Hidden in a skirmish: every block below carries its own name, and the
        // picker above needs the 17dp more than the heading does.
        rulesLabel = sectionLabel("战斗规则");
        right.addView(rulesLabel);
        rulesBox = new LinearLayout(this);
        rulesBox.setOrientation(LinearLayout.VERTICAL);
        right.addView(rulesBox);
        // Absorbs the height a short map list did not need, so the rules sit
        // directly under the briefing instead of floating at the bottom.
        right.addView(new View(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Footer: mode on the left, the one action that matters on the right.
        final LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = px(6);
        console.addView(footer, flp);

        final LinearLayout modes = new LinearLayout(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        footer.addView(modes, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));
        modes.addView(modeChip("战役", true));
        modes.addView(modeChip("遭遇战", false));
        final TextView dev = new TextView(this);
        dev.setText("开发工具");
        dev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        dev.setTextColor(0xFF6F6A52);
        dev.setPadding(px(8), px(6), px(8), px(6));
        dev.setOnClickListener(v -> startActivity(
                new Intent(this, com.qzrsa.ra3port.MainActivity.class)));
        modes.addView(dev);

        selection = new TextView(this);
        selection.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        selection.setTextColor(HudSkin.BRASS_DIM);
        selection.setGravity(Gravity.CENTER_VERTICAL);
        footer.addView(selection, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));

        startPlate = startButton();
        footer.addView(startPlate, new LinearLayout.LayoutParams(px(150), px(36)));

        setContentView(root);
        refresh();
    }

    /**
     * The map's own picture, four to one against text.
     *
     * <p>It is a cache of a cache: the parser already shades every cell for the
     * battle and throws it away, so the room asks for the same bytes, shrinks
     * them once and keeps the small copy (see {@link MapThumb}). The plate is
     * drawn whether or not a picture ever arrives, so the row does not jump
     * when it does.
     */
    private View thumbFrame() {
        final FrameLayout box = new FrameLayout(this);
        box.setBackground(plate(0x18000000, 0x66DCC98C));
        box.setPadding(px(2), px(2), px(2), px(2));
        thumbView = new ImageView(this);
        // FIT, not CROP: a map is not a photograph, and the edges of the
        // ground are exactly what a player is trying to see. A square map in
        // this wide plate leaves two dark bars, which is honest.
        thumbView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        thumbView.setVisibility(View.INVISIBLE);
        box.addView(thumbView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        thumbNote = new TextView(this);
        thumbNote.setText("无预览");
        thumbNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 7.5f);
        thumbNote.setTextColor(0xFF6F6A52);
        thumbNote.setGravity(Gravity.CENTER);
        box.addView(thumbNote, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return box;
    }

    /**
     * Requests the selected map's picture, once per selection. Parsing a map is
     * a second of work and the answer is cached in two places, so flicking
     * between maps costs nothing after the first look at each.
     */
    private void requestThumb(final MatchMap m) {
        if (m == thumbFor) return;
        thumbFor = m;
        if (m == null) {
            thumbView.setImageDrawable(null);
            thumbView.setVisibility(View.INVISIBLE);
            thumbNote.setText("无预览");
            thumbNote.setVisibility(View.VISIBLE);
            return;
        }
        final Bitmap hit = MapThumb.cached(m.key());
        if (hit != null) {
            showThumb(m, hit);
            return;
        }
        thumbView.setVisibility(View.INVISIBLE);
        thumbNote.setText("预览中…");
        thumbNote.setVisibility(View.VISIBLE);
        final File big = m.big;
        final String entry = m.entry;
        final File terrain = m.terrain;
        try {
            io.execute(() -> {
                final Bitmap bmp = MapThumb.load(this, m.key(), big, entry, terrain);
                ui.post(() -> {
                    if (thumbFor != m) return;    // the room moved on
                    if (bmp == null) {
                        thumbView.setImageDrawable(null);
                        thumbView.setVisibility(View.INVISIBLE);
                        thumbNote.setText("无预览");
                        thumbNote.setVisibility(View.VISIBLE);
                    } else {
                        showThumb(m, bmp);
                    }
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException closing) {
            // The screen is going away; nobody is left to look at it.
        }
    }

    private void showThumb(MatchMap m, Bitmap bitmap) {
        if (thumbView == null || m != thumbFor) return;
        thumbView.setImageBitmap(bitmap);
        thumbView.setVisibility(View.VISIBLE);
        thumbNote.setVisibility(View.GONE);
    }

    private TextView sectionLabel(String text) {
        final TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        v.setTypeface(null, android.graphics.Typeface.BOLD);
        v.setTextColor(HudSkin.BRASS);
        v.setPadding(px(2), px(2), 0, px(3));
        return v;
    }

    private View modeChip(final String text, final boolean isCampaign) {
        final TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        chip.setTypeface(null, android.graphics.Typeface.BOLD);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(px(14), px(5), px(14), px(5));
        chip.setOnClickListener(v -> setCampaign(isCampaign));
        modeButtons.add(chip);
        return chip;
    }

    private View startButton() {
        final FrameLayout plate = new FrameLayout(this);
        plate.setBackground(HudSkin.button(px(150), px(36),
                getResources().getDisplayMetrics().density, HudSkin.STRIPES_TOP));
        startLabel = new TextView(this);
        startLabel.setText("开 战");
        startLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        startLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        startLabel.setGravity(Gravity.CENTER);
        plate.addView(startLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        plate.setOnClickListener(v -> startMatch());
        return plate;
    }

    // ------------------------------------------------------------- the seats

    /**
     * Rebuilt on every change. Six seats is small enough that diffing them
     * would cost more code than it saves; what matters is that one state (the
     * {@link Slot} array) drives the table, the footer and the intent, so a tap
     * can never leave two of them disagreeing.
     */
    private void rebuildSlots() {
        slotBox.removeAllViews();
        final int count = campaign ? 1 : MAX_SLOTS;
        for (int i = 0; i < count; ++i) {
            slotBox.addView(slotRow(i), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, px(22)));
        }
        if (campaign) {
            final TextView note = new TextView(this);
            note.setText("战役只有你一个；切到「遭遇战」才能加电脑。");
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
            note.setTextColor(HudSkin.BRASS_DIM);
            note.setPadding(px(2), px(3), 0, 0);
            slotBox.addView(note);
        }
    }

    private View slotRow(final int index) {
        final Slot s = slots[index];
        final boolean empty = s.kind == SLOT_EMPTY;
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(px(5), 0, px(3), 0);
        row.setBackground(plate(0x12000000, 0x2EDCC98C));

        final TextView num = new TextView(this);
        num.setText(String.valueOf(index + 1));
        num.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        num.setTextColor(empty ? 0xFF4F4B3C : HudSkin.BRASS_DIM);
        row.addView(num, new LinearLayout.LayoutParams(px(14),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView name = new TextView(this);
        name.setText(s.human() ? "你" : s.ai() ? "电脑 " + index : "空位");
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        name.setTypeface(null, empty ? android.graphics.Typeface.NORMAL
                : android.graphics.Typeface.BOLD);
        name.setTextColor(empty ? 0xFF6F6A52 : HudSkin.BRASS_LIT);
        row.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (empty) {
            final TextView hint = new TextView(this);
            hint.setText("可加入电脑");
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
            hint.setTextColor(0xFF4F4B3C);
            row.addView(hint);
            row.setOnClickListener(v -> addAiAt(index));
            return row;
        }

        // The faction shown is the level's when a campaign fixes it, otherwise
        // the seat's own pick. Cycling is disabled where the level decides.
        final int shownFaction = campaign ? campaignSide() : s.faction;
        final TextView faction = seatChip(FACTION_LABEL[shownFaction],
                FACTION_COLOR[shownFaction], !campaign);
        if (!campaign) {
            faction.setOnClickListener(v -> {
                s.faction = nextAiFaction(s.faction);
                refresh();
            });
        }
        row.addView(faction);

        if (s.ai()) {
            final TextView difficulty = seatChip(DIFFICULTY_LABEL[s.difficulty],
                    0xFFC9B27A, true);
            difficulty.setOnClickListener(v -> {
                s.difficulty = (s.difficulty + 1) % DIFFICULTY_LABEL.length;
                refresh();
            });
            row.addView(difficulty);
        } else if (campaign) {
            // Campaign difficulty is the level's difficulty setting; the same
            // three retail steps, and it scales enemy damage in the battle.
            final TextView difficulty = seatChip(DIFFICULTY_LABEL[s.difficulty],
                    0xFFC9B27A, true);
            difficulty.setOnClickListener(v -> {
                s.difficulty = (s.difficulty + 1) % DIFFICULTY_LABEL.length;
                refresh();
            });
            row.addView(difficulty);
        }

        if (!campaign) {
            final TextView team = seatChip(TEAM_LABEL[s.team],
                    s.team == 0 ? 0xFF8C8570 : 0xFFA8C08A, true);
            team.setOnClickListener(v -> {
                s.team = (s.team + 1) % TEAM_LABEL.length;
                refresh();
            });
            row.addView(team);
        }
        return row;
    }

    /**
     * Cycles a computer's faction, skipping the player's own. A same-side seat
     * is not an opponent in this engine - hostility is per faction, so an AI on
     * our side would simply be an ally - and offering it as "对手" would make
     * the seat count a lie. "随机" is still in the cycle; the roll also avoids
     * our side.
     */
    private int nextAiFaction(int current) {
        final int mine = slots[0].faction;
        int f = current;
        for (int i = 0; i < FACTION_LABEL.length; ++i) {
            f = (f + 1) % FACTION_LABEL.length;
            if (f == FACTION_RANDOM || f != mine) return f;
        }
        return current;
    }

    /** A small tappable tag inside a seat row. */
    private TextView seatChip(String text, int color, boolean tappable) {
        final TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        chip.setTextColor(color);
        chip.setPadding(px(5), px(1), px(5), px(1));
        if (tappable) chip.setBackground(plate(0x1C000000, 0x33DCC98C));
        return chip;
    }

    private TextView smallButton(String text, View.OnClickListener click) {
        final TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        b.setGravity(Gravity.CENTER);
        b.setTextColor(HudSkin.BRASS_DIM);
        b.setBackground(plate(0x14000000, 0x33DCC98C));
        b.setOnClickListener(click);
        return b;
    }

    private void addAi() {
        for (int i = 1; i < MAX_SLOTS; ++i) {
            if (slots[i].kind == SLOT_EMPTY) {
                addAiAt(i);
                return;
            }
        }
        status.setText("六个位置都满了");
    }

    private void addAiAt(int index) {
        if (index <= 0 || index >= MAX_SLOTS || campaign) return;
        final Slot s = new Slot();
        s.kind = SLOT_AI;
        s.faction = FACTION_RANDOM;
        s.difficulty = 1;
        slots[index] = s;
        refresh();
    }

    /** Removes the highest computer seat, closing the gap the way retail does. */
    private void removeLastAi() {
        for (int i = MAX_SLOTS - 1; i >= 1; --i) {
            if (!slots[i].ai()) continue;
            for (int j = i; j < MAX_SLOTS - 1; ++j) slots[j] = slots[j + 1];
            slots[MAX_SLOTS - 1] = new Slot();
            refresh();
            return;
        }
        status.setText("没有可以移除的电脑");
    }

    // ----------------------------------------------------------------- rules

    /**
     * One rule: its name and its options, on one line.
     *
     * <p>Two of these share a line, so five rules cost three rows instead of
     * five. On a 360dp-tall screen that is not a preference - the map list sits
     * above the rules and had been squeezed to a single visible row.
     */
    private LinearLayout ruleBlock(String label, String[] options, int chosen, Picker onPick) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        l.setTextColor(HudSkin.BRASS_DIM);
        row.addView(l, new LinearLayout.LayoutParams(px(30),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < options.length; ++i) {
            final int pick = i;
            final TextView chip = ruleChip(options[i], i == chosen, v -> onPick.pick(pick));
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(20), 1f);
            lp.rightMargin = px(2);
            row.addView(chip, lp);
        }
        return row;
    }

    /** Puts two rule blocks side by side, equal weight. */
    private void addRuleRow(View left, View right) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(left, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rlp.leftMargin = px(6);
        row.addView(right, rlp);
        rulesBox.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView ruleChip(String text, boolean on, View.OnClickListener click) {
        final TextView chip = new TextView(this);
        chip.setText(text);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
        chip.setTypeface(null, on ? android.graphics.Typeface.BOLD
                : android.graphics.Typeface.NORMAL);
        chip.setGravity(Gravity.CENTER);
        chip.setTextColor(on ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
        chip.setBackground(on ? plate(0x2EFFE9AE, 0x88FFE9AE)
                : plate(0x10000000, 0x2EDCC98C));
        chip.setOnClickListener(click);
        return chip;
    }

    private interface Picker {
        void pick(int index);
    }

    private void rebuildRules() {
        rulesBox.removeAllViews();
        if (campaign) {
            final TextView note = new TextView(this);
            note.setText("战役：资金、速度与超级武器由关卡决定。");
            note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
            note.setTextColor(0xFF6F6A52);
            note.setPadding(px(2), 0, 0, 0);
            rulesBox.addView(note);
            return;
        }
        addRuleRow(ruleBlock("资源", CREDITS_LABEL, creditsIdx, i -> {
            creditsIdx = i;
            refresh();
        }), ruleBlock("超武", new String[]{"开", "关"}, superweapons ? 0 : 1, i -> {
            superweapons = i == 0;
            refresh();
        }));
        addRuleRow(ruleBlock("速度", SPEED_LABEL, speedIdx, i -> {
            speedIdx = i;
            refresh();
        }), ruleBlock("胜利", VICTORY_LABEL, victoryIdx, i -> {
            victoryIdx = i;
            refresh();
        }));
        rulesBox.addView(houseRow());
    }

    /** 颜色, as six swatches - a word cannot show a colour. */
    private LinearLayout houseRow() {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView l = new TextView(this);
        l.setText("颜色");
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f);
        l.setTextColor(HudSkin.BRASS_DIM);
        // Same 30dp gutter as a rule block, so the label column lines up.
        row.addView(l, new LinearLayout.LayoutParams(px(30),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final int chosen = houseChoice();
        for (int i = 0; i < com.qzrsa.ra3port.Player.HOUSE_RGB.length; ++i) {
            final int pick = i;
            final boolean on = i == chosen;
            final float[] rgb = com.qzrsa.ra3port.Player.HOUSE_RGB[i];
            final TextView chip = new TextView(this);
            chip.setText(com.qzrsa.ra3port.Player.HOUSE_LABELS[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f);
            chip.setTypeface(null, on ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            chip.setGravity(Gravity.CENTER);
            // Dark ink: every palette entry is bright enough to carry it, and
            // white on yellow is unreadable.
            chip.setTextColor(0xF015170F);
            final android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(android.graphics.Color.rgb(
                    Math.round(rgb[0] * 255f), Math.round(rgb[1] * 255f),
                    Math.round(rgb[2] * 255f)));
            bg.setCornerRadius(px(2));
            bg.setStroke(px(on ? 2 : 1), on ? 0xFFFFE9AE : 0x66000000);
            chip.setBackground(bg);
            chip.setOnClickListener(v -> {
                houseIdx = pick;
                refresh();
            });
            final LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(0, px(20), 1f);
            lp.rightMargin = px(2);
            row.addView(chip, lp);
        }
        return row;
    }

    /** The colour in force: the room's pick, or the faction's own palette. */
    private int houseChoice() {
        if (houseIdx >= 0 && houseIdx < com.qzrsa.ra3port.Player.HOUSE_RGB.length) {
            return houseIdx;
        }
        switch (slots[0].faction) {
            case 1: return 1;   // soviet red
            case 2: return 3;   // japan gold
            default: return 0;  // allied blue
        }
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
            // Lesson order, not alphabetical: the tutorials are meant to be
            // played 1..6 and a codepoint sort scatters them.
            Collections.sort(found, (a, b) -> {
                final int ka = knownOrder(a.label);
                final int kb = knownOrder(b.label);
                if (ka != kb) return ka < kb ? -1 : 1;
                return a.label.compareTo(b.label);
            });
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

    /** Position in {@link #KNOWN_MAPS}, or a large number for an unknown map. */
    private static int knownOrder(String label) {
        for (int i = 0; i < KNOWN_MAPS.length; ++i) {
            if (KNOWN_MAPS[i][1].equals(label)) return i;
        }
        return KNOWN_MAPS.length;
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
        if (rememberedKey != null) {
            markRemembered(rememberedKey);
            rememberedKey = null;
        }
        if (selected == null || !mapVisible(selected)) {
            selected = firstVisible();
        }
        if (maps.isEmpty()) {
            status.setText("未找到地图");
        } else {
            int camp = 0;
            for (MatchMap m : maps) if (m.campaignMap()) ++camp;
            status.setText(String.format(Locale.US, "本机 %d 张地图 · 战役 %d · %s",
                    maps.size(), camp, dir == null ? "" : dir.getName()));
        }
        scrolledFor = null;
        rebuildMapList();
        refresh();
    }

    private boolean mapVisible(MatchMap m) {
        // Campaign missions are the maps that name their side. A tutorial map
        // has no side to lock and no mission briefing, so it stays in the
        // skirmish list instead of pretending to be a campaign level.
        return !campaign || m.campaignMap();
    }

    private MatchMap firstVisible() {
        for (MatchMap m : maps) {
            if (mapVisible(m)) return m;
        }
        return null;
    }

    /**
     * Builds the map picker as two chips per row.
     *
     * <p>Why not a tall list: this column shares a 360dp-tall screen with six
     * seats and five rules, and a two-line row per map left exactly one row
     * visible - a picker you cannot see is worse than a picker you have to
     * read twice. A chip carries the name and nothing else; the archive and
     * pack it will be loaded from are the room's business, not the player's,
     * and the one case that matters (a map with no model pack) is spelled out
     * in the briefing instead.
     */
    private void rebuildMapList() {
        mapColumn.removeAllViews();
        mapRows.clear();
        mapOrder.clear();
        for (MatchMap m : maps) {
            if (!mapVisible(m)) continue;
            mapOrder.add(m);
        }
        LinearLayout row = null;
        for (int i = 0; i < mapOrder.size(); ++i) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                mapColumn.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, px(20)));
            }
            final LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            clp.rightMargin = px(3);
            row.addView(mapChip(mapOrder.get(i)), clp);
        }
        // As tall as its rows, no taller: a picker that eats the whole column
        // pushes the briefing halfway down the screen in a two-map campaign.
        final int rows = Math.max(1, (mapOrder.size() + 1) / 2);
        final int height = Math.min(rows, 4) * px(20);
        final ViewGroup.LayoutParams lp = mapScroll.getLayoutParams();
        if (lp != null && lp.height != height) {
            lp.height = height;
            if (lp instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) lp).weight = 0f;
            }
            mapScroll.setLayoutParams(lp);
        }
        if (mapColumn.getChildCount() == 0) {
            final TextView empty = new TextView(this);
            empty.setText(maps.isEmpty()
                    ? "没有找到可用的地图。\n\n把 Maps*.big（或别的含 .map 的 .big）、Terrain.big、\n"
                    + "模型包 *.pak 和 gamedata.txt 放进应用的外部目录。"
                    : "这张模式下没有可用的地图。\n战役需要 camp_a## / camp_s## / camp_j## 关卡；"
                    + "教程图切到「遭遇战」可以玩。");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
            empty.setTextColor(0xFFC86A5A);
            empty.setPadding(px(6), px(4), px(6), px(4));
            mapColumn.addView(empty);
        }
    }

    private TextView mapChip(final MatchMap m) {
        final TextView chip = new TextView(this);
        chip.setText(m.label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        chip.setPadding(px(4), 0, px(4), 0);
        chip.setOnClickListener(v -> {
            selected = m;
            if (campaign && m.sideHint >= 0) slots[0].faction = m.sideHint;
            refresh();
        });
        mapRows.add(chip);
        return chip;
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

    /** The side a campaign level fixes; the seat's pick when there is none. */
    private int campaignSide() {
        return selected != null && selected.sideHint >= 0 ? selected.sideHint : slots[0].faction;
    }

    private void setCampaign(boolean on) {
        if (campaign == on) return;
        campaign = on;
        if (campaign) {
            if (selected != null && !mapVisible(selected)) selected = firstVisible();
            if (selected != null && selected.campaignMap()) slots[0].faction = selected.sideHint;
        }
        scrolledFor = null;
        rebuildMapList();
        refresh();
    }

    /**
     * Resolves "随机" for a seat, the way retail rolls it at match start.
     * {@code avoid} keeps a computer roll off the player's own side: a seat
     * that resolves to our faction would be an ally, not an opponent.
     */
    private int resolveFaction(Slot s, Random rnd, int avoid) {
        if (s.faction != FACTION_RANDOM) return s.faction;
        int f = rnd.nextInt(3);
        while (avoid >= 0 && f == avoid) f = rnd.nextInt(3);
        return f;
    }

    private int aiCount() {
        int n = 0;
        for (int i = 1; i < MAX_SLOTS; ++i) if (slots[i].ai()) ++n;
        return n;
    }

    /**
     * True when at least one computer is not on the player's team. A seat can
     * only be known to be friendly when both sides name a team and the numbers
     * match; "no team" is a group of its own, so it still counts as hostile
     * until the factions are rolled.
     */
    private boolean hasEnemySeat() {
        final int mine = slots[0].team;
        for (int i = 1; i < MAX_SLOTS; ++i) {
            if (!slots[i].ai()) continue;
            if (mine > 0 && slots[i].team == mine) continue;
            return true;
        }
        return false;
    }

    /** Why 开战 is unavailable, or null when the room is ready. */
    private String problem() {
        if (selected == null) return "先选一张地图";
        if (campaign) {
            return selected.campaignMap() ? null : "战役需要一张关卡地图";
        }
        if (aiCount() == 0) return "遭遇战至少要加一台电脑";
        // Two computers in our own team, and no other seat, would start a
        // match nobody can win: the room must contain at least one side the
        // player is actually hostile to.
        return hasEnemySeat() ? null : "电脑都在你的队伍里，至少要有一个敌对队伍";
    }

    private void refresh() {
        rebuildSlots();
        rebuildRules();
        refreshInfo();

        for (int i = 0; i < modeButtons.size(); ++i) {
            final TextView chip = (TextView) modeButtons.get(i);
            final boolean on = (i == 0) == campaign;
            chip.setTextColor(on ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
            chip.setBackground(on ? plate(0x2EFFE9AE, 0x88FFE9AE) : null);
        }

        for (int i = 0; i < mapRows.size(); ++i) {
            final TextView chip = (TextView) mapRows.get(i);
            final boolean on = mapOrder.get(i) == selected;
            chip.setTextColor(on ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
            chip.setTypeface(null, on ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            // Every chip keeps a faint plate, so the picker reads as a grid
            // rather than a paragraph of names with one highlighted.
            chip.setBackground(on ? plate(0x33FFE9AE, 0x66FFE9AE)
                    : plate(0x0C000000, 0x2ADCC98C));
        }

        if (selected != null && selected != scrolledFor) {
            scrolledFor = selected;
            final int idx = mapOrder.indexOf(selected);
            if (idx >= 0 && idx < mapRows.size()) {
                // Two chips per row: scroll by rows, not by chips.
                mapScroll.post(() -> mapScroll.smoothScrollTo(0,
                        Math.max(0, (idx / 2) * px(20) - px(6))));
            }
        }

        if (rulesLabel != null) {
            rulesLabel.setVisibility(campaign ? View.VISIBLE : View.GONE);
        }
        final String why = problem();
        if (selection != null) {
            selection.setText(why != null ? why : summary());
        }
        requestThumb(selected);
        if (startPlate != null) {
            final boolean ready = why == null;
            startPlate.setAlpha(ready ? 1f : 0.5f);
            startPlate.setEnabled(true);
            startLabel.setTextColor(ready ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
        }
        // Written here rather than only in onPause: force-stop and an app
        // update both kill the process without a pause callback, and a room
        // that forgets the seats it was just given is worse than a few extra
        // preference writes. Nothing is saved before the scan lands, so the
        // remembered map key is not overwritten with "none".
        if (selected != null) saveState();
    }

    /**
     * The briefing block under the table: what the room will hand the battle.
     * It reads the same state the intent is built from, so the two cannot
     * disagree - the panel is a view of the room, not a second description of
     * it.
     */
    private void refreshInfo() {
        if (infoBox == null) return;
        if (selected == null) {
            infoBox.setText("还没有选地图。");
            return;
        }
        // Two lines, because a full table leaves the left column about that
        // much room. Everything here is derived from the same state the intent
        // is built from, so the panel cannot promise a match the battle will
        // not start.
        final StringBuilder s = new StringBuilder();
        if (campaign) {
            final int side = campaignSide();
            s.append("关卡　").append(selected.label).append('\n')
                    .append("阵营　").append(side >= 0 ? Player.LABELS[side] : "?")
                    .append("（关卡决定） · 难度 ").append(DIFFICULTY_LABEL[slots[0].difficulty])
                    .append(" 敌军伤害 ×").append(DIFFICULTY_DAMAGE[slots[0].difficulty]);
        } else {
            s.append("电脑　");
            if (aiCount() == 0) {
                s.append("还没加电脑");
            } else {
                boolean first = true;
                for (int i = 1; i < MAX_SLOTS; ++i) {
                    final Slot a = slots[i];
                    if (!a.ai()) continue;
                    s.append(first ? "" : "、").append(i).append("号")
                            .append(a.faction == FACTION_RANDOM
                                    ? "随机" : shortFaction(a.faction))
                            .append('×').append(DIFFICULTY_SQUAD[a.difficulty]);
                    first = false;
                }
            }
            s.append('\n')
                    .append("规则　").append(CREDITS_LABEL[creditsIdx])
                    .append(" · ").append(SPEED_LABEL[speedIdx])
                    .append(" · 超武").append(superweapons ? "开" : "关")
                    .append(" · ").append(teamSummary())
                    .append(" · ").append(VICTORY_FULL[victoryIdx])
                    .append(" · ").append(com.qzrsa.ra3port.Player.HOUSE_LABELS[houseChoice()]);
        }
        // The one archive fact a player can act on: a map whose models are
        // missing draws as boxes, and nothing on the battlefield explains why.
        if (selected.pack == null) s.append('\n').append("没有模型包，只能摆盒体");
        infoBox.setText(s);
    }

    private static String shortFaction(int faction) {
        return faction >= 0 && faction < 3 ? Player.LABELS[faction].substring(0, 1) : "?";
    }

    /** Which sides share a team, in the room as it stands. */
    private String teamSummary() {
        final StringBuilder s = new StringBuilder();
        for (int f = 0; f < 3; ++f) {
            int team = -1;
            if (f == slots[0].faction && slots[0].team > 0) team = slots[0].team;
            for (int i = 1; i < MAX_SLOTS && team < 0; ++i) {
                if (slots[i].ai() && slots[i].faction == f && slots[i].team > 0) {
                    team = slots[i].team;
                }
            }
            if (team > 0) {
                s.append(s.length() == 0 ? "" : "/")
                        .append(shortFaction(f)).append(team);
            }
        }
        return s.length() == 0 ? "各自为战" : s.toString();
    }

    /** One line describing the match that 开战 would start. */
    private String summary() {        if (campaign) {
            final int side = campaignSide();
            return String.format(Locale.US, "战役 · %s · %s · 难度 %s",
                    side >= 0 ? Player.LABELS[side] : "?",
                    selected.label, DIFFICULTY_LABEL[slots[0].difficulty]);
        }
        final Slot me = slots[0];
        return String.format(Locale.US, "遭遇战 · %s · %d 台电脑 · %s · %s · 超武%s · %s",
                me.faction == FACTION_RANDOM ? "随机" : FACTION_LABEL[me.faction],
                aiCount(), CREDITS_LABEL[creditsIdx], SPEED_LABEL[speedIdx],
                superweapons ? "开" : "关", VICTORY_FULL[victoryIdx]);
    }

    private void startMatch() {
        final String why = problem();
        if (why != null) {
            status.setText(why);
            return;
        }
        final Random rnd = new Random();
        Log.i(TAG, "startMatch state: campaign=" + campaign + " creditsIdx=" + creditsIdx
                + " speedIdx=" + speedIdx + " superweapons=" + superweapons);
        final int team = campaign ? campaignSide() : resolveFaction(slots[0], rnd, -1);

        // Opponent squads: one per computer seat, sized by its difficulty.
        final StringBuilder opponents = new StringBuilder();
        final int[] factionTeam = {-1, -1, -1};
        int hardest = 0;
        if (!campaign) {
            // A faction can only be one side in this engine, so two computers
            // rolling the same side would merge into one force. "Random" hands
            // out the factions nobody has yet, and an explicit pick that
            // collides with the player's side is moved rather than started as
            // an "opponent" that never fires.
            final boolean[] usedFaction = {false, false, false};
            usedFaction[team] = true;
            for (int i = 1; i < MAX_SLOTS; ++i) {
                final Slot s = slots[i];
                if (!s.ai()) continue;
                int f;
                if (s.faction != FACTION_RANDOM) {
                    f = s.faction;
                } else {
                    int chosen = -1;
                    int free = 0;
                    for (int k = 0; k < 3; ++k) if (!usedFaction[k]) ++free;
                    if (free > 0) {
                        int pick = rnd.nextInt(free);
                        for (int k = 0; k < 3; ++k) {
                            if (usedFaction[k]) continue;
                            if (pick-- == 0) { chosen = k; break; }
                        }
                    }
                    if (chosen < 0) {
                        do { chosen = rnd.nextInt(3); } while (chosen == team);
                    }
                    f = chosen;
                }
                if (f == team) {
                    int alt = rnd.nextInt(3);
                    while (alt == team) alt = rnd.nextInt(3);
                    Log.i(TAG, "seat " + (i + 1) + " shares the player's side "
                            + Player.SIDES[team] + "; moved to " + Player.SIDES[alt]);
                    f = alt;
                }
                usedFaction[f] = true;
                opponents.append(opponents.length() == 0 ? "" : ",")
                        .append(Player.SIDES[f]).append(':')
                        .append(DIFFICULTY_SQUAD[s.difficulty]);
                hardest = Math.max(hardest, s.difficulty);
                if (s.team > 0) {
                    // Same faction on two different teams cannot be expressed:
                    // allegiance is per faction in this engine. First seat wins
                    // and the log says so rather than silently picking one.
                    if (factionTeam[f] >= 0 && factionTeam[f] != s.team) {
                        Log.i(TAG, "team conflict on " + Player.SIDES[f]
                                + " (seat " + (i + 1) + " wants " + s.team
                                + ", already team " + factionTeam[f] + ")");
                    } else {
                        factionTeam[f] = s.team;
                    }
                }
            }
            // The player's own team, and the default for sides with no seat:
            // everyone on their own team unless the room said otherwise.
            final int mine = slots[0].team;
            if (mine > 0) factionTeam[team] = mine;
        }
        final StringBuilder teams = new StringBuilder();
        for (int f = 0; f < 3; ++f) {
            final int t = factionTeam[f] > 0 ? factionTeam[f] : f;
            teams.append(teams.length() == 0 ? "" : ",").append(t);
        }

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
        // Rules. A campaign level owns its resources and pace, so the room's
        // skirmish settings must not leak into it: 10000 / normal speed /
        // superweapons on is the retail default, and the difficulty chip is
        // the one knob a campaign actually offers. `startcredits` also tells
        // the battle this is a fresh match, which is what makes it reset the
        // stored ledger instead of carrying the previous match's balance in.
        final int startCredits = campaign ? CREDITS[1] : CREDITS[creditsIdx];
        final float speedMul = campaign ? 1f : SPEED_MUL[speedIdx];
        // `campaign || superweapons`, not `!campaign || ...`: a campaign always
        // has them, a skirmish uses the room's switch.
        final boolean sw = campaign || superweapons;
        i.putExtra("startcredits", startCredits);
        i.putExtra("speed", speedMul);
        i.putExtra("superweapons", sw);
        i.putExtra("teams", teams.toString());
        // A campaign level's objective lives in its script, which this port
        // does not run, so the one arbiter it can honour is the standard one.
        i.putExtra("victory", campaign ? 0 : victoryIdx);
        i.putExtra("house", houseChoice());
        if (!campaign) {
            if (opponents.length() > 0) i.putExtra("opponents", opponents.toString());
            // One global damage multiplier has to stand for per-seat
            // difficulties; the hardest seat setting it is the only choice that
            // does not quietly weaken the opponent the player asked to be hard.
            i.putExtra("aidmg", DIFFICULTY_DAMAGE[hardest]);
        } else {
            i.putExtra("aidmg", DIFFICULTY_DAMAGE[slots[0].difficulty]);
        }

        saveState();

        Log.i(TAG, String.format(Locale.US,
                "match start: %s, %s side %s (hint %d), pack %s, terrain %s",
                campaign ? "campaign" : "skirmish", selected.label, Player.SIDES[team],
                selected.sideHint, selected.pack == null ? "-" : selected.pack.getName(),
                selected.terrain == null ? "-" : selected.terrain.getName())
                + String.format(Locale.US, "; seats %d, ai %d, credits %d, speed x%.2f,"
                        + " superweapons %s, teams %s, ai damage x%.2f, victory %s, colour %s",
                campaign ? 1 : 1 + aiCount(), campaign ? 0 : aiCount(), startCredits,
                speedMul, sw ? "on" : "off", teams,
                DIFFICULTY_DAMAGE[campaign ? slots[0].difficulty : hardest],
                VICTORY_FULL[campaign ? 0 : victoryIdx],
                com.qzrsa.ra3port.Player.HOUSE_LABELS[houseChoice()]));
        startActivity(i);
    }

    // ------------------------------------------------------------ persistence

    /**
     * The whole room, in one JSON blob, written on every change and again in
     * {@link #onPause} (the screen is paused as the battle starts), so
     * reopening the lobby shows exactly the room that was left.
     */
    private void saveState() {
        try {
            final org.json.JSONObject o = new org.json.JSONObject();
            o.put("campaign", campaign);
            o.put("credits", creditsIdx);
            o.put("speed", speedIdx);
            o.put("sw", superweapons);
            o.put("victory", victoryIdx);
            o.put("house", houseIdx);
            if (selected != null) o.put("map", selected.key());
            final org.json.JSONArray arr = new org.json.JSONArray();
            for (int i = 0; i < MAX_SLOTS; ++i) {
                final Slot s = slots[i];
                final org.json.JSONObject j = new org.json.JSONObject();
                j.put("k", s.kind);
                j.put("f", s.faction);
                j.put("t", s.team);
                j.put("d", s.difficulty);
                arr.put(j);
            }
            o.put("slots", arr);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(PREF_STATE, o.toString()).apply();
        } catch (org.json.JSONException e) {
            Log.w(TAG, "state save failed: " + e.getMessage());
        }
    }

    private void restoreState() {
        final SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        final String raw = p.getString(PREF_STATE, null);
        if (raw != null) {
            try {
                final org.json.JSONObject o = new org.json.JSONObject(raw);
                campaign = o.optBoolean("campaign", campaign);
                creditsIdx = clamp(o.optInt("credits", creditsIdx), CREDITS.length);
                speedIdx = clamp(o.optInt("speed", speedIdx), SPEED_MUL.length);
                superweapons = o.optBoolean("sw", superweapons);
                victoryIdx = clamp(o.optInt("victory", victoryIdx), VICTORY_LABEL.length);
                houseIdx = o.optInt("house", houseIdx);
                if (houseIdx >= com.qzrsa.ra3port.Player.HOUSE_RGB.length) houseIdx = -1;
                rememberedKey = o.optString("map", null);
                if (rememberedKey != null && rememberedKey.isEmpty()) rememberedKey = null;
                final org.json.JSONArray arr = o.optJSONArray("slots");
                if (arr != null) {
                    for (int i = 0; i < MAX_SLOTS && i < arr.length(); ++i) {
                        final org.json.JSONObject j = arr.optJSONObject(i);
                        if (j == null) continue;
                        final Slot s = new Slot();
                        s.kind = clamp(j.optInt("k", SLOT_EMPTY), 3);
                        s.faction = clamp(j.optInt("f", FACTION_RANDOM), FACTION_LABEL.length);
                        s.team = clamp(j.optInt("t", 0), TEAM_LABEL.length);
                        s.difficulty = clamp(j.optInt("d", 1), DIFFICULTY_LABEL.length);
                        slots[i] = s;
                    }
                }
                // Seat 1 is the player by definition; a stored file that says
                // otherwise is corrupt, not a valid room.
                slots[0].kind = SLOT_HUMAN;
                Log.i(TAG, "room restored: " + raw);
                return;
            } catch (org.json.JSONException e) {
                Log.w(TAG, "state restore failed (" + e.getMessage() + "), using defaults");
            }
        }
        // Migration from the V73 keys.
        campaign = p.getBoolean(PREF_CAMPAIGN, campaign);
        final int side = Player.indexOf(p.getString(PREF_SIDE, Player.side()));
        if (side >= 0) slots[0].faction = side;
        rememberedKey = p.getString(PREF_MAP, null);
    }

    private static int clamp(int v, int n) {
        return v < 0 ? 0 : Math.min(v, n - 1);
    }

    // ------------------------------------------------------------------ misc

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
