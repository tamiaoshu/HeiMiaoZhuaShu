using System.Net;
using System.Net.NetworkInformation;
using System.Security.Cryptography;
using static System.Buffers.Binary.BinaryPrimitives;

namespace WearShifter;

public sealed class WifiPackets : IDisposable
{
    private readonly AesGcm aes;
    private readonly uint sender;
    private ulong sent, received;
    private byte[]? lastPacket, cached;

    public WifiPackets(ReadOnlySpan<byte> secret, bool phone = false)
    {
        if (secret.Length != 32) throw new ArgumentException("需要 32 字节会话密钥");
        aes = new AesGcm(secret, 16);
        sender = phone ? 1u : 2u;
    }

    public byte[] Seal(ReadOnlySpan<byte> clear)
    {
        if (clear.Length is < 1 or > 17) throw new InvalidDataException("Wi-Fi 消息长度无效");
        var packet = new byte[clear.Length + 28];
        WriteUInt32BigEndian(packet, sender);
        WriteUInt64BigEndian(packet.AsSpan(4), checked(++sent));
        aes.Encrypt(packet.AsSpan(0, 12), clear, packet.AsSpan(12, clear.Length), packet.AsSpan(12 + clear.Length));
        return packet;
    }

    public byte[]? Open(ReadOnlySpan<byte> packet)
    {
        if (packet.Length is < 29 or > 45 || ReadUInt32BigEndian(packet) != 3 - sender) return null;
        var counter = ReadUInt64BigEndian(packet[4..]);
        if (counter <= received) return null;
        var body = new byte[packet.Length - 28];
        try { aes.Decrypt(packet[..12], packet[12..^16], packet[^16..], body); }
        catch (AuthenticationTagMismatchException) { return null; }
        received = counter;
        lastPacket = packet.ToArray();
        cached = null;
        return body;
    }

    public void SaveAck(Frame reply) => cached = reply.Body();
    public byte[]? PreviousAck(ReadOnlySpan<byte> packet) => cached != null && packet.SequenceEqual(lastPacket) ? cached : null;
    public void Dispose() => aes.Dispose();
}

public sealed class GapDetector
{
    private long? last, spike, offered;
    public bool Assisting { get; private set; }
    public bool Record(long now)
    {
        if (now - last is >= 45 and <= 230)
        {
            if (now - spike < 2000) Assisting = true;
            spike = now;
        }
        last = now;
        if (now - spike > 6000) Assisting = false;
        if (!Assisting || now - offered <= 1000) return false;
        offered = now;
        return true;
    }
}

public static class LocalWifi
{
    public static bool OnSubnet(uint remote, uint local, uint mask)
    {
        var host = remote & ~mask;
        bool Private(uint ip) => ip >> 24 == 10 || ip >> 20 == 0xac1 || ip >> 16 == 0xc0a8;
        var privateIp = Private(remote) && Private(local);
        return privateIp && mask != 0 && remote != local && (remote & mask) == (local & mask) &&
            host != 0 && host != ~mask;
    }

    public static IPEndPoint? Target(byte[] data)
    {
        if (data.Length != 38) return null;
        var address = ReadUInt32BigEndian(data);
        var port = ReadUInt16BigEndian(data.AsSpan(4));
        if (port < 1024) return null;
        foreach (var adapter in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (adapter.OperationalStatus != OperationalStatus.Up ||
                adapter.NetworkInterfaceType is not (NetworkInterfaceType.Wireless80211 or NetworkInterfaceType.Ethernet)) continue;
            foreach (var ip in adapter.GetIPProperties().UnicastAddresses)
            {
                if (ip.Address.AddressFamily != System.Net.Sockets.AddressFamily.InterNetwork) continue;
                if (OnSubnet(address, ReadUInt32BigEndian(ip.Address.GetAddressBytes()), ReadUInt32BigEndian(ip.IPv4Mask.GetAddressBytes())))
                    return new IPEndPoint(new IPAddress(data.AsSpan(0, 4)), port);
            }
        }
        return null;
    }
}
