package app.pocketdesk;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity {
    private LinearLayout list;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Ui.BG);
        getWindow().setNavigationBarColor(Ui.BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 20);
        root.setPadding(pad, Ui.dp(this, 28), pad, pad);
        scroll.addView(root);

        root.addView(Ui.text(this, "PocketDesk", 30, Ui.TEXT, true));
        TextView sub = Ui.text(this, "Control your PC from your phone, privately on your own network.", 15, Ui.MUTED, false);
        sub.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 24));
        root.addView(sub);

        root.addView(section("YOUR PCS"));
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);

        Button find = Ui.button(this, "Find PCs on this network", true);
        find.setOnClickListener(v -> findPcs());
        root.addView(find, lp(16));

        Button manual = Ui.button(this, "Add a PC by IP address", false);
        manual.setOnClickListener(v -> addManually());
        root.addView(manual, lp(10));

        TextView tips = Ui.text(this,
                "How to connect\n"
                        + "1. Open PocketDesk on your PC and click \"Pair a new phone\".\n"
                        + "2. Tap \"Find PCs on this network\" and pick your PC.\n"
                        + "3. Type the 8-character code shown on the PC.\n\n"
                        + "Your phone and PC must be on the same Wi-Fi, or the PC must be connected to your phone's hotspot. "
                        + "Nothing goes through the internet.", 13, Ui.MUTED, false);
        tips.setLineSpacing(0, 1.2f);
        tips.setPadding(0, Ui.dp(this, 28), 0, 0);
        root.addView(tips);

        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private LinearLayout.LayoutParams lp(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = Ui.dp(this, topDp);
        return p;
    }

    private TextView section(String s) {
        TextView t = Ui.text(this, s, 12, Ui.MUTED, true);
        t.setLetterSpacing(0.08f);
        t.setPadding(0, 0, 0, Ui.dp(this, 8));
        return t;
    }

    private void refresh() {
        list.removeAllViews();
        List<Store.Pc> pcs = Store.load(this);
        if (pcs.isEmpty()) {
            TextView empty = Ui.text(this, "No PCs paired yet.", 15, Ui.MUTED, false);
            empty.setPadding(Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 18));
            empty.setBackground(Ui.rounded(this, Ui.CARD, Ui.BORDER, 14));
            list.addView(empty, lp(0));
            return;
        }
        for (Store.Pc pc : pcs) list.addView(card(pc), lp(list.getChildCount() == 0 ? 0 : 10));
    }

    private View card(Store.Pc pc) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.HORIZONTAL);
        c.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(this, 16);
        c.setPadding(p, p, p, p);
        c.setBackground(Ui.pressable(this, Ui.CARD, Ui.BORDER, 14));
        c.setClickable(true);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Ui.text(this, pc.name, 18, Ui.TEXT, true));
        texts.addView(Ui.text(this, pc.host + "  ·  tap to connect", 13, Ui.MUTED, false));
        c.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        TextView more = Ui.text(this, "⋮", 22, Ui.MUTED, true);
        more.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 4), 0);
        more.setOnClickListener(v -> pcOptions(pc));
        c.addView(more);

        c.setOnClickListener(v -> connect(pc));
        c.setOnLongClickListener(v -> { pcOptions(pc); return true; });
        return c;
    }

    private void connect(Store.Pc pc) {
        Intent i = new Intent(this, RemoteActivity.class);
        i.putExtra("fp", pc.fp);
        startActivity(i);
    }

    private void pcOptions(Store.Pc pc) {
        new AlertDialog.Builder(this)
                .setTitle(pc.name)
                .setItems(new String[]{"Connect", "Rename", "Forget this PC"}, (d, which) -> {
                    if (which == 0) connect(pc);
                    else if (which == 1) rename(pc);
                    else new AlertDialog.Builder(this)
                                .setMessage("Forget " + pc.name + "? You'll need a new pairing code to connect again.")
                                .setPositiveButton("Forget", (d2, w2) -> { Store.remove(this, pc.fp); refresh(); })
                                .setNegativeButton("Cancel", null).show();
                }).show();
    }

    private void rename(Store.Pc pc) {
        EditText e = new EditText(this);
        e.setText(pc.name);
        e.setSingleLine();
        new AlertDialog.Builder(this).setTitle("Rename PC").setView(wrap(e))
                .setPositiveButton("Save", (d, w) -> {
                    String n = e.getText().toString().trim();
                    if (!n.isEmpty()) { pc.name = n; Store.put(this, pc); refresh(); }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private View wrap(View v) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 22);
        l.setPadding(p, Ui.dp(this, 8), p, 0);
        l.addView(v);
        return l;
    }

    @SuppressWarnings("deprecation")
    private void findPcs() {
        ProgressDialog pd = ProgressDialog.show(this, null, "Looking for PCs running PocketDesk…", true, false);
        new Thread(() -> {
            List<Net.Found> found = Net.discover(2500);
            ui.post(() -> {
                pd.dismiss();
                if (isFinishing()) return;
                if (found.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle("No PCs found")
                            .setMessage("Make sure PocketDesk is open on your PC and both devices are on the same Wi-Fi or hotspot.\n\n"
                                    + "If Windows asked about the firewall, allow PocketDesk on private networks. You can also add the PC by its IP address.")
                            .setPositiveButton("Try again", (d, w) -> findPcs())
                            .setNeutralButton("Enter IP", (d, w) -> addManually())
                            .setNegativeButton("Close", null).show();
                    return;
                }
                String[] names = new String[found.size()];
                for (int i = 0; i < found.size(); i++) {
                    Net.Found f = found.get(i);
                    names[i] = f.name + "  (" + f.host + ")" + (Store.find(this, f.fp) != null ? "  ✓ paired" : "");
                }
                new AlertDialog.Builder(this).setTitle("Choose your PC").setItems(names, (d, which) -> {
                    Net.Found f = found.get(which);
                    Store.Pc known = Store.find(this, f.fp);
                    if (known != null) {
                        known.host = f.host;
                        known.port = f.port;
                        Store.put(this, known);
                        connect(known);
                    } else {
                        askCode(f.host, f.port, f.name);
                    }
                }).setNegativeButton("Cancel", null).show();
            });
        }).start();
    }

    private void addManually() {
        EditText e = new EditText(this);
        e.setHint("e.g. 192.168.1.20");
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle("PC address")
                .setMessage("Shown in the PocketDesk window on your PC.")
                .setView(wrap(e))
                .setPositiveButton("Next", (d, w) -> {
                    String s = e.getText().toString().trim();
                    int port = Net.PORT;
                    int colon = s.lastIndexOf(':');
                    if (colon > 0) {
                        try { port = Integer.parseInt(s.substring(colon + 1)); } catch (Exception ignored) { }
                        s = s.substring(0, colon);
                    }
                    if (s.isEmpty()) return;
                    askCode(s, port, s);
                })
                .setNegativeButton("Cancel", null).show();
    }

    @SuppressWarnings("deprecation")
    private void askCode(String host, int port, String label) {
        EditText e = new EditText(this);
        e.setHint("ABCD-1234");
        e.setSingleLine();
        e.setTextSize(24);
        e.setGravity(Gravity.CENTER);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        e.setFilters(new InputFilter[]{new InputFilter.AllCaps(), new InputFilter.LengthFilter(9)});
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle("Pair with " + label)
                .setMessage("On the PC, click \"Pair a new phone\" and type the code it shows.")
                .setView(wrap(e))
                .setPositiveButton("Pair", null)
                .setNegativeButton("Cancel", null).create();
        dlg.setOnShowListener(x -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String code = e.getText().toString();
            if (Net.normalizeCode(code).length() != 8) { e.setError("8 characters, like ABCD-1234"); return; }
            dlg.dismiss();
            ProgressDialog pd = ProgressDialog.show(this, null, "Pairing securely…", true, false);
            String phoneName = Build.MANUFACTURER + " " + Build.MODEL;
            new Thread(() -> {
                try {
                    Store.Pc pc = Net.pair(host, port, code, phoneName);
                    Store.put(this, pc);
                    ui.post(() -> {
                        pd.dismiss();
                        refresh();
                        Toast.makeText(this, "Paired with " + pc.name, Toast.LENGTH_SHORT).show();
                        connect(pc);
                    });
                } catch (Exception ex) {
                    String msg = ex instanceof java.net.ConnectException || ex instanceof java.net.SocketTimeoutException
                            ? "Couldn't reach the PC at " + host + ". Check that PocketDesk is open and both devices are on the same network."
                            : (ex.getMessage() != null ? ex.getMessage() : ex.toString());
                    ui.post(() -> {
                        pd.dismiss();
                        new AlertDialog.Builder(this).setTitle("Pairing failed").setMessage(msg).setPositiveButton("OK", null).show();
                    });
                }
            }).start();
        }));
        dlg.show();
    }
}
