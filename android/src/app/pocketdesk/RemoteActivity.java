package app.pocketdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSocket;

public class RemoteActivity extends Activity implements RemoteView.Input {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private RemoteView view;
    private TextView overlay;
    private Button modeBtn, kbBtn, ctrlBtn, altBtn, shiftBtn, winBtn;
    private Store.Pc pc;

    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private volatile boolean closing;
    private volatile int screenCount = 1;
    private Thread netThread;

    private boolean ctrl, alt, shift, win, keyboardShown;
    private volatile float moveX, moveY;
    private final AtomicBoolean moveQueued = new AtomicBoolean();

    private static final int[][] QUALITY = {{40, 960, 10}, {60, 1280, 15}, {75, 1920, 20}};
    private static final String[] QUALITY_NAMES = {"Fast (low data)", "Balanced", "Sharp"};

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        pc = Store.find(this, getIntent().getStringExtra("fp"));
        if (pc == null) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(0xFF000000);
        getWindow().setNavigationBarColor(Ui.BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF000000);

        FrameLayout stage = new FrameLayout(this);
        view = new RemoteView(this);
        view.setInput(this);
        view.touchpad = Store.touchpad(this);
        stage.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay = Ui.text(this, "Connecting to " + pc.name + "…", 15, Ui.TEXT, true);
        overlay.setBackground(Ui.rounded(this, 0xE61E293B, Ui.BORDER, 12));
        int p = Ui.dp(this, 14);
        overlay.setPadding(p, Ui.dp(this, 10), p, Ui.dp(this, 10));
        overlay.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        olp.topMargin = Ui.dp(this, 16);
        olp.leftMargin = olp.rightMargin = Ui.dp(this, 16);
        stage.addView(overlay, olp);
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        root.addView(buildToolbar());
        setContentView(root);
        applyOrientation();

