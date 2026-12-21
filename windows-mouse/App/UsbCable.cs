using System.Diagnostics;
using System.Net;
using System.Net.Sockets;

namespace WearShifter;

internal sealed class UsbCable(string adb) : ICable
{
    private string Run(params string[] arguments)
    {
        var info = new ProcessStartInfo(adb)
        {
            CreateNoWindow = true, UseShellExecute = false,
            RedirectStandardOutput = true, RedirectStandardError = true,
            WorkingDirectory = Path.GetDirectoryName(adb)!
        };
        info.ArgumentList.Add("-d");
        foreach (var arg in arguments) info.ArgumentList.Add(arg);
        using var child = Process.Start(info) ?? throw new IOException();
        var result = child.StandardOutput.ReadToEndAsync();
        child.BeginErrorReadLine();
        if (!child.WaitForExit(3800))
        {
            try { child.Kill(); } catch (InvalidOperationException) { }
            throw new TimeoutException();
        }
        if (child.ExitCode != 0 || !result.Wait(500)) throw new IOException();
        return result.Result.Trim();
    }

    public void WithConnection(string endpoint, Action<Stream> connected)
    {
        if (!Path.IsPathFullyQualified(adb) || !File.Exists(adb) ||
            !Path.GetFileName(adb).Equals("adb.exe",StringComparison.OrdinalIgnoreCase)) return;
        if (!ushort.TryParse(Run("forward","tcp:0","localabstract:" + endpoint), out var port) || port == 0) return;
        try
        {
            using var tcp = new TcpClient { NoDelay = true, ReceiveTimeout = 3000, SendTimeout = 1000 };
            tcp.Connect(IPAddress.Loopback,port);
            connected(tcp.GetStream());
        }
        finally { Run("forward","--remove","tcp:" + port); }
    }
}
