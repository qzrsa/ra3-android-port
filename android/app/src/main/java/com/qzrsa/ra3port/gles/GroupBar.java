package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The nine control groups, as a strip of numbered plates on the bottom edge.
 *
 * <p>The original maps these to Ctrl+1..9 (bank the selection) and 1..9
 * (recall it). A phone has no modifier key and no number row during a match,
 * so the two halves become two gestures on one plate: a tap on a filled plate
 * recalls that group, a tap on an empty one banks the current selection, and a
 * long press always banks - which is the only way to overwrite a plate that
 * already holds units, since a plain tap on it has to keep meaning "take me
 * there".
 *
 * <p>The plate carries the count because a group is not a fixed thing: units
 * die, and a plate reading 5 when three of them are gone is worse than no
 * plate at all. Counts are polled from the renderer instead of cached here, so
 * the strip cannot disagree with the battlefield.
 */
final class GroupBar extends LinearLayout {

    /** Called with the line the strip wants shown in the status readout. */
    interface Listener {
        void onStatus(String line);
    }

    private static final int SLOTS = 9;

    private final TerrainRenderer renderer;
    private final Listener listener;
    private final TextView[] cells = new TextView[SLOTS];
    private final Drawable plateFilled;
    private final Drawable plateEmpty;
    private final int platePx;

    GroupBar(Context context, TerrainRenderer renderer, Listener listener,
             int plateDp, float density) {
        super(context);
        this.renderer = renderer;
        this.listener = listener;
        this.platePx = Math.round(plateDp * density);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        // Brass plate for a bank that holds units, a plain recessed well for an
        // empty one: the difference has to read at a glance, before any count
        // is legible.
        plateFilled = HudSkin.button(platePx, platePx, density, 0);
        plateEmpty = HudSkin.panel(platePx, platePx, density, HudSkin.COMPACT);
        final float textSize = Math.max(8f, plateDp * 0.44f);
        for (int i = 0; i < SLOTS; ++i) {
            final int slot = i;
            final TextView cell = new TextView(context);
            cell.setGravity(Gravity.CENTER);
            cell.setTypeface(Typeface.DEFAULT_BOLD);
            cell.setTextSize(textSize);
            cell.setIncludeFontPadding(false);
            cell.setTextColor(HudSkin.BRASS_DIM);
            cell.setBackground(plateEmpty);
            final LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(platePx, platePx);
            if (i > 0) lp.leftMargin = Math.max(2, Math.round(3 * density));
            addView(cell, lp);
            cells[i] = cell;
            cell.setOnClickListener(v -> {
                // A plate that holds a bank - live or wiped - is "go there":
                // the wiped case is worth answering, because a tap that
                // silently overwrote it would leave the player wondering where
                // their group went. Only a plate that was never written banks
                // the current selection.
                if (renderer.groupSize(slot) > 0) {
                    report(renderer.recallGroup(slot));
                } else {
                    report(renderer.assignGroup(slot));
                }
                refresh();
            });
            cell.setOnLongClickListener(v -> {
                report(renderer.assignGroup(slot));
                refresh();
                // Consumed, otherwise the long press would also fire the click
                // and immediately recall the bank that was just written.
                return true;
            });
        }
    }

    private void report(String line) {
        if (line != null && !line.isEmpty() && listener != null) listener.onStatus(line);
    }

    /** Repaints every plate from the renderer's banks. Cheap, called at 2 Hz. */
    void refresh() {
        if (renderer == null) return;
        for (int i = 0; i < SLOTS; ++i) {
            final TextView cell = cells[i];
            final int alive = renderer.groupCount(i);
            final int banked = renderer.groupSize(i);
            final SpannableStringBuilder sb = new SpannableStringBuilder();
            sb.append(String.valueOf(i + 1));
            if (alive > 0 || banked > 0) {
                final int start = sb.length();
                sb.append('\n').append(alive > 99 ? "99+" : String.valueOf(alive));
                sb.setSpan(new RelativeSizeSpan(0.68f), start, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(alive > 0 ? 0xFFE8C86A : 0xFF9A6A5A),
                        start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            cell.setText(sb);
            final boolean filled = alive > 0;
            cell.setBackground(filled ? plateFilled : plateEmpty);
            cell.setTextColor(filled ? HudSkin.BRASS_LIT : HudSkin.BRASS_DIM);
            // A bank whose units are all gone keeps its zero on the plate until
            // the next tap drops it - that "0" is the only place the player can
            // see that the group they banked no longer exists.
            cell.setAlpha(filled ? 1f : banked > 0 ? 0.8f : 0.6f);
            cell.setContentDescription(filled
                    ? "编队 " + (i + 1) + "，" + alive + " 个单位"
                    : "编队 " + (i + 1) + "，空");
        }
    }
}
