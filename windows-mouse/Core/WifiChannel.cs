using System.Net;
using System.Net.Sockets;
using System.Runtime.CompilerServices;

[assembly: InternalsVisibleTo("Tests")]

namespace WearShifter;

internal sealed class WifiChannel : IDisposable
{
    private readonly UdpClient socket = new(AddressFamily.InterNetwork);
    private readonly WifiPackets cipher;
    private readonly Func<Frame,long,Frame?> receive;
    private readonly Action<Frame> backup;
    private readonly GapDetector gap = new();
    private long? lastPrimary, lastHello;
    private int attempts;
    public bool Active { get; private set; }
    public bool Assisting => gap.Assisting;

    public WifiChannel(IPEndPoint target, ReadOnlySpan<byte> key, Func<Frame,long,Frame?> receive, Action<Frame> backup)
    {
        this.receive = receive;
        this.backup = backup;
        cipher = new WifiPackets(key);
        try { socket.Connect(target); }
        catch { Dispose(); throw; }
    }

    public byte[] Read()
    {
        IPEndPoint? sender = null;
        return socket.Receive(ref sender);
    }

    private void Send(ReadOnlySpan<byte> clear) => socket.Send(cipher.Seal(clear));

    public bool Tick(long now)
    {
        if (Active || now - lastHello < 180) return true;
        if (++attempts > 24) return false;
        lastHello = now;
        Send([0]);
        return true;
    }

    // 主包和蓝牙副本共用一次认证和一次执行。丢失 ACK 后手机只重传原密文。
    public void Handle(byte[] packet, bool primary, long now)
    {
        if (!primary && (!Active || now - lastPrimary > 350)) return;
        var body = cipher.Open(packet);
        if (body == null)
        {
            if (primary && cipher.PreviousAck(packet) is byte[] cached) Send(cached);
            return;
        }
        if (primary) lastPrimary = now;
        if (primary && body is [0])
        {
            Active = true;
            Send([1]);
            return;
        }
        if (!Active || body.Length < 2) return;
        var frame = Frame.Parse(body);
        if (!frame.CanUseWifi) return;
        if (primary && gap.Record(now)) Send([2]);
        if (receive(frame, now) is not Frame ack) return;
        cipher.SaveAck(ack);
        Send(ack.Body());
        if (Assisting || !primary) backup(ack);
    }

    public void Dispose()
    {
        socket.Dispose();
        cipher.Dispose();
    }
}
