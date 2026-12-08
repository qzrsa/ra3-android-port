package com.qzrsa.ra3port.gles;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.qzrsa.ra3port.NativeBridge;

import java.util.ArrayList;
import java.util.List;

/**
 * The map's trigger scripts, browsable on the device.
 *
 * <p>Retail Red Alert 3 runs these as the campaign's logic: every script is a
 * list of conditions and a list of actions, and the condition/action names ship
 * inside the map itself (see {@code parse_scripts} and
 * {@code docs/SCRIPT_FORMAT.md}). Cannes alone carries 172 scripts, 275
 * conditions and 683 actions, so one flat wall of text is unreadable on a phone
 * - the panel therefore steps through four levels with a back stack:
 *
 * <pre>
 *   player  ->  group  ->  sub-group/script  ->  conditions + actions
 * </pre>
 *
 * <p>Only the current level is laid out, which keeps a 2900-line map cheap: one
 * {@link TextView} with clickable rows, no per-node views.
 */
final class ScriptBrowser {

    private static final String TAG = "ra3port";

    /** One tap target: a player slot, a tree node, or "go back". */
    private static final class Row extends ClickableSpan {
        final ScriptBrowser host;
        final int kind;
        final int arg;

        Row(ScriptBrowser host, int kind, int arg) {
            this.host = host;
            this.kind = kind;
            this.arg = arg;
        }

        @Override
        public void onClick(View widget) {
            host.onRow(kind, arg);
        }

        @Override
        public void updateDrawState(TextPaint ds) {
            // The colour comes from the ForegroundColorSpan next to this span;
            // ClickableSpan's default would repaint everything as a link.
            ds.setUnderlineText(false);
        }
    }

    private static final int ROW_BACK = 0;
    private static final int ROW_PLAYER = 1;
    private static final int ROW_NODE = 2;

    private final Activity host;
    private final FrameLayout panel;
    private final TextView heading;
    private final TextView content;
    private final android.view.View chip;
    private final ScrollView scroll;

    // Parsed lines, parallel arrays: one entry per node of the pre-order dump.
    private char[] kinds = new char[0];
    private int[] depths = new int[0];
    private String[] names = new String[0];
    private String[] extras = new String[0];
    private int[] playerStarts = new int[0];

    /** Breadcrumb of node indices; -1 means "the player list". */
    private final List<int[]> stack = new ArrayList<>();
    private boolean loaded;

    ScriptBrowser(Activity host, FrameLayout root, android.view.View chip) {
        this.host = host;
        this.chip = chip;

        final FrameLayout wrap = new FrameLayout(host);
        wrap.setVisibility(View.GONE);

        final HudPanel card = new HudPanel(host, HudSkin.RIVETS);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(10), dp(14), dp(10));

        heading = new TextView(host);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setTextColor(HudSkin.BRASS_LIT);
        heading.setPadding(0, 0, 0, dp(5));
        card.addView(heading);

        content = new TextView(host);
        content.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        content.setTextColor(HudSkin.BRASS_LIT);
        content.setLineSpacing(dp(2), 1f);
        content.setMovementMethod(LinkMovementMethod.getInstance());
        content.setHighlightColor(0x55FFE9AE);

