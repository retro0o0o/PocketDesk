package app.pocketdesk;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Saved PCs. Stored in app-private storage; app backup is disabled so tokens never leave the phone. */
final class Store {
    static final class Pc {
        String name, host, fp, token;
        int port;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("pocketdesk", Context.MODE_PRIVATE);
    }

    static List<Pc> load(Context c) {
        List<Pc> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("pcs", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Pc p = new Pc();
                p.name = o.getString("name");
                p.host = o.getString("host");
                p.port = o.getInt("port");
                p.fp = o.getString("fp");
                p.token = o.getString("token");
                out.add(p);
            }
        } catch (Exception ignored) { }
        return out;
    }

    static void save(Context c, List<Pc> list) {
        JSONArray a = new JSONArray();
        try {
            for (Pc p : list) {
                JSONObject o = new JSONObject();
                o.put("name", p.name);
                o.put("host", p.host);
                o.put("port", p.port);
                o.put("fp", p.fp);
                o.put("token", p.token);
                a.put(o);
            }
        } catch (Exception ignored) { }
        prefs(c).edit().putString("pcs", a.toString()).apply();
    }

    static Pc find(Context c, String fp) {
        for (Pc p : load(c)) if (p.fp.equals(fp)) return p;
        return null;
    }

    /** Insert or replace (matched by the PC's certificate fingerprint). */
    static void put(Context c, Pc pc) {
        List<Pc> list = load(c);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).fp.equals(pc.fp)) { list.set(i, pc); save(c, list); return; }
        }
        list.add(pc);
        save(c, list);
    }

    static void remove(Context c, String fp) {
        List<Pc> list = load(c);
        for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).fp.equals(fp)) list.remove(i);
        save(c, list);
    }

    static int quality(Context c) { return prefs(c).getInt("quality", 1); }
    static void setQuality(Context c, int q) { prefs(c).edit().putInt("quality", q).apply(); }
    static boolean landscape(Context c) { return prefs(c).getBoolean("landscape", true); }
    static void setLandscape(Context c, boolean l) { prefs(c).edit().putBoolean("landscape", l).apply(); }
    static boolean touchpad(Context c) { return prefs(c).getBoolean("touchpad", true); }
    static void setTouchpad(Context c, boolean t) { prefs(c).edit().putBoolean("touchpad", t).apply(); }
}
