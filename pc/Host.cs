using System.Buffers.Binary;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace PocketDesk;

/// <summary>Wire format: [1 byte type][4 byte big-endian length][payload]. Everything runs inside TLS.</summary>
static class Proto
{
    public const byte Json = 1, Frame = 2, Cursor = 3;
    public const string DiscoverRequest = "POCKETDESK_DISCOVER_1";

    public static async Task<(byte type, byte[] data)> ReadAsync(Stream s, int maxLen, CancellationToken ct)
    {
        var hdr = new byte[5];
        await s.ReadExactlyAsync(hdr, ct);
        int len = BinaryPrimitives.ReadInt32BigEndian(hdr.AsSpan(1));
        if (len < 0 || len > maxLen) throw new InvalidDataException("Message too large");
        var data = new byte[len];
        await s.ReadExactlyAsync(data, ct);
        return (hdr[0], data);
    }

    public static byte[] Pack(byte type, ReadOnlySpan<byte> payload)
    {
        var buf = new byte[5 + payload.Length];
        buf[0] = type;
        BinaryPrimitives.WriteInt32BigEndian(buf.AsSpan(1), payload.Length);
        payload.CopyTo(buf.AsSpan(5));
        return buf;
    }

    public static byte[] PackJson(object o) => Pack(Json, JsonSerializer.SerializeToUtf8Bytes(o));

    /// <summary>Only private / local-network addresses may talk to PocketDesk.</summary>
    public static bool IsLocalNetwork(IPAddress a)
    {
        if (a.IsIPv4MappedToIPv6) a = a.MapToIPv4();
        if (IPAddress.IsLoopback(a)) return true;
        if (a.AddressFamily != AddressFamily.InterNetwork) return a.IsIPv6LinkLocal || a.IsIPv6UniqueLocal;
        var b = a.GetAddressBytes();
        return b[0] == 10
            || (b[0] == 172 && b[1] >= 16 && b[1] <= 31)
            || (b[0] == 192 && b[1] == 168)
            || (b[0] == 169 && b[1] == 254)
            || (b[0] == 100 && b[1] >= 64 && b[1] <= 127);
    }
}

public sealed class Host
{
    public AppConfig Config { get; }
    public string FingerprintHex { get; }
    public string MachineName { get; } = Environment.MachineName;

    readonly X509Certificate2 cert;
    readonly byte[] fingerprint;
    readonly object gate = new();
    readonly Dictionary<IPAddress, (int fails, DateTime until)> failures = new();
    TcpListener? listener;
    UdpClient? discovery;
    Session? active;
    string? pairCode;
    DateTime pairExpiresUtc;

    public event Action? StateChanged;          // raised from background threads
    public event Action<string, string>? Notify; // title, text

    const string CodeAlphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    public static readonly TimeSpan PairWindow = TimeSpan.FromMinutes(5);
    const int Pbkdf2Iterations = 100_000;

    public Host()
    {
        Config = AppConfig.Load();
        cert = CertStore.LoadOrCreate();
        fingerprint = SHA256.HashData(cert.RawData);
        FingerprintHex = Convert.ToHexString(fingerprint);
    }

    public string? ActiveDescription { get { lock (gate) return active?.Description; } }

    public (string? code, DateTime expiresUtc) PairingState
    {
        get { lock (gate) return pairCode != null && DateTime.UtcNow < pairExpiresUtc ? (pairCode, pairExpiresUtc) : (null, default); }
    }

    public void Start()
    {
        listener = new TcpListener(IPAddress.Any, Config.Port);
        listener.Start();
        _ = AcceptLoop(listener);
        try
        {
            discovery = new UdpClient(new IPEndPoint(IPAddress.Any, Config.Port + 1));
            _ = DiscoveryLoop(discovery);
        }
        catch { /* discovery is optional; manual IP entry still works */ }
    }

    public void Stop()
    {
        try { listener?.Stop(); } catch { }
        try { discovery?.Dispose(); } catch { }
        Session? s;
        lock (gate) { s = active; active = null; }
        s?.Close(); // plain close: the phone keeps retrying, so it reconnects if PocketDesk is restarted
    }

    public void SetEnabled(bool on)
    {
        Config.Enabled = on;
        Config.Save();
        if (!on) { CancelPairing(); DisconnectActive("Remote control was turned off on the PC."); }
        StateChanged?.Invoke();
    }

