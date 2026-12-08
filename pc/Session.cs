using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Text.Json;

namespace PocketDesk;

/// <summary>One authenticated phone connection: streams the screen and applies input.</summary>
sealed class Session
{
    readonly Host host;
    readonly TcpClient tcp;
    readonly SslStream ssl;
    readonly SemaphoreSlim writeLock = new(1, 1);
    readonly CancellationTokenSource cts = new();
    public Device Device { get; }
    public IPAddress Ip { get; }
    public string Description => $"{Device.Name} ({Ip})";

    // Settings requested by the phone.
    volatile int quality = 60, maxWidth = 1280, fps = 15, monitor = 0;
    volatile bool forceFrame = true;
    int inFlight;                        // frames sent but not yet displayed by the phone
    long lastReceiveTicks = Stopwatch.GetTimestamp();
    long lastInputTicks = Stopwatch.GetTimestamp();
    Rectangle bounds = Screen.PrimaryScreen!.Bounds;

    static readonly Dictionary<string, ushort> ModKeys = new() { ["ctrl"] = 0x11, ["alt"] = 0x12, ["shift"] = 0x10, ["win"] = 0x5B };

    public Session(Host host, TcpClient tcp, SslStream ssl, Device device, IPAddress ip)
    {
        this.host = host; this.tcp = tcp; this.ssl = ssl; Device = device; Ip = ip;
    }

    public async Task RunAsync()
    {
        try
        {
            UpdateBounds();
            await Send(Proto.PackJson(new { t = "ok", pc = host.MachineName, w = bounds.Width, h = bounds.Height, screens = Screen.AllScreens.Length }));
            var reader = ReadLoop();
            var sender = Task.Run(SendLoop);
            await Task.WhenAny(reader, sender);
        }
        catch { }
        finally
        {
            Close();
            host.SessionEnded(this);
        }
    }

    /// <summary>Tells the phone why the session ends (so it doesn't auto-reconnect), then closes.</summary>
    public void Kick(string message)
    {
        _ = Task.Run(() =>
        {
            try { Send(Proto.PackJson(new { t = "bye", msg = message })).Wait(1500); } catch { }
            Close();
        });
    }

    public void Close()
    {
        try { cts.Cancel(); } catch { }
        try { ssl.Dispose(); } catch { }
        try { tcp.Close(); } catch { }
    }

    async Task Send(byte[] packet)
    {
        await writeLock.WaitAsync(cts.Token);
        try { await ssl.WriteAsync(packet, cts.Token); }
        finally { writeLock.Release(); }
    }

    void UpdateBounds()
    {
        var screens = Screen.AllScreens;
        int m = monitor;
        if (m < 0 || m >= screens.Length) { m = 0; monitor = 0; }
        // Keep primary first for index 0.
        var ordered = screens.OrderByDescending(s => s.Primary).ToArray();
        bounds = ordered[m].Bounds;
    }

    static double Seconds(long since) => (Stopwatch.GetTimestamp() - since) / (double)Stopwatch.Frequency;

    // ---------------------------------------------------------------- screen

