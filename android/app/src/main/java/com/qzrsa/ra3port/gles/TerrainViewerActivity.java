package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.qzrsa.ra3port.Economy;
import com.qzrsa.ra3port.NativeBridge;
import com.qzrsa.ra3port.Rank;
import com.qzrsa.ra3port.Save;

import java.util.Locale;

/**
 * Displays a native-decoded RA3 map as an interactive GLES scene: terrain mesh
 * with the real tile atlas, extruded object boxes, map lighting, fog and water.
 * Touch layout follows the mobile RTS convention: one finger slides the map,
 * two fingers pan further, a pinch zooms, a two-finger twist orbits the camera,
 * a tap selects or orders, a long-press drag box-selects and a double tap
 * resets the camera.
 */
public class TerrainViewerActivity extends Activity {
    public static final String EXTRA_BIGPATH = "bigpath";
    public static final String EXTRA_MAPNAME = "mapname";
    public static final String EXTRA_TERRAINBIG = "terrainbig";
    public static final String EXTRA_MODELPACK = "modelpack";
    /** Object stats table written by tools/object_defs.py --stats. */
    public static final String EXTRA_GAMEDATA = "gamedata";
    /** Weapon damage table written by tools/object_defs.py --weapondata. */
    public static final String EXTRA_WEAPONDATA = "weapondata";
    /** Armour multiplier table written by tools/object_defs.py --armordata. */
    public static final String EXTRA_ARMORDATA = "armordata";
    /** Optional object type name; the camera drops onto the first placement of it. */
    public static final String EXTRA_FOCUS = "focus";
    /**
     * Optional comma separated list of model type names. Each one is stood on the
     * map at true world scale so decoded geometry can be inspected in context.
     */
    public static final String EXTRA_GALLERY = "gallery";
    private static final String TAG = "ra3port";

    private TerrainRenderer renderer;
    /** Retail sound effects; null whenever the sfx folder is not on the device. */
    private Sfx sfx;
    private TextView info;
    private TextView title;
    /** Shown only while a construction vehicle is selected: unpack it. */
    private PlateButton deployChip;
    private BuildBar buildBar;
    private boolean debugHud;
    private boolean drawOreMarkers = true;
    private String baseInfo = "";
    private String pickedInfo = "";
    /** Last selection line written to logcat, so it is logged once per change. */
    private String loggedInfo = "";
    private float lastX;
    private float lastY;
    private float downX;
    private float downY;
    private long downMs;
    private long lastTapMs;
    private long prevTapMs;
    private Runnable boxSelectStart;
    private boolean boxSelecting;
    /** Distance between the first two pointers, for telling a pinch from a drag. */
    private float lastSpan;
    /**
     * What a one-finger drag does. True (the default, and what a mobile RTS
     * does): draw a selection marquee, exactly the gesture the desktop marquee
     * became on a phone. False: slide the camera, the pre-V87 behaviour, kept
     * for players who would rather pan with one finger.
     *
     * <p>The two cannot share a gesture, and the box was the one that lost:
     * it sat behind a 320 ms hold, so a player who dragged - the obvious thing
     * - panned the map and never found the marquee at all.
     */
    private boolean dragBoxes = true;
    private boolean multiTouch;
    private boolean suppressTap;
    private float boxX0;
    private float boxY0;
    private SelectionOverlay boxOverlay;
    private MinimapView minimap;
    private AbilityBar abilityBar;
    private GroupBar groupBar;
    private TextView levelText;
    private TextView xpText;
    /** Top-of-screen bar shown while a finished building waits for a cell. */
    private LinearLayout placeBar;
    private TextView placeName;
    private View[] rankTicks;
    /** Ticks in the bottom-left experience gauge. */
    private static final int RANK_TICKS = 12;
    /** Kills already paid out as experience, so a poll only banks the delta. */
    private int bankedKills;
    /** Rank the last poll reported, so only an actual rank-up is logged. */
    private int bankedLevel = -1;
    private final android.os.Handler hud = new android.os.Handler(
            android.os.Looper.getMainLooper());
    /** Result card and the two lines on it; null until the HUD is built. */
    private View resultPanel;
    private TextView resultTitle;
    private TextView resultBody;
    /** Set once, so a decided match does not re-show the card every poll. */
    private boolean resultShown;

    /** Mission-objectives card; hidden by default, toggled by the 目标 chip. */
    private View objectivesPanel;
    private LinearLayout objectivesList;
    private PlateButton objectivesChip;
    /** Trigger-area overlay chip, and whether the overlay is currently on. */
    private PlateButton areaChip;
    private boolean areaOverlayOn;
    /** Script tree browser (V123): chip plus a drill-down panel. */
    private ScriptBrowser scriptBrowser;
    /** Decoded gamestrings labels, upper-case keys. Shared across activities. */
    private static java.util.HashMap<String, String> sCsfLabels;
    private static String sCsfBigLoaded;
    /** Auto-hide callback, cancelled when the card is opened by hand. */
    private Runnable objectivesHide;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Side index of the open tab, matching the renderer's team ids. */
    /**
     * Allegiance of the player, as the renderer's team index. This used to be
     * "whichever build tab is open"; it is now the one faction the player
     * swore to, so a power cast near a Soviet tab still lands on the player's
     * own team.
     */
    private int sideIndex() {
        return com.qzrsa.ra3port.Player.team();
    }

