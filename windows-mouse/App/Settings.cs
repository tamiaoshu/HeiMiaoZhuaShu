using Microsoft.Win32;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;

namespace WearShifter;

internal sealed class Settings
{
    public ulong Phone { get; set; }
    public bool LocalNetwork { get; set; }
    public string? NetworkKey { get; set; }
    public string? AdapterIp { get; set; }
    public string? PhoneIp { get; set; }
    [System.Text.Json.Serialization.JsonIgnore]
    public bool Authorized => LocalNetwork ? !string.IsNullOrEmpty(NetworkKey) : Phone != 0;
    public bool Enabled { get; set; } = true;
    public bool Pointer { get; set; } = true;
    public bool Typing { get; set; } = true;
    public int Speed { get; set; } = 100;
    public string? AdbPath { get; set; }

    private static readonly string Folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"WearShifter");
    private static readonly string FileName = Path.Combine(Folder,"settings.json");
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private static string StartupCommand => $"\"{Environment.ProcessPath}\" --tray";

    // 手机仅保存接收器的证书指纹。私钥由当前 Windows 账户的 DPAPI 保护。
    internal static X509Certificate2 Certificate(string? testFolder = null)
    {
        var path = Path.Combine(testFolder ?? Folder,"receiver.bin");
        byte[] pfx;
        if (File.Exists(path))
            pfx=ProtectedData.Unprotect(File.ReadAllBytes(path),null,DataProtectionScope.CurrentUser);
        else
        {
            Directory.CreateDirectory(testFolder ?? Folder);
            using var cert=LanProtocol.NewCertificate();
            pfx=cert.Export(X509ContentType.Pfx);
            var bytes=ProtectedData.Protect(pfx,null,DataProtectionScope.CurrentUser);
            string tmp=path+"."+Guid.NewGuid().ToString("N");
            File.WriteAllBytes(tmp,bytes);
            try { File.Move(tmp,path,false); }
            finally { File.Delete(tmp); }
        }
        try { return X509CertificateLoader.LoadPkcs12(pfx,null,X509KeyStorageFlags.UserKeySet); }
        finally { CryptographicOperations.ZeroMemory(pfx); }
    }

    public static Settings Load()
    {
        try
        {
            var value = JsonSerializer.Deserialize<Settings>(File.ReadAllText(FileName)) ?? new();
            value.Speed = Math.Clamp(value.Speed,30,200);
            return value;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or JsonException) { return new(); }
    }

    public void Save()
    {
        Directory.CreateDirectory(Folder);
        var temp = FileName + ".tmp";
        File.WriteAllText(temp,JsonSerializer.Serialize(this));
        File.Move(temp,FileName,true);
    }

    public static bool Startup
    {
        get
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKey);
            return string.Equals(key?.GetValue("WearShifter") as string,StartupCommand,StringComparison.OrdinalIgnoreCase);
        }
        set
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKey);
            if (value) key.SetValue("WearShifter",StartupCommand);
            else key.DeleteValue("WearShifter",false);
        }
    }
}
