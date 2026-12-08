using System.Runtime.InteropServices;

namespace PocketDesk;

/// <summary>Mouse and keyboard injection through the Win32 SendInput API.</summary>
static class Native
{
    [StructLayout(LayoutKind.Sequential)]
    struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr dwExtraInfo; }

    [StructLayout(LayoutKind.Sequential)]
    struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr dwExtraInfo; }

    [StructLayout(LayoutKind.Explicit)]
    struct InputUnion { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }

    [StructLayout(LayoutKind.Sequential)]
    struct INPUT { public uint type; public InputUnion u; }

    [StructLayout(LayoutKind.Sequential)]
    public struct POINT { public int X, Y; }

    [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [DllImport("user32.dll")] static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] public static extern bool GetCursorPos(out POINT p);
    [DllImport("kernel32.dll")] static extern uint SetThreadExecutionState(uint flags);

    const uint INPUT_MOUSE = 0, INPUT_KEYBOARD = 1;
    const uint MOUSEEVENTF_LEFTDOWN = 0x2, MOUSEEVENTF_LEFTUP = 0x4, MOUSEEVENTF_RIGHTDOWN = 0x8, MOUSEEVENTF_RIGHTUP = 0x10,
               MOUSEEVENTF_MIDDLEDOWN = 0x20, MOUSEEVENTF_MIDDLEUP = 0x40, MOUSEEVENTF_WHEEL = 0x800, MOUSEEVENTF_HWHEEL = 0x1000;
    const uint KEYEVENTF_EXTENDEDKEY = 0x1, KEYEVENTF_KEYUP = 0x2, KEYEVENTF_UNICODE = 0x4;

    static readonly int InputSize = Marshal.SizeOf<INPUT>();

    static void Send(params INPUT[] inputs) => SendInput((uint)inputs.Length, inputs, InputSize);

    static INPUT Mouse(uint flags, int data = 0) =>
        new() { type = INPUT_MOUSE, u = new InputUnion { mi = new MOUSEINPUT { dwFlags = flags, mouseData = unchecked((uint)data) } } };

    static INPUT Key(ushort vk, bool up)
    {
        uint flags = up ? KEYEVENTF_KEYUP : 0;
        if (IsExtended(vk)) flags |= KEYEVENTF_EXTENDEDKEY;
        return new() { type = INPUT_KEYBOARD, u = new InputUnion { ki = new KEYBDINPUT { wVk = vk, dwFlags = flags } } };
    }

    static INPUT Unicode(char c, bool up) =>
        new() { type = INPUT_KEYBOARD, u = new InputUnion { ki = new KEYBDINPUT { wScan = c, dwFlags = KEYEVENTF_UNICODE | (up ? KEYEVENTF_KEYUP : 0) } } };

    static bool IsExtended(ushort vk) => vk is >= 0x21 and <= 0x28   // PgUp PgDn End Home arrows
        or 0x2D or 0x2E                                              // Insert Delete
        or 0x5B or 0x5C or 0x5D                                      // Win keys, Apps
        or 0xA3 or 0xA5                                              // RCtrl RAlt
        or 0x6F or 0x90 or 0x2C;                                     // Num /, NumLock, PrintScreen

    public static void MoveTo(Rectangle screen, double nx, double ny)
    {
        nx = Math.Clamp(nx, 0, 1); ny = Math.Clamp(ny, 0, 1);
        SetCursorPos(screen.X + (int)Math.Round(nx * (screen.Width - 1)), screen.Y + (int)Math.Round(ny * (screen.Height - 1)));
    }

    public static void Button(string b, string action)
    {
        (uint down, uint up) = b switch
        {
            "r" => (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
            "m" => (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
            _ => (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
        };
        switch (action)
        {
            case "down": Send(Mouse(down)); break;
            case "up": Send(Mouse(up)); break;
            default: Send(Mouse(down), Mouse(up)); break;
        }
    }

    public static void Wheel(int dy, int dx)
    {
        if (dy != 0) Send(Mouse(MOUSEEVENTF_WHEEL, Math.Clamp(dy, -2400, 2400)));
        if (dx != 0) Send(Mouse(MOUSEEVENTF_HWHEEL, Math.Clamp(dx, -2400, 2400)));
    }

    public static void KeyPress(ushort vk, IReadOnlyList<ushort> mods)
    {
        var list = new List<INPUT>();
        foreach (var m in mods) list.Add(Key(m, false));
        list.Add(Key(vk, false));
        list.Add(Key(vk, true));
        for (int i = mods.Count - 1; i >= 0; i--) list.Add(Key(mods[i], true));
        Send(list.ToArray());
    }

    public static void KeyState(ushort vk, bool up) => Send(Key(vk, up));

    public static void Text(string s)
    {
        foreach (char c in s)
        {
            if (c == '\n' || c == '\r') { KeyPress(0x0D, Array.Empty<ushort>()); continue; }
            if (c == '\t') { KeyPress(0x09, Array.Empty<ushort>()); continue; }
            Send(Unicode(c, false), Unicode(c, true));
        }
    }

    /// <summary>Keeps the PC and display awake while a phone is connected (resets the idle timer).</summary>
    public static void KeepAwake() => SetThreadExecutionState(0x00000001 | 0x00000002);
}
