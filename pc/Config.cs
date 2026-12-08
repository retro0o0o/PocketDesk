using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;

namespace PocketDesk;

public sealed class Device
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string TokenHash { get; set; } = "";   // SHA-256 of the device token, hex. The token itself is never stored.
    public DateTime PairedUtc { get; set; }
    public DateTime LastSeenUtc { get; set; }
}

public sealed class AppConfig
{
    public int Port { get; set; } = 47800;
    public bool Enabled { get; set; } = true;
    public List<Device> Devices { get; set; } = new();

    public static string Dir => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "PocketDesk");
    static string FilePath => Path.Combine(Dir, "config.json");
    static readonly JsonSerializerOptions Opts = new() { WriteIndented = true };

    public static AppConfig Load()
    {
        try
        {
            if (File.Exists(FilePath))
                return JsonSerializer.Deserialize<AppConfig>(File.ReadAllText(FilePath)) ?? new AppConfig();
        }
        catch { /* corrupted config: start fresh */ }
        return new AppConfig();
    }

    public void Save()
    {
        Directory.CreateDirectory(Dir);
        var tmp = FilePath + ".tmp";
        File.WriteAllText(tmp, JsonSerializer.Serialize(this, Opts));
        File.Move(tmp, FilePath, true);
    }
}

/// <summary>Self-signed TLS identity of this PC. The private key is stored encrypted with Windows DPAPI (current user only).</summary>
public static class CertStore
{
    static string FilePath => Path.Combine(AppConfig.Dir, "identity.bin");

    public static X509Certificate2 LoadOrCreate()
    {
        Directory.CreateDirectory(AppConfig.Dir);
        byte[]? pfx = null;
        if (File.Exists(FilePath))
        {
            try { pfx = ProtectedData.Unprotect(File.ReadAllBytes(FilePath), null, DataProtectionScope.CurrentUser); }
            catch { pfx = null; }
        }
        if (pfx == null)
        {
            using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
            var req = new CertificateRequest("CN=PocketDesk " + Environment.MachineName, key, HashAlgorithmName.SHA256);
            using var cert = req.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1), DateTimeOffset.UtcNow.AddYears(25));
            pfx = cert.Export(X509ContentType.Pfx);
            File.WriteAllBytes(FilePath, ProtectedData.Protect(pfx, null, DataProtectionScope.CurrentUser));
        }
        // Re-import from PFX so Windows' TLS stack (Schannel) can use the private key.
        return X509CertificateLoader.LoadPkcs12(pfx, null, X509KeyStorageFlags.UserKeySet);
    }
}
