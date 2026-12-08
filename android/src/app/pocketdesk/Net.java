package app.pocketdesk;

import android.util.Base64;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Networking, crypto and the PocketDesk wire protocol. */
final class Net {
    static final int PORT = 47800;
    static final byte JSON = 1, FRAME = 2, CURSOR = 3;
    private static final SecureRandom RNG = new SecureRandom();

    // ------------------------------------------------------------------ crypto helpers

    static byte[] sha256(byte[] d) throws Exception { return MessageDigest.getInstance("SHA-256").digest(d); }

    static byte[] hmac(byte[] key, byte[]... parts) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    static byte[] pbkdf2(String code, byte[] salt) throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        return f.generateSecret(new PBEKeySpec(code.toCharArray(), salt, 100_000, 256)).getEncoded();
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02X", x));
        return sb.toString();
    }

    static byte[] unhex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    static String b64(byte[] b) { return Base64.encodeToString(b, Base64.NO_WRAP); }
    static byte[] unb64(String s) { return Base64.decode(s, Base64.NO_WRAP); }

    static String normalizeCode(String code) {
        return code.toUpperCase(Locale.US).replaceAll("[^A-Z0-9]", "");
    }

    // ------------------------------------------------------------------ TLS with certificate pinning

    static final class PinException extends IOException {
        PinException() { super("The PC's security identity doesn't match the one you paired with. "
                + "If you reinstalled PocketDesk on the PC, forget this PC and pair again. Otherwise someone may be intercepting the connection."); }
    }

    /**
     * Opens a TLS connection. If expectedFp is set, the PC's certificate must match it exactly (pinning).
     * If null (pairing only), any certificate is accepted and its fingerprint is returned in seenFp; the pairing
     * protocol then proves the certificate belongs to the PC showing the code.
     */
    static SSLSocket open(String host, int port, final byte[] expectedFp, final byte[][] seenFp) throws Exception {
        final boolean[] pinFailed = {false};
        TrustManager tm = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("not a server");
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("no certificate");
                byte[] fp;
                try { fp = sha256(chain[0].getEncoded()); } catch (Exception e) { throw new CertificateException(e); }
                if (seenFp != null) seenFp[0] = fp;
                if (expectedFp != null && !MessageDigest.isEqual(fp, expectedFp)) {
                    pinFailed[0] = true;
                    throw new CertificateException("certificate pin mismatch");
                }
            }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{tm}, RNG);

        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(host, port), 4000);
        raw.setTcpNoDelay(true);
        raw.setSoTimeout(15000);
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, host, port, true);
        List<String> wanted = new ArrayList<>();
        for (String p : s.getSupportedProtocols()) if (p.equals("TLSv1.2") || p.equals("TLSv1.3")) wanted.add(p);
        s.setEnabledProtocols(wanted.toArray(new String[0]));
        try {
            s.startHandshake();
        } catch (IOException e) {
            try { s.close(); } catch (Exception ignored) { }
            if (pinFailed[0]) throw new PinException();
            throw e;
        }
        return s;
    }

    static void write(OutputStream out, byte type, byte[] payload) throws IOException {
        byte[] buf = new byte[5 + payload.length];
        buf[0] = type;
        buf[1] = (byte) (payload.length >>> 24);
        buf[2] = (byte) (payload.length >>> 16);
        buf[3] = (byte) (payload.length >>> 8);
        buf[4] = (byte) payload.length;
        System.arraycopy(payload, 0, buf, 5, payload.length);
        synchronized (out) {
            out.write(buf);
            out.flush();
        }
    }

    static void writeJson(OutputStream out, JSONObject o) throws IOException {
        write(out, JSON, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Reads one message; returns {type (Byte), payload (byte[])}. */
    static Object[] read(DataInputStream in, int maxLen) throws IOException {
        int type = in.readUnsignedByte();
        int len = in.readInt();
        if (len < 0 || len > maxLen) throw new IOException("Bad message from PC");
        byte[] data = new byte[len];
        in.readFully(data);
        return new Object[]{(byte) type, data};
    }

    static JSONObject readJson(DataInputStream in) throws Exception {
        Object[] m = read(in, 1 << 16);
        if ((Byte) m[0] != JSON) throw new IOException("Unexpected reply from PC");
        return new JSONObject(new String((byte[]) m[1], StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------------ pairing

    static final class ServerError extends IOException {
        final String code;
        ServerError(String code, String msg) { super(msg); this.code = code; }
    }

    static Store.Pc pair(String host, int port, String rawCode, String phoneName) throws Exception {
        String code = normalizeCode(rawCode);
        if (code.length() != 8) throw new IOException("The pairing code has 8 characters, like ABCD-1234.");
        byte[][] seen = new byte[1][];
        SSLSocket s = open(host, port, null, seen);
        try {
            byte[] fp = seen[0];
            byte[] nonce = new byte[32];
            RNG.nextBytes(nonce);
            byte[] key = pbkdf2(code, fp);
            byte[] proof = hmac(key, "PD-client".getBytes(StandardCharsets.US_ASCII), fp, nonce);

            JSONObject req = new JSONObject();
            req.put("t", "pair");
            req.put("name", phoneName);
            req.put("nonce", b64(nonce));
            req.put("proof", b64(proof));
            writeJson(s.getOutputStream(), req);

            JSONObject r = readJson(new DataInputStream(s.getInputStream()));
            if ("error".equals(r.optString("t"))) throw new ServerError(r.optString("code"), r.optString("msg", "Pairing failed."));
            if (!"paired".equals(r.optString("t"))) throw new IOException("Unexpected reply from PC.");

            byte[] token = unb64(r.getString("token"));
            byte[] serverProof = unb64(r.getString("proof"));
            byte[] expected = hmac(key, "PD-server".getBytes(StandardCharsets.US_ASCII), fp, nonce, token);
            if (!MessageDigest.isEqual(expected, serverProof))
                throw new IOException("The PC could not prove it knows the code. Pairing was stopped for safety.");

            Store.Pc pc = new Store.Pc();
            pc.name = r.optString("pc", "My PC");
            pc.host = host;
            pc.port = port;
            pc.fp = hex(fp);
            pc.token = b64(token);
            return pc;
        } finally {
            try { s.close(); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ discovery

    static final class Found {
        String name, host, fp;
        int port;
    }

    /** Broadcasts a discovery request on every local network (Wi-Fi and hotspot) and collects replies. */
    static List<Found> discover(int timeoutMs) {
        List<Found> found = new ArrayList<>();
        Set<String> seenFp = new LinkedHashSet<>();
        byte[] req = "POCKETDESK_DISCOVER_1".getBytes(StandardCharsets.US_ASCII);
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setBroadcast(true);
            sock.setSoTimeout(250);
            List<InetAddress> targets = new ArrayList<>();
            try { targets.add(InetAddress.getByName("255.255.255.255")); } catch (Exception ignored) { }
            try {
                for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        if (ia.getAddress() instanceof Inet4Address && ia.getBroadcast() != null) targets.add(ia.getBroadcast());
                    }
                }
            } catch (Exception ignored) { }

            long end = System.currentTimeMillis() + timeoutMs;
            long nextSend = 0;
            byte[] buf = new byte[2048];
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextSend) {
                    for (InetAddress t : targets) {
                        try { sock.send(new DatagramPacket(req, req.length, t, PORT + 1)); } catch (Exception ignored) { }
                    }
                    nextSend = System.currentTimeMillis() + 700;
                }
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    sock.receive(p);
                    JSONObject o = new JSONObject(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
                    if (!"PocketDesk".equals(o.optString("app"))) continue;
                    String fp = o.optString("fp");
                    if (fp.length() != 64 || !seenFp.add(fp)) continue;
                    Found f = new Found();
                    f.name = o.optString("name", "PC");
                    f.port = o.optInt("port", PORT);
                    f.fp = fp;
                    f.host = p.getAddress().getHostAddress();
                    found.add(f);
                } catch (SocketTimeoutException ignored) {
                } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return found;
    }

    static boolean sameBytes(byte[] a, byte[] b) { return Arrays.equals(a, b); }
}