    void SendLoop()
    {
        using var cap = new Capturer();
        float lastCx = -2, lastCy = -2;
        long lastFrameSent = 0, lastChange = Stopwatch.GetTimestamp();
        bool lockedNotified = false;
        var ct = cts.Token;

        while (!ct.IsCancellationRequested)
        {
            long start = Stopwatch.GetTimestamp();
            Native.KeepAwake();

            if (Seconds(Interlocked.Read(ref lastReceiveTicks)) > 15) return; // phone vanished (it pings every 5 s)

            UpdateBounds();

            // Cursor position (sent separately so the phone's pointer stays smooth even when the picture is unchanged).
            if (Native.GetCursorPos(out var p))
            {
                float cx = -1, cy = -1;
                if (bounds.Contains(p.X, p.Y))
                {
                    cx = (p.X - bounds.X) / (float)Math.Max(1, bounds.Width - 1);
                    cy = (p.Y - bounds.Y) / (float)Math.Max(1, bounds.Height - 1);
                }
                if (Math.Abs(cx - lastCx) > 0.0002f || Math.Abs(cy - lastCy) > 0.0002f)
                {
                    lastCx = cx; lastCy = cy;
                    var buf = new byte[8];
                    BinaryPrimitives.WriteSingleBigEndian(buf, cx);
                    BinaryPrimitives.WriteSingleBigEndian(buf.AsSpan(4), cy);
                    try { Send(Proto.Pack(Proto.Cursor, buf)).Wait(ct); } catch { return; }
                }
            }

            if (Volatile.Read(ref inFlight) < 2)
            {
                try
                {
                    bool changed = cap.Grab(bounds);
                    lockedNotified = false;
                    if (changed) lastChange = Stopwatch.GetTimestamp();
                    bool due = forceFrame || (lastFrameSent == 0) || Seconds(lastFrameSent) > 8;
                    if (changed || due)
                    {
                        forceFrame = false;
                        var jpeg = cap.Encode(maxWidth, quality);
                        var head = new byte[10];
                        BinaryPrimitives.WriteInt32BigEndian(head, cap.Width);
                        BinaryPrimitives.WriteInt32BigEndian(head.AsSpan(4), cap.Height);
                        head[8] = (byte)monitor;
                        head[9] = (byte)Screen.AllScreens.Length;
                        var payload = new byte[head.Length + jpeg.Length];
                        head.CopyTo(payload, 0);
                        jpeg.CopyTo(payload, head.Length);
                        Interlocked.Increment(ref inFlight);
                        Send(Proto.Pack(Proto.Frame, payload)).Wait(ct);
                        lastFrameSent = Stopwatch.GetTimestamp();
                    }
                }
                catch (System.ComponentModel.Win32Exception)
                {
                    // Lock screen / UAC secure desktop cannot be captured.
                    if (!lockedNotified)
                    {
                        lockedNotified = true;
                        try { Send(Proto.PackJson(new { t = "status", msg = "The PC is on the lock screen or a secure (admin) prompt, which can't be shown." })).Wait(ct); } catch { return; }
                    }
                    Thread.Sleep(500);
                }
                catch (OperationCanceledException) { return; }
                catch (AggregateException) { return; }
            }

            // Adaptive rate: full speed while something happens, slow down when idle to save CPU.
            int targetFps = fps;
            double sinceInput = Seconds(Interlocked.Read(ref lastInputTicks));
            if (sinceInput > 5) targetFps = Math.Min(targetFps, 6);              // nobody touching the phone
            if (sinceInput > 2 && Seconds(lastChange) > 2) targetFps = Math.Min(targetFps, 2); // nothing moving on screen
            double frameTime = 1.0 / Math.Clamp(targetFps, 1, 30);
            double wait = frameTime - Seconds(start);
            if (wait > 0.002) { try { Task.Delay(TimeSpan.FromSeconds(wait), ct).Wait(ct); } catch { return; } }
        }
    }

    // ---------------------------------------------------------------- input

    async Task ReadLoop()
    {
        var ct = cts.Token;
        while (!ct.IsCancellationRequested)
        {
            var (type, data) = await Proto.ReadAsync(ssl, 64 * 1024, ct);
            Interlocked.Exchange(ref lastReceiveTicks, Stopwatch.GetTimestamp());
            if (type != Proto.Json) continue;
            try { Handle(data); } catch { /* ignore malformed input */ }
        }
    }

    void Handle(byte[] data)
    {
        using var doc = JsonDocument.Parse(data);
        var m = doc.RootElement;
        string t = m.GetProperty("t").GetString() ?? "";
        if (t != "ack" && t != "ping") Interlocked.Exchange(ref lastInputTicks, Stopwatch.GetTimestamp());

        switch (t)
        {
            case "ack":
                if (Interlocked.Decrement(ref inFlight) < 0) Interlocked.Exchange(ref inFlight, 0);
                break;
            case "ping":
                break;
            case "cfg":
                if (m.TryGetProperty("q", out var q)) quality = Math.Clamp(q.GetInt32(), 20, 95);
                if (m.TryGetProperty("maxw", out var w)) maxWidth = Math.Clamp(w.GetInt32(), 320, 3840);
                if (m.TryGetProperty("fps", out var f)) fps = Math.Clamp(f.GetInt32(), 1, 30);
                forceFrame = true;
                break;
            case "screen":
                monitor = (monitor + 1) % Math.Max(1, Screen.AllScreens.Length);
                UpdateBounds();
                forceFrame = true;
                break;
            case "move":
                Native.MoveTo(bounds, m.GetProperty("x").GetDouble(), m.GetProperty("y").GetDouble());
                break;
            case "btn":
                Native.Button(m.GetProperty("b").GetString() ?? "l", m.GetProperty("a").GetString() ?? "click");
                break;
            case "wheel":
                Native.Wheel(m.TryGetProperty("dy", out var dy) ? dy.GetInt32() : 0, m.TryGetProperty("dx", out var dx) ? dx.GetInt32() : 0);
                break;
            case "key":
                {
                    int vk = m.GetProperty("vk").GetInt32();
                    if (vk <= 0 || vk > 254) break;
                    var mods = new List<ushort>();
                    if (m.TryGetProperty("mods", out var ms) && ms.ValueKind == JsonValueKind.Array)
                        foreach (var x in ms.EnumerateArray())
                            if (ModKeys.TryGetValue(x.GetString() ?? "", out var mk) && !mods.Contains(mk)) mods.Add(mk);
                    Native.KeyPress((ushort)vk, mods);
                    break;
                }
            case "text":
                {
                    var s = m.GetProperty("s").GetString() ?? "";
                    if (s.Length > 2000) s = s[..2000];
                    Native.Text(s);
                    break;
                }
        }
    }
}
