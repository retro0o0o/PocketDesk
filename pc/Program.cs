namespace PocketDesk;

static class Program
{
    [STAThread]
    static void Main(string[] args)
    {
        using var mutex = new Mutex(true, @"Local\PocketDesk.Host", out bool first);
        if (!first)
        {
            MessageBox.Show("PocketDesk is already running. Look for its icon in the system tray.", "PocketDesk");
            return;
        }
        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        bool startInTray = args.Any(a => a.Equals("--tray", StringComparison.OrdinalIgnoreCase));
        Application.Run(new MainForm(startInTray));
    }
}
