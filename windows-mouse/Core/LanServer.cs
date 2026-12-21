using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using static System.Buffers.Binary.BinaryPrimitives;

namespace WearShifter;

public readonly record struct LanAdapter(IPAddress Address, uint Mask, bool Gateway)
{
    public bool Accepts(IPAddress remote) => remote.AddressFamily==AddressFamily.InterNetwork &&
        LocalWifi.OnSubnet(ReadUInt32BigEndian(remote.GetAddressBytes()),ReadUInt32BigEndian(Address.GetAddressBytes()),Mask);

    public static LanAdapter[] List()
    {
        var result = new List<LanAdapter>();
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus!=OperationalStatus.Up || nic.NetworkInterfaceType is not
                (NetworkInterfaceType.Ethernet or NetworkInterfaceType.GigabitEthernet or NetworkInterfaceType.Wireless80211)) continue;
            var properties = nic.GetIPProperties();
            bool gateway = properties.GatewayAddresses.Any(a=>a.Address.AddressFamily==AddressFamily.InterNetwork);
            foreach (var entry in properties.UnicastAddresses)
            {
                if (entry.Address.AddressFamily!=AddressFamily.InterNetwork) continue;
                uint value = ReadUInt32BigEndian(entry.Address.GetAddressBytes());
                if (value>>24!=10 && value>>20!=0xac1 && value>>16!=0xc0a8) continue;
                uint mask = ReadUInt32BigEndian(entry.IPv4Mask.GetAddressBytes());
                if (mask!=0) result.Add(new LanAdapter(entry.Address,mask,gateway));
            }
        }
        return result.Distinct().OrderByDescending(item=>item.Gateway).ToArray();
    }
}

/// <summary>仅在所选私网地址上接收 TLS。UDP 查询不能建立会话，也不能执行输入。</summary>
public sealed class LanServer(LanAdapter adapter, X509Certificate2 certificate, string? trustedKey, IPAddress? phone = null)
{
    public async Task Run(Action<Stream> receive, Func<string,CancellationToken,Task<bool>>? confirm,
        Action<string> paired, Action<bool> listening, CancellationToken stopped)
    {
        if (phone!=null && !adapter.Accepts(phone)) throw new InvalidOperationException("手机不在所选局域网");
        using var tcp = phone==null ? new TcpListener(adapter.Address,LanProtocol.Port) : null;
        if (tcp!=null) { tcp.ExclusiveAddressUse=true; tcp.Start(3); }
        using var session = CancellationTokenSource.CreateLinkedTokenSource(stopped);
        using var udp = phone==null ? BindDiscovery() : null;
        var discovery = udp==null ? Task.CompletedTask : Discover(udp,session.Token);
        listening(udp!=null);
        try
        {
            while (!stopped.IsCancellationRequested)
            {
                using var client = tcp==null ? await ConnectToPhone(phone!,stopped) : await tcp.AcceptTcpClientAsync(stopped);
                if (client.Client.RemoteEndPoint is not IPEndPoint remote || !adapter.Accepts(remote.Address))
                {
                    Trace.WriteLine("LAN connection outside local subnet");
                    continue;
                }
                client.NoDelay=true;
                client.SendTimeout=1500;
                using var tls = new SslStream(client.GetStream(),false);
                try
                {
                    string key = await LanProtocol.Authenticate(tls,certificate,trustedKey,
                        trustedKey==null ? confirm : null,stopped);
                    stopped.ThrowIfCancellationRequested();
                    if (trustedKey==null) { trustedKey=key; paired(key); }
                    receive(tls);
                }
                catch (Exception e) when (e is AuthenticationException or InvalidDataException or IOException or
                    SocketException or CryptographicException or OperationCanceledException or ObjectDisposedException)
                {
                    Trace.WriteLine($"LAN: {e.GetType().Name} {e.HResult:X8} / {e.InnerException?.GetType().Name} {e.InnerException?.HResult:X8}");
                    if (stopped.IsCancellationRequested) return;
                    await Task.Delay(120,stopped);
                }
            }
        }
        finally { session.Cancel(); await discovery; }
    }

    // 用户明确输入手机 IP 时仅连接这一个地址。TCP 发起方改变，证书和签名角色保持不变。
    private async Task<TcpClient> ConnectToPhone(IPAddress address,CancellationToken stopped)
    {
        while (true)
        {
            stopped.ThrowIfCancellationRequested();
            using var timeout=CancellationTokenSource.CreateLinkedTokenSource(stopped);
            timeout.CancelAfter(2500);
            var client=new TcpClient(new IPEndPoint(adapter.Address,0));
            try
            {
                await client.ConnectAsync(address,LanProtocol.Port,timeout.Token);
                return client;
            }
            catch (Exception e) when (e is SocketException or OperationCanceledException)
            {
                client.Dispose();
                await Task.Delay(trustedKey==null ? 1100 : 3000,stopped);
            }
        }
    }

    private static UdpClient? BindDiscovery()
    {
        try { return new UdpClient(new IPEndPoint(IPAddress.Any,LanProtocol.Port)); }
        catch (SocketException) { return null; } // 仍可按 IP 连接。
    }

    private async Task Discover(UdpClient udp,CancellationToken stopped)
    {
        var fingerprint = certificate.GetCertHash(HashAlgorithmName.SHA256);
        long last = 0;
        while (!stopped.IsCancellationRequested)
        {
            try
            {
                var packet = await udp.ReceiveAsync(stopped);
                var now = Environment.TickCount64;
                if (!adapter.Accepts(packet.RemoteEndPoint.Address) || packet.RemoteEndPoint.Port<1024 || now-last<40) continue;
                var reply = LanProtocol.DiscoveryReply(packet.Buffer,Environment.MachineName,fingerprint);
                if (reply==null) continue;
                last=now;
                await udp.SendAsync(reply,packet.RemoteEndPoint,stopped);
            }
            catch (OperationCanceledException) { return; }
            catch (SocketException) { if (!stopped.IsCancellationRequested) await Task.Delay(120); }
        }
    }
}
