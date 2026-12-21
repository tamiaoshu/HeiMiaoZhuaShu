using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;

namespace WearShifter;

public interface ICable
{
    // 回调退出时，无论握手是否成功都要移除本次转发。
    void WithConnection(string endpoint, Action<Stream> connected);
}

public static class CableProof
{
    public static string Endpoint(byte[] key) => "wearshifter." + Convert.ToHexStringLower(SHA256.HashData(key));
    public static bool Authenticate(Stream stream, byte[] key)
    {
        Span<byte> phone = stackalloc byte[32];
        stream.ReadExactly(phone);
        if (key.Length != 32 || !CryptographicOperations.FixedTimeEquals(phone, HMACSHA256.HashData(key, "phone"u8))) return false;
        // 旧手机用 "mac" 代表接收端，保留已有协议字段。
        stream.Write(HMACSHA256.HashData(key, "mac"u8));
        return true;
    }
}

public readonly record struct LinkState(bool Connected, bool Running, bool Hid, string Channel, long Packets);

/// <summary>已授权的蓝牙或 TLS 通道承担会话生命周期。附加链路只在此会话内有效。</summary>
public sealed class Peer(Stream primary, Receiver receiver, ICable? cable = null, bool lan = false) : IDisposable
{
    private readonly object gate = new();
    private readonly long started = Environment.TickCount64;
    private Stream? usb;
    private WifiChannel? wifi;
    private bool closed, cablePending;
    private long packets;
    internal Func<byte[], IPEndPoint?> Resolve { get; init; } = LocalWifi.Target;

    public LinkState State
    {
        get
        {
            lock (gate) return new(receiver.Connected, receiver.Running, receiver.Hid, usb != null ? "USB" : lan ? "局域网" :
                wifi?.Active == true ? wifi.Assisting ? "Wi-Fi + 蓝牙补偿" : "Wi-Fi" : "蓝牙", packets);
        }
    }
    public void Configure(bool mouse, bool voice, double speed)
    {
        lock (gate) if (!closed) receiver.Configure(mouse, voice, speed);
    }

    public void Run()
    {
        using var timer = new Timer(Tick, null, 125, 125);
        try
        {
            while (true)
            {
                var frame = Frame.Read(primary);
                lock (gate)
                {
                    if (closed) break;
                    if (frame.Control == Command.Hello && !receiver.Connected)
                        primary.Write(Frame.Ack(Frame.HostInfo, Reply.Windows).Encode());
                    else if (!receiver.Connected || frame.Control == Command.Hello) break;
                    // 直连通道本身已加密，禁用只用于蓝牙的 UDP 副本与加速协商。
                    if (lan && frame.Kind is not (Kind.Motion or Kind.Event or Kind.Cable)) return;
                    switch (frame.Kind)
                    {
                        case Kind.Wifi:
                            if (!receiver.SupportsWifi || usb != null)
                            {
                                CryptographicOperations.ZeroMemory(frame.Payload.AsSpan(6));
                                break;
                            }
                            StopWifi();
                            var data = frame.Payload;
                            var id = offerId;
                            _ = Task.Run(() => StartWifi(data, id));
                            break;
                        case Kind.WifiCopy:
                            if (wifi?.Active == true) wifi.Handle(frame.Payload, false, Environment.TickCount64);
                            break;
                        case Kind.WifiClose: StopWifi(); break;
                        case Kind.Cable:
                            if (cable != null && usb == null && !cablePending)
                            {
                                cablePending = true;
                                _ = Task.Run(() => TryCable(cable, frame.Payload));
                            }
                            break;
                        case Kind.Motion or Kind.Event:
                            ProcessStream(primary, frame);
                            if (!receiver.Connected) return;
                            break;
                        default: return;
                    }
                }
            }
        }
        catch (Exception e) when (IsLinkError(e)) { }
        finally { Dispose(); }
    }

    private static bool IsLinkError(Exception e) => e is IOException or InvalidDataException or ObjectDisposedException
        or SocketException or CryptographicException or System.Net.NetworkInformation.NetworkInformationException;

    private Frame? Process(Frame frame, long now)
    {
        if (frame.Kind == Kind.Motion || frame.Type == EventType.Pointer) packets++;
        return receiver.Receive(frame, now);
    }
    private void ProcessStream(Stream stream, Frame frame)
    {
        if (Process(frame, Environment.TickCount64) is Frame reply) stream.Write(reply.Encode());
    }

    private void Tick(object? _)
    {
        lock (gate)
        {
            if (closed) return;
            var now = Environment.TickCount64;
            if (receiver.Expire(now) || !receiver.Connected && now - started > 8000) { Dispose(); return; }
            try { if (wifi?.Tick(now) == false) StopWifi(); }
            catch (Exception e) when (IsLinkError(e)) { StopWifi(); }
        }
    }

    private void TryCable(ICable provider, byte[] key)
    {
        bool active = false;
        try
        {
            provider.WithConnection(CableProof.Endpoint(key), stream =>
            {
                lock (gate) if (closed) return;
                if (!CableProof.Authenticate(stream, key)) return;
                lock (gate)
                {
                    if (closed) return;
                    // 安卓等待最后一条 Wi-Fi 可靠事件收到回复，再通过蓝牙发 WifiClose。
                    // 提前关闭 UDP 会让插线瞬间正在按下的鼠标键失去确认。
                    usb = stream;
                    active = true;
                }
                if (stream.CanTimeout) stream.ReadTimeout = Timeout.Infinite;
                while (true)
                {
                    var frame = Frame.Read(stream);
                    lock (gate)
                    {
                        if (closed || frame.Control == Command.Hello || frame.Kind is not (Kind.Motion or Kind.Event)) return;
                        ProcessStream(stream, frame);
                        if (!receiver.Connected) return;
                    }
                }
            });
        }
        catch (Exception e) when (IsLinkError(e) || e is System.ComponentModel.Win32Exception or TimeoutException) { }
        finally
        {
            CryptographicOperations.ZeroMemory(key);
            lock (gate)
            {
                cablePending = false;
                if (active) Dispose();
            }
        }
    }

    private long offerId;
    private void StartWifi(byte[] offer, long id)
    {
        WifiChannel? channel = null;
        try
        {
            var target = Resolve(offer);
            if (target == null) return;
            lock (gate)
            {
                if (closed || id != offerId || usb != null) return;
                channel = new WifiChannel(target, offer.AsSpan(6), Process, ack => primary.Write(ack.Encode()));
                wifi = channel;
                channel.Tick(Environment.TickCount64);
            }
            while (true)
            {
                byte[] packet = channel.Read();
                lock (gate)
                {
                    if (closed || channel != wifi) return;
                    channel.Handle(packet, true, Environment.TickCount64);
                }
            }
        }
        catch (Exception e) when (IsLinkError(e)) { }
        finally
        {
            CryptographicOperations.ZeroMemory(offer.AsSpan(6));
            lock (gate) if (channel != null && channel == wifi) StopWifi();
        }
    }

    private void StopWifi()
    {
        offerId++;
        wifi?.Dispose();
        wifi = null;
    }
    public void Dispose()
    {
        lock (gate)
        {
            if (closed) return;
            closed = true;
            receiver.Close();
            StopWifi();
            usb?.Dispose();
            primary.Dispose();
        }
    }
}