        final ScrollView scroll = new ScrollView(host);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(60)));
        this.scroll = scroll;

        wrap.addView(card, new FrameLayout.LayoutParams(
                Math.min(dp(360), getWidthPixels() * 3 / 5),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        final FrameLayout.LayoutParams wrapLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START);
        wrapLp.leftMargin = dp(8);
        wrapLp.topMargin = dp(30);
        root.addView(wrap, wrapLp);
        panel = wrap;

        heading.setText("地图脚本");
        content.setText("读取中…");
        fit();
    }

    private int getWidthPixels() {
        return host.getResources().getDisplayMetrics().widthPixels;
    }

    boolean isVisible() {
        return panel.getVisibility() == View.VISIBLE;
    }

    void toggle() {
        final boolean show = !isVisible();
        panel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && loaded && kinds.length == 0) {
            content.setText("这个地图没有脚本。");
            fit();
        }
    }

    /**
     * Reads the script trees on a worker thread and fills the panel.
     *
     * <p>A map without {@code PlayerScriptsList} is normal - skirmish maps and
     * most custom maps carry none - so a null answer just leaves the panel
     * saying so rather than reporting an error.
     */
    void load(String bigPath, String mapName) {
        new Thread(() -> {
            String raw = null;
            try {
                raw = NativeBridge.nativeScripts(bigPath, mapName);
            } catch (Throwable t) {
                Log.w(TAG, "script read failed: " + t.getMessage());
            }
            final String data = raw;
            host.runOnUiThread(() -> parse(data));
        }, "scripts").start();
    }

    private void parse(String raw) {
        loaded = true;
        if (raw == null || raw.isEmpty()) {
            panel.setVisibility(View.GONE);
            return;
        }
        final String[] lines = raw.split("\n");
        final List<Character> kindList = new ArrayList<>();
        final List<Integer> depthList = new ArrayList<>();
        final List<String> nameList = new ArrayList<>();
        final List<String> extraList = new ArrayList<>();
        final List<Integer> starts = new ArrayList<>();
        int scripts = 0;
        int actions = 0;
        for (String line : lines) {
            if (line.isEmpty()) continue;
            final String[] f = line.split("\t", -1);
            if (f[0].isEmpty()) continue;
            final char kind = f[0].charAt(0);
            if (kind == 'P') {
                // P  index  bytes  groups  scripts  conditions  actions
                starts.add(kindList.size());
                kindList.add('P');
                depthList.add(0);
                nameList.add("玩家 " + (Integer.parseInt(f[1]) + 1));
                extraList.add(f.length >= 7
                        ? f[3] + " 组 / " + f[4] + " 脚本 / " + f[5] + " 条件 / " + f[6] + " 动作"
                        : "");
                scripts += Integer.parseInt(f[4]);
                actions += Integer.parseInt(f[6]);
            } else if (kind == 'G' || kind == 'S') {
                kindList.add(kind);
                depthList.add(Integer.parseInt(f[1]));
                nameList.add(f[2]);
                extraList.add("");
            } else if (kind == 'C') {
                kindList.add(kind);
                depthList.add(Integer.parseInt(f[1]));
                nameList.add(f[2]);
                extraList.add("");
            } else if (kind == 'A') {
                kindList.add(kind);
                depthList.add(Integer.parseInt(f[1]));
                nameList.add(f[2]);
                extraList.add(f.length > 3 ? f[3] : "do");
            }
        }
        final int n = kindList.size();
        kinds = new char[n];
        depths = new int[n];
        names = new String[n];
        extras = new String[n];
        for (int i = 0; i < n; ++i) {
            kinds[i] = kindList.get(i);
            depths[i] = depthList.get(i);
            names[i] = nameList.get(i);
            extras[i] = extraList.get(i);
        }
        playerStarts = new int[starts.size()];
        for (int i = 0; i < playerStarts.length; ++i) playerStarts[i] = starts.get(i);
        Log.i(TAG, "scripts: " + starts.size() + " players, " + scripts + " scripts, "
                + actions + " actions, " + n + " lines");

        stack.clear();
        render();
        // Only now does the chip earn its place: a map with no scripts shows
        // nothing at all rather than a dead button.
        if (chip != null) chip.setVisibility(View.VISIBLE);
    }

    private void onRow(int kind, int arg) {
        if (kind == ROW_BACK) {
            if (!stack.isEmpty()) stack.remove(stack.size() - 1);
            render();
            return;
        }
        if (kind == ROW_PLAYER) {
            stack.add(new int[]{arg, -1});
            render();
            return;
        }
        stack.add(new int[]{stack.isEmpty() ? 0 : stack.get(stack.size() - 1)[0], arg});
        render();
    }

    private int playerEnd(int playerSlot) {
        for (int p : playerStarts) {
            if (p > playerSlot) return p;
        }
        return kinds.length;
    }

    /** First index after `from` whose depth drops back to `depth` or less. */
    private int subtreeEnd(int from, int limit) {
        final int depth = depths[from];
        for (int i = from + 1; i < limit; ++i) {
            if (depths[i] <= depth) return i;
        }
        return limit;
    }

    private void render() {
        if (kinds.length == 0) return;
        final SpannableStringBuilder sb = new SpannableStringBuilder();
        if (stack.isEmpty()) {
            heading.setText("地图脚本");
            int total = 0;
            for (int s : playerStarts) {
                final String meta = extras[s];
                append(sb, names[s], HudSkin.BRASS_LIT, true, new Row(this, ROW_PLAYER, s));
                append(sb, "  " + meta, HudSkin.BRASS_DIM, false, null);
                sb.append('\n');
                ++total;
            }
            if (total == 0) {
                sb.append("这个地图没有脚本。");
            } else {
                sb.append('\n');
                append(sb, "点任意一行进入；脚本里 IF 是条件，→ 是动作", HudSkin.BRASS_DIM, false,
                        null);
            }
            commit(sb);
            return;
        }
        final int[] frame = stack.get(stack.size() - 1);
        final int player = frame[0];
        final int node = frame[1];
        final int lo = node < 0 ? player + 1 : node + 1;
        final int hi = node < 0 ? playerEnd(player) : subtreeEnd(node, playerEnd(player));

        heading.setText(node < 0 ? names[player] : names[node]);

        append(sb, "← 返回", HudSkin.BRASS_DIM, false, new Row(this, ROW_BACK, 0));
        sb.append('\n');

        if (node >= 0 && kinds[node] == 'S') {
            // Leaf level: the script's own conditions and actions, then any
            // scripts nested inside it (41 of cannes' 258 are nested) so the
            // drill-down does not stop at "there is more below".
            final int stepDepth = depths[node] + 1;
            int steps = 0;
            for (int i = lo; i < hi; ++i) {
                if (depths[i] != stepDepth) continue;
                if (kinds[i] == 'C') {
                    append(sb, "IF ", HudSkin.BRASS_DIM, false, null);
                    append(sb, names[i], 0xFFB9D2A8, false, null);
                } else if (kinds[i] == 'A') {
                    final boolean otherwise = "false".equals(extras[i]);
                    append(sb, otherwise ? "否则 " : "→ ", HudSkin.BRASS_DIM, false, null);
                    append(sb, names[i], otherwise ? 0xFFC8B89A : 0xFFF0E6C8, false, null);
                } else {
                    continue;
                }
                sb.append('\n');
                ++steps;
            }
            if (steps == 0) {
                append(sb, "（无条件、无动作）", HudSkin.BRASS_DIM, false, null);
                sb.append('\n');
            }
            for (int i = lo; i < hi; ++i) {
                if (depths[i] != stepDepth) continue;
                if (kinds[i] == 'S' || kinds[i] == 'G') appendNodeRow(sb, i, hi);
            }
            commit(sb);
            return;
        }

        final int wantDepth = node < 0 ? 0 : depths[node] + 1;
        int rows = 0;
        for (int i = lo; i < hi; ++i) {
            if (depths[i] != wantDepth) continue;
            if (kinds[i] != 'S' && kinds[i] != 'G') continue;
            appendNodeRow(sb, i, hi);
            ++rows;
        }
        if (rows == 0) sb.append("（空）");
        commit(sb);
    }

    /** One clickable tree row: a group with its child count, or a script with its step count. */
    private void appendNodeRow(SpannableStringBuilder sb, int i, int hi) {
        final int end = subtreeEnd(i, hi);
        if (kinds[i] == 'G') {
            int kids = 0;
            for (int k = i + 1; k < end; ++k) {
                if (depths[k] == depths[i] + 1) ++kids;
            }
            append(sb, "▸ " + names[i], HudSkin.BRASS_LIT, true, new Row(this, ROW_NODE, i));
            append(sb, "  " + kids, HudSkin.BRASS_DIM, false, null);
        } else {
            int conds = 0;
            int acts = 0;
            for (int k = i + 1; k < end; ++k) {
                if (depths[k] != depths[i] + 1) continue;
                if (kinds[k] == 'C') ++conds;
                else if (kinds[k] == 'A') ++acts;
            }
            append(sb, "· " + names[i], 0xFFE8E2C4, false, new Row(this, ROW_NODE, i));
            append(sb, "  " + conds + "→" + acts, HudSkin.BRASS_DIM, false, null);
        }
        sb.append('\n');
    }

    /**
     * Sizes the scroll well to what was just written, capped so it never eats
     * the map.
     *
     * <p>The measurement has to happen in two passes: with a fixed height the
     * ScrollView measures its child against that height, so the child would
     * report the old box rather than the new text. Dropping to WRAP_CONTENT
     * first lets the text lay out at its natural height, and the post then
     * reads that height and clamps it.
     */
    private void fit() {
        final ViewGroup.LayoutParams lp = scroll.getLayoutParams();
        if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            scroll.setLayoutParams(lp);
        }
        content.post(() -> {
            final int natural = content.getHeight();
            if (natural <= 0) return;
            final int want = Math.min(natural, dp(280));
            if (lp.height != want) {
                lp.height = want;
                scroll.setLayoutParams(lp);
            }
        });
    }

    private void commit(SpannableStringBuilder sb) {
        // Every row is written with a trailing newline; the last one would cost
        // an empty line of height at the bottom of the well.
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '\n') {
            sb.delete(sb.length() - 1, sb.length());
        }
        content.setText(sb);
        fit();
    }

    private void append(SpannableStringBuilder sb, String text, int color, boolean bold,
                        Row row) {
        final int start = sb.length();
        sb.append(text);
        if (row != null) sb.setSpan(row, start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(color), start, sb.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (bold) {
            sb.setSpan(new StyleSpan(Typeface.BOLD), start, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private int dp(int value) {
        return (int) (value * host.getResources().getDisplayMetrics().density + 0.5f);
    }
}
