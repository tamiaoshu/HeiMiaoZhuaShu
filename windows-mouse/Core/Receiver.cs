using static System.Buffers.Binary.BinaryPrimitives;

namespace WearShifter;

public interface IDesktop
{
    void Move(int x, int y);
    void Button(int button, bool pressed);
    void Scroll(int vertical, int horizontal);
    void Action(int action);
    void Center();
}

public sealed class PointerMapper
{
    private uint? previous;
    private double remX, remY;
    public void Reset() { previous = null; remX = remY = 0; }

    public (int X, int Y) Move(double x, double y, double scale)
    {
        x = Math.Clamp(x * scale + remX, -8192, 8192);
        y = Math.Clamp(y * scale + remY, -8192, 8192);
        remX = x - (int)x;
        remY = y - (int)y;
        return ((int)x, (int)y);
    }

    public (int X, int Y) Gyro(uint time, float yaw, float pitch, double scale)
    {
        var last = previous;
        previous = time;
        if (!last.HasValue) return default;
        var dt = unchecked(time - last.Value) / 1000d;
        if (dt is <= 0 or > .25) { remX = remY = 0; return default; }
        double Axis(double degrees)
        {
            double speed = Math.Abs(degrees) / dt;
            if (speed <= 2) return 0;
            return Math.Sign(degrees) * (speed - 2) * dt * (14 + 28 * Math.Min(speed / 120, 1));
        }
        return Move(Axis(yaw), -Axis(pitch), scale);
    }
}

/// <summary>每台获准连接的手机只建立一个会话。蓝牙、USB、Wi-Fi 共用事件序号和松键状态。</summary>
public sealed class Receiver(IDesktop desktop, ITextTarget text)
{
    private readonly PointerMapper mapper = new();
    private readonly VoiceSession voice = new(text);
    private readonly HashSet<int> held = [];
    private ushort? lastEvent, lastMotion;
    private long lastSeen;
    public bool Connected { get; private set; }
    private bool requested;
    public bool Running => requested && PointerEnabled;
    public bool Hid { get; private set; }
    public bool SupportsWifi { get; private set; }
    public bool PointerEnabled { get; private set; }
    public bool VoiceEnabled { get; private set; }
    public Action<VoiceOp,Reply>? TextFeedback { get; init; }
    public double Speed { get; private set; } = 1;
    public const int TimeoutMs = 1500;

    public void Configure(bool pointer, bool allowVoice, double speed)
    {
        if (!pointer && PointerEnabled) Release();
        if (!allowVoice && VoiceEnabled) voice.Reset();
        PointerEnabled = pointer;
        VoiceEnabled = allowVoice;
        Speed = double.IsFinite(speed) ? Math.Clamp(speed, .3, 2) : 1;
    }

    private void Release()
    {
        foreach (int button in held) desktop.Button(button, false);
        held.Clear();
        mapper.Reset();
    }

    public void Close()
    {
        Release();
        voice.Reset();
        Connected = requested = SupportsWifi = Hid = false;
        lastEvent = lastMotion = null;
    }

    public bool Expire(long now)
    {
        if (!Connected || now - lastSeen < TimeoutMs) return false;
        Close();
        return true;
    }

    private static bool Advance(ushort seq, ref ushort? last)
    {
        if (last != null && unchecked((ushort)(seq - last.Value)) is 0 or >= 32768) return false;
        last = seq;
        return true;
    }

    private Reply HidPermission => PointerEnabled ? Reply.Takeover : Reply.HidOnly;
    private double Scale => Hid ? 1 : Speed * (held.Contains(1) ? .5 : 1);

    public Frame? Receive(Frame frame, long now)
    {
        if (!frame.Valid() || frame.Kind is not (Kind.Event or Kind.Motion))
            throw new InvalidDataException("需要输入帧");
        if (frame.Control == Command.Hello)
        {
            Close();
            Connected = true;
            lastSeen = now;
            lastEvent = frame.Sequence;
            Hid = frame.Sequence == Frame.HidHello;
            SupportsWifi = Hid || frame.Sequence == Frame.WifiHello;
            return Frame.Ack(frame.Sequence, frame.Sequence switch
            {
                Frame.HidHello => HidPermission, Frame.WifiHello => Reply.Wifi,
                Frame.LegacyHello => Reply.Extended, _ => Reply.Ok
            });
        }
        if (Expire(now) || !Connected) throw new InvalidDataException("会话未握手或已失效");
        var p = frame.Payload.AsSpan();
        if (frame.Kind == Kind.Motion)
        {
            if (!Advance(frame.Sequence, ref lastMotion)) return null;
            lastSeen = now;
            if (Running && PointerEnabled && !Hid)
                Move(mapper.Gyro(frame.Time, ReadSingleLittleEndian(p[7..]), ReadSingleLittleEndian(p[11..]), Scale));
            return null;
        }
        if (!Advance(frame.Sequence, ref lastEvent))
            return frame.Reliable ? Frame.Ack(frame.Sequence, Reply.Invalid) : null;
        lastSeen = now;
        var result = Reply.Ok;
        if (frame.Control is Command cmd)
        {
            if (cmd is Command.Pause or Command.Resume or Command.Disconnect) voice.Reset();
            switch (cmd)
            {
                case Command.Resume: Release(); requested = true; break;
                case Command.Idle:
                case Command.Pause: Release(); requested = false; break;
                case Command.ReleaseAll: Release(); break;
                case Command.Center: Release(); if (PointerEnabled) desktop.Center(); break;
                case Command.Disconnect: Close(); break;
            }
            if (Hid && cmd is Command.Resume or Command.Alive or Command.Idle) result = HidPermission;
        }
        else if (frame.Type == EventType.Voice)
        {
            if (p[8] == (byte)VoiceOp.Start) { Release(); requested = false; }
            result = VoiceEnabled ? voice.Accept(p[8..]) : Reply.Disabled;
            TextFeedback?.Invoke((VoiceOp)p[8], result);
        }
        else if (PointerEnabled && Running)
        {
            switch (frame.Type)
            {
                case EventType.Button:
                    var down = p[9] != 0;
                    if (down ? held.Add(p[8]) : held.Remove(p[8]))
                    {
                        if (down) mapper.Reset();
                        desktop.Button(p[8], down);
                    }
                    break;
                case EventType.Pointer:
                    Move(mapper.Move(ReadSingleLittleEndian(p[8..]), ReadSingleLittleEndian(p[12..]), Scale));
                    break;
                case EventType.TwoFinger:
                case EventType.Wheel:
                    desktop.Scroll(Wheel(ReadInt32LittleEndian(p[8..])), p.Length == 16 ? Wheel(ReadInt32LittleEndian(p[12..])) : 0);
                    break;
                case EventType.Desktop:
                    if (!Hid) { Release(); desktop.Action(p[8]); }
                    break;
            }
        }
        return frame.Reliable ? Frame.Ack(frame.Sequence, result) : null;
    }
    // Windows 每个滚轮刻度是 120，安卓通用鼠标每 24 个滚动像素为一格。
    private static int Wheel(int value) => Math.Clamp(value, -2400, 2400) * 5;
    private void Move((int X, int Y) delta)
    {
        if (delta != (0, 0)) desktop.Move(delta.X, delta.Y);
    }
}
