package app.pocketdesk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/**
 * Shows the PC screen and turns touches into mouse input.
 * Touchpad mode: drag to move the pointer, tap = click, long-press then drag = drag, two-finger tap = right click.
 * Touch mode: tap where you want to click, drag = drag, long-press = right click.
 * Both: two-finger drag = scroll, pinch = zoom.
 */
final class RemoteView extends View {
    interface Input {
        void move(float x, float y);
        void button(String b, String action);
        void wheel(int dy, int dx);
        void text(String s);
        void key(int keyCode, KeyEvent e);
    }

    private Input input;
    private Bitmap frame;
    private int pcW = 16, pcH = 9;
    private float cx = 0.5f, cy = 0.5f;
    private boolean cursorVisible = true;
    boolean touchpad = true;
    private long lastLocalMove;

    private float zoom = 1f, panX = 0f, panY = 0f;
    private final RectF dst = new RectF();
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint cursorFill = new Paint(Paint.ANTI_ALIAS_FLAG), cursorStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();

    // gesture state
    private float downX, downY, lastX, lastY;
    private long downTime;
    private int maxPointers;
    private boolean moved, dragging, longPressFired, directDrag, ignoreSingle;
    private int twoMode; // 0 undecided, 1 scroll, 2 pinch
    private float startDist, startZoom, startMidX, startMidY, lastMidX, lastMidY, imgU, imgV;
    private float wheelAccY, wheelAccX;
    private final float slop;

    private final Runnable longPress = this::onLongPress;

    private void onLongPress() {
        if (moved || maxPointers > 1 || input == null) return;
        longPressFired = true;
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (touchpad) {
            dragging = true;
            input.button("l", "down");
        } else {
            moveCursorToView(downX, downY);
            input.button("r", "click");
        }
    }

    RemoteView(Context c) {
        super(c);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(0xFF000000);
        slop = Ui.dp(c, 8);
        cursorFill.setColor(0xFFFFFFFF);
        cursorFill.setStyle(Paint.Style.FILL);
        cursorStroke.setColor(0xFF000000);
        cursorStroke.setStyle(Paint.Style.STROKE);
        cursorStroke.setStrokeWidth(Ui.dp(c, 1.2f));
        cursorStroke.setStrokeJoin(Paint.Join.ROUND);
        float s = Ui.dp(c, 1);
        arrow.moveTo(0, 0);
        arrow.lineTo(0, 17 * s);
        arrow.lineTo(4.5f * s, 13 * s);
        arrow.lineTo(7.5f * s, 19.5f * s);
        arrow.lineTo(10 * s, 18.5f * s);
        arrow.lineTo(7 * s, 12 * s);
        arrow.lineTo(12.5f * s, 12 * s);
        arrow.close();
    }

    void setInput(Input i) { input = i; }

    void setFrame(Bitmap b, int w, int h) {
        frame = b;
        if (w > 0 && h > 0 && (w != pcW || h != pcH)) { pcW = w; pcH = h; clampPan(); }
        invalidate();
    }

    void setServerCursor(float x, float y) {
        if (SystemClock.uptimeMillis() - lastLocalMove < 400 || dragging) return;
        if (x < 0 || y < 0) { cursorVisible = false; }
        else { cursorVisible = true; cx = x; cy = y; }
        invalidate();
    }

    void resetZoom() { zoom = 1f; panX = panY = 0; invalidate(); }

    // ------------------------------------------------------------------ geometry

    private void computeDst() {
        float vw = getWidth(), vh = getHeight();
        float fit = Math.min(vw / pcW, vh / pcH);
        float w = pcW * fit * zoom, h = pcH * fit * zoom;
        float l = (vw - w) / 2f + panX, t = (vh - h) / 2f + panY;
        dst.set(l, t, l + w, t + h);
    }

    private void clampPan() {
        float vw = getWidth(), vh = getHeight();
        if (vw == 0 || vh == 0) return;
        float fit = Math.min(vw / pcW, vh / pcH);
        float w = pcW * fit * zoom, h = pcH * fit * zoom;
        float mx = Math.max(0, (w - vw) / 2f), my = Math.max(0, (h - vh) / 2f);
        panX = Math.max(-mx, Math.min(mx, panX));
        panY = Math.max(-my, Math.min(my, panY));
    }

