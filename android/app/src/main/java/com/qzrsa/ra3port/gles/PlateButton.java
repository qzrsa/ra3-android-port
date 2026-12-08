package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A brass plate with a label - the smallest piece of HUD chrome there is.
 *
 * <p>These used to be plain {@link TextView}s with a 1dp stroke and a 3dp
 * corner radius, which is the shape Android gives a generic button. Next to
 * the milled frames everywhere else on screen they read as flat stickers. This
 * wraps the label in a {@link HudPanel} instead, so the bevel, the lit hairline
 * and the rivets are drawn at the plate's final pixel size exactly like the
 * minimap block and the build grid - the chip now belongs to the same metal as
 * the rest of the HUD.
 *
 * <p>The label stays its own view so callers can still retitle it in place
 * ("区域" → "区域 ✓"); the click listener belongs to the plate, which is also
 * what gets added to the layout.
 */
final class PlateButton extends HudPanel {

    /** The text inside the frame. Retitle this, never the plate. */
    final TextView label;

    PlateButton(Context context, String text, int color) {
        super(context, HudSkin.COMPACT);
        setOrientation(LinearLayout.HORIZONTAL);
        setGravity(Gravity.CENTER);

        final float d = getResources().getDisplayMetrics().density;
        // The well starts at the bevel, so the inset has to clear it or the
        // glyphs sit on the brass lip instead of in the recess.
        setPadding(Math.round(5f * d), Math.round(4f * d),
                Math.round(5f * d), Math.round(4f * d));

        label = new TextView(context);
        label.setText(text);
        label.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER);
        label.setIncludeFontPadding(false);
        label.setPadding(Math.round(6f * d), Math.round(1f * d),
                Math.round(6f * d), Math.round(1f * d));
        addView(label, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    /** Convenience for the chips, which swap their caption on every tap. */
    void retitle(String text, int color) {
        label.setText(text);
        label.setTextColor(color);
    }
}