    public string StartPairing()
    {
        var sb = new StringBuilder();
        for (int i = 0; i < 8; i++) sb.Append(CodeAlphabet[RandomNumberGenerator.GetInt32(CodeAlphabet.Length)]);
        lock (gate) { pairCode = sb.ToString(); pairExpiresUtc = DateTime.UtcNow + PairWindow; }
        StateChanged?.Invoke();
        return pairCode;
    }

    public void CancelPairing()
    {
        lock (gate) pairCode = null;
        StateChanged?.Invoke();
    }

    public void RemoveDevice(string id)
    {
        lock (gate)
        {
            Config.Devices.RemoveAll(d => d.Id == id);
            Config.Save();
            if (active != null && active.Device.Id == id) active.Close();
        }
        StateChanged?.Invoke();
    }

    public void DisconnectActive(string message = "The PC ended the session.")
    {
        Session? s;
        lock (gate) { s = active; active = null; }
        if (s == null) return;
        s.Kick(message);
        StateChanged?.Invoke();
    }

    internal void SessionEnded(Session s)
    {
        bool was;
        lock (gate) { was = active == s; if (was) active = null; }
        if (was) { StateChanged?.Invoke(); Notify?.Invoke("Phone disconnected", s.Device.Name); }
    }

    public static IEnumerable<string> LocalAddresses()
    {
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                if (ua.Address.AddressFamily == AddressFamily.InterNetwork && Proto.IsLocalNetwork(ua.Address))
                    yield return ua.Address.ToString();
        }
    }

    // ---------------------------------------------------------------- networking

    async Task DiscoveryLoop(UdpClient udp)
    {
        var reply = JsonSerializer.SerializeToUtf8Bytes(new { app = "PocketDesk", name = MachineName, port = Config.Port, fp = FingerprintHex });
        while (true)
        {
            UdpReceiveResult r;
            try { r = await udp.ReceiveAsync(); } catch (ObjectDisposedException) { return; } catch { continue; }
            if (!Config.Enabled || !Proto.IsLocalNetwork(r.RemoteEndPoint.Address)) continue;
            if (Encoding.ASCII.GetString(r.Buffer) != Proto.DiscoverRequest) continue;
            try { await udp.SendAsync(reply, r.RemoteEndPoint); } catch { }
        }
    }

    async Task AcceptLoop(TcpListener l)
    {
        while (true)
        {
            TcpClient tc;
            try { tc = await l.AcceptTcpClientAsync(); } catch (ObjectDisposedException) { return; } catch (SocketException) { return; }
            _ = Task.Run(() => HandleClient(tc));
        }
    }

    bool IsBlocked(IPAddress ip)
    {
        lock (gate) return failures.TryGetValue(ip, out var f) && f.fails >= 5 && DateTime.UtcNow < f.until;
    }

    void RegisterFailure(IPAddress ip)
    {
        lock (gate)
        {
            failures.TryGetValue(ip, out var f);
            if (DateTime.UtcNow > f.until) f = (0, default);
            failures[ip] = (f.fails + 1, DateTime.UtcNow.AddMinutes(10));
        }
    }

    async Task HandleClient(TcpClient tc)
    {
        var ip = ((IPEndPoint)tc.Client.RemoteEndPoint!).Address;
        if (ip.IsIPv4MappedToIPv6) ip = ip.MapToIPv4();
        if (!Config.Enabled || !Proto.IsLocalNetwork(ip) || IsBlocked(ip)) { tc.Close(); return; }

        tc.NoDelay = true;
        var ssl = new SslStream(tc.GetStream(), false);
        bool handedOff = false;
        try
        {
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
            await ssl.AuthenticateAsServerAsync(new SslServerAuthenticationOptions
            {
                ServerCertificate = cert,
                EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13,
                ClientCertificateRequired = false,
            }, timeout.Token);

            var (type, data) = await Proto.ReadAsync(ssl, 4096, timeout.Token);
            if (type != Proto.Json) return;
            var msg = JsonNode.Parse(data)!.AsObject();
            string t = (string?)msg["t"] ?? "";

            if (t == "pair") { await HandlePair(ssl, ip, msg); return; }
            if (t != "auth") return;

            var device = Authenticate((string?)msg["token"]);
            if (device == null)
            {
                RegisterFailure(ip);
                await ssl.WriteAsync(Proto.PackJson(new { t = "error", code = "unpaired", msg = "This phone is not paired with the PC (or was removed). Pair it again." }));
                Notify?.Invoke("Connection refused", $"An unknown device at {ip} tried to connect.");
                return;
            }

            var session = new Session(this, tc, ssl, device, ip);
            Session? old;
            lock (gate)
            {
                if (!Config.Enabled) return;
                old = active;
                active = session;
                device.LastSeenUtc = DateTime.UtcNow;
                Config.Save();
            }
            // Same phone reconnecting: the old session is dead, just drop it. A different phone: tell the first one.
            if (old != null)
            {
                if (old.Device.Id == device.Id) old.Close();
                else old.Kick($"{device.Name} connected to this PC.");
            }
            handedOff = true;
            StateChanged?.Invoke();
            Notify?.Invoke("Phone connected", $"{device.Name} is now controlling this PC.");
            await session.RunAsync();
        }
        catch { /* bad handshake, timeout, disconnect */ }
        finally
        {
            if (!handedOff) { try { ssl.Dispose(); tc.Close(); } catch { } }
        }
    }

    Device? Authenticate(string? tokenB64)
    {
        byte[] token;
        try { token = Convert.FromBase64String(tokenB64 ?? ""); } catch { return null; }
        if (token.Length != 32) return null;
        var hash = SHA256.HashData(token);
        lock (gate)
        {
            Device? match = null;
            foreach (var d in Config.Devices)
            {
                byte[] stored;
                try { stored = Convert.FromHexString(d.TokenHash); } catch { continue; }
                if (stored.Length == hash.Length && CryptographicOperations.FixedTimeEquals(stored, hash)) match = d;
            }
            return match;
        }
    }

    static byte[] Concat(params byte[][] parts)
    {
        var ms = new MemoryStream();
        foreach (var p in parts) ms.Write(p);
        return ms.ToArray();
    }

    /// <summary>
    /// Pairing: both sides prove knowledge of the one-time code AND agree on this PC's certificate fingerprint,
    /// so a man-in-the-middle with a different certificate can neither pair nor fool the phone.
    /// The code is consumed by the first attempt, right or wrong.
    /// </summary>
    async Task HandlePair(SslStream ssl, IPAddress ip, JsonObject msg)
    {
        string? code;
        lock (gate)
        {
            code = pairCode != null && DateTime.UtcNow < pairExpiresUtc ? pairCode : null;
            pairCode = null;
        }
        StateChanged?.Invoke();
        if (code == null)
        {
            await ssl.WriteAsync(Proto.PackJson(new { t = "error", code = "nopair", msg = "Pairing is not active. Click \"Pair a new phone\" on the PC first." }));
            return;
        }

        byte[] nonce, proof;
        try
        {
            nonce = Convert.FromBase64String((string?)msg["nonce"] ?? "");
            proof = Convert.FromBase64String((string?)msg["proof"] ?? "");
        }
        catch { return; }
        if (nonce.Length < 16 || nonce.Length > 64 || proof.Length != 32) return;

        string name = ((string?)msg["name"] ?? "Phone").Trim();
        if (name.Length == 0) name = "Phone";
        if (name.Length > 40) name = name[..40];

        var key = Rfc2898DeriveBytes.Pbkdf2(Encoding.ASCII.GetBytes(code), fingerprint, Pbkdf2Iterations, HashAlgorithmName.SHA256, 32);
        var expected = HMACSHA256.HashData(key, Concat(Encoding.ASCII.GetBytes("PD-client"), fingerprint, nonce));
        if (!CryptographicOperations.FixedTimeEquals(expected, proof))
        {
            RegisterFailure(ip);
            await ssl.WriteAsync(Proto.PackJson(new { t = "error", code = "badcode", msg = "Wrong pairing code. Click \"Pair a new phone\" on the PC to get a new code." }));
            Notify?.Invoke("Pairing failed", $"Wrong code entered from {ip}. The code has been cancelled.");
            return;
        }

        var token = RandomNumberGenerator.GetBytes(32);
        var device = new Device
        {
            Id = Convert.ToHexString(RandomNumberGenerator.GetBytes(8)),
            Name = name,
            TokenHash = Convert.ToHexString(SHA256.HashData(token)),
            PairedUtc = DateTime.UtcNow,
            LastSeenUtc = DateTime.UtcNow,
        };
        lock (gate) { Config.Devices.Add(device); Config.Save(); }

        var serverProof = HMACSHA256.HashData(key, Concat(Encoding.ASCII.GetBytes("PD-server"), fingerprint, nonce, token));
        await ssl.WriteAsync(Proto.PackJson(new { t = "paired", token = Convert.ToBase64String(token), proof = Convert.ToBase64String(serverProof), pc = MachineName }));
        await ssl.FlushAsync();
        StateChanged?.Invoke();
        Notify?.Invoke("Phone paired", $"{name} can now connect to this PC.");
    }
}