    /** When zoomed in, scroll the view so the pointer stays visible. */
    private void followCursor() {
        if (zoom <= 1.01f) return;
        computeDst();
        float px = dst.left + cx * dst.width(), py = dst.top + cy * dst.height();
        float mx = getWidth() * 0.18f, my = getHeight() * 0.18f;
        if (px < mx) panX += mx - px;
        else if (px > getWidth() - mx) panX -= px - (getWidth() - mx);
        if (py < my) panY += my - py;
        else if (py > getHeight() - my) panY -= py - (getHeight() - my);
        clampPan();
    }

    private void moveCursorToView(float x, float y) {
        computeDst();
        cx = clamp01((x - dst.left) / dst.width());
        cy = clamp01((y - dst.top) / dst.height());
        sendMove();
    }

    private void sendMove() {
        lastLocalMove = SystemClock.uptimeMillis();
        cursorVisible = true;
        if (input != null) input.move(cx, cy);
        invalidate();
    }

    private static float clamp01(float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        clampPan();
    }

    @Override
    protected void onDraw(Canvas c) {
        computeDst();
        if (frame != null && !frame.isRecycled()) c.drawBitmap(frame, null, dst, bmpPaint);
        if (cursorVisible) {
            float px = dst.left + cx * dst.width(), py = dst.top + cy * dst.height();
            c.save();
            c.translate(px, py);
            c.drawPath(arrow, cursorFill);
            c.drawPath(arrow, cursorStroke);
            c.restore();
        }
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (input == null) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                downTime = SystemClock.uptimeMillis();
                maxPointers = 1;
                moved = dragging = longPressFired = directDrag = ignoreSingle = false;
                twoMode = 0;
                wheelAccX = wheelAccY = 0;
                postDelayed(longPress, 450);
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                maxPointers = Math.max(maxPointers, e.getPointerCount());
                removeCallbacks(longPress);
                if (e.getPointerCount() == 2) {
                    startDist = dist(e);
                    startZoom = zoom;
                    startMidX = lastMidX = midX(e);
                    startMidY = lastMidY = midY(e);
                    computeDst();
                    imgU = (startMidX - dst.left) / dst.width();
                    imgV = (startMidY - dst.top) / dst.height();
                    twoMode = 0;
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() >= 2) { twoFingerMove(e); return true; }
                if (maxPointers > 1 || ignoreSingle) return true;
                singleFingerMove(e.getX(), e.getY());
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerCount() - 1 < 2) ignoreSingle = true;
                return true;

            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                long dur = SystemClock.uptimeMillis() - downTime;
                if (maxPointers >= 2) {
                    if (twoMode == 0 && dur < 350) {
                        if (!touchpad) moveCursorToView(startMidX, startMidY);
                        input.button("r", "click");
                    }
                } else if (dragging) {
                    input.button("l", "up");
                } else if (directDrag) {
                    input.button("l", "up");
                } else if (!moved && !longPressFired && dur < 400) {
                    if (!touchpad) moveCursorToView(e.getX(), e.getY());
                    input.button("l", "click");
                }
                dragging = directDrag = false;
                return true;

            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                if (dragging || directDrag) input.button("l", "up");
                dragging = directDrag = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void singleFingerMove(float x, float y) {
        if (!moved) {
            if (Math.hypot(x - downX, y - downY) < slop) return;
            moved = true;
            if (!longPressFired) removeCallbacks(longPress);
            if (!touchpad && longPressFired) return; // right-click already done
            if (!touchpad) {
                moveCursorToView(downX, downY);
                input.button("l", "down");
                directDrag = true;
            }
        }
        if (!touchpad && !directDrag) { lastX = x; lastY = y; return; }
        float dx = x - lastX, dy = y - lastY;
        lastX = x;
        lastY = y;
        if (touchpad) {
            computeDst();
            float d = (float) Math.hypot(dx, dy);
            float accel = 0.9f + Math.min(1.4f, d / Ui.dp(getContext(), 12));
            cx = clamp01(cx + dx * accel / dst.width());
            cy = clamp01(cy + dy * accel / dst.height());
            sendMove();
            followCursor();
        } else {
            moveCursorToView(x, y);
        }
    }

