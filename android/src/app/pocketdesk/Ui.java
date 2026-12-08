package app.pocketdesk;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.TextView;

/** Small styling helpers so the app needs no layout XML. */
final class Ui {
    static final int BG = 0xFF0F172A, CARD = 0xFF1E293B, BORDER = 0xFF334155, TEXT = 0xFFF1F5F9,
            MUTED = 0xFF94A3B8, ACCENT = 0xFF3B82F6, DANGER = 0xFFEF4444, OK = 0xFF22C55E;

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable rounded(Context c, int color, int strokeColor, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        if (strokeColor != 0) g.setStroke(dp(c, 1), strokeColor);
        return g;
    }

    static RippleDrawable pressable(Context c, int color, int strokeColor, float radiusDp) {
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded(c, color, strokeColor, radiusDp), null);
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static Button button(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTextColor(primary ? Color.WHITE : TEXT);
        b.setBackground(pressable(c, primary ? ACCENT : CARD, primary ? 0 : BORDER, 12));
        b.setStateListAnimator(null);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 52));
        return b;
    }

    /** Compact key button for the remote toolbar. */
    static Button key(Context c, String label) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTextColor(TEXT);
        b.setBackground(pressable(c, CARD, BORDER, 8));
        b.setStateListAnimator(null);
        b.setMinWidth(dp(c, 48));
        b.setMinimumWidth(dp(c, 48));
        b.setMinHeight(dp(c, 40));
        b.setMinimumHeight(dp(c, 40));
        b.setPadding(dp(c, 10), 0, dp(c, 10), 0);
        return b;
    }

    /** Arrow key drawn as a shape, so it looks right on phones whose font lacks arrow characters. */
    static Button arrowKey(Context c, int rotationDeg) {
        Button b = key(c, "");
        b.setForeground(new ArrowDrawable(dp(c, 7), rotationDeg));
        return b;
    }

    private static final class ArrowDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final float r;
        private final int rot;

        ArrowDrawable(float radius, int rotationDeg) {
            r = radius;
            rot = rotationDeg;
            paint.setColor(TEXT);
        }

        @Override public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect bb = getBounds();
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(r, 0);                 // pointing right before rotation
            p.lineTo(-r * 0.7f, -r * 0.9f);
            p.lineTo(-r * 0.7f, r * 0.9f);
            p.close();
            canvas.save();
            canvas.translate(bb.exactCenterX(), bb.exactCenterY());
            canvas.rotate(rot);
            canvas.drawPath(p, paint);
            canvas.restore();
        }

        @Override public void setAlpha(int a) { paint.setAlpha(a); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static void setActive(Context c, Button b, boolean on) {
        b.setBackground(pressable(c, on ? ACCENT : CARD, on ? 0 : BORDER, 8));
    }
}
