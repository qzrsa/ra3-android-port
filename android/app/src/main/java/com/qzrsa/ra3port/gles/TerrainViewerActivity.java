package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.qzrsa.ra3port.NativeBridge;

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
    private ScaleGestureDetector scaleDetector;
    private TextView info;
    private TextView title;
    private BuildBar buildBar;
    private boolean debugHud;
    private String baseInfo = "";
    private String pickedInfo = "";
    private float lastX;
    private float lastY;
    private float downX;
    private float downY;
    private long downMs;
    private long lastTapMs;
    private long prevTapMs;
    private Runnable boxSelectStart;
    private boolean boxSelecting;
    private boolean multiTouch;
    private boolean suppressTap;
    private float boxX0;
    private float boxY0;
    private SelectionOverlay boxOverlay;
    private MinimapView minimap;
    private TextView emblem;

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** One of the two square switches the retail HUD keeps left of the map. */
    private View hudSwitch(String glyph) {
        final TextView t = new TextView(this);
        t.setText(glyph);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(HudSkin.BRASS_LIT);
        t.setTextSize(13f);
        t.setBackground(HudSkin.button(dp(24), dp(24),
                getResources().getDisplayMetrics().density, 0));
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        return t;
    }

    /**
     * Repaints the bottom-right emblem plate for the open faction: the retail
     * plate is a red well with the faction mark on it, so the well takes the
     * faction colour and the name stands in for the missing emblem art.
     */
    private void updateEmblem(String label, int index) {
        if (emblem == null) return;
        emblem.setText(label);
        final int[] stops = index == 0
                ? new int[]{0xFF2C62A8, 0xFF0B1F3C}
                : index == 1 ? new int[]{0xFFB21515, 0xFF5C0606}
                : new int[]{0xFFA8301E, 0xFF480C06};
        final android.graphics.drawable.GradientDrawable well =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        stops);
        well.setCornerRadius(dp(3));
        well.setStroke(Math.max(1, dp(1)), 0xFFE8C46A);
        emblem.setBackground(well);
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
        // Diagnostic: --ez noanim true draws the pack's bind pose, which tells a
        // broken skin apart from a broken mesh.
        renderer.setAnimationEnabled(!getIntent().getBooleanExtra("noanim", false));
        // --ez freeze true holds every unit still; the patrol demo would
        // otherwise move the target out from under a scripted tap.
        renderer.setUnitsPatrol(!getIntent().getBooleanExtra("freeze", false));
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
        root.addView(panel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // ---- Retail RA3 HUD: separate floating brass blocks, not one
        // continuous column. The right edge stacks the minimap module over
        // the command/build blocks with the battlefield showing between
        // them; the faction emblem sits in the bottom-right corner and the
        // rank gauge in the bottom-left, exactly the retail arrangement.
        //
        // Screen height decides how many grid rows fit. A 1080p phone at
        // 480dpi is only 360dp tall in landscape, so every block is sized as
        // a fraction of what is actually available rather than a fixed dp -
        // fixed values overflow the screen and clip the bottom of the column.
        final int screenH = getResources().getConfiguration().screenHeightDp;
        final int topDp = Math.max(24, Math.min(48, screenH / 12));
        final int avail = screenH - topDp - 4;
        final int mapDp = Math.max(84, Math.min(152, Math.round(screenH * 0.27f)));
        final int emblemDp = 30;
        // Fixed blocks under the map: command row, tabs, progress, emblem and
        // the 4dp gaps between them.
        final int fixed = mapDp + 4 + 28 + 4 + 26 + 4 + 12 + 3 + emblemDp;
        final int gridDp = Math.max(58, avail - fixed);
        final int columnDp = 192;

        minimap = new MinimapView(this);
        buildBar = new BuildBar(this, renderer, gridDp);
        buildBar.setSettingsListener(this::showQualitySettings);
        buildBar.setSideListener((id, index, label) -> updateEmblem(label, index));

        // Minimap module: the two square switches, the power column, the map.
        final HudPanel mapBlock = new HudPanel(this,
                HudSkin.STRIPES_LEFT | HudSkin.RIVETS);
        mapBlock.setOrientation(LinearLayout.HORIZONTAL);
        mapBlock.setPadding(dp(5), dp(5), dp(5), dp(5));

        final LinearLayout switches = new LinearLayout(this);
        switches.setOrientation(LinearLayout.VERTICAL);
        switches.addView(hudSwitch("◍"));
        switches.addView(hudSwitch("⇄"));
        mapBlock.addView(switches, new LinearLayout.LayoutParams(
                dp(24), ViewGroup.LayoutParams.MATCH_PARENT));

        final PowerBar power = new PowerBar(this);
        final LinearLayout.LayoutParams powerLp = new LinearLayout.LayoutParams(
                dp(9), ViewGroup.LayoutParams.MATCH_PARENT);
        powerLp.leftMargin = dp(4);
        powerLp.rightMargin = dp(5);
        mapBlock.addView(power, powerLp);

        mapBlock.addView(minimap, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        final LinearLayout rightColumn = new LinearLayout(this);
        rightColumn.setOrientation(LinearLayout.VERTICAL);
        rightColumn.addView(mapBlock, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(mapDp)));
        final LinearLayout.LayoutParams bbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bbLp.topMargin = dp(6);
        rightColumn.addView(buildBar, bbLp);

        // Faction emblem, at the foot of the column: the retail plate lives
        // in the bottom-right corner, and this keeps it there without taking
        // a separate block out of an already short screen.
        final HudPanel emblemPanel = new HudPanel(this,
                HudSkin.COMPACT | HudSkin.RIVETS);
        emblemPanel.setPadding(dp(5), dp(3), dp(5), dp(3));
        emblem = new TextView(this);
        emblem.setGravity(Gravity.CENTER);
        emblem.setTextColor(0xFFFFE9AE);
        emblem.setTextSize(12f);
        emblem.setTypeface(null, android.graphics.Typeface.BOLD);
        updateEmblem("苏联", 1);
        emblemPanel.addView(emblem, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final LinearLayout.LayoutParams emblemLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(emblemDp));
        emblemLp.topMargin = dp(6);
        rightColumn.addView(emblemPanel, emblemLp);

        final FrameLayout.LayoutParams rightLp = new FrameLayout.LayoutParams(
                dp(columnDp), ViewGroup.LayoutParams.WRAP_CONTENT);
        rightLp.gravity = Gravity.END | Gravity.TOP;
        rightLp.topMargin = dp(topDp);
        rightLp.rightMargin = dp(4);
        root.addView(rightColumn, rightLp);

        // ---- Bottom-left: the rank disc and the experience gauge.
        final HudPanel rank = new HudPanel(this, HudSkin.RIVETS);
        rank.setOrientation(LinearLayout.HORIZONTAL);
        rank.setGravity(Gravity.CENTER_VERTICAL);
        rank.setPadding(dp(5), dp(4), dp(8), dp(4));

        final TextView level = new TextView(this);
        level.setText("1");
        level.setGravity(Gravity.CENTER);
        level.setTextColor(0xFF2A1C08);
        level.setTextSize(15f);
        level.setTypeface(null, android.graphics.Typeface.BOLD);
        final android.graphics.drawable.GradientDrawable disc =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0xFFFFE9A0, 0xFFD9A62E, 0xFF8A6410});
        disc.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        disc.setStroke(Math.max(1, dp(1)), 0xFF3A2A10);
        level.setBackground(disc);
        rank.addView(level, new LinearLayout.LayoutParams(dp(30), dp(30)));

        // Tick marks rather than a smooth bar: the retail gauge is a row of
        // separate cells, which also reads better at this size.
        final LinearLayout ticks = new LinearLayout(this);
        ticks.setOrientation(LinearLayout.HORIZONTAL);
        ticks.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams ticksLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ticksLp.leftMargin = dp(6);
        for (int i = 0; i < 16; ++i) {
            final View tick = new View(this);
            tick.setBackgroundColor(i == 0 ? 0xFFFFD873 : 0xFF2C3024);
            final LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                    dp(3), dp(11));
            tp.rightMargin = dp(2);
            ticks.addView(tick, tp);
        }
        rank.addView(ticks, ticksLp);

        final FrameLayout.LayoutParams rankParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rankParams.gravity = Gravity.BOTTOM | Gravity.START;
        rankParams.leftMargin = dp(6);
        rankParams.bottomMargin = dp(6);
        root.addView(rank, rankParams);
        setContentView(root);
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

        scaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        renderer.zoom(detector.getScaleFactor());
                        return true;
                    }
                });

        view.setOnTouchListener((v, event) -> {
            scaleDetector.onTouchEvent(event);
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
                    // No camera reset on tap pairs: two quick gameplay taps
                    // (select, then order) kept snapping the view to map
                    // centre. Double tap now selects all of the tapped type
                    // instead, handled at ACTION_UP.
                    prevTapMs = lastTapMs;
                    lastTapMs = downMs;
                    // A held one-finger gesture is a group selection. A normal
                    // drag stays an orbit: the pending runnable is cancelled as
                    // soon as the finger travels more than a few pixels.
                    boxSelectStart = () -> {
                        if (!multiTouch && !boxSelecting) {
                            boxSelecting = true;
                            renderer.beginBoxSelection(boxX0, boxY0);
                            boxOverlay.set(boxX0, boxY0, boxX0, boxY0);
                        }
                    };
                    view.postDelayed(boxSelectStart, 280);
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
                    break;
                case MotionEvent.ACTION_UP:
                    cancelBoxSelectStart();
                    if (boxSelecting) {
                        boxSelecting = false;
                        boxOverlay.clear();
                        pickedInfo = renderer.endBoxSelection(
                                boxX0, boxY0, event.getX(), event.getY());
                        applyInfo();
                        multiTouch = false;
                        return true;
                    }
                    if (suppressTap) {
                        suppressTap = false;
                        break;
                    }
                    if (!multiTouch && event.getPointerCount() == 1
                            && System.currentTimeMillis() - downMs < 260) {
                        final float dx = event.getX() - downX;
                        final float dy = event.getY() - downY;
                        if (dx * dx + dy * dy < 14f * 14f) {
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
                    if ((moveX - downX) * (moveX - downX)
                            + (moveY - downY) * (moveY - downY) > 12f * 12f) {
                        cancelBoxSelectStart();
                    }
                    if (event.getPointerCount() >= 2) {
                        if (!scaleDetector.isInProgress()) {
                            // Two-finger drag still slides the map, and the
                            // twist between the fingers orbits the camera.
                            final float ax = averageX(event);
                            final float ay = averageY(event);
                            renderer.pan(ax - lastX, ay - lastY);
                            if (twistValid) {
                                final float angle = twoFingerAngle(event);
                                float diff = angle - lastTwistAngle;
                                while (diff > Math.PI) diff -= 2f * (float) Math.PI;
                                while (diff < -Math.PI) diff += 2f * (float) Math.PI;
                                renderer.rotate(diff);
                                lastTwistAngle = angle;
                            }
                            lastX = ax;
                            lastY = ay;
                        }
                    } else {
                        // Mobile RTS convention: the most frequent gesture,
                        // one-finger drag, slides the map - the orbit camera
                        // moved behind a two-finger twist.
                        renderer.pan(moveX - lastX, moveY - lastY);
                        lastX = moveX;
                        lastY = moveY;
                    }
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
                String summary = NativeBridge.nativeTerrainInfo(bigPath, finalMapName, finalTerrainBig);
                Log.i(TAG, summary);
                float[] environment = NativeBridge.nativeTerrainEnvironment(bigPath, finalMapName);
                short[] heights = NativeBridge.nativeTerrainHeights(
                        bigPath, finalMapName, finalTerrainBig);
                byte[] pixels = NativeBridge.nativeTerrainPixels(
                        bigPath, finalMapName, finalTerrainBig);
                short[] tiles = NativeBridge.nativeTerrainTiles(
                        bigPath, finalMapName, finalTerrainBig);
                int[] size = NativeBridge.nativeTerrainSize(
                        bigPath, finalMapName, finalTerrainBig);
                int[] atlasSize = NativeBridge.nativeTerrainAtlasSize(
                        bigPath, finalMapName, finalTerrainBig);
                byte[] atlas = NativeBridge.nativeTerrainAtlas(
                        bigPath, finalMapName, finalTerrainBig);
                float[] tileUv = NativeBridge.nativeTerrainTileUV(
                        bigPath, finalMapName, finalTerrainBig);
                String[] objects = NativeBridge.nativeMapObjects(bigPath, finalMapName);
                NativeBridge.nativeTerrainRelease();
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
                final String packText = loadModelPack(finalModelPack);
                renderer.setTerrain(heights, pixels, tiles, size[0], size[1],
                        atlas, atlasSize[0], atlasSize[1], tileUv, objects);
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

    private void applyInfo() {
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
    protected void onDestroy() {
        if (buildBar != null) buildBar.dispose();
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
        private android.graphics.Bitmap terrain;
        private int mapW;
        private int mapH;
        private final android.os.Handler refresh = new android.os.Handler(
                android.os.Looper.getMainLooper());

        MinimapView(android.app.Activity activity) {
            super(activity);
            backing.setColor(0xFF0E100B);
            border.setColor(0xFFC8A55A);
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(2f);
            viewport.setColor(0xFFFFD873);
            viewport.setStyle(Paint.Style.STROKE);
            viewport.setStrokeWidth(2.5f);
            viewportFill.setColor(0x33FFD873);
            dot.setColor(0xFFFFFFFF);
            setOnTouchListener((v, event) -> {
                final float pad = dp(4);
                final float inner = Math.max(1f, getWidth() - pad * 2);
                // Scene spans -1..1 on both axes; invert the inner square.
                final float wx = (event.getX() - pad) / inner * 2f - 1f;
                final float wz = (event.getY() - pad) / inner * 2f - 1f;
                if (wx >= -1f && wx <= 1f && wz >= -1f && wz <= 1f) {
                    renderer.centerOnWorld(wx, wz);
                }
                return true;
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
            final float inner = Math.max(1f, w - pad * 2);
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
            // Scene is a square [-1..1]² but the map grid may be rectangular:
            // fit the bitmap into the square with its true scene extent.
            final int maxDim = Math.max(1, Math.max(mapW, mapH));
            final float halfW = inner * 0.5f * (mapW > 0 ? mapW / (float) maxDim : 1f);
            final float halfH = inner * 0.5f * (mapH > 0 ? mapH / (float) maxDim : 1f);
            final float cx = pad + inner * 0.5f;
            final float cy = pad + inner * 0.5f;
            if (terrain != null) {
                canvas.drawBitmap(terrain, null,
                        new android.graphics.RectF(cx - halfW, cy - halfH,
                                cx + halfW, cy + halfH), null);
            }
            // One dot per live unit, coloured by faction.
            final float[] units = renderer.minimapUnits();
            for (int i = 0; i + 2 < units.length; i += 3) {
                final float px = cx + units[i] * inner * 0.5f;
                final float py = cy + units[i + 1] * inner * 0.5f;
                final int t = (int) units[i + 2];
                dot.setColor(t == 0 ? 0xFF4F88C8 : t == 1 ? 0xFFC43B3B
                        : t == 2 ? 0xFFE0A030 : 0xFFAAAAAA);
                canvas.drawCircle(px, py, dp(2.5f), dot);
            }
            // Camera footprint: a square of side ~distance, rotated by yaw.
            final float yaw = renderer.camYaw();
            final float dist = renderer.camDistance();
            final float side = Math.max(0.2f, Math.min(2.2f, dist * 1.05f));
            final float hx = Math.min(1f, side * 0.5f);
            final float hz = hx;
            // World half-extent to pixels: one world unit spans inner/2 px.
            final float scale = inner * 0.5f;
            final float rx = (float) -Math.cos(yaw), rz = (float) Math.sin(yaw);
            final float ux = (float) -Math.sin(yaw), uz = (float) -Math.cos(yaw);
            final float tx = cx + renderer.camTargetX() * inner * 0.5f;
            final float ty = cy + renderer.camTargetZ() * inner * 0.5f;
            final float x0 = tx + hx * scale * rx + hz * scale * ux,
                    y0 = ty + hx * scale * rz + hz * scale * uz;
            final float x1 = tx - hx * scale * rx + hz * scale * ux,
                    y1 = ty - hx * scale * rz + hz * scale * uz;
            final float x2 = tx - hx * scale * rx - hz * scale * ux,
                    y2 = ty - hx * scale * rz - hz * scale * uz;
            final float x3 = tx + hx * scale * rx - hz * scale * ux,
                    y3 = ty + hx * scale * rz - hz * scale * uz;
            final android.graphics.Path quad = new android.graphics.Path();
            quad.moveTo(x0, y0);
            quad.lineTo(x1, y1);
            quad.lineTo(x2, y2);
            quad.lineTo(x3, y3);
            quad.close();
            canvas.drawPath(quad, viewportFill);
            canvas.drawPath(quad, viewport);
        }
    }
}