    private void twoFingerMove(MotionEvent e) {
        float d = dist(e), mx = midX(e), my = midY(e);
        if (twoMode == 0) {
            if (Math.abs(d - startDist) > Ui.dp(getContext(), 28)) twoMode = 2;
            else if (Math.hypot(mx - startMidX, my - startMidY) > Ui.dp(getContext(), 12)) twoMode = 1;
            else return;
        }
        if (twoMode == 2) {
            zoom = Math.max(1f, Math.min(5f, startZoom * d / Math.max(1f, startDist)));
            float vw = getWidth(), vh = getHeight();
            float fit = Math.min(vw / pcW, vh / pcH);
            float w = pcW * fit * zoom, h = pcH * fit * zoom;
            panX = (mx - imgU * w) - (vw - w) / 2f;
            panY = (my - imgV * h) - (vh - h) / 2f;
            clampPan();
            invalidate();
        } else {
            float k = 700f / getResources().getDisplayMetrics().densityDpi; // wheel units per pixel (120 = one notch)
            wheelAccY += (my - lastMidY) * k;
            wheelAccX += -(mx - lastMidX) * k;
            int sy = (int) (wheelAccY / 20) * 20, sx = (int) (wheelAccX / 20) * 20;
            if (sy != 0 || sx != 0) {
                wheelAccY -= sy;
                wheelAccX -= sx;
                input.wheel(sy, sx);
            }
        }
        lastMidX = mx;
        lastMidY = my;
    }

    private static float dist(MotionEvent e) { return (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)); }
    private static float midX(MotionEvent e) { return (e.getX(0) + e.getX(1)) / 2f; }
    private static float midY(MotionEvent e) { return (e.getY(0) + e.getY(1)) / 2f; }

    // ------------------------------------------------------------------ keyboard

    @Override
    public boolean onCheckIsTextEditor() { return true; }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo out) {
        out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_NONE;
        return new KeyConnection(this);
    }

    /** Forwards everything the soft keyboard types to the PC (static nested class: no hidden outer reference). */
    private static final class KeyConnection extends BaseInputConnection {
        private final RemoteView owner;
        private String composing = "";

        KeyConnection(RemoteView owner) {
            super(owner, false);
            this.owner = owner;
        }

        private void replaceComposing(String next) {
            Input input = owner.input;
            int common = 0;
            while (common < composing.length() && common < next.length() && composing.charAt(common) == next.charAt(common)) common++;
            for (int i = composing.length(); i > common; i--) input.key(KeyEvent.KEYCODE_DEL, null);
            if (next.length() > common) input.text(next.substring(common));
            composing = next;
        }

        @Override public boolean commitText(CharSequence text, int pos) {
            if (owner.input == null) return true;
            replaceComposing(text.toString());
            composing = "";
            return true;
        }

        @Override public boolean setComposingText(CharSequence text, int pos) {
            if (owner.input != null) replaceComposing(text.toString());
            return true;
        }

        @Override public boolean finishComposingText() { composing = ""; return true; }

        @Override public boolean deleteSurroundingText(int before, int after) {
            Input input = owner.input;
            if (input == null) return true;
            for (int i = 0; i < before; i++) input.key(KeyEvent.KEYCODE_DEL, null);
            for (int i = 0; i < after; i++) input.key(KeyEvent.KEYCODE_FORWARD_DEL, null);
            return true;
        }

        @Override public boolean sendKeyEvent(KeyEvent ev) {
            if (owner.input != null && ev.getAction() == KeyEvent.ACTION_DOWN) owner.input.key(ev.getKeyCode(), ev);
            return true;
        }

        @Override public boolean performEditorAction(int action) {
            if (owner.input != null) owner.input.key(KeyEvent.KEYCODE_ENTER, null);
            return true;
        }
    }
}
