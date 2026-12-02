package com.qzrsa.ra3port.gles;

import android.content.Context;
import android.widget.LinearLayout;

/**
 * A HUD block that paints itself with the retail brass frame once its size is
 * known. The frame is generated at the final pixel size, so the bevel, hazard
 * strip and rivets keep their proportions at any panel dimension instead of
 * being stretched from a 9-patch.
 */
class HudPanel extends LinearLayout {

    private final int flags;
    private int paintedW = -1;
    private int paintedH = -1;

    HudPanel(Context context, int flags) {
        super(context);
        this.flags = flags;
        setOrientation(VERTICAL);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && (w != paintedW || h != paintedH)) {
            paintedW = w;
            paintedH = h;
            setBackground(HudSkin.panel(w, h,
                    getResources().getDisplayMetrics().density, flags));
        }
    }
}
