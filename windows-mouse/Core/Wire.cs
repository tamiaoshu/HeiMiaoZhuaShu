using static System.Buffers.Binary.BinaryPrimitives;

namespace WearShifter;

public enum Kind : byte { Motion = 1, Event, Ack, Cable, Wifi, WifiClose, WifiCopy }
public enum EventType : byte { Button = 1, Wheel, Control, Pointer, Desktop, TwoFinger, Voice }
public enum Command : byte { Idle, Alive, Resume, Pause, ReleaseAll, Center, Hello, Disconnect }
public enum VoiceOp : byte
{
    Start, Seal, End, Backspace, Left, Right, CheckFocus, SelectAll, Send,
    Middle = 0x10, First = 0x14, Last = 0x18, Single = 0x1c
}
public enum Reply : byte
{
    Ok, Invalid, Rejected, NoFocus, Selection, Password, Disabled, Permission, Moved, Unconfirmed, Waiting,
    Extended = 0x40, Wifi = 0x41, Takeover = 0x42, HidOnly = 0x43, Windows = 0x57
}

/// <summary>与 Android ClassicFrame 一致。流长度包含种类字节，不包含前两个字节。</summary>
public readonly record struct Frame(Kind Kind, byte[] Payload)
{
    public const string Service = "6E0F6A20-5B1C-4C7E-9B57-3A6C2D8F1A01";
    public const ushort HidHello = 0x5751, WifiHello = 0x5752, LegacyHello = 0x5753, HostInfo = 0x5757;
    public EventType Type => Kind == Kind.Event ? (EventType)Payload[1] : 0;
    public Command? Control => Type == EventType.Control ? (Command)Payload[8] : null;
    public ushort Sequence => ReadUInt16LittleEndian(Payload.AsSpan(Kind == Kind.Motion ? 1 : 2));
    public uint Time => ReadUInt32LittleEndian(Payload.AsSpan(Kind == Kind.Motion ? 3 : 4));
    public bool Reliable => Type is EventType.Control or EventType.Button or EventType.Desktop or EventType.Voice;
    public bool CanUseWifi => Kind == Kind.Motion || (Kind == Kind.Event &&
        Type != EventType.Voice && Control is not (Command.Hello or Command.Disconnect));

    public bool Valid()
    {
        var b = Payload.AsSpan();
        return Kind switch
        {
            Kind.Motion => b.Length == 15 && b[0] == 1 && FinitePair(b[7..]),
            Kind.Event => b.Length is >= 9 and <= 63 && b[0] == 1 && Type switch
            {
                EventType.Button => b.Length == 10 && b[8] is 1 or 2 && b[9] <= 1,
                EventType.Wheel => b.Length is 12 or 16,
                EventType.TwoFinger => b.Length == 16,
                EventType.Control => b.Length == 9 && b[8] <= 7,
                EventType.Pointer => b.Length == 16 && FinitePair(b[8..]),
                EventType.Desktop => b.Length == 9 && b[8] is >= 1 and <= 8,
                EventType.Voice => ValidVoice(b[8..]),
                _ => false
            },
            Kind.Ack => b.Length == 3,
            Kind.Cable => b.Length == 32,
            Kind.Wifi => b.Length == 38,
            Kind.WifiClose => b.Length == 0,
            Kind.WifiCopy => b.Length is >= 29 and <= 45,
            _ => false
        };
    }

    private static bool FinitePair(ReadOnlySpan<byte> bytes) =>
        float.IsFinite(ReadSingleLittleEndian(bytes)) && float.IsFinite(ReadSingleLittleEndian(bytes[4..]));

    internal static bool ValidVoice(ReadOnlySpan<byte> v)
    {
        if (v.Length is < 1 or > 55) return false;
        if (v[0] is >= 3 and <= 5 && v.Length == 2) return v[1] is >= 2 and <= 12;
        if (v[0] <= 8) return v.Length == 1;
        if (v.Length < 3 || v[0] is not (0x10 or 0x14 or 0x18 or 0x1c)) return false;
        var deletes = ReadUInt16LittleEndian(v[1..]);
        return deletes <= 4096 && (deletes == 0 || v[0] is 0x14 or 0x1c) &&
            (v.Length > 3 || v[0] == 0x1c && deletes > 0);
    }

    public static Frame Ack(ushort seq, Reply status) =>
        new(Kind.Ack, [(byte)seq, (byte)(seq >> 8), (byte)status]);
    public byte[] Body() => [(byte)Kind, .. Payload];
    public byte[] Encode()
    {
        if (!Valid()) throw new InvalidDataException("无法编码的帧");
        return [(byte)(Payload.Length + 1), 0, (byte)Kind, .. Payload];
    }
    public static Frame Parse(ReadOnlySpan<byte> bytes)
    {
        if (bytes.Length is < 1 or > 64) throw new InvalidDataException("数据长度无效");
        var frame = new Frame((Kind)bytes[0], bytes[1..].ToArray());
        if (!frame.Valid()) throw new InvalidDataException("数据格式无效");
        return frame;
    }
    public static Frame Read(Stream source)
    {
        Span<byte> buffer = stackalloc byte[64];
        source.ReadExactly(buffer[..2]);
        var n = ReadUInt16LittleEndian(buffer);
        if (n is 0 or > 64) throw new InvalidDataException("帧长度无效");
        source.ReadExactly(buffer[..n]);
        return Parse(buffer[..n]);
    }
}