    /**
     * Banks the commander's kill experience and repaints the rank gauge.
     *
     * <p>Kills are counted by the renderer per side; only the delta since the
     * last poll is paid out, so the total can never double-count.
     */
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (renderer != null) {
                final int killed = renderer.killsOf(sideIndex());
                if (killed > bankedKills) {
                    Rank.add((killed - bankedKills) * 120);
                    android.util.Log.i("ra3port", "xp +" + (killed - bankedKills) * 120
                            + " total " + Rank.xp() + " level " + Rank.level());
                    bankedKills = killed;
                }
            }
            // A rank-up is what clears the next protocol, so it is worth a log
            // line: the screenshot of the strip alone cannot say whether the
            // tile lit up from a kill or from the debug jump.
            final int lv = Rank.level();
            if (lv != bankedLevel) {
                bankedLevel = lv;
                android.util.Log.i("ra3port", "rank " + lv + " xp " + Rank.xp()
                        + " points " + Rank.points());
            }
            refreshRank();
            syncPlacementUi();
            if (groupBar != null) groupBar.refresh();
            // The base writes one line when it opens the match: "MCV delivered"
            // or "this map has no MCV mesh". The strip is under the emulator's
            // stats overlay, so the same line also goes out as a toast.
            if (renderer != null) {
                final String baseLine = renderer.takeBaseHint();
                if (!baseLine.isEmpty()) {
                    pickedInfo = baseLine;
                    applyInfo();
                    final android.widget.Toast t = android.widget.Toast.makeText(
                            TerrainViewerActivity.this,
                            baseLine, android.widget.Toast.LENGTH_LONG);
                    t.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(52));
                    t.show();
                    android.util.Log.i("ra3port", "base hint: " + baseLine);
                }
            }
            showResultIfDecided();
            hud.postDelayed(this, 500);
        }
    };

    /**
     * The end-of-match card: what happened, how long it took, and the two
     * ways on. A scrim rather than a banner, because a banner over a live
     * battlefield reads as a status line and the player keeps tapping at a
     * match that is already decided.
     */
    private void buildResultPanel(FrameLayout root) {
        final LinearLayout scrim = new LinearLayout(this);
        scrim.setOrientation(LinearLayout.VERTICAL);
        scrim.setGravity(Gravity.CENTER);
        scrim.setBackgroundColor(0xC0090B08);
        // Swallows taps: the battle underneath is over, and a stray tap would
        // otherwise still order a dead army around.
        scrim.setClickable(true);
        scrim.setVisibility(View.GONE);

        final HudPanel card = new HudPanel(this, HudSkin.RIVETS);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(26), dp(16), dp(26), dp(14));

        resultTitle = new TextView(this);
        resultTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f);
        resultTitle.setTypeface(Typeface.DEFAULT_BOLD);
        resultTitle.setGravity(Gravity.CENTER);
        resultTitle.setLetterSpacing(0.14f);
        card.addView(resultTitle);

        resultBody = new TextView(this);
        resultBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        resultBody.setTextColor(HudSkin.BRASS_DIM);
        resultBody.setGravity(Gravity.CENTER);
        resultBody.setLineSpacing(dp(2), 1f);
        resultBody.setPadding(0, dp(8), 0, dp(14));
        card.addView(resultBody);

        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        final PlateButton lobby = plateButton("返回大厅", HudSkin.BRASS_LIT, v -> backToLobby());
        final PlateButton stay = plateButton("留在战场", HudSkin.BRASS_DIM,
                v -> scrim.setVisibility(View.GONE));
        final LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.rightMargin = dp(8);
        row.addView(lobby, blp);
        row.addView(stay);
        card.addView(row);

        // An explicit width: a dialog that spans the screen reads as a banner,
        // and the panel's own frame is drawn at whatever size it is given.
        scrim.addView(card, new LinearLayout.LayoutParams(
                Math.min(dp(360), getResources().getDisplayMetrics().widthPixels * 3 / 4),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        resultPanel = scrim;
    }

    /** A brass plate with a label - the smallest piece of HUD chrome here. */
    private PlateButton plateButton(String label, int color, View.OnClickListener click) {
        final PlateButton b = new PlateButton(this, label, color);
        b.setOnClickListener(click);
        return b;
    }

    /**
     * The mission-objectives card: one row per objective from the map's
     * MissionObjectives chunk, with the shown text resolved through
     * gamestrings.csf. Bonus objectives (the chunk's isBonus byte) get a
     * ★ prefix. The card opens itself once loaded and closes after ten
     * seconds; the 目标 chip brings it back.
     */
    private void buildObjectivesPanel(FrameLayout root, int chipRight) {
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setVisibility(View.GONE);
        wrap.setClickable(false);

        final HudPanel card = new HudPanel(this, HudSkin.RIVETS);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));

        final TextView title = new TextView(this);
        title.setText("任务目标");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(HudSkin.BRASS_LIT);
        title.setPadding(0, 0, 0, dp(6));
        card.addView(title);

        objectivesList = new LinearLayout(this);
        objectivesList.setOrientation(LinearLayout.VERTICAL);
        card.addView(objectivesList);

        // Tapping the card parks it; the chip is the way back.
        card.setOnClickListener(v -> setObjectivesVisible(false));

        wrap.addView(card, new FrameLayout.LayoutParams(
                Math.min(dp(300), getResources().getDisplayMetrics().widthPixels / 2),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(wrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));
        ((FrameLayout.LayoutParams) wrap.getLayoutParams()).leftMargin = dp(8);
        ((FrameLayout.LayoutParams) wrap.getLayoutParams()).topMargin = dp(30);
        objectivesPanel = wrap;

        final PlateButton chip = plateButton("目标", HudSkin.BRASS_DIM, v ->
                setObjectivesVisible(objectivesPanel.getVisibility() != View.VISIBLE));
        final FrameLayout.LayoutParams chipLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.gravity = Gravity.END | Gravity.TOP;
        chipLp.rightMargin = chipRight;
        chipLp.topMargin = dp(50);
        chip.setVisibility(View.GONE);
        root.addView(chip, chipLp);
        objectivesChip = chip;
    }

    /**
     * The trigger-area overlay chip, sitting under 目标.
     *
     * <p>Off by default and only shown when the map actually carries polygons.
     * These regions are map-authoring scaffolding (reveal-shroud bounds, spawn
     * guards, script zones) that retail Red Alert 3 never paints; drawing them
     * unconditionally made one custom map read as a broken magenta texture.
     */
    private void buildAreaChip(FrameLayout root, int chipRight) {
        final PlateButton chip = plateButton("区域", HudSkin.BRASS_DIM, v -> {
            areaOverlayOn = !areaOverlayOn;
            if (renderer != null) renderer.setAreaOverlayVisible(areaOverlayOn);
            ((PlateButton) v).retitle(areaOverlayOn ? "区域 ✓" : "区域",
                    areaOverlayOn ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
        });
        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.END | Gravity.TOP;
        lp.rightMargin = chipRight;
        lp.topMargin = dp(92);
        chip.setVisibility(View.GONE);
        root.addView(chip, lp);
        areaChip = chip;
    }

    /**
     * The script-browser chip, sitting under 区域.
     *
     * <p>Campaign maps carry a real logic tree (cannes: 10 player slots, 53
     * groups, 258 scripts, 275 conditions and 683 actions); skirmish and custom
     * maps carry none. The chip only appears once the trees actually parsed, so
     * its presence is the honest answer to "does this map have scripts".
     */
    private void buildScriptsPanel(FrameLayout root, String bigPath, String mapName,
            int chipRight) {
        final PlateButton chip = plateButton("脚本", HudSkin.BRASS_DIM, v -> {
            if (scriptBrowser == null) return;
            scriptBrowser.toggle();
            ((PlateButton) v).retitle(scriptBrowser.isVisible() ? "脚本 ✓" : "脚本",
                    scriptBrowser.isVisible() ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
        });
        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.END | Gravity.TOP;
        lp.rightMargin = chipRight;
        lp.topMargin = dp(134);
        chip.setVisibility(View.GONE);
        root.addView(chip, lp);

        scriptBrowser = new ScriptBrowser(this, root, chip);
        scriptBrowser.load(bigPath, mapName);
    }

    private void setObjectivesVisible(boolean show) {
        if (objectivesPanel == null) return;
        if (objectivesHide != null) {
            hud.removeCallbacks(objectivesHide);
            objectivesHide = null;
        }
        objectivesPanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && objectivesHide == null) {
            objectivesHide = () -> objectivesPanel.setVisibility(View.GONE);
            hud.postDelayed(objectivesHide, 10000);
        }
    }

    /**
     * Reads the map's objectives and the game strings off the UI thread, then
     * fills the card. Missing chunk or missing string table is not an error -
     * the chip just never appears (skirmish and custom maps have no script).
     */
    private void loadMissionObjectives(String bigPath, String mapName, String terrainBig) {
        // Prefer the Chinese table when the device has one, fall back to
        // English; either way the CSF lives inside the language .big.
        String stringsBig = null;
        final java.io.File base = getExternalFilesDir(null);
        for (String name : new String[]{"ChineseT.big", "English.big"}) {
            final java.io.File f = new java.io.File(base, name);
            if (f.exists()) {
                stringsBig = f.getAbsolutePath();
                break;
            }
        }
        final String csfBig = stringsBig;
        new Thread(() -> {
            String raw = null;
            try {
                raw = NativeBridge.nativeMissionObjectives(bigPath, mapName, terrainBig);
            } catch (Throwable t) {
                Log.w(TAG, "objectives read failed: " + t.getMessage());
            }
            if (raw == null || raw.isEmpty()) {
                Log.i(TAG, "objectives: map has no MissionObjectives chunk");
                return;
            }
            java.util.HashMap<String, String> labels = loadCsfLabels(csfBig);
            final java.util.List<String[]> rows = new java.util.ArrayList<>();
            for (String line : raw.split("\n")) {
                final String[] f = line.split("\u0001");
                if (f.length < 5) continue;
                final String title = f[1].isEmpty() ? f[0] : lookupCsf(labels, f[1]);
                final String desc = lookupCsf(labels, f[2]);
                rows.add(new String[]{title, desc, f[3]});
            }
            if (rows.isEmpty()) return;
            Log.i(TAG, "objectives: " + rows.size() + " resolved");
            runOnUiThread(() -> {
                if (objectivesList == null) return;
                // Primary first, bonus last - retail lists them in chunk order
                // but the bonus goal reads better at the bottom.
                rows.sort((a, b) -> (a[2].equals("1") ? 1 : 0) - (b[2].equals("1") ? 1 : 0));
                objectivesList.removeAllViews();
                for (String[] row : rows) {
                    final boolean bonus = "1".equals(row[2]);
                    final TextView t = new TextView(this);
                    t.setText((bonus ? "★ " : "") + row[0]);
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                    t.setTextColor(bonus ? 0xFFFFD873 : HudSkin.BRASS_LIT);
                    t.setTypeface(Typeface.DEFAULT_BOLD);
                    objectivesList.addView(t);
                    if (!row[1].isEmpty()) {
                        final TextView d = new TextView(this);
                        d.setText(row[1]);
                        d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
                        d.setTextColor(HudSkin.BRASS_DIM);
                        d.setPadding(bonus ? dp(14) : 0, 0, 0, dp(5));
                        objectivesList.addView(d);
                    } else {
                        t.setPadding(0, 0, 0, dp(5));
                    }
                }
                if (objectivesChip != null) objectivesChip.setVisibility(View.VISIBLE);
                hud.postDelayed(() -> {
                    if (objectivesPanel != null) setObjectivesVisible(true);
                }, 1200);
            });
        }, "ra3-objectives").start();
    }

    /** CSF label lookup that ignores case: maps store mixed-case labels. */
    private static String lookupCsf(java.util.HashMap<String, String> labels, String key) {
        if (labels == null || key == null || key.isEmpty()) return "";
        return labels.getOrDefault(key.toUpperCase(Locale.ROOT), "");
    }

    /** Decodes gamestrings.csf once per big file, shared across activities. */
    private static synchronized java.util.HashMap<String, String> loadCsfLabels(String csfBig) {
        if (csfBig == null) return null;
        if (sCsfLabels != null && csfBig.equals(sCsfBigLoaded)) return sCsfLabels;
        String[] lines = null;
        try {
            lines = NativeBridge.nativeCsfStrings(csfBig, "data\\gamestrings.csf");
        } catch (Throwable t) {
            Log.w("ra3port", "csf read failed: " + t.getMessage());
        }
        if (lines == null || lines.length == 0) return null;
        final java.util.HashMap<String, String> out = new java.util.HashMap<>(lines.length * 2);
        for (String line : lines) {
            final int at = line.indexOf('\u0001');
            if (at <= 0) continue;
            out.put(line.substring(0, at).toUpperCase(Locale.ROOT),
                    line.substring(at + 1));
        }
        sCsfLabels = out;
        sCsfBigLoaded = csfBig;
        Log.i("ra3port", "csf labels: " + out.size() + " from " + csfBig);
        return out;
    }

    /** Pops the card the first time the arbiter reports a result. */
    private void showResultIfDecided() {
        if (resultShown || resultPanel == null || renderer == null) return;
        final int r = renderer.matchResult();
        if (r == 0) return;
        resultShown = true;
        final boolean win = r == 1;
        final float secs = renderer.matchSeconds();
        resultTitle.setText(win ? "胜  利" : "失  败");
        resultTitle.setTextColor(win ? 0xFFFFD873 : 0xFFD2705F);
        final String tally = renderer.tallyLine();
        resultBody.setText(String.format(Locale.US, "%s\n用时 %d:%02d · 歼敌 %d",
                renderer.matchReason(), (int) (secs / 60f), (int) (secs % 60f),
                renderer.killsOf(sideIndex()))
                + (tally.isEmpty() ? "" : "\n" + tally));
        android.util.Log.i("ra3port", "result tally: "
                + tally.replace('\n', '|'));
        resultPanel.setVisibility(View.VISIBLE);
        Log.i(TAG, "result card: " + (win ? "victory" : "defeat")
                + " - " + renderer.matchReason());
    }

    /**
     * Leaves the battle for the room screen. The lobby is normally the caller
     * and sits right below in the back stack; when the battle was launched
     * directly (the debug extras, a script) there is nothing to return to, so
     * the room is started instead of dropping the player on the launcher.
     */
    private void backToLobby() {
        if (isTaskRoot()) startActivity(new Intent(this, MatchSetupActivity.class));
        finish();
    }

    /**
     * Shows or hides the placement bar and says why the cell under the finger
     * is red.
     *
     * <p>Polled with the rank gauge rather than pushed from the sidebar: the
     * order finishes on the sidebar's own clock, and half a second before the
     * bar appears is invisible next to the build time that just elapsed.
     */
    private void syncPlacementUi() {
        if (placeBar == null) return;
        final boolean held = renderer != null && renderer.placing();
        placeBar.setVisibility(held ? View.VISIBLE : View.GONE);
        if (!held) return;
        final String type = renderer.placingType();
        final String why = renderer.placementHint();
        final String name = type == null
                ? "建筑" : com.qzrsa.ra3port.GameData.display(type);
        placeName.setText((why == null || why.isEmpty())
                ? name + " · 点地面放下" : name + " · " + why);
    }

    private void refreshRank() {
        if (levelText == null || rankTicks == null) return;
        final int lv = Rank.level();
        final Object tag = levelText.getTag();
        if (!(tag instanceof Integer) || (Integer) tag != lv) {
            levelText.setTag(lv);
            levelText.setText(String.valueOf(lv));
        }
        if (xpText != null) xpText.setText(Rank.readout());
        final int lit = Math.round(RANK_TICKS * Rank.progress());
        for (int i = 0; i < rankTicks.length; ++i) {
            rankTicks[i].setBackgroundColor(i < lit ? 0xFFFFD873 : 0xFF2C3024);
        }
    }

    /**
     * Resolves an armed commander power at the tapped point. The money is only
     * spent once a valid target exists, so a mis-tap costs nothing.
     */
    private void castAbility(int index, float sx, float sy) {
        if (renderer == null || abilityBar == null) return;
        final AbilityBar.Power p = abilityBar.power(index);
        if (p == null) {
            abilityBar.clearArmed();
            return;
        }
        final float[] ground = renderer.groundAt(sx, sy);
        if (ground == null) {
            abilityBar.clearArmed();
            pickedInfo = "目标点不在战场上";
            applyInfo();
            return;
        }
        final int side = sideIndex();
        // A drop needs a mesh the loaded pack can actually draw. Resolve it
        // before paying, so a missing mesh costs nothing.
        String paraUnit = null;
        if (p.kind == AbilityBar.KIND_DROP) {
            paraUnit = renderer.firstWithMesh(
                    AbilityBar.paraCandidates(com.qzrsa.ra3port.Player.side()));
            if (paraUnit == null) {
                abilityBar.clearArmed();
                pickedInfo = "本图模型包没有可空降的步兵";
                applyInfo();
                return;
            }
        }
        // A rift with nothing selected would burn its recharge on an empty
        // order, so it is refused before the timer starts, not after.
        if (p.kind == AbilityBar.KIND_WARP && renderer.selectedMobileCount() == 0) {
            abilityBar.clearArmed();
            pickedInfo = p.name + "：先选中要传送的部队";
            applyInfo();
            return;
        }
        // Re-check the gates now that a target exists: the arming ring stays on
        // while the player pans, and the superweapon may have been sold or
        // shelled flat in between.
        final String blocked = abilityBar.blockedReason(index);
        if (blocked != null) {
            abilityBar.clearArmed();
            pickedInfo = blocked;
            applyInfo();
            return;
        }
        // Payment after the target checks: a mis-tap or a missing mesh must
        // not cost the player anything.
        if (!abilityBar.fire(index)) {
            pickedInfo = "资金不足，无法施放" + p.name;
            applyInfo();
            return;
        }
        // Radius travels in metres (the retail unit) and lands in world units
        // through the map's own scale, so the footprint is the same number of
        // cells on every map.
        final float radius = p.radius * renderer.metersToWorld();
        switch (p.kind) {
            case AbilityBar.KIND_DROP: {
                // Three riflemen on the marker, spread so they do not spawn
                // inside each other.
                for (int k = 0; k < 3; ++k) {
                    final float a = k * 2.094f;
                    renderer.requestSpawnAt(paraUnit, side,
                            ground[0] + (float) Math.cos(a) * 0.02f,
                            ground[1] + (float) Math.sin(a) * 0.02f);
                }
                pickedInfo = p.name + "：部队抵达";
                break;
            }
            case AbilityBar.KIND_STRIKE: {
                final int hits = renderer.strikeAt(ground[0], ground[1],
                        radius, p.amount, side);
                pickedInfo = p.name + " 命中 " + hits + " 个目标";
                break;
            }
            case AbilityBar.KIND_FREEZE: {
                final int n = renderer.freezeAt(ground[0], ground[1],
                        radius, p.seconds, side);
                pickedInfo = p.name + " 冻结 " + n + " 个目标";
                break;
            }
            case AbilityBar.KIND_SHIELD: {
                final int n = renderer.shieldAt(ground[0], ground[1],
                        radius, p.seconds, side);
                pickedInfo = p.name + " 护住 " + n + " 个单位";
                break;
            }
            case AbilityBar.KIND_WARP: {
                final int n = renderer.warpSelectedTo(ground[0], ground[1]);
                pickedInfo = p.name + " 传送 " + n + " 个单位";
                break;
            }
            case AbilityBar.KIND_PULL: {
                final int n = renderer.pullAt(ground[0], ground[1],
                        radius, p.amount, side);
                pickedInfo = p.name + " 牵引 " + n + " 个目标";
                break;
            }
            case AbilityBar.KIND_DOT: {
                final int n = renderer.irradiateAt(ground[0], ground[1],
                        radius, p.amount, p.seconds, side);
                pickedInfo = p.name + " 污染 " + n + " 个目标";
                break;
            }
            default: {
                final int n = renderer.healAt(ground[0], ground[1],
                        radius, p.amount, side);
                pickedInfo = p.name + " 修复 " + n + " 个单位";
                break;
            }
        }
        applyInfo();
    }

    /** One of the two square switches the retail HUD keeps left of the map. */
    private TextView hudSwitch(String glyph) {
        final TextView t = new TextView(this);
        t.setText(glyph);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(HudSkin.BRASS_LIT);
        t.setTextSize(13f);
        t.setBackground(HudSkin.button(dp(20), dp(20),
                getResources().getDisplayMetrics().density, 0));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(20), dp(20)));
        return t;
    }

    /** The sidebar gear: quality settings. MSAA flips require the EGL
     * context to be rebuilt, so picking the other tier recreates the
     * activity; the choice persists in prefs for the next launch too. */
    private void showQualitySettings() {
        final android.content.SharedPreferences gfx =
                getSharedPreferences("gfx", MODE_PRIVATE);
        final boolean msaa = gfx.getBoolean("msaa", true);
        new android.app.AlertDialog.Builder(this)
                .setTitle("画质设置")
                .setSingleChoiceItems(
                        new String[]{"高清（MSAA 抗锯齿）", "流畅（关闭抗锯齿）"},
                        msaa ? 0 : 1,
                        (dlg, which) -> {
                            final boolean want = which == 0;
                            if (want != msaa) {
                                gfx.edit().putBoolean("msaa", want).apply();
                                recreate();
                            }
                            dlg.dismiss();
                        })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** Two-finger twist tracking: the previous angle between the two pointers. */
    private float lastTwistAngle;
    private boolean twistValid;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String bigPath = getIntent().getStringExtra(EXTRA_BIGPATH);
        String mapName = getIntent().getStringExtra(EXTRA_MAPNAME);
        if (bigPath == null || mapName == null) {
            finish();
            return;
        }
        // The commander's ledger survives process death; read it before
        // the HUD is built, so the balance and the corner gauge come up
        // already correct.
        Save.bind(this);
        Save.restore();
        mapName = mapName.replace('/', '\\');
        String terrainBig = getIntent().getStringExtra(EXTRA_TERRAINBIG);
        if (terrainBig == null || terrainBig.isEmpty()) {
            terrainBig = getExternalFilesDir(null) + "/Terrain.big";
        }

        final String finalMapName = mapName;
        final String finalTerrainBig = terrainBig;
        String modelPack = getIntent().getStringExtra(EXTRA_MODELPACK);
        if (modelPack == null || modelPack.isEmpty()) {
            modelPack = getExternalFilesDir(null) + "/tutorial.pak";
        }
        final String finalModelPack = modelPack;
        // Health / cost / build time from the compiled GameObject payloads.
        // Missing is not fatal: the scene still renders, the selection line just
        // stops showing numbers.
        String gameData = getIntent().getStringExtra(EXTRA_GAMEDATA);
        if (gameData == null || gameData.isEmpty()) {
            gameData = getExternalFilesDir(null) + "/gamedata.txt";
        }
        final int statCount = com.qzrsa.ra3port.GameData.load(gameData);
        Log.i(TAG, "gamedata rows: " + statCount + " (" + gameData + ")");
        // Veteran thresholds, packed into the APK from the ExperienceLevel
        // records (tools/veteran_defs.py). Missing means no unit can be
        // promoted; the fights themselves still work.
        try {
            final int vetRows = com.qzrsa.ra3port.Veteran.loadFromAssets(
                    getAssets().open("veteran.json"));
            Log.i(TAG, "veteran rows: " + vetRows);
        } catch (Exception e) {
            Log.w(TAG, "veteran.json missing (" + e.getMessage() + ")");
        }
        // Firepower and armour, decoded from the warhead nuggets and the
        // `<type>Armor` tables (tools/object_defs.py --weapondata/--armordata).
        final String weaponData = getIntent().getStringExtra(EXTRA_WEAPONDATA) != null
                ? getIntent().getStringExtra(EXTRA_WEAPONDATA)
                : getExternalFilesDir(null) + "/weapondata.txt";
        final String armorData = getIntent().getStringExtra(EXTRA_ARMORDATA) != null
                ? getIntent().getStringExtra(EXTRA_ARMORDATA)
                : getExternalFilesDir(null) + "/armordata.txt";
        com.qzrsa.ra3port.WeaponData.loadWeapons(weaponData);
        com.qzrsa.ra3port.WeaponData.loadArmor(armorData);
        final String focusType = getIntent().getStringExtra(EXTRA_FOCUS);
        final float focusDistance = getIntent().getFloatExtra("dist", 0f);
        final float focusPitch = getIntent().getFloatExtra("pitch", -1f);
        final String gallerySpec = getIntent().getStringExtra(EXTRA_GALLERY);
        // The decode wall (terrain summary, atlas, model counts) is dev
        // diagnostics; the game look is a single RA3-style hint line, so the
        // wall only shows behind --ez debug true.
        debugHud = getIntent().getBooleanExtra("debug", false);
        // `--ez noore true` draws the minimap without the ore flecks: the only
        // way to tell "the flecks cost frames" from "the map costs frames".
        drawOreMarkers = !getIntent().getBooleanExtra("noore", false);
        title = new TextView(this);
        title.setText("RA3 原生地形 / GLES 场景（单击选中·双击选同类·拖动平移·双指旋转/缩放·长按拖动框选·点小地图跳转）");
        title.setTextColor(0xffc8a55a);
        title.setTextSize(12f);
        title.setPadding(12, 8, 12, 4);
        title.setVisibility(debugHud ? View.VISIBLE : View.GONE);
        info = new TextView(this);
        info.setTextColor(0xffe8dfc8);
        info.setTextSize(12f);
        info.setPadding(12, debugHud ? 0 : 6, 12, 6);
        // Two lines in game mode: the selection line plus its flavour text.
        info.setMaxLines(debugHud ? Integer.MAX_VALUE : 3);
        GLSurfaceView view = new GLSurfaceView(this);
        view.setEGLContextClientVersion(2);
        // Quality setting: 4x MSAA needs an EGL config with sample buffers,
        // which must be chosen before the context exists. Stored in prefs;
        // the sidebar gear flips it and recreates the activity (EGL contexts
        // cannot gain samples after creation).
        final android.content.SharedPreferences gfxPrefs =
                getSharedPreferences("gfx", MODE_PRIVATE);
        // What one finger does has to be known before the switch that shows it
        // is built, not on the first touch: an install that chose "pan" must
        // come back with the pan glyph already on the plate.
        dragBoxes = getSharedPreferences("ui", MODE_PRIVATE)
                .getBoolean("dragSelect", true);
        final boolean msaaFinal = gfxPrefs.getBoolean("msaa", true);
        if (msaaFinal) {
            view.setEGLConfigChooser((egl, display) -> {
                final javax.microedition.khronos.egl.EGLConfig[] cfg =
                        new javax.microedition.khronos.egl.EGLConfig[1];
                final int[] num = new int[1];
                final int[] attrs = {
                        javax.microedition.khronos.egl.EGL10.EGL_RED_SIZE, 8,
                        javax.microedition.khronos.egl.EGL10.EGL_GREEN_SIZE, 8,
                        javax.microedition.khronos.egl.EGL10.EGL_BLUE_SIZE, 8,
                        javax.microedition.khronos.egl.EGL10.EGL_DEPTH_SIZE, 16,
                        javax.microedition.khronos.egl.EGL10.EGL_SAMPLE_BUFFERS, 1,
                        javax.microedition.khronos.egl.EGL10.EGL_SAMPLES, 4,
                        javax.microedition.khronos.egl.EGL10.EGL_NONE};
                if (egl.eglChooseConfig(display, attrs, cfg, 1, num)
                        && num[0] > 0) return cfg[0];
                // This driver has no MSAA surface: fall back to plain 888/16
                // instead of failing GL surface creation entirely.
                final int[] plain = {
                        javax.microedition.khronos.egl.EGL10.EGL_RED_SIZE, 8,
                        javax.microedition.khronos.egl.EGL10.EGL_GREEN_SIZE, 8,
                        javax.microedition.khronos.egl.EGL10.EGL_BLUE_SIZE, 8,
                        javax.microedition.khronos.egl.EGL10.EGL_DEPTH_SIZE, 16,
                        javax.microedition.khronos.egl.EGL10.EGL_NONE};
                egl.eglChooseConfig(display, plain, cfg, 1, num);
                return num[0] > 0 ? cfg[0] : null;
            });
        }
        renderer = new TerrainRenderer();
        // Retail sound effects live next to the model packs in the app's own
        // files directory. Absent folder = silent port, which is how every
        // build up to V128 behaved, so nothing downstream may assume audio.
        sfx = getIntent().getBooleanExtra("nosfx", false) ? null : Sfx.load(this);
        renderer.setSfx(sfx);
        // Debug: `--ez nobase true` opens a sandbox with no yard at all, which
        // is the only way to see the sidebar refuse a structure before the MCV
        // is unpacked.
        renderer.skipStartingBase = getIntent().getBooleanExtra("nobase", false);
        // Ownership is resolved from Player.team(), and a campaign level ships
        // one army: the launch default (Allied) is usually not the one on the
        // ground. The renderer then adopts the map's side and writes it back to
        // Player, which leaves the sidebar painting another army's protocols
        // over the troops the player actually commands. Repaint it on the UI
        // thread when the renderer says so.
        renderer.setSideAdoptListener((team, label) -> hud.post(
                () -> applyAdoptedSide(team, label)));
        // Diagnostic: --ez noanim true draws the pack's bind pose, which tells a
        // broken skin apart from a broken mesh.
        renderer.setAnimationEnabled(!getIntent().getBooleanExtra("noanim", false));
        // `--ez nocull true` turns the per-instance frustum test off: the A/B
        // half of "is the frame rate the view's or the map's".
        renderer.setCullInstances(!getIntent().getBooleanExtra("nocull", false));
        renderer.setCullDebug(getIntent().getBooleanExtra("culldebug", false));
        renderer.setPropBatching(!getIntent().getBooleanExtra("nopropbatch", false));
        // `--ez nolod true` drops the far prop boxes, so the whole-map view can
        // be captured with and without them and the two compared pixel by pixel.
        renderer.setPropLod(!getIntent().getBooleanExtra("nolod", false));
        // `--ez nolightyaw true` puts the sun back to ignoring an instance's yaw
        // (how every prop was lit before V101), for the A/B screenshot.
        renderer.setLightWithYaw(!getIntent().getBooleanExtra("nolightyaw", false));
        // `--ez novbo true` keeps static geometry in client-side arrays instead
        // of buffer objects. Same vertices, same picture, one per-frame copy
        // more - the A/B for every frame-time claim about uploads.
        renderer.setUseVbo(!getIntent().getBooleanExtra("novbo", false));
        // `--ez noterrain true` leaves the ground out of the frame. Nothing to
        // look at, everything to learn: it prices the half-million ground
        // vertices against the props in a timed pair.
        renderer.setSkipTerrain(getIntent().getBooleanExtra("noterrain", false));
        // `--ez noterraincull true` draws every ground chunk, for the A/B that
        // proves the chunks leave no hole behind.
        renderer.setTerrainCull(!getIntent().getBooleanExtra("noterraincull", false));
        // `--ez nocliffshade true` leaves the ground untinted, which is the A/B
        // for the slope shading: same vertices, same draws, only the colour
        // attribute differs.
        renderer.setCliffShade(!getIntent().getBooleanExtra("nocliffshade", false));
        // `--ez nosubdiv true` leaves the cliff texture/tint on but restores the
        // 2-cell ground mesh: the A/B for V106's subdivision alone.
        renderer.setCliffSubdivide(!getIntent().getBooleanExtra("nosubdiv", false));
        // `--ei skinthreads N` fans animation poses and per-instance matrices
        // out to N worker cores, with the render thread taking the last slice.
        // The default is one - serial on the render thread - because that is
        // what measured fastest on every scene tried: a frame's pose work is
        // one or two calls of ~170 us plus a matrix range, and the hand-off and
        // big.LITTLE scheduling cost of splitting it exceeded the arithmetic
        // saved. `--ei skinthreads 2` or `3` still reaches the parallel path for
        // A/B, and the log now prints `serial`/`fanout` so the two are never
        // confused. See REVERSE_LOG V108 for the numbers.
        renderer.setSkinThreads(getIntent().getIntExtra("skinthreads", 1));
        // `--el seed N` sets the seed every simulated random draw derives from.
        // Networking needs two devices to agree exactly, and the spawn-time
        // weapon cooldown was the one place the simulation read a global
        // random stream. Fixed default so a replay of the same map is
        // reproducible; a real lobby will carry the host's value here.
        renderer.setMatchSeed(getIntent().getLongExtra("seed", 0x524133L));
        renderer.setStateHash(!getIntent().getBooleanExtra("nohash", false));
        // `--ez nofarpose true` keeps re-skinning units that are only a few
        // pixels tall, the way it was before their poses were held.
        renderer.setFreezeFarPoses(!getIntent().getBooleanExtra("nofarpose", false));
        // The other two thirds of the same split: props out, then the
        // simulation out, leaving a frame of water and HUD quads to subtract.
        renderer.setSkipProps(getIntent().getBooleanExtra("noprops", false));
        renderer.setSkipLogic(getIntent().getBooleanExtra("nologic", false));
        // `--ez noalpha true` turns off the foliage cut-out: leaves go square,
        // and the frame time says what the discard costs.
        renderer.setNoAlphaTest(getIntent().getBooleanExtra("noalpha", false));
        // Frame-time forensics: `--ez finish true` waits for the GPU so the
        // number is real work rather than the next refresh, and `--ef res 0.5`
        // shades a quarter of the pixels so the fill cost and the submission
        // cost can be told apart. Neither one changes the scene.
        renderer.setGpuFinish(getIntent().getBooleanExtra("finish", false));
        final float renderScale = getIntent().getFloatExtra("res", 1f);
        if (renderScale != 1f) renderer.setRenderScale(renderScale);
        // Units stand where the map put them until they are given an order, as
        // in retail. The old default was a patrol demo - every unit circling
        // its spawn point - which read as units wandering off on their own and
        // made a preplaced unit a moving target for a tap. --ez patrol true
        // brings the circling back for screenshots that want motion.
        renderer.setUnitsPatrol(getIntent().getBooleanExtra("patrol", false));
        // --ez frame N pins every model to frame N of its clip, so two builds
        // can be compared on an identical pose instead of a random phase.
        renderer.setFixedFrame(getIntent().getIntExtra("frame", -1));
        // --ez stagger false restores the old lockstep pose. On by default:
        // each unit of the same type samples its clip at its own phase.
        renderer.setStaggerAnimation(getIntent().getBooleanExtra("stagger", true));
        renderer.setStaggerLog(getIntent().getBooleanExtra("staggerlog", false));
        // --ez combat false holds fire. On by default: armed units of different
        // sides engage each other inside their own AttackRange, which is the
        // only way to see the decoded damage numbers work.
        renderer.setCombat(getIntent().getBooleanExtra("combat", true));
        // Debug: `--ef damage 0.4` wounds the first friendly structure that
        // stands up, so the repair key can be tried without an enemy.
        final float damageFrac = getIntent().getFloatExtra("damage", 0f);
        if (damageFrac > 0f) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    final String hit = renderer.debugDamageOwn(damageFrac);
                    if (hit == null) {
                        hud.postDelayed(this, 1500);
                        return;
                    }
                    android.util.Log.i("ra3port", "debug damage " + hit);
                }
            }, 3000);
        }
        // Debug: `--ei credits 5000` refills the pool after the save restore,
        // so a test run can cast several powers without waiting on harvesters.
        final int bonus = getIntent().getIntExtra("credits", 0);
        if (bonus > 0) com.qzrsa.ra3port.Economy.set(bonus);

        // --- match settings from the setup screen -------------------------
        // A lobby start carries its starting balance. It is applied after
        // Save.restore() so a new match never inherits the previous one's
        // bank, and it resets the stored rank: RA3 ranks are earned within a
        // match, not carried across matches, which is also why the commander
        // strip starts back at "协议 1/N".
        final int startCredits = getIntent().getIntExtra("startcredits", -1);
        if (startCredits >= 0) {
            com.qzrsa.ra3port.Economy.set(startCredits);
            com.qzrsa.ra3port.Rank.set(0);
            com.qzrsa.ra3port.Save.persist();
            Log.i(TAG, "match credits " + startCredits + ", rank reset");
        }
        // Game speed and difficulty, both from the room settings.
        final float speed = getIntent().getFloatExtra("speed", 0f);
        if (speed > 0f) renderer.setTimeScale(speed);
        final float aiDamage = getIntent().getFloatExtra("aidmg", 0f);
        if (aiDamage > 0f) renderer.setEnemyDamageMul(aiDamage);
        // Superweapons have two halves: the build list and the four gated
        // protocols. The build list is read when the sidebar is built below,
        // so the flag has to be set before that happens.
        final boolean superweapons = getIntent().getBooleanExtra("superweapons", true);
        com.qzrsa.ra3port.GameData.superweaponsAllowed = superweapons;
        Log.i(TAG, "match rules: speed x" + (speed > 0f ? speed : 1f)
                + ", superweapons " + (superweapons ? "on" : "off")
                + (aiDamage > 0f ? String.format(Locale.US, ", ai damage x%.2f", aiDamage) : ""));
        // Victory condition and house colour, the other two room controls.
        // Both have a neutral default (摧毁基地, the faction's own colour), so a
        // launch without a room - the debug extras, a campaign shortcut - still
        // starts a match that can be won or lost.
        renderer.setVictoryCondition(getIntent().getIntExtra("victory", 0));
        final int house = getIntent().getIntExtra("house", -1);
        if (house >= 0 && house < com.qzrsa.ra3port.Player.HOUSE_RGB.length) {
            final float[] rgb = com.qzrsa.ra3port.Player.HOUSE_RGB[house];
            renderer.setHouseColor(rgb[0], rgb[1], rgb[2]);
        }
        // Debug: `--ei rank 4` jumps the commander to that rank, which is what
        // clears the lower protocols on the strip. Must land before the strip
        // is built, since every tile is painted from Rank at construction.
        final int jump = getIntent().getIntExtra("rank", 0);
        if (jump > 0) {
            com.qzrsa.ra3port.Rank.setLevel(jump);
            android.util.Log.i("ra3port", "rank jump " + com.qzrsa.ra3port.Rank.level()
                    + " xp " + com.qzrsa.ra3port.Rank.xp()
                    + " points " + com.qzrsa.ra3port.Rank.points());
        }
        // Debug: `--es player soviet` starts the session as another faction.
        // Must land before the sidebar is built - the tabs, the open page and
        // the commander strip all read Player during construction.
        final String startSide = getIntent().getStringExtra("player");
        if (startSide != null && !startSide.isEmpty() && !"auto".equals(startSide)) {
            com.qzrsa.ra3port.Player.setSide(startSide);
            // This is the port's match setup - retail picks the faction in the
            // lobby, and a campaign mission ships it with the level. What was
            // chosen there outranks anything the map implies, so it is pinned
            // rather than re-derived on every tap. `--es player auto` opts out
            // and lets the level decide.
            renderer.pinPlayerTeam(sideIndex());
            android.util.Log.i("ra3port", "player side "
                    + com.qzrsa.ra3port.Player.side() + " team " + sideIndex());
        }
        // Debug: `--ei wipe <team+1>` removes a whole side a couple of seconds
        // in, which is how the victory arbiter gets tested without a full
        // battle. 1 allied, 2 soviet, 3 japan.
        final int wipe = getIntent().getIntExtra("wipe", 0);
        if (wipe > 0) {
            hud.postDelayed(() -> {
                renderer.requestWipe(wipe - 1);
                Log.i(TAG, "debug wipe queued for side " + (wipe - 1));
            }, 2500);
        }
        // Debug: `--ei foes 3` drops three hostiles beside the first own
        // structure. Used to check the freeze and shield powers, which need
        // live targets; the tutorial map ships none.
        final int foes = getIntent().getIntExtra("foes", 0);
        // Opponents from the room: `faction:count` per AI slot, e.g.
        // "soviet:3,japan:2". Placed like the debug wave - after the map is
        // assembled, retried until the renderer has its instances.
        final String opponents = getIntent().getStringExtra("opponents");
        if (opponents != null && !opponents.isEmpty()) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (renderer.spawnOpponents(opponents, sideIndex(),
                            startCredits > 0 ? startCredits : 8000) == 0) {
                        hud.postDelayed(this, 1500);
                    }
                }
            }, 3000);
        }
        if (foes > 0) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (renderer.debugSpawnFoes(foes, sideIndex()) == 0) {
                        hud.postDelayed(this, 1500);
                    }
                }
            }, 3000);
        }
        // Debug: `--es lookat "0.66,0"` puts the camera on a world point, which
        // is how an opponent's base gets photographed without driving there.
        // `--ef camdist 0.2` on top of it is the pinch adb cannot perform:
        // a ten-man skirmish is four pixels wide at the default distance.
        final float camDist = getIntent().getFloatExtra("camdist", 0f);
        final String lookAt = getIntent().getStringExtra("lookat");
        if (lookAt != null && "ai".equals(lookAt.trim())) {
            // The computer's base is chosen by geometry while the scene is
            // built, so its coordinates are not known on the command line. Poll
            // for it: the camera lands on the yard as soon as there is one.
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    final float[] p = renderer.firstAiBase();
                    if (p == null) {
                        hud.postDelayed(this, 2000);
                        return;
                    }
                    renderer.centerOnWorld(p[0], p[1]);
                    if (camDist > 0f) renderer.setCamDistance(camDist);
                    android.util.Log.i(TAG, "camera -> ai base " + p[0] + "," + p[1]);
                }
            }, 4000);
        } else if (lookAt != null && lookAt.contains(",")) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    final String[] xy = lookAt.split(",");
                    try {
                        final float wx = Float.parseFloat(xy[0].trim());
                        final float wz = Float.parseFloat(xy[1].trim());
                        renderer.centerOnWorld(wx, wz);
                        if (camDist > 0f) renderer.setCamDistance(camDist);
                        android.util.Log.i(TAG, "camera -> " + wx + "," + wz);
                    } catch (NumberFormatException ignored) {
                        // a typo in a debug flag is not worth a crash
                    }
                }
            }, 6000);
        }
        // Debug: `--ei vet 4` promotes every unit already on the map, so the
        // chevrons can be photographed without fighting for them. Runs after
        // the foe drop for the same reason - the spawns are added later.
        final int vet = getIntent().getIntExtra("vet", 0);
        if (vet > 0) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    renderer.setVeterancy(vet);
                }
            }, 3500);
        }
        // Debug: `--ei tracerms 2500` stretches the shot flash so a screenshot
        // taken over adb can catch it.
        if (getIntent().getIntExtra("tracerms", 0) > 0) {
            renderer.setTracerLife(getIntent().getIntExtra("tracerms", 0) / 1000f);
        }
        // Debug: `--es fight a,b` drops two units of opposite sides next to the
        // camera so a fight can be watched without clicking through the sidebar.
        final String fight = getIntent().getStringExtra("fight");
        if (fight != null && !fight.isEmpty()) {
            for (String t : fight.split(",")) {
                if (!t.trim().isEmpty()) renderer.requestSpawnAuto(t.trim());
            }
        }
        // Debug: `--ei aiarmy 9` fields that many of the computer's own men at
        // its yard, so the defence can be measured against a real army instead
        // of the two or three a tutorial build order produces.
        final int aiArmy = getIntent().getIntExtra("aiarmy", 0);
        if (aiArmy > 0) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (renderer.debugFieldAiArmy(aiArmy) == 0) {
                        hud.postDelayed(this, 1500);
                    }
                }
            }, 5000);
        }
        // Debug: `--es raid "type,type" --ei raidms 45000` drops those units
        // into the computer's yard once its base exists, so the defence can be
        // watched without playing a raid by hand. Delayed on purpose: the base
        // is built over the first half-minute.
        final String raid = getIntent().getStringExtra("raid");
        if (raid != null && !raid.isEmpty()) {
            final long at = Math.max(5000, getIntent().getIntExtra("raidms", 45000));
            // --es raidat "x,z" drops them on that point instead of the yard:
            // the outpost is the case where a recall target actually matters.
            float rx = Float.NaN, rz = Float.NaN;
            final String raidAt = getIntent().getStringExtra("raidat");
            if (raidAt != null && raidAt.contains(",")) {
                try {
                    final String[] p = raidAt.split(",");
                    rx = Float.parseFloat(p[0].trim());
                    rz = Float.parseFloat(p[1].trim());
                } catch (NumberFormatException ignored) {
                    rx = Float.NaN;
                    rz = Float.NaN;
                }
            }
            final float dropX = rx, dropZ = rz;
            // --ei raidteam 1 puts the raiders on the player's own side. Needed
            // to stage a fight the computer can lose: a raider on a third team
            // is shot at with the difficulty multiplier and dies before it has
            // touched anything, which measures the drop rather than the army.
            final int raidTeam = getIntent().getIntExtra("raidteam", -1);
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    final int n = renderer.debugRaidAt(raid, dropX, dropZ, raidTeam);
                    android.util.Log.i(TAG, "debug raid -> " + n + " units");
                }
            }, at);
        }
        // Debug: `--es waterbuild "sovietbarracks"` stands that structure on the
        // widest open water so the pad under it can be inspected. Also points
        // the camera at the spot it picked.
        final String waterBuild = getIntent().getStringExtra("waterbuild");
        if (waterBuild != null && !waterBuild.isEmpty()) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    final String where = renderer.debugBuildOnWater(waterBuild);
                    if (where == null) {
                        hud.postDelayed(this, 1500);
                        return;
                    }
                    final String[] p = where.split(",");
                    try {
                        renderer.centerOnWorld(Float.parseFloat(p[0]),
                                Float.parseFloat(p[1]));
                    } catch (NumberFormatException ignored) {
                        // the build still happened; only the framing is lost
                    }
                    android.util.Log.i(TAG, "water build at " + where);
                }
            }, 6000);
        }
        // Debug: `--es base mcv` drops a construction vehicle even on a map
        // whose own base is already unpacked, which is how the deploy chip and
        // the placement gate get exercised without hunting for a map.
        if ("mcv".equals(getIntent().getStringExtra("base"))) {
            hud.postDelayed(() -> {
                if (renderer != null) renderer.debugDeliverMcv(sideIndex());
            }, 7000);
        }
        // Debug: `--es place "sovietbarracks"` skips the build clock and puts
        // the type straight into the placement hand, so the footprint cursor can
        // be photographed without waiting out a production queue.
        final String placeType = getIntent().getStringExtra("place");
        if (placeType != null && !placeType.isEmpty()) {
            hud.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (renderer.placing()) return;
                    if (renderer.beginPlacement(placeType,
                            com.qzrsa.ra3port.Player.team())) {
                        pickedInfo = "放置模式：" + placeType;
                        applyInfo();
                        syncPlacementUi();
                        android.util.Log.i(TAG, "debug place: holding " + placeType);
                        return;
                    }
                    hud.postDelayed(this, 1500);
                }
            }, 6000);
        }
        // Debug: `--es buy "sovietconscript,sovietbarracks"` runs paid orders
        // without the sidebar clock, which is how the delivery point is
        // checked: a bought unit has to come out of its factory door.
        final String buy = getIntent().getStringExtra("buy");
        // Debug: `--es buildrow "alliedbarracks,sovietbarracks,japanbarracks"`
        // lays the types out on a row in front of the camera and starts each
        // one's own construction sequence, so the three ways of putting a
        // structure up can be photographed side by side - and so the sequence
        // can be timed without tapping through the sidebar.
        final String buildRow = getIntent().getStringExtra("buildrow");
        if (buildRow != null && !buildRow.isEmpty()) {
            renderer.setBuildTimeScale(getIntent().getFloatExtra("buildslow", 1f));
            renderer.setBuildTrace(getIntent().getBooleanExtra("buildtrace", false));
            hud.postDelayed(() -> {
                if (renderer == null) return;
                final String[] types = buildRow.split(",");
                for (int i = 0; i < types.length; ++i) {
                    final String t = types[i].trim();
                    if (t.isEmpty()) continue;
                    final float off = (i - (types.length - 1) / 2f) * 0.062f;
                    renderer.spawnAtCameraOffset(t, off);
                }
                android.util.Log.i(TAG, "debug buildrow: " + buildRow);
            }, 7000);
        }        if (buy != null && !buy.isEmpty()) {
            hud.postDelayed(() -> {
                if (renderer == null) return;
                for (String t : buy.split(",")) {
                    if (!t.trim().isEmpty()) {
                        renderer.requestSpawn(t.trim(),
                                com.qzrsa.ra3port.Player.team());
                    }
                }
                android.util.Log.i(TAG, "debug buy: " + buy);
            }, 7000);
        }
        // --ei cull 1 keeps counter-clockwise faces, 2 keeps clockwise ones.
        // Infantry meshes are double walled and the inner wall's UVs land on the
        // empty half of the sheet, which is what turns a soldier into a striped
        // shirt; buildings have a single wall and never showed it.
        renderer.setCullMode(getIntent().getIntExtra("cull", 0));
        // --ez alpha true drops texels below half alpha instead of drawing them
        // black, which is what RA3's own shaders do for character sheets.
        renderer.setAlphaTest(getIntent().getBooleanExtra("alpha", false));
        // Debug: `--ez water false` hides the translucent water plane, which is
        // the quickest way to tell whether a blue cast comes from water or from
        // the map's own textures and lighting.
        if (getIntent().hasExtra("boxes")) {
            renderer.setPlaceholderBoxes(getIntent().getBooleanExtra("boxes", false));
        }
        if (getIntent().hasExtra("water")) {
            renderer.setWaterOverride(getIntent().getBooleanExtra("water", true));
        }
        // --ez trans 0..3 selects how the decoded scalar translation channels
        // enter the bone chain; 0 keeps the bind pivot (the old behaviour).
        NativeBridge.nativeTranslationMode(getIntent().getIntExtra("trans", 0));
        view.setRenderer(renderer);
        // The text panel floats over the scene instead of sitting above it: the
        // viewport keeps one size for the whole session (so the picture does not
        // jump when a status line wraps) and a touch is 1:1 with the surface.
        FrameLayout root = new FrameLayout(this);
        root.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        boxOverlay = new SelectionOverlay(this);
        root.addView(boxOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        // RA3 look: a slim dark strip with a gold hairline under it, not a
        // solid text wall covering the top of the map.
        panel.setBackgroundColor(debugHud ? 0xB0000000 : 0x66000000);
        panel.addView(title);
        panel.addView(info);
        // Retail puts "deploy" on the MCV's command card. A phone has no room
        // for a full command card, so the one order that matters appears as a
        // chip under the status line, and only while an MCV is selected - a
        // permanently visible button would look like scenery.
        deployChip = plateButton("⛏ 展开基地车", HudSkin.BRASS_LIT, v -> {
            if (renderer == null) return;
            renderer.requestDeploy(com.qzrsa.ra3port.Player.team());
            pickedInfo = "正在展开基地车…";
            applyInfo();
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        });
        root.addView(panel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // Bottom-left, to the right of the rank disc: within thumb reach, clear
        // of the protocol strip above it and of the telemetry overlay an
        // emulator paints across the top edge.
        final FrameLayout.LayoutParams deployLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        deployLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        deployLp.bottomMargin = dp(58);
        root.addView(deployChip, deployLp);
        // ---- Retail RA3 HUD: two floating brass islands on the right edge,
        // the minimap module at the top and the build panel at the foot, with
        // the battlefield showing between them - the retail split. No faction
        // plate: the retail plate belongs to the side panel, and the tabs
        // already say which side is open.
        //
        // Width: the desktop column is ~13% of a 16:9 frame, but 13% of a
        // phone is narrower than a fingertip, so it is widened to ~21% and no
        // further - a third of the screen was eating the battlefield. Height:
        // the grid takes whatever rows are left between the map block and the
        // bottom edge, capped at four.
        final int screenH = getResources().getConfiguration().screenHeightDp;
        final int screenW = getResources().getConfiguration().screenWidthDp;
        final int topDp = Math.max(22, Math.min(44, screenH / 14));
        final int columnDp = Math.max(118,
                Math.min(158, Math.round(screenW * 0.215f)));
        // The minimap well is only as wide as the column minus the switch
        // column and the power bar, and the map itself is taller than wide -
        // a short well letterboxes it into two black bars. Giving the well
        // ~30% of the screen height makes the map fill it edge to edge.
        final int mapDp = Math.max(92,
                Math.min(150, Math.round(screenH * 0.30f)));
        // Same tile maths as BuildBar: 4dp of grid padding a side, 3dp gaps.
        final int tileDp = Math.max(30, (columnDp - 8 - 9) / 3);
        final int rowDp = tileDp + 3;
        // Command row, tabs, progress bar, their gaps and a gap in the middle.
        final int chromeDp = 28 + 3 + 24 + 3 + 3 + 10 + 10;
        final int rows = Math.max(2, Math.min(4,
                (screenH - topDp - mapDp - chromeDp) / rowDp));
        final int gridDp = rows * rowDp;

        minimap = new MinimapView(this);
        buildBar = new BuildBar(this, renderer, columnDp, gridDp);
        buildBar.setSettingsListener(this::showQualitySettings);

        // Minimap module: the two square switches, the power column, the map.
        final HudPanel mapBlock = new HudPanel(this,
                HudSkin.STRIPES_LEFT | HudSkin.RIVETS);
        mapBlock.setOrientation(LinearLayout.HORIZONTAL);
        mapBlock.setPadding(dp(4), dp(4), dp(4), dp(4));

        final LinearLayout switches = new LinearLayout(this);
        switches.setOrientation(LinearLayout.VERTICAL);
        // The two square plates under the minimap. They used to be paint: one
        // switches what a one-finger drag does, the other puts the camera back
        // where it started - the two things a player reaches for mid-battle.
        final TextView dragSwitch = hudSwitch(dragBoxes ? "▭" : "✥");
        dragSwitch.setOnClickListener(v -> {
            dragBoxes = !dragBoxes;
            getSharedPreferences("ui", MODE_PRIVATE).edit()
                    .putBoolean("dragSelect", dragBoxes).apply();
            dragSwitch.setText(dragBoxes ? "▭" : "✥");
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            final android.widget.Toast t = android.widget.Toast.makeText(this,
                    dragBoxes ? "单指拖动＝框选部队（双指平移）"
                            : "单指拖动＝平移镜头（按住不动再拖＝框选）",
                    android.widget.Toast.LENGTH_SHORT);
            t.setGravity(Gravity.CENTER, 0, dp(70));
            t.show();
            android.util.Log.i(TAG, "drag mode -> " + (dragBoxes ? "box" : "pan"));
        });
        switches.addView(dragSwitch);
        final TextView homeSwitch = hudSwitch("◍");
        homeSwitch.setOnClickListener(v -> {
            renderer.resetCamera();
            v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            final android.widget.Toast t = android.widget.Toast.makeText(this,
                    "视角已复位", android.widget.Toast.LENGTH_SHORT);
            t.setGravity(Gravity.CENTER, 0, dp(70));
            t.show();
        });
        switches.addView(homeSwitch);
        mapBlock.addView(switches, new LinearLayout.LayoutParams(
                dp(20), ViewGroup.LayoutParams.MATCH_PARENT));

        final PowerBar power = new PowerBar(this);
        buildBar.setPowerBar(power);
        power.setOnClickListener(v -> {
            final android.widget.Toast t = android.widget.Toast.makeText(this,
                    power.readout(), android.widget.Toast.LENGTH_SHORT);
            t.setGravity(Gravity.CENTER, 0, dp(60));
            t.show();
        });
        final LinearLayout.LayoutParams powerLp = new LinearLayout.LayoutParams(
                dp(8), ViewGroup.LayoutParams.MATCH_PARENT);
        powerLp.leftMargin = dp(3);
        powerLp.rightMargin = dp(4);
        mapBlock.addView(power, powerLp);

        mapBlock.addView(minimap, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        final FrameLayout.LayoutParams mapLp = new FrameLayout.LayoutParams(
                dp(columnDp), dp(mapDp));
        mapLp.gravity = Gravity.END | Gravity.TOP;
        mapLp.topMargin = dp(topDp);
        mapLp.rightMargin = dp(4);
        root.addView(mapBlock, mapLp);

        final FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                dp(columnDp), ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.END | Gravity.BOTTOM;
        barLp.rightMargin = dp(4);
        barLp.bottomMargin = dp(8);
        root.addView(buildBar, barLp);

        // ---- Bottom-left: the rank disc and the experience gauge.
        final HudPanel rank = new HudPanel(this, HudSkin.RIVETS);
        rank.setOrientation(LinearLayout.HORIZONTAL);
        rank.setGravity(Gravity.CENTER_VERTICAL);
        rank.setPadding(dp(5), dp(4), dp(8), dp(4));

        levelText = new TextView(this);
        levelText.setText("1");
        levelText.setGravity(Gravity.CENTER);
        levelText.setTextColor(0xFF2A1C08);
        levelText.setTextSize(15f);
        levelText.setTypeface(null, android.graphics.Typeface.BOLD);
        final android.graphics.drawable.GradientDrawable disc =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0xFFFFE9A0, 0xFFD9A62E, 0xFF8A6410});
        disc.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        disc.setStroke(Math.max(1, dp(1)), 0xFF3A2A10);
        levelText.setBackground(disc);
        rank.addView(levelText, new LinearLayout.LayoutParams(dp(30), dp(30)));

        // Right of the disc: the experience figure and the segmented gauge,
        // both driven by Rank - the gauge is not a decorative tick strip.
        final LinearLayout gauge = new LinearLayout(this);
        gauge.setOrientation(LinearLayout.VERTICAL);
        gauge.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams gaugeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        gaugeLp.leftMargin = dp(6);

        xpText = new TextView(this);
        xpText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 8f);
        xpText.setTextColor(HudSkin.BRASS_LIT);
        xpText.setTypeface(null, android.graphics.Typeface.BOLD);
        xpText.setText("0 / 500");
        gauge.addView(xpText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // Tick marks rather than a smooth bar: the retail gauge is a row of
        // separate cells, which also reads better at this size.
        final LinearLayout ticks = new LinearLayout(this);
        ticks.setOrientation(LinearLayout.HORIZONTAL);
        ticks.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams ticksLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ticksLp.topMargin = dp(2);
        rankTicks = new View[RANK_TICKS];
        for (int i = 0; i < RANK_TICKS; ++i) {
            final View tick = new View(this);
            tick.setBackgroundColor(0xFF2C3024);
            final LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    dp(3), dp(9));
            tp.rightMargin = dp(2);
            ticks.addView(tick, tp);
            rankTicks[i] = tick;
        }
        gauge.addView(ticks, ticksLp);
        rank.addView(gauge, gaugeLp);
        rank.setOnClickListener(v -> {
            final android.widget.Toast t = android.widget.Toast.makeText(this,
                    String.format(java.util.Locale.US, "等级 %d · %s · 累计经验 %d",
                            Rank.level(), Rank.readout(), Rank.xp()),
                    android.widget.Toast.LENGTH_SHORT);
            t.setGravity(Gravity.CENTER, 0, dp(60));
            t.show();
        });

        final FrameLayout.LayoutParams rankParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rankParams.gravity = Gravity.BOTTOM | Gravity.START;
        rankParams.leftMargin = dp(6);
        rankParams.bottomMargin = dp(6);
        root.addView(rank, rankParams);

        // ---- Commander powers, as a strip on the left edge above the rank
        // gauge. Armed abilities wait for the next tap on the map.
        abilityBar = new AbilityBar(this);
        abilityBar.setListener(new AbilityBar.Listener() {
            @Override
            public void onArm(int index) {
                final AbilityBar.Power p = abilityBar.power(index);
                pickedInfo = "选择目标：" + (p == null ? "技能" : p.name);
                applyInfo();
            }

            @Override
            public void onRefused(String reason) {
                pickedInfo = reason;
                applyInfo();
                // The status strip sits under the emulator's own stats overlay
                // on the test rig, so the log is the readable copy of a
                // refusal during verification.
                android.util.Log.i("ra3port", "power refused: " + reason);
            }
        });
        // The strip belongs to the player's faction, not to the open shop tab.
        abilityBar.setSide(com.qzrsa.ra3port.Player.side());
        // Superweapon gate: four powers are the click of a building, so the
        // strip asks the world whether that building is standing for us.
        abilityBar.setGate(renderer::ownsStructure);
        // Room setting "超级武器" - off shows the four gated protocols dark
        // with 禁用 on the foot instead of a gate the player can never meet.
        abilityBar.setSuperweaponsAllowed(superweapons);
        buildBar.setPlayerListener((id, label) -> {
            abilityBar.setSide(id);
            // Same thing as the lobby picker, just mid-match: the long press is
            // this port's sandbox way of changing sides. Pin it, otherwise the
            // map's own army would talk the renderer back into its side and the
            // selection would silently follow a faction the HUD no longer shows.
            final int owned = renderer.pinPlayerTeam(com.qzrsa.ra3port.Player.team());
            // The banks were written against the old army; keeping them would
            // let a number recall a group the player no longer commands.
            renderer.clearGroups();
            if (groupBar != null) groupBar.refresh();
            pickedInfo = owned == 0
                    ? "阵营：" + label + "（这张地图没有该阵营的单位）"
                    : "玩家阵营：" + label;
            applyInfo();
        });
        // Debug: `--es gatetype alliedbarracks` retargets the last power's
        // superweapon gate at a building this map's pack can actually draw.
        final String gateType = getIntent().getStringExtra("gatetype");
        if (gateType != null && !gateType.isEmpty()) {
            abilityBar.debugRequire(abilityBar.count() - 1, gateType);
        }
        // The protocol strip is a block of the interface, not a column of
        // stickers dropped on the terrain: the six cells used to float straight
        // over the ground with nothing behind them, which read as a rendering
        // accident the moment the camera looked at water. Wrapping it in the
        // same self-painting frame as the minimap and the rank badge costs one
        // view and makes the silhouette match. Rivets only - the hazard strip
        // belongs to the minimap, and six cells deep it turns into a long
        // yellow ladder down the side of the screen.
        final HudPanel abBlock = new HudPanel(this, HudSkin.RIVETS);
        abBlock.setPadding(dp(4), dp(4), dp(5), dp(4));
        abBlock.addView(abilityBar);
        final FrameLayout.LayoutParams abLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.gravity = Gravity.START | Gravity.BOTTOM;
        abLp.leftMargin = dp(6);
        abLp.bottomMargin = dp(46);
        root.addView(abBlock, abLp);

        // ---- Placement bar: the question the sidebar used to answer itself.
        // While a finished building waits for a cell it sits at the top of the
        // screen with the reason it is red, and a way out that refunds it.
        placeBar = new HudPanel(this, HudSkin.RIVETS);
        placeBar.setOrientation(LinearLayout.HORIZONTAL);
        placeBar.setGravity(Gravity.CENTER_VERTICAL);
        placeBar.setPadding(dp(9), dp(2), dp(4), dp(2));
        placeName = new TextView(this);
        placeName.setTextColor(HudSkin.BRASS_LIT);
        placeName.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f);
        placeName.setTypeface(null, android.graphics.Typeface.BOLD);
        placeName.setSingleLine(true);
        placeBar.addView(placeName);
        final TextView placeCancel = new TextView(this);
        placeCancel.setText("✕ 取消");
        placeCancel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f);
        placeCancel.setTextColor(0xFFE4D3A6);
        placeCancel.setGravity(Gravity.CENTER);
        placeCancel.setPadding(dp(10), dp(6), dp(8), dp(6));
        placeCancel.setOnClickListener(v -> {
            final String dropped = renderer.cancelPlacement();
            if (dropped != null) {
                final android.widget.Toast t = android.widget.Toast.makeText(this,
                        "已取消 " + com.qzrsa.ra3port.GameData.display(dropped)
                                + "，费用已退回",
                        android.widget.Toast.LENGTH_SHORT);
                t.setGravity(Gravity.CENTER, 0, dp(90));
                t.show();
                pickedInfo = "已取消放置";
                applyInfo();
            }
            syncPlacementUi();
        });
        placeBar.addView(placeCancel);
        placeBar.setVisibility(View.GONE);
        final FrameLayout.LayoutParams pbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        pbLp.topMargin = dp(6);
        root.addView(placeBar, pbLp);

        // ---- Control groups, centred on the bottom edge: the one strip of the
        // frame that belongs to neither floating island, and short enough to
        // sit under the action without covering it. Plate size is derived from
        // what the two islands leave free, so nine of them fit a narrow phone
        // as well as a wide tablet.
        final int freeDp = Math.max(9 * 20 + 24,
                screenW - columnDp - 122 - 12);
        final int plateDp = Math.max(20, Math.min(30, (freeDp - 24) / 9));
        groupBar = new GroupBar(this, renderer, line -> {
            pickedInfo = line;
            applyInfo();
        }, plateDp, getResources().getDisplayMetrics().density);
        final FrameLayout.LayoutParams gbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        gbLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        gbLp.bottomMargin = dp(6);
        root.addView(groupBar, gbLp);

        // ---- the two ways out of a battle. 大厅 is always reachable - retail
        // has a menu for it and this port only had the system back key - and
        // the result card appears once the arbiter says the match is decided.
        //
        // All four utility chips used to hang at rightMargin 8dp, i.e. on top
        // of the minimap block: on a 1080p capture they covered about 40% of
        // the map image, which makes reconnaissance useless. They now form a
        // column just to the LEFT of that block. The extra 12dp clears the
        // map frame entirely at every supported column width.
        final int chipRight = dp(columnDp + 12);
        final PlateButton lobbyChip = plateButton("大厅", HudSkin.BRASS_DIM, v -> backToLobby());
        final FrameLayout.LayoutParams chipLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipLp.gravity = Gravity.END | Gravity.TOP;
        chipLp.rightMargin = chipRight;
        chipLp.topMargin = dp(6);
        root.addView(lobbyChip, chipLp);

        buildResultPanel(root);
        buildObjectivesPanel(root, chipRight);
        buildAreaChip(root, chipRight);
        buildScriptsPanel(root, bigPath, finalMapName, chipRight);
        loadMissionObjectives(bigPath, finalMapName, finalTerrainBig);

        setContentView(root);
        // The two gestures on a plate are not guessable from the art, so the
        // first battle on this install says them out loud. Once only: a hint
        // that reappears every match is a nag.
        final android.content.SharedPreferences ui =
                getSharedPreferences("ui", MODE_PRIVATE);
        if (!ui.getBoolean("grouphint", false)) {
            ui.edit().putBoolean("grouphint", true).apply();
            hud.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                final android.widget.Toast t = android.widget.Toast.makeText(this,
                        "编队条：点空编号＝存入选中部队，点编号＝召回，长按＝覆盖",
                        android.widget.Toast.LENGTH_LONG);
                t.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, dp(60));
                t.show();
                android.util.Log.i(TAG, "group hint shown");
            }, 2500);
        }
        // Box selection is the gesture a phone player cannot guess when it is
        // hidden behind a hold: the first battle says what one finger and two
        // fingers do, and the switch in the minimap block switches one finger
        // back to panning for anyone who prefers it.
        if (!ui.getBoolean("gesturehint3", false)) {
            ui.edit().putBoolean("gesturehint3", true).apply();
            hud.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                final android.widget.Toast t = android.widget.Toast.makeText(this,
                        "单指拖动＝框选部队 · 双指拖动＝平移 · 捏合＝缩放/扭转",
                        android.widget.Toast.LENGTH_LONG);
                t.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(52));
                t.show();
                android.util.Log.i(TAG, "gesture hint shown (drag="
                        + (dragBoxes ? "box" : "pan") + ")");
            }, 1400);
        }
        refreshRank();
        hud.post(progressTick);
        // RA3 is a fullscreen game: hide the status and navigation bars and
        // keep them hidden; the sticky-immersive flag reapplies after each
        // system reveal (a toast, a notification) without resizing the GL
        // surface, so the viewport - and with it every tap coordinate - stays.
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);

        view.setOnTouchListener((v, event) -> {
            final int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                    cancelBoxSelectStart();
                    boxSelecting = false;
                    multiTouch = false;
                    twistValid = false;
                    lastX = event.getX();
                    lastY = event.getY();
                    downX = lastX;
                    downY = lastY;
                    boxX0 = downX;
                    boxY0 = downY;
                    downMs = System.currentTimeMillis();
                    // A building in hand puts its footprint under the finger
                    // the moment it lands, so the first touch already answers
                    // "can it go here".
                    if (renderer.placing()) {
                        final float[] w = renderer.groundAt(downX, downY);
                        if (w != null) renderer.moveGhostTo(w[0], w[1]);
                    }
                    // No camera reset on tap pairs: two quick gameplay taps
                    // (select, then order) kept snapping the view to map
                    // centre. Double tap now selects all of the tapped type
                    // instead, handled at ACTION_UP.
                    prevTapMs = lastTapMs;
                    lastTapMs = downMs;
                    // In pan mode the marquee still needs a deliberate hold
                    // first, so the runnable is armed here. In box mode the
                    // drag itself draws the box and there is nothing to arm:
                    // a hold that never moves must do nothing at all.
                    if (!dragBoxes) {
                        boxSelectStart = () -> {
                            if (!multiTouch && !boxSelecting && !renderer.placing()) {
                                boxSelecting = true;
                                // A phone has no cursor: without a jolt there is
                                // no way to tell the hold has armed the box, and
                                // the player keeps waiting for something to happen.
                                view.performHapticFeedback(
                                        android.view.HapticFeedbackConstants.LONG_PRESS);
                                renderer.beginBoxSelection(boxX0, boxY0);
                                boxOverlay.set(boxX0, boxY0, boxX0, boxY0);
                            }
                        };
                        view.postDelayed(boxSelectStart, 320);
                    }
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    cancelBoxSelectStart();
                    multiTouch = true;
                    if (boxSelecting) {
                        boxSelecting = false;
                        boxOverlay.clear();
                    }
                    lastX = averageX(event);
                    lastY = averageY(event);
                    lastSpan = pointerSpan(event);
                    lastTwistAngle = twoFingerAngle(event);
                    twistValid = true;
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    // A finger lifted: re-anchor the pan midpoint and the twist
                    // angle on the remaining fingers so neither jumps.
                    twistValid = event.getPointerCount() > 2;
                    if (twistValid) lastTwistAngle = twoFingerAngle(event);
                    final int stay = event.getActionIndex() == 0 ? 1 : 0;
                    lastX = event.getX(stay);
                    lastY = event.getY(stay);
                    lastSpan = 0f;
                    break;
                case MotionEvent.ACTION_UP:
                    cancelBoxSelectStart();
                    if (boxSelecting) {
                        boxSelecting = false;
                        boxOverlay.clear();
                        final float adx = event.getX() - boxX0;
                        final float ady = event.getY() - boxY0;
                        if (adx * adx + ady * ady >= 14f * 14f) {
                            pickedInfo = renderer.endBoxSelection(
                                    boxX0, boxY0, event.getX(), event.getY());
                            applyInfo();
                            view.performHapticFeedback(
                                    android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                            multiTouch = false;
                            return true;
                        }
                        // A box that never grew is a tap; fall through.
                    }
                    if (suppressTap) {
                        suppressTap = false;
                        break;
                    }
                    // No press-time limit: a deliberate, slow tap is still a
                    // tap. The old 260 ms gate silently ate every tap held a
                    // little long - the player saw a unit, pressed it, and
                    // nothing happened.
                    if (!multiTouch && event.getPointerCount() == 1) {
                        final float dx = event.getX() - downX;
                        final float dy = event.getY() - downY;
                        if (dx * dx + dy * dy < 14f * 14f) {
                            // A building in hand eats the tap: the point the
                            // player picked is the cell, not an order.
                            if (renderer.placing()) {
                                final float[] w = renderer.groundAt(
                                        event.getX(), event.getY());
                                if (w == null) return true;
                                final String refused = renderer.placeAt(w[0], w[1]);
                                pickedInfo = refused == null
                                        ? "已放下，可继续建造" : "不能放这里：" + refused;
                                applyInfo();
                                if (refused != null) {
                                    android.widget.Toast t = android.widget.Toast.makeText(
                                            this, refused, android.widget.Toast.LENGTH_SHORT);
                                    t.setGravity(Gravity.CENTER, 0, dp(90));
                                    t.show();
                                }
                                syncPlacementUi();
                                return true;
                            }
                            // Second tap of a pair on a unit: the classic
                            // select-everything-of-this-type command.
                            if (downMs - prevTapMs < 320) {
                                final int again = renderer.pickUnitAt(
                                        event.getX(), event.getY());
                                if (again >= 0) {
                                    pickedInfo = renderer.selectAllSameType(again);
                                    applyInfo();
                                    return true;
                                }
                            }
                            // An armed commander power eats the tap: the
                            // point the player picked is the target.
                            if (abilityBar != null && abilityBar.armed() >= 0) {
                                castAbility(abilityBar.armed(),
                                        event.getX(), event.getY());
                                return true;
                            }
                            // A tap that lands on a unit (or while units are
                            // selected) is an order, not an object pick.
                            final String order = renderer.commandAt(
                                    event.getX(), event.getY());
                            if (order != null) {
                                pickedInfo = order;
                            } else {
                                renderer.pickAt(event.getX(), event.getY());
                                pickedInfo = renderer.getPickedInfo();
                            }
                            applyInfo();
                        }
                    }
                    if (event.getPointerCount() <= 1) multiTouch = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (boxSelecting && !multiTouch) {
                        boxOverlay.set(boxX0, boxY0, event.getX(), event.getY());
                        return true;
                    }
                    if (event.getPointerCount() > 1) multiTouch = true;
                    final float moveX = event.getX();
                    final float moveY = event.getY();
                    final float travel = (moveX - downX) * (moveX - downX)
                            + (moveY - downY) * (moveY - downY);
                    // Box mode: the marquee starts as soon as the finger has
                    // travelled the same 14 px a tap allows. This is the whole
                    // gesture - no hold, no timer, nothing to discover.
                    if (dragBoxes && !multiTouch && !renderer.placing()
                            && !boxSelecting && travel > 14f * 14f) {
                        boxSelecting = true;
                        view.performHapticFeedback(
                                android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                        renderer.beginBoxSelection(boxX0, boxY0);
                        boxOverlay.set(boxX0, boxY0, moveX, moveY);
                        return true;
                    }
                    if (travel > 12f * 12f) {
                        cancelBoxSelectStart();
                    }
                    if (event.getPointerCount() >= 2) {
                        // Two fingers do three things, and the span decides
                        // which: a pinch changes the distance between them, a
                        // drag keeps it and moves their midpoint. The stock
                        // ScaleGestureDetector cannot separate the two - its
                        // slop is a few pixels, so a drag trips "in progress"
                        // and the pan is swallowed, which is exactly what made
                        // two-finger panning feel dead. Measure the span here.
                        final float ax = averageX(event);
                        final float ay = averageY(event);
                        final float span = pointerSpan(event);
                        final boolean pinch = lastSpan > 4f && span > 4f
                                && Math.abs(span - lastSpan) > lastSpan * 0.06f;
                        if (pinch) {
                            renderer.zoomAt(span / lastSpan, ax, ay);
                        } else {
                            renderer.pan(ax - lastX, ay - lastY);
                        }
                        if (twistValid) {
                            final float angle = twoFingerAngle(event);
                            float diff = angle - lastTwistAngle;
                            while (diff > Math.PI) diff -= 2f * (float) Math.PI;
                            while (diff < -Math.PI) diff += 2f * (float) Math.PI;
                            // A few degrees of jitter must not spin the camera.
                            if (Math.abs(diff) > 0.035f) renderer.rotate(diff);
                            lastTwistAngle = angle;
                        }
                        lastSpan = span;
                        lastX = ax;
                        lastY = ay;
                    } else if (renderer.placing()) {
                        // While a building is in hand a one-finger drag drags
                        // the footprint, not the map. Retail's cursor follows
                        // the mouse; a phone has no mouse, so the finger is the
                        // cursor. Two fingers still pan, so the view is not
                        // stuck behind the ghost.
                        final float[] w = renderer.groundAt(moveX, moveY);
                        if (w != null) renderer.moveGhostTo(w[0], w[1]);
                        lastX = moveX;
                        lastY = moveY;
                    } else if (!dragBoxes) {
                        // Pan mode: one finger slides the map.
                        renderer.pan(moveX - lastX, moveY - lastY);
                        lastX = moveX;
                        lastY = moveY;
                    }
                    // Box mode and one finger below the threshold: nothing.
                    // Panning here would nudge the map under every tap.
                    break;
                case MotionEvent.ACTION_CANCEL:
                    cancelBoxSelectStart();
                    boxSelecting = false;
                    multiTouch = false;
                    boxOverlay.clear();
                    break;
                default:
                    break;
            }
            return true;
        });

        new Thread(() -> {
            try {
                // One global terrain cache in C++: a room still rendering a map
                // thumbnail holds this same lock, and taking it here means the
                // battle always parses its own copy instead of reading a cache
                // someone else is halfway through replacing.
                final String summary;
                final float[] environment;
                final Object[][] waterAreas;
                final short[] heights;
                final byte[] pixels;
                final short[] tiles;
                final short[] blendTiles;
                final byte[] blendWeights;
                final byte[] blendDirs;
                final int[] size;
                final int[] atlasSize;
                final byte[] atlas;
                final float[] tileUv;
                final String[] objects;
                final String[] waypoints;
                final String[] texNames;
                final byte[] lutPixels;
                final int[] lutSize;
                synchronized (NativeBridge.TERRAIN_LOCK) {
                    summary = NativeBridge.nativeTerrainInfo(bigPath, finalMapName, finalTerrainBig);
                    Log.i(TAG, summary);
                    environment = NativeBridge.nativeTerrainEnvironment(bigPath, finalMapName);
                    waterAreas = (Object[][]) NativeBridge.nativeWaterAreas(
                            bigPath, finalMapName);
                    heights = NativeBridge.nativeTerrainHeights(
                            bigPath, finalMapName, finalTerrainBig);
                    pixels = NativeBridge.nativeTerrainPixels(
                            bigPath, finalMapName, finalTerrainBig);
                    tiles = NativeBridge.nativeTerrainTiles(
                            bigPath, finalMapName, finalTerrainBig);
                    blendTiles = NativeBridge.nativeTerrainBlendTiles(
                            bigPath, finalMapName, finalTerrainBig);
                    blendWeights = NativeBridge.nativeTerrainBlendWeights(
                            bigPath, finalMapName, finalTerrainBig);
                    blendDirs = NativeBridge.nativeTerrainBlendDirs(
                            bigPath, finalMapName, finalTerrainBig);
                    size = NativeBridge.nativeTerrainSize(
                            bigPath, finalMapName, finalTerrainBig);
                    atlasSize = NativeBridge.nativeTerrainAtlasSize(
                            bigPath, finalMapName, finalTerrainBig);
                    atlas = NativeBridge.nativeTerrainAtlas(
                            bigPath, finalMapName, finalTerrainBig);
                    tileUv = NativeBridge.nativeTerrainTileUV(
                            bigPath, finalMapName, finalTerrainBig);
                    texNames = NativeBridge.nativeTerrainTextureNames(
                            bigPath, finalMapName, finalTerrainBig);
                    // Water colour comes from the map's own depth LUT,
                    // not from a hardcoded blue.
                    final String lutName = "art\\terrain\\lutdepthtint.tga";
                    lutSize = NativeBridge.nativeTextureSize(finalTerrainBig, lutName);
                    lutPixels = lutSize != null
                            ? NativeBridge.nativeTexturePixels(finalTerrainBig, lutName)
                            : null;
                    objects = NativeBridge.nativeMapObjects(bigPath, finalMapName);
                    waypoints = NativeBridge.nativeMapWaypoints(bigPath, finalMapName);
                    NativeBridge.nativeTerrainRelease();
                }
                if (size == null || heights == null || pixels == null || tiles == null ||
                        atlasSize == null || atlas == null || tileUv == null || objects == null) {
                    Log.e(TAG, "native terrain decode failed");
                    runOnUiThread(() -> info.setText("原生地形解码失败：" + summary));
                    return;
                }
                final StringBuilder sample = new StringBuilder("object sample:");
                int shown = 0;
                for (int i = 0; i < objects.length && shown < 12; ++i) {
                    final String head = objects[i].split("\\|", 2)[0];
                    if (head.startsWith("*") || head.toLowerCase(java.util.Locale.US).startsWith("amb")) {
                        continue;
                    }
                    sample.append(' ').append(objects[i]);
                    ++shown;
                }
                Log.i(TAG, sample.toString());
                if (environment != null) renderer.setEnvironment(environment);
                // Before setTerrain: the mesh build decides which water to draw,
                // and area water has to be known by then or cannes falls back to
                // the global plane it should not use.
                renderer.setWaterAreas(waterAreas);
                if (lutPixels != null && lutSize != null && lutSize.length >= 2) {
                    renderer.setWaterLut(lutPixels, lutSize[0], lutSize[1]);
                }
                final String packText = loadModelPack(finalModelPack);
                renderer.setTerrain(heights, pixels, tiles, size[0], size[1],
                        atlas, atlasSize[0], atlasSize[1], tileUv, objects);
                if (texNames != null) renderer.setTerrainTextureNames(texNames);
                renderer.setTerrainBlends(blendTiles, blendWeights, blendDirs);
                // Trigger-area outlines are map logic made visible: the same
                // polygons the retail script engine tests units against. They
                // ride the mesh rebuild, so hand them over before setTerrain's
                // build triggers.
                float[] areaPacked = null;
                String[] areaNames = null;
                try {
                    areaPacked = NativeBridge.nativeTriggerAreas(
                            bigPath, finalMapName, finalTerrainBig);
                    areaNames = NativeBridge.nativeTriggerAreaNames(
                            bigPath, finalMapName, finalTerrainBig);
                } catch (Throwable t) {
                    Log.w(TAG, "trigger areas read failed: " + t.getMessage());
                }
                if (areaPacked != null) {
                    renderer.setTriggerAreas(areaPacked);
                    final StringBuilder names = new StringBuilder();
                    if (areaNames != null) {
                        for (String n : areaNames) {
                            names.append(' ').append(n);
                        }
                    }
                    Log.i(TAG, "trigger areas: "
                            + (areaNames == null ? "?" : areaNames.length) + names);
                    runOnUiThread(() -> {
                        if (areaChip != null) areaChip.setVisibility(View.VISIBLE);
                    });
                } else {
                    Log.i(TAG, "trigger areas: none");
                }
                // Spawn points are map data, not a guess: the waypoint objects
                // named Player_N_Start say where each seat opens. Handing them
                // over before the first base is delivered is what lets the
                // player's yard land on the spawn instead of the map centre.
                renderer.setStartPositions(waypoints);
                // The minimap paints the same decoded terrain pixels; build
                // the bitmap off the UI thread and hand it over.
                if (minimap != null) {
                    final android.graphics.Bitmap minimapBmp =
                            android.graphics.Bitmap.createBitmap(
                                    size[0], size[1], android.graphics.Bitmap.Config.ARGB_8888);
                    minimapBmp.copyPixelsFromBuffer(
                            java.nio.ByteBuffer.wrap(pixels));
                    runOnUiThread(() -> minimap.setTerrain(minimapBmp));
                }
                if (focusType != null && !focusType.isEmpty()) {
                    renderer.requestFocus(focusType, getIntent().getIntExtra("focusindex", 0));
                }
                if (focusDistance > 0f) renderer.requestDistance(focusDistance);
                if (focusPitch >= 0f) renderer.requestPitch(focusPitch);
                if (gallerySpec != null && !gallerySpec.isEmpty()) {
                    renderer.showModelGallery(gallerySpec.split(","));
                    // The gallery frames itself from the grid it laid out, which
                    // is a close-up tuned for one model. A six-building row needs
                    // the camera to stand back much further, so let the caller
                    // override the framing without touching the layout.
                    final float galleryDistance = getIntent().getFloatExtra("gallerydist", 0f);
                    if (galleryDistance > 0f) renderer.requestGalleryDistance(galleryDistance);
                }
                final String envText = environment == null
                        ? "\n环境: 无（使用默认光照）"
                        : String.format(java.util.Locale.US,
                        "\n环境: ambient %.2f/%.2f/%.2f  sun %.2f/%.2f/%.2f  水 %s  雾 %s",
                        environment[0], environment[1], environment[2],
                        environment[6], environment[7], environment[8],
                        environment[9] > 0.5f
                                ? String.format(java.util.Locale.US, "%.0f", environment[10]) : "无",
                        environment.length > 12 && environment[11] > 0.5f
                                ? String.format(java.util.Locale.US, "%.0f", environment[12]) : "无");
                final String footer = "\natlas " + atlasSize[0] + "x" + atlasSize[1]
                        + " objects=" + objects.length + packText;
                baseInfo = summary + envText + footer;
                runOnUiThread(this::applyInfo);
                Log.i(TAG, "GLES terrain " + size[0] + "x" + size[1]
                        + " heights=" + heights.length + " rgba=" + pixels.length
                        + " atlas=" + atlas.length + " uv=" + tileUv.length
                        + " objects=" + objects.length
                        + " env=" + (environment == null ? "none" : environment.length));
            } catch (Throwable t) {
                Log.e(TAG, "terrain viewer error", t);
                runOnUiThread(() -> info.setText("错误：" + t));
            }
        }, "ra3-terrain-decode").start();
    }

    /**
     * Loads the model pack built by the {@code modelpack} probe command and hands
     * the decoded geometry to the renderer. Object boxes whose type has a real
     * mesh are then replaced by that mesh. Runs on the decode thread; returns a
     * short status fragment for the overlay.
     */
    private String loadModelPack(String packPath) {
        if (packPath == null || packPath.isEmpty()
                || !new java.io.File(packPath).isFile()) {
            Log.i(TAG, "model pack absent: " + packPath);
            return "（无模型包，盒体替代）";
        }
        final String[] names = NativeBridge.nativeModelPackInfo(packPath);
        if (names == null || names.length == 0) {
            Log.e(TAG, "model pack unreadable: " + packPath);
            return "（模型包读取失败）";
        }
        final float[][] verts = new float[names.length][];
        final short[][] tris = new short[names.length][];
        final int[][] texSize = new int[names.length][];
        final byte[][] texPixels = new byte[names.length][];
        // Decode the animated entries now, on this thread: the GL thread only
        // gets a cache hit when it starts posing them.
        final int prepared = NativeBridge.nativeModelPackPrepare(packPath);
        Log.i(TAG, "model pack animated entries prepared: " + prepared);
        int decoded = 0;
        long triangles = 0;
        for (int i = 0; i < names.length; ++i) {
            final Object[] entry = NativeBridge.nativeModelPackMesh(packPath, i);
            if (entry == null || entry.length < 4 || entry[0] == null || entry[1] == null) {
                Log.w(TAG, "model pack entry " + i + " (" + names[i] + ") failed to decode");
                continue;
            }
            verts[i] = (float[]) entry[0];
            tris[i] = (short[]) entry[1];
            texSize[i] = (int[]) entry[2];
            texPixels[i] = (byte[]) entry[3];
            triangles += tris[i].length / 3;
            ++decoded;
            // Rest-pose extent, logged per entry: it is the only cheap way to
            // tell a bad bone table (a limb flung metres away) from a bad camera
            // when the scene is looked at on a phone.
            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
            for (int v = 0; v + 7 < verts[i].length; v += 8) {
                minX = Math.min(minX, verts[i][v]);
                maxX = Math.max(maxX, verts[i][v]);
                minY = Math.min(minY, verts[i][v + 1]);
                maxY = Math.max(maxY, verts[i][v + 1]);
                minZ = Math.min(minZ, verts[i][v + 2]);
                maxZ = Math.max(maxZ, verts[i][v + 2]);
            }
            Log.i(TAG, "model pack " + i + " " + names[i]
                    + " verts=" + verts[i].length / 8 + " tris=" + tris[i].length / 3
                    + " tex=" + texSize[i][0] + "x" + texSize[i][1]
                    + String.format(java.util.Locale.US, " box=%.2f,%.2f,%.2f..%.2f,%.2f,%.2f",
                    minX, minY, minZ, maxX, maxY, maxZ));
        }
        if (decoded == 0) return "（模型包内无可用网格）";
        renderer.setModelPack(packPath, names, verts, tris, texSize, texPixels);
        return String.format(java.util.Locale.US,
                " 模型 %d/%d 种 / %,d 面 / 动画 %d 条", decoded, names.length, triangles, prepared);
    }

    /**
     * The renderer decided the level's own army is the player's, and has
     * already written it to {@code Player}. Bring the HUD over: the commander
     * strip, the shop page and the allegiance pip all read Player, and the
     * strip in particular was painted in onCreate from the launch default.
     *
     * <p>The listener fires on the GL thread as soon as the first frame
     * resolves ownership, which can be before this activity has finished
     * building the sidebar - hence the retry instead of an assumption.
     */
    private void applyAdoptedSide(int team, String label) {
        if (abilityBar == null || buildBar == null) {
            hud.postDelayed(() -> applyAdoptedSide(team, label), 100);
            return;
        }
        abilityBar.setSide(com.qzrsa.ra3port.Player.side());
        buildBar.adoptSide(com.qzrsa.ra3port.Player.side(), label);
        pickedInfo = "阵营：" + label + "（按地图判定）";
        applyInfo();
        refreshRank();
        android.util.Log.i("ra3port", "hud adopted " + label + " (team " + team + ")");
    }

    private void applyInfo() {
        // The selection line is the only readout a game-look session has, and
        // it is invisible to an adb test. Echo each new one to logcat once.
        if (!pickedInfo.equals(loggedInfo)) {
            loggedInfo = pickedInfo;
            if (!pickedInfo.isEmpty()) {
                android.util.Log.i("ra3port", "sel: " + pickedInfo.replace('\n', '|'));
            }
        }
        // Every selection change funnels through here, so the group plates are
        // repainted from the same event that repaints the status line.
        if (groupBar != null) groupBar.refresh();
        if (deployChip != null) {
            // Kept on screen rather than appearing only while an MCV is
            // selected: a chip that blinks in for one selection is a chip the
            // player never learns. It goes away entirely on a map whose pack
            // has no MCV mesh - there is nothing there to unpack.
            final boolean mesh = renderer != null
                    && renderer.hasMcvMesh(com.qzrsa.ra3port.Player.team());
            final boolean sel = mesh
                    && renderer.mcvSelected(com.qzrsa.ra3port.Player.team());
            deployChip.setVisibility(mesh ? View.VISIBLE : View.GONE);
            deployChip.setAlpha(sel ? 1f : 0.55f);
        }
        if (debugHud) {
            final String picked = pickedInfo;
            // The unit paths already open with 选中/框选, so prefixing "选中: " made
            // the line read "选中: 选中 #1155 ...".
            info.setText(baseInfo + (picked.isEmpty() ? "" : "\n" + picked)
                    + "\n" + renderer.getStatus());
        } else {
            // Game look: only the selection / order feedback, one slim line.
            info.setText(pickedInfo);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    protected void onPause() {
        Save.persist();
        super.onPause();
    }

    protected void onDestroy() {
        hud.removeCallbacksAndMessages(null);
        if (buildBar != null) buildBar.dispose();
        if (abilityBar != null) abilityBar.dispose();
        if (sfx != null) {
            renderer.setSfx(null);
            sfx.close();
            sfx = null;
        }
        super.onDestroy();
    }

    private static float averageX(MotionEvent event) {
        float sum = 0f;
        for (int i = 0; i < event.getPointerCount(); ++i) sum += event.getX(i);
        return sum / Math.max(1, event.getPointerCount());
    }

    private static float averageY(MotionEvent event) {
        float sum = 0f;
        for (int i = 0; i < event.getPointerCount(); ++i) sum += event.getY(i);
        return sum / Math.max(1, event.getPointerCount());
    }

    /** Angle of the line between the first two fingers, for the twist gesture. */
    private static float twoFingerAngle(MotionEvent event) {
        return (float) Math.atan2(event.getY(1) - event.getY(0),
                event.getX(1) - event.getX(0));
    }

    /** Distance between the first two fingers, for telling a pinch from a drag. */
    private static float pointerSpan(MotionEvent event) {
        if (event.getPointerCount() < 2) return 0f;
        final float dx = event.getX(1) - event.getX(0);
        final float dy = event.getY(1) - event.getY(0);
        return (float) Math.hypot(dx, dy);
    }

    private void cancelBoxSelectStart() {
        if (boxOverlay != null && boxSelectStart != null) {
            boxOverlay.removeCallbacks(boxSelectStart);
        }
        boxSelectStart = null;
    }

    /** Transparent canvas used only while the long-press selection rectangle is live. */
    private static class SelectionOverlay extends View {        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float left;
        private float top;
        private float right;
        private float bottom;
        private boolean visible;

        SelectionOverlay(Activity activity) {
            super(activity);
            setWillNotDraw(false);
            setClickable(false);
            fill.setColor(0x3355ff88);
            stroke.setColor(0xff88ffbb);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(3f);
        }

        void set(float x0, float y0, float x1, float y1) {
            left = Math.min(x0, x1);
            right = Math.max(x0, x1);
            top = Math.min(y0, y1);
            bottom = Math.max(y0, y1);
            visible = true;
            invalidate();
        }

        void clear() {
            visible = false;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (visible) {
                canvas.drawRect(left, top, right, bottom, fill);
                canvas.drawRect(left, top, right, bottom, stroke);
            }
        }
    }

    /**
     * RA3-style minimap at the top of the right edge: the whole decoded
     * terrain, a dot per live unit, and a gold rectangle for the camera's
     * ground footprint. Tap or drag anywhere on it to slide the camera.
     */
    private class MinimapView extends View {
        private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint viewport = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint viewportFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint backing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint terrainEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bandFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint selRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint spawnRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint spawnDot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint oreDot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint oreEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private android.graphics.Bitmap terrain;
        private int mapW;
        private int mapH;
        // Where the terrain bitmap actually landed inside the well; taps and
        // dots both convert through it, so a letterboxed map stays in sync.
        private final android.graphics.RectF mapRect = new android.graphics.RectF();
        // Minimap rubber band, in view pixels.
        private boolean banding;
        // One line whenever the ore list changes size: how many flecks the map
        // asked for and where the first one landed. Without it, "the minimap
        // has no ore" and "the ore is amber on sand" look exactly the same.
        private int oreLoggedCount = -1;
        private int blipsLogged = -1;
        private float bandX0, bandY0, bandX1, bandY1;
        private float downX, downY;
        private int downUnit = -1;
        private long downMs;
        private long lastTapMs;
        private int lastTapUnit = -1;
        private final float[] world = new float[2];
        private final Runnable bandStart = () -> {
            banding = true;
            bandX0 = downX;
            bandY0 = downY;
            bandX1 = downX;
            bandY1 = downY;
            invalidate();
        };
        private final android.os.Handler refresh = new android.os.Handler(
                android.os.Looper.getMainLooper());

        MinimapView(android.app.Activity activity) {
            super(activity);
            backing.setColor(0xFF0E100B);
            terrainEdge.setColor(0xFF232A1D);
            border.setColor(0xFFC8A55A);
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(2f);
            viewport.setColor(0xFFFFD873);
            viewport.setStyle(Paint.Style.STROKE);
            viewport.setStrokeWidth(2.5f);
            viewportFill.setColor(0x33FFD873);
            dot.setColor(0xFFFFFFFF);
            selRing.setColor(0xFFFFFFFF);
            selRing.setStyle(Paint.Style.STROKE);
            selRing.setStrokeWidth(Math.max(1f, dp(1.2f)));
            spawnRing.setStyle(Paint.Style.STROKE);
            spawnRing.setStrokeWidth(Math.max(1f, dp(1.4f)));
            spawnDot.setStyle(Paint.Style.FILL);
            oreDot.setColor(0xFFFFDA70);
            oreEdge.setColor(0xFF14160F);
            band.setColor(0xFFFFE08A);
            band.setStyle(Paint.Style.STROKE);
            band.setStrokeWidth(Math.max(1f, dp(1f)));
            bandFill.setColor(0x33FFE08A);
            // Three gestures on one well: a tap selects the unit under the
            // finger (or jumps the camera where there is none), a drag slides
            // the camera as before, and a held drag rubber-bands a group -
            // the same hold-then-drag rule the battlefield already uses.
            setOnTouchListener((v, event) -> {
                switch (event.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        downMs = android.os.SystemClock.uptimeMillis();
                        banding = false;
                        downUnit = -1;
                        if (toWorld(downX, downY) != null) {
                            downUnit = renderer.pickUnitNearWorld(world[0], world[1],
                                    worldTolerance(dp(9f)));
                        }
                        removeCallbacks(bandStart);
                        postDelayed(bandStart, 300);
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (banding) {
                            bandX1 = event.getX();
                            bandY1 = event.getY();
                            invalidate();
                            return true;
                        }
                        if (Math.hypot(event.getX() - downX, event.getY() - downY)
                                > dp(4f)) {
                            removeCallbacks(bandStart);
                        }
                        if (toWorld(event.getX(), event.getY()) != null) {
                            renderer.centerOnWorld(world[0], world[1]);
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        removeCallbacks(bandStart);
                        if (banding && Math.hypot(bandX1 - bandX0, bandY1 - bandY0)
                                > dp(5f)) {
                            // Rubber band released: take every unit inside it.
                            banding = false;
                            final float[] a = toWorld(bandX0, bandY0);
                            if (a != null) {
                                final float ax = a[0], az = a[1];
                                final float[] b = toWorld(bandX1, bandY1);
                                if (b != null) {
                                    final String info = renderer.selectWorldRect(
                                            ax, az, b[0], b[1]);
                                    if (info != null && !info.isEmpty()) {
                                        pickedInfo = info;
                                        applyInfo();
                                    }
                                }
                            }
                            invalidate();
                            return true;
                        }
                        banding = false;
                        invalidate();
                        if (event.getPointerCount() > 1) return true;
                        // A tap on a dot selects it; tapping bare ground keeps
                        // the old behaviour and just walks the camera there.
                        if (toWorld(event.getX(), event.getY()) == null) return true;
                        final boolean near = Math.hypot(event.getX() - downX,
                                event.getY() - downY) < dp(10f);
                        if (downUnit >= 0 && near) {
                            final long now = android.os.SystemClock.uptimeMillis();
                            final String info = now - lastTapMs < 320
                                    && lastTapUnit == downUnit
                                    ? renderer.selectAllSameType(downUnit)
                                    : renderer.selectUnit(downUnit);
                            if (info != null) {
                                pickedInfo = info;
                                applyInfo();
                            }
                            lastTapMs = now;
                            lastTapUnit = downUnit;
                            renderer.centerOnWorld(world[0], world[1]);
                        } else {
                            lastTapMs = 0L;
                            lastTapUnit = -1;
                            renderer.centerOnWorld(world[0], world[1]);
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_CANCEL:
                        removeCallbacks(bandStart);
                        banding = false;
                        invalidate();
                        return true;
                    default:
                        return true;
                }
            });
            // Keep the dots and the viewport rectangle live at 2 Hz.
            final Runnable tick = new Runnable() {
                @Override
                public void run() {
                    if (isAttachedToWindow()) {
                        invalidate();
                        refresh.postDelayed(this, 500);
                    }
                }
            };
            refresh.postDelayed(tick, 500);
        }

        /** Hands the decoded terrain over from the decode thread's callback. */
        void setTerrain(android.graphics.Bitmap bmp) {
            terrain = bmp;
            if (bmp != null) {
                mapW = bmp.getWidth();
                mapH = bmp.getHeight();
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            final float w = getWidth();
            final float h = getHeight();
            final float pad = dp(4);
            canvas.drawRect(0, 0, w, h, backing);
            // Recessed lip: the map sits sunk into the brass frame, so a dark
            // inner shadow runs just inside the rim before the brass hairline.
            border.setColor(0xFF0A0C07);
            border.setStrokeWidth(Math.max(1f, dp(1)));
            canvas.drawRect(pad - dp(1), pad - dp(1),
                    w - pad + dp(1), h - pad + dp(1), border);
            border.setColor(0xFF9A8248);
            border.setStrokeWidth(Math.max(1f, dp(0.8f)));
            canvas.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, border);
            // Fit the whole map inside the well, keeping its aspect: scaling
            // off the width alone clipped tall maps top and bottom once the
            // well became wider than it is tall.
            final float boxW = Math.max(1f, w - pad * 2);
            final float boxH = Math.max(1f, h - pad * 2);
            final float s = mapW > 0 && mapH > 0
                    ? Math.min(boxW / mapW, boxH / mapH) : 1f;
            final float halfW = mapW > 0 ? mapW * s * 0.5f : boxW * 0.5f;
            final float halfH = mapH > 0 ? mapH * s * 0.5f : boxH * 0.5f;
            final float cx = pad + boxW * 0.5f;
            final float cy = pad + boxH * 0.5f;
            // The margin either side of a non-square map reads as the well
            // floor rather than a black hole.
            canvas.drawRect(pad, pad, w - pad, h - pad, terrainEdge);
            if (terrain != null) {
                canvas.drawBitmap(terrain, null,
                        new android.graphics.RectF(cx - halfW, cy - halfH,
                                cx + halfW, cy + halfH), null);
            }
            // The drawn rect is the single source of truth for the inverse
            // transform, so dots, the camera quad and touches cannot drift.
            mapRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
            // Ore fields before the units, so a truck parked on a mine still
            // reads as a truck. A pale square rather than a dot: ore is a
            // patch of ground, and the alpha carries how much of it is left,
            // which is the one thing a dot cannot say. The node list is the
            // same one the harvesters walk to, so a marker on a corner of the
            // map that no truck ever visits is a bug, not a decoration.
            final float[] ore = drawOreMarkers ? renderer.oreMarkers() : new float[0];
            // Log on every change of count, not once: the map is placed in more
            // than one pass, so a latched "4 fields" line would be the truth
            // about a half-built object list.
            if (ore.length > 0 && ore.length != oreLoggedCount) {
                oreLoggedCount = ore.length;
                // Screen coordinates as well as view coordinates, so a
                // screenshot can be checked pixel-for-pixel against the log.
                final int[] at = new int[2];
                getLocationOnScreen(at);
                Log.i("ra3port", String.format(java.util.Locale.US,
                        "minimap: %d ore fields, first at %.0f,%.0f, map rect %.0f,%.0f %.0fx%.0f, view at %d,%d",
                        ore.length / 3, cx + ore[0] * halfW, cy + ore[1] * halfH,
                        mapRect.left, mapRect.top, mapRect.width(), mapRect.height(),
                        at[0], at[1]));
            }
            for (int i = 0; i + 2 < ore.length; i += 3) {
                final float px = cx + ore[i] * halfW;
                final float py = cy + ore[i + 1] * halfH;
                final float frac = ore[i + 2];
                final float side = dp(1.2f + 1.2f * frac);
                // A dark halo first: cannes is sand on sand, and a bare gold
                // tile measured 208,188,132 against a 215,195,136 plaza -
                // invisible. The halo is what makes it a mark rather than a
                // lighter patch of ground.
                final float halo = dp(0.8f);
                oreEdge.setAlpha(110);
                canvas.drawRect(px - side - halo, py - side - halo,
                        px + side + halo, py + side + halo, oreEdge);
                oreDot.setAlpha((int) (150f + 105f * frac));
                canvas.drawRect(px - side, py - side, px + side, py + side, oreDot);
            }
            // One dot per live unit, coloured by faction; the group that is
            // currently selected gets a white ring so the minimap doubles as
            // a selection readout.
            final float[] units = renderer.minimapUnits();
            if (units.length != blipsLogged) {
                blipsLogged = units.length;
                Log.i("ra3port", "minimap: " + (units.length / 4) + " blips");
            }
            for (int i = 0; i + 3 < units.length; i += 4) {
                final float px = cx + units[i] * halfW;
                final float py = cy + units[i + 1] * halfH;
                final int t = (int) units[i + 2];
                dot.setColor(t == 0 ? 0xFF4F88C8 : t == 1 ? 0xFFC43B3B
                        : t == 2 ? 0xFFE0A030 : 0xFFAAAAAA);
                canvas.drawCircle(px, py, dp(2.5f), dot);
                if (units[i + 3] > 0f) {
                    canvas.drawCircle(px, py, dp(3.6f), selRing);
                }
            }
            // Spawn points the map itself writes down, one per seat: a hollow
            // ring in the owner's colour so it stays readable under a yard.
            // This is also the only minimap answer to "where does the enemy
            // come from" that does not require scouting the whole map.
            final float[] spawns = renderer.spawnMarkers();
            for (int i = 0; i + 2 < spawns.length; i += 3) {
                final float px = cx + spawns[i] * halfW;
                final float py = cy + spawns[i + 1] * halfH;
                final int t = (int) spawns[i + 2];
                final int colour = t == 0 ? 0xFF4F88C8 : t == 1 ? 0xFFC43B3B
                        : t == 2 ? 0xFFE0A030 : 0xFFB9B39A;
                spawnRing.setColor(colour);
                canvas.drawCircle(px, py, dp(4.4f), spawnRing);
                spawnDot.setColor(colour);
                canvas.drawCircle(px, py, dp(1.1f), spawnDot);
            }
            // Camera footprint: a square of side ~distance, rotated by yaw.
            final float yaw = renderer.camYaw();
            final float dist = renderer.camDistance();
            final float side = Math.max(0.2f, Math.min(2.2f, dist * 1.05f));
            final float hx = Math.min(1f, side * 0.5f);
            final float hz = hx;
            final float scaleX = halfW, scaleZ = halfH;
            final float rx = (float) -Math.cos(yaw), rz = (float) Math.sin(yaw);
            final float ux = (float) -Math.sin(yaw), uz = (float) -Math.cos(yaw);
            final float tx = cx + renderer.camTargetX() * halfW;
            final float ty = cy + renderer.camTargetZ() * halfH;
            final float x0 = tx + hx * scaleX * rx + hz * scaleZ * ux,
                    y0 = ty + hx * scaleX * rz + hz * scaleZ * uz;
            final float x1 = tx - hx * scaleX * rx + hz * scaleZ * ux,
                    y1 = ty - hx * scaleX * rz + hz * scaleZ * uz;
            final float x2 = tx - hx * scaleX * rx - hz * scaleZ * ux,
                    y2 = ty - hx * scaleX * rz - hz * scaleZ * uz;
            final float x3 = tx + hx * scaleX * rx - hz * scaleZ * ux,
                    y3 = ty + hx * scaleX * rz - hz * scaleZ * uz;
            final android.graphics.Path quad = new android.graphics.Path();
            quad.moveTo(x0, y0);
            quad.lineTo(x1, y1);
            quad.lineTo(x2, y2);
            quad.lineTo(x3, y3);
            quad.close();
            canvas.drawPath(quad, viewportFill);
            canvas.drawPath(quad, viewport);
            if (banding) {
                final float left = Math.min(bandX0, bandX1);
                final float top = Math.min(bandY0, bandY1);
                final float right = Math.max(bandX0, bandX1);
                final float bottom = Math.max(bandY0, bandY1);
                canvas.drawRect(left, top, right, bottom, bandFill);
                canvas.drawRect(left, top, right, bottom, band);
            }
        }

        /**
         * View pixel to scene coordinate (-1..1 on both axes), read through the
         * rect the terrain was actually painted into. Returns the shared
         * scratch array, or null when the point is outside the map.
         */
        private float[] toWorld(float px, float py) {
            if (mapRect.width() <= 0f || mapRect.height() <= 0f) return null;
            final float u = (px - mapRect.left) / mapRect.width();
            final float v = (py - mapRect.top) / mapRect.height();
            if (u < -0.04f || u > 1.04f || v < -0.04f || v > 1.04f) return null;
            world[0] = u * 2f - 1f;
            world[1] = v * 2f - 1f;
            return world;
        }

        /** A pixel tolerance expressed in world units along the map's width. */
        private float worldTolerance(float px) {
            return mapRect.width() > 0f ? px / (mapRect.width() * 0.5f) : 0.05f;
        }
    }
}