        // Track whether the soft keyboard is really on screen (it can also be closed with the phone's own buttons).
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            android.graphics.Rect r = new android.graphics.Rect();
            root.getWindowVisibleDisplayFrame(r);
            int full = root.getRootView().getHeight();
            boolean shown = full > 0 && (full - r.bottom) > full * 0.15f;
            if (shown != keyboardShown) {
                keyboardShown = shown;
                Ui.setActive(this, kbBtn, shown);
            }
        });

        connectLoop();
    }

    // ------------------------------------------------------------------ toolbar

    private View buildToolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Ui.BG);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(this, 6);
        bar.setPadding(p, p, p, p);

        kbBtn = Ui.key(this, "⌨");
        kbBtn.setOnClickListener(v -> toggleKeyboard());
        bar.addView(kbBtn, keyLp());

        modeBtn = Ui.key(this, "");
        updateModeButton();
        modeBtn.setOnClickListener(v -> {
            view.touchpad = !view.touchpad;
            Store.setTouchpad(this, view.touchpad);
            updateModeButton();
            status(view.touchpad
                    ? "Touchpad: drag to move · tap = click · 2-finger tap = right click · hold+drag = drag"
                    : "Touch: tap to click · hold = right click · drag = drag", 3500);
        });
        bar.addView(modeBtn, keyLp());

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout keys = new LinearLayout(this);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        hs.addView(keys);

        ctrlBtn = modKey(keys, "Ctrl", 0);
        altBtn = modKey(keys, "Alt", 1);
        shiftBtn = modKey(keys, "Shift", 2);
        winBtn = modKey(keys, "Win", 3);
        addKey(keys, "Esc", 27);
        addKey(keys, "Tab", 9);
        addArrow(keys, 180, 37);
        addArrow(keys, 270, 38);
        addArrow(keys, 90, 40);
        addArrow(keys, 0, 39);
        addKey(keys, "Del", 46);
        addKey(keys, "Start", 91);
        addCombo(keys, "Alt+Tab", 9, "alt");
        addCombo(keys, "Copy", 'C', "ctrl");
        addCombo(keys, "Paste", 'V', "ctrl");
        addCombo(keys, "Undo", 'Z', "ctrl");
        addCombo(keys, "Desktop", 'D', "win");
        addCombo(keys, "Task Mgr", 27, "ctrl", "shift");
        addKey(keys, "Home", 36);
        addKey(keys, "End", 35);
        addKey(keys, "PgUp", 33);
        addKey(keys, "PgDn", 34);
        for (int i = 1; i <= 12; i++) addKey(keys, "F" + i, 111 + i);
        bar.addView(hs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        Button menu = Ui.key(this, "⋮");
        menu.setOnClickListener(this::showMenu);
        bar.addView(menu, keyLp());
        return bar;
    }

    private LinearLayout.LayoutParams keyLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 42));
        lp.rightMargin = Ui.dp(this, 6);
        return lp;
    }

    private void updateModeButton() {
        modeBtn.setText(view.touchpad ? "Touchpad" : "Touch");
    }

    private Button modKey(LinearLayout parent, String label, int which) {
        Button b = Ui.key(this, label);
        b.setOnClickListener(v -> {
            switch (which) {
                case 0: ctrl = !ctrl; break;
                case 1: alt = !alt; break;
                case 2: shift = !shift; break;
                default: win = !win; break;
            }
            refreshMods();
        });
        parent.addView(b, keyLp());
        return b;
    }

    private void refreshMods() {
        Ui.setActive(this, ctrlBtn, ctrl);
        Ui.setActive(this, altBtn, alt);
        Ui.setActive(this, shiftBtn, shift);
        Ui.setActive(this, winBtn, win);
    }

    private boolean anyMod() { return ctrl || alt || shift || win; }

    private JSONArray takeMods(String... extra) {
        JSONArray a = new JSONArray();
        if (ctrl) a.put("ctrl");
        if (alt) a.put("alt");
        if (shift) a.put("shift");
        if (win) a.put("win");
        for (String e : extra) a.put(e);
        if (anyMod()) { ctrl = alt = shift = win = false; ui.post(this::refreshMods); }
        return a;
    }

    private void addKey(LinearLayout parent, String label, int vk) {
        Button b = Ui.key(this, label);
        b.setOnClickListener(v -> sendKey(vk, takeMods()));
        parent.addView(b, keyLp());
    }

    private void addArrow(LinearLayout parent, int rotation, int vk) {
        Button b = Ui.arrowKey(this, rotation);
        b.setOnClickListener(v -> sendKey(vk, takeMods()));
        parent.addView(b, keyLp());
    }

    private void addCombo(LinearLayout parent, String label, int vk, String... mods) {
        Button b = Ui.key(this, label);
        b.setOnClickListener(v -> sendKey(vk, takeMods(mods)));
        parent.addView(b, keyLp());
    }

    private void toggleKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboardShown) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        } else {
            view.requestFocus();
            imm.restartInput(view);
            imm.showSoftInput(view, InputMethodManager.SHOW_FORCED);
        }
        // keyboardShown and the button highlight are updated by the layout listener once the keyboard moves.
    }

    private void applyOrientation() {
        setRequestedOrientation(Store.landscape(this)
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    /** Keys from a physical (USB/Bluetooth) keyboard, or any key event not coming through the soft keyboard. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int kc = e.getKeyCode();
        if (e.isSystem() || kc == KeyEvent.KEYCODE_BACK || KeyEvent.isModifierKey(kc)) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) key(kc, e);
        else if (e.getAction() == KeyEvent.ACTION_MULTIPLE && e.getCharacters() != null) text(e.getCharacters());
        return true;
    }

    private void showMenu(View anchor) {
        PopupMenu m = new PopupMenu(this, anchor);
        m.getMenu().add(0, 1, 0, "Picture: " + QUALITY_NAMES[Store.quality(this)]);
        if (screenCount > 1) m.getMenu().add(0, 2, 0, "Switch to next screen");
        m.getMenu().add(0, 6, 0, Store.landscape(this) ? "Switch to portrait" : "Switch to landscape");
        m.getMenu().add(0, 3, 0, "Reset zoom");
        m.getMenu().add(0, 4, 0, "Middle click");
        m.getMenu().add(0, 5, 0, "Disconnect");
        m.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    new AlertDialog.Builder(this).setTitle("Picture quality")
                            .setSingleChoiceItems(QUALITY_NAMES, Store.quality(this), (d, w) -> {
                                Store.setQuality(this, w);
                                sendCfg();
                                d.dismiss();
                            }).show();
                    break;
                case 2: sendJson(json("t", "screen")); break;
                case 3: view.resetZoom(); break;
                case 4: button("m", "click"); break;
                case 5: finish(); break;
                case 6:
                    Store.setLandscape(this, !Store.landscape(this));
                    applyOrientation();
                    break;
            }
            return true;
        });
        m.show();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        new AlertDialog.Builder(this).setMessage("Disconnect from " + pc.name + "?")
                .setPositiveButton("Disconnect", (d, w) -> finish())
                .setNegativeButton("Stay", null).show();
    }

    private void status(String s, long hideAfterMs) {
        ui.post(() -> {
            overlay.setText(s);
            overlay.setVisibility(View.VISIBLE);
            overlay.removeCallbacks(hideOverlay);
            if (hideAfterMs > 0) overlay.postDelayed(hideOverlay, hideAfterMs);
        });
    }

    private final Runnable hideOverlay = () -> overlay.setVisibility(View.GONE);

    // ------------------------------------------------------------------ connection

    private void connectLoop() {
        netThread = new Thread(() -> {
            while (!closing) {
                try {
                    runSession();
                } catch (Net.PinException e) {
                    fatal("Security warning", e.getMessage());
                    return;
                } catch (Net.ServerError e) {
                    if ("bye".equals(e.code)) {
                        fatal("Disconnected", e.getMessage());
                        return;
                    }
                    if ("unpaired".equals(e.code)) {
                        fatal("Not paired anymore", e.getMessage() + "\n\nOpen the PC app, click \"Pair a new phone\", then forget and re-add this PC on your phone.");
                        return;
                    }
                    status(e.getMessage(), 0);
                } catch (Exception e) {
                    if (closing) return;
                    if (lostAt == 0) lostAt = System.currentTimeMillis();
                    attempt++;
                    // The PC's IP may have changed (new Wi-Fi/hotspot lease): look for it by its security identity.
                    if (attempt % 2 == 0) {
                        status("Looking for " + pc.name + " on the network…", 0);
                        List<Net.Found> found = Net.discover(1500);
                        for (Net.Found f : found) {
                            if (f.fp.equals(pc.fp) && !f.host.equals(pc.host)) {
                                pc.host = f.host;
                                pc.port = f.port;
                                Store.put(this, pc);
                            }
                        }
                    }
                    if (System.currentTimeMillis() - lostAt > 60000) {
                        fatal("Can't reach " + pc.name,
                                "Make sure PocketDesk is running on the PC, remote control is allowed, and both devices are on the same Wi-Fi or hotspot.");
                        return;
                    }
                    status("Can't reach " + pc.name + ". Retrying…", 0);
                }
                if (closing) return;
                try { Thread.sleep(1500); } catch (InterruptedException ie) { return; }
            }
        }, "pocketdesk-net");
        netThread.start();
    }

    // Reconnect bookkeeping, reset every time a session is established (only the network thread touches these).
    private long lostAt;
    private int attempt;

    private void fatal(String title, String msg) {
        ui.post(() -> {
            if (isFinishing()) return;
            new AlertDialog.Builder(this).setTitle(title).setMessage(msg).setCancelable(false)
                    .setPositiveButton("OK", (d, w) -> finish()).show();
        });
    }

    private void runSession() throws Exception {
        SSLSocket s = Net.open(pc.host, pc.port, Net.unhex(pc.fp), null);
        socket = s;
        try {
            s.setSoTimeout(25000);
            OutputStream o = s.getOutputStream();
            DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream(), 64 * 1024));
            JSONObject auth = new JSONObject();
            auth.put("t", "auth");
            auth.put("token", pc.token);
            Net.writeJson(o, auth);

            JSONObject r = Net.readJson(in);
            if ("error".equals(r.optString("t"))) throw new Net.ServerError(r.optString("code"), r.optString("msg"));
            if (!"ok".equals(r.optString("t"))) throw new java.io.IOException("Unexpected reply");
            screenCount = r.optInt("screens", 1);
            out = o;
            lostAt = 0;
            attempt = 0;
            status("Connected to " + pc.name, 1500);
            sendCfg();
            startPings();

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            while (!closing) {
                Object[] m = Net.read(in, 32 * 1024 * 1024);
                byte type = (Byte) m[0];
                byte[] d = (byte[]) m[1];
                if (type == Net.FRAME && d.length > 10) {
                    ByteBuffer bb = ByteBuffer.wrap(d);
                    int w = bb.getInt(), h = bb.getInt();
                    screenCount = Math.max(1, d[9] & 0xFF);
                    Bitmap bmp = BitmapFactory.decodeByteArray(d, 10, d.length - 10, opts);
                    if (bmp != null) ui.post(() -> view.setFrame(bmp, w, h));
                    sendJson(json("t", "ack"));
                } else if (type == Net.CURSOR && d.length >= 8) {
                    ByteBuffer bb = ByteBuffer.wrap(d);
                    float x = bb.getFloat(), y = bb.getFloat();
                    ui.post(() -> view.setServerCursor(x, y));
                } else if (type == Net.JSON) {
                    JSONObject j = new JSONObject(new String(d, java.nio.charset.StandardCharsets.UTF_8));
                    if ("status".equals(j.optString("t"))) status(j.optString("msg"), 4000);
                    else if ("bye".equals(j.optString("t"))) throw new Net.ServerError("bye", j.optString("msg", "The PC ended the session."));
                }
            }
        } finally {
            out = null;
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    private final Runnable pingTask = this::pingTick;

    private void pingTick() {
        if (closing || out == null) return;
        sendJson(json("t", "ping"));
        ui.postDelayed(pingTask, 5000);
    }

    private void startPings() {
        ui.removeCallbacks(pingTask);
        ui.postDelayed(pingTask, 5000);
    }

    private void sendCfg() {
        int[] q = QUALITY[Store.quality(this)];
        try {
            JSONObject o = new JSONObject();
            o.put("t", "cfg");
            o.put("q", q[0]);
            int dispMax = Math.max(getResources().getDisplayMetrics().widthPixels, getResources().getDisplayMetrics().heightPixels);
            o.put("maxw", Math.min(q[1], Math.max(960, dispMax * 2)));
            o.put("fps", q[2]);
            sendJson(o);
        } catch (Exception ignored) { }
    }

    private static JSONObject json(String k, Object v) {
        JSONObject o = new JSONObject();
        try { o.put(k, v); } catch (Exception ignored) { }
        return o;
    }

    private void sendJson(JSONObject o) {
        final OutputStream target = out;
        if (target == null) return;
        writer.execute(() -> {
            try { Net.writeJson(target, o); } catch (Exception ignored) { }
        });
    }

    private void sendKey(int vk, JSONArray mods) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "key");
            o.put("vk", vk);
            o.put("mods", mods);
            sendJson(o);
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ RemoteView.Input

    @Override
    public void move(float x, float y) {
        moveX = x;
        moveY = y;
        if (moveQueued.getAndSet(true)) return; // coalesce: only the latest position matters
        final OutputStream target = out;
        if (target == null) { moveQueued.set(false); return; }
        writer.execute(() -> {
            moveQueued.set(false);
            try {
                JSONObject o = new JSONObject();
                o.put("t", "move");
                o.put("x", (double) moveX);
                o.put("y", (double) moveY);
                Net.writeJson(target, o);
            } catch (Exception ignored) { }
        });
    }

    @Override
    public void button(String b, String action) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "btn");
            o.put("b", b);
            o.put("a", action);
            sendJson(o);
        } catch (Exception ignored) { }
    }

    @Override
    public void wheel(int dy, int dx) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "wheel");
            o.put("dy", dy);
            o.put("dx", dx);
            sendJson(o);
        } catch (Exception ignored) { }
    }

    @Override
    public void text(String s) {
        if (s.isEmpty()) return;
        if (anyMod()) {
            // With Ctrl/Alt/Win held, send real key presses (Ctrl+C etc.) instead of text.
            JSONArray mods = takeMods();
            for (char c : s.toCharArray()) {
                char u = Character.toUpperCase(c);
                if ((u >= 'A' && u <= 'Z') || (u >= '0' && u <= '9')) sendKey(u, mods);
                else if (c == ' ') sendKey(32, mods);
            }
            return;
        }
        try {
            JSONObject o = new JSONObject();
            o.put("t", "text");
            o.put("s", s);
            sendJson(o);
        } catch (Exception ignored) { }
    }

    @Override
    public void key(int keyCode, KeyEvent e) {
        boolean hwCtrl = e != null && e.isCtrlPressed(), hwAlt = e != null && e.isAltPressed(),
                hwWin = e != null && e.isMetaPressed(), hwShift = e != null && e.isShiftPressed();
        boolean chord = anyMod() || hwCtrl || hwAlt || hwWin;
        int vk;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DEL: vk = 8; break;
            case KeyEvent.KEYCODE_FORWARD_DEL: vk = 46; break;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER: vk = 13; break;
            case KeyEvent.KEYCODE_TAB: vk = 9; break;
            case KeyEvent.KEYCODE_ESCAPE: vk = 27; break;
            case KeyEvent.KEYCODE_SPACE: vk = 32; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: vk = 37; break;
            case KeyEvent.KEYCODE_DPAD_UP: vk = 38; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: vk = 39; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: vk = 40; break;
            case KeyEvent.KEYCODE_MOVE_HOME: vk = 36; break;
            case KeyEvent.KEYCODE_MOVE_END: vk = 35; break;
            case KeyEvent.KEYCODE_PAGE_UP: vk = 33; break;
            case KeyEvent.KEYCODE_PAGE_DOWN: vk = 34; break;
            case KeyEvent.KEYCODE_INSERT: vk = 45; break;
            default:
                if (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12) { vk = 112 + (keyCode - KeyEvent.KEYCODE_F1); break; }
                if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z && chord) { vk = 'A' + (keyCode - KeyEvent.KEYCODE_A); break; }
                if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9 && chord) { vk = '0' + (keyCode - KeyEvent.KEYCODE_0); break; }
                if (e != null) {
                    int ch = e.getUnicodeChar();
                    if (ch > 0) { text(String.valueOf((char) ch)); }
                }
                return;
        }
        JSONArray mods = takeMods();
        java.util.List<String> have = new java.util.ArrayList<>();
        for (int i = 0; i < mods.length(); i++) have.add(mods.optString(i));
        if (hwCtrl && !have.contains("ctrl")) mods.put("ctrl");
        if (hwAlt && !have.contains("alt")) mods.put("alt");
        if (hwWin && !have.contains("win")) mods.put("win");
        if (hwShift && !have.contains("shift")) mods.put("shift");
        sendKey(vk, mods);
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onDestroy() {
        closing = true;
        ui.removeCallbacksAndMessages(null);
        SSLSocket s = socket;
        if (s != null) new Thread(() -> { try { s.close(); } catch (Exception ignored) { } }).start();
        if (netThread != null) netThread.interrupt();
        writer.shutdownNow();
        super.onDestroy();
    }
}
