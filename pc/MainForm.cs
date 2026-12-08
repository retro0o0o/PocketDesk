using Microsoft.Win32;

namespace PocketDesk;

sealed class MainForm : Form
{
    readonly Host host;
    readonly NotifyIcon tray;
    readonly System.Windows.Forms.Timer tick = new() { Interval = 1000 };
    readonly bool startHidden;
    bool reallyExit, trayHintShown;

    readonly Label status = new(), address = new(), codeLabel = new(), codeHint = new(), fpLabel = new();
    readonly Panel codePanel = new();
    readonly CheckBox enabledBox = new(), autostartBox = new();
    readonly Button pairBtn = new(), disconnectBtn = new(), removeBtn = new();
    readonly ListBox devices = new();

    static readonly Color Accent = Color.FromArgb(37, 99, 235);
    static readonly Color Bg = Color.FromArgb(248, 250, 252);
    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

    public MainForm(bool startInTray)
    {
        startHidden = startInTray;
        host = new Host();

        Text = "PocketDesk";
        Icon = AppIcon.Create();
        AutoScaleMode = AutoScaleMode.Dpi;
        Font = new Font("Segoe UI", 10f);
        BackColor = Bg;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        ClientSize = new Size(440, 600);

        var root = new FlowLayoutPanel { Dock = DockStyle.Fill, FlowDirection = FlowDirection.TopDown, WrapContents = false, Padding = new Padding(20, 16, 20, 16), AutoScroll = true };
        Controls.Add(root);

        var title = new Label { Text = "PocketDesk", Font = new Font("Segoe UI Semibold", 18f), AutoSize = true, ForeColor = Color.FromArgb(15, 23, 42) };
        root.Controls.Add(title);

        status.AutoSize = true; status.Font = new Font("Segoe UI Semibold", 10.5f); status.Margin = new Padding(3, 4, 3, 2);
        root.Controls.Add(status);
        address.AutoSize = true; address.ForeColor = Color.FromArgb(71, 85, 105); address.MaximumSize = new Size(400, 0);
        root.Controls.Add(address);

        enabledBox.Text = "Allow my paired phone to control this PC";
        enabledBox.AutoSize = true; enabledBox.Margin = new Padding(3, 12, 3, 3);
        enabledBox.Checked = host.Config.Enabled;
        enabledBox.CheckedChanged += (_, _) => host.SetEnabled(enabledBox.Checked);
        root.Controls.Add(enabledBox);

        disconnectBtn.Text = "Disconnect phone";
        Style(disconnectBtn, false);
        disconnectBtn.Click += (_, _) => host.DisconnectActive();
        root.Controls.Add(disconnectBtn);

        // Pairing
        root.Controls.Add(Section("Pair a phone"));
        pairBtn.Text = "Pair a new phone";
        Style(pairBtn, true);
        pairBtn.Click += (_, _) =>
        {
            if (host.PairingState.code != null) host.CancelPairing();
            else host.StartPairing();
            RefreshUi();
        };
        root.Controls.Add(pairBtn);

        codePanel.Size = new Size(396, 104);
        codePanel.BackColor = Color.White;
        codePanel.BorderStyle = BorderStyle.FixedSingle;
        codePanel.Margin = new Padding(3, 8, 3, 3);
        codeLabel.Font = new Font("Consolas", 26f, FontStyle.Bold);
        codeLabel.ForeColor = Accent;
        codeLabel.TextAlign = ContentAlignment.MiddleCenter;
        codeLabel.SetBounds(0, 8, 394, 52);
        codeHint.TextAlign = ContentAlignment.MiddleCenter;
        codeHint.ForeColor = Color.FromArgb(71, 85, 105);
        codeHint.SetBounds(0, 60, 394, 40);
        codePanel.Controls.Add(codeLabel);
        codePanel.Controls.Add(codeHint);
        root.Controls.Add(codePanel);

        // Devices
        root.Controls.Add(Section("Paired phones"));
        devices.Size = new Size(396, 90);
        devices.BorderStyle = BorderStyle.FixedSingle;
        devices.IntegralHeight = false;
        root.Controls.Add(devices);
        removeBtn.Text = "Remove selected phone";
        Style(removeBtn, false);
        removeBtn.Click += (_, _) =>
        {
            if (devices.SelectedItem is DeviceItem di &&
                MessageBox.Show($"Remove \"{di.Device.Name}\"? It will no longer be able to connect.", "PocketDesk", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes)
                host.RemoveDevice(di.Device.Id);
        };
        root.Controls.Add(removeBtn);

        root.Controls.Add(Section("Settings"));
        autostartBox.Text = "Start PocketDesk when Windows starts";
        autostartBox.AutoSize = true;
        autostartBox.Checked = IsAutostart();
        autostartBox.CheckedChanged += (_, _) => SetAutostart(autostartBox.Checked);
        root.Controls.Add(autostartBox);

        fpLabel.AutoSize = true; fpLabel.MaximumSize = new Size(400, 0);
        fpLabel.ForeColor = Color.FromArgb(100, 116, 139);
        fpLabel.Font = new Font("Segoe UI", 8.5f);
        fpLabel.Margin = new Padding(3, 10, 3, 3);
        fpLabel.Text = "Security ID: " + string.Join(" ", Enumerable.Range(0, 8).Select(i => host.FingerprintHex.Substring(i * 4, 4)));
        root.Controls.Add(fpLabel);

        // Tray
        var menu = new ContextMenuStrip();
        menu.Items.Add("Open PocketDesk", null, (_, _) => ShowWindow());
        menu.Items.Add("Disconnect phone", null, (_, _) => host.DisconnectActive());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => { reallyExit = true; Close(); });
        tray = new NotifyIcon { Icon = Icon, Text = "PocketDesk", Visible = true, ContextMenuStrip = menu };
        tray.DoubleClick += (_, _) => ShowWindow();

        host.StateChanged += () => { if (IsHandleCreated) BeginInvoke(RefreshUi); };
        host.Notify += (t, s) => { if (IsHandleCreated) BeginInvoke(() => tray.ShowBalloonTip(3000, t, s, ToolTipIcon.Info)); };

        tick.Tick += (_, _) => RefreshUi();
        tick.Start();

        try { host.Start(); }
        catch (Exception ex)
        {
            MessageBox.Show($"PocketDesk couldn't open network port {host.Config.Port}.\n\n{ex.Message}\n\nIs another copy running?", "PocketDesk", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
        RefreshUi();
    }

    protected override void SetVisibleCore(bool value)
    {
        if (startHidden && !IsHandleCreated) { CreateHandle(); value = false; }
        base.SetVisibleCore(value);
    }

    static Label Section(string text) => new()
    {
        Text = text.ToUpperInvariant(),
        AutoSize = true,
        Font = new Font("Segoe UI Semibold", 8.5f),
        ForeColor = Color.FromArgb(100, 116, 139),
        Margin = new Padding(3, 18, 3, 4),
    };

    static void Style(Button b, bool primary)
    {
        b.FlatStyle = FlatStyle.Flat;
        b.Size = new Size(396, 38);
        b.Margin = new Padding(3, 6, 3, 3);
        b.Cursor = Cursors.Hand;
        b.BackColor = primary ? Accent : Color.White;
        b.ForeColor = primary ? Color.White : Color.FromArgb(15, 23, 42);
        b.FlatAppearance.BorderColor = primary ? Accent : Color.FromArgb(203, 213, 225);
    }

    void RefreshUi()
    {
        var active = host.ActiveDescription;
        if (!host.Config.Enabled) { status.Text = "● Remote control is OFF"; status.ForeColor = Color.FromArgb(185, 28, 28); }
        else if (active != null) { status.Text = "● Connected: " + active; status.ForeColor = Color.FromArgb(22, 163, 74); }
        else { status.Text = "● Ready, waiting for your phone"; status.ForeColor = Accent; }
        tray.Text = active != null ? "PocketDesk: connected" : "PocketDesk";

        var ips = Host.LocalAddresses().ToList();
        address.Text = ips.Count == 0
            ? "Not connected to a network."
            : $"PC name: {host.MachineName}\nAddress: {string.Join(", ", ips)} (port {host.Config.Port})";

        disconnectBtn.Visible = active != null;

        var (code, exp) = host.PairingState;
        codePanel.Visible = code != null;
        pairBtn.Text = code != null ? "Cancel pairing" : "Pair a new phone";
        pairBtn.Enabled = host.Config.Enabled;
        if (code != null)
        {
            codeLabel.Text = code[..4] + "-" + code[4..];
            var left = exp - DateTime.UtcNow;
            codeHint.Text = $"In the PocketDesk phone app, tap this PC and enter the code.\nValid once, for {left.Minutes}:{left.Seconds:00}";
        }

        var selectedId = (devices.SelectedItem as DeviceItem)?.Device.Id;
        var items = host.Config.Devices.Select(d => new DeviceItem(d)).ToList();
        if (devices.Items.Count != items.Count || !items.Select(i => i.ToString()).SequenceEqual(devices.Items.Cast<object>().Select(o => o.ToString())))
        {
            devices.Items.Clear();
            foreach (var it in items) devices.Items.Add(it);
            foreach (var it in items) if (it.Device.Id == selectedId) devices.SelectedItem = it;
        }
        removeBtn.Enabled = devices.Items.Count > 0;
    }

    sealed record DeviceItem(Device Device)
    {
        public override string ToString() => $"{Device.Name}   (last used {Device.LastSeenUtc.ToLocalTime():d MMM, HH:mm})";
    }

    void ShowWindow()
    {
        Show();
        WindowState = FormWindowState.Normal;
        Activate();
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!reallyExit && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
            if (!trayHintShown)
            {
                trayHintShown = true;
                tray.ShowBalloonTip(3000, "PocketDesk is still running", "It keeps waiting for your phone in the tray. Right-click the icon to exit.", ToolTipIcon.Info);
            }
            return;
        }
        host.Stop();
        tray.Visible = false;
        tray.Dispose();
        base.OnFormClosing(e);
    }

    static bool IsAutostart()
    {
        using var k = Registry.CurrentUser.OpenSubKey(RunKey);
        return k?.GetValue("PocketDesk") is string;
    }

    static void SetAutostart(bool on)
    {
        using var k = Registry.CurrentUser.CreateSubKey(RunKey);
        if (on) k.SetValue("PocketDesk", $"\"{Environment.ProcessPath}\" --tray");
        else k.DeleteValue("PocketDesk", false);
    }
}

static class AppIcon
{
    public static Icon Create()
    {
        try
        {
            var exeIcon = Icon.ExtractAssociatedIcon(Environment.ProcessPath!);
            if (exeIcon != null) return exeIcon;
        }
        catch { }
        return SystemIcons.Application;
    }
}
