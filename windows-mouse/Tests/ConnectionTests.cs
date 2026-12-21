using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using WearShifter;

internal static class ConnectionTests
{
    private static (TcpClient, TcpClient) Pair()
    {
        using var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var phone = new TcpClient { NoDelay = true, ReceiveTimeout = 3000 };
        phone.Connect((IPEndPoint)listener.LocalEndpoint);
        return (phone, listener.AcceptTcpClient());
    }

    private sealed class Cable(TcpClient pc) : ICable
    {
        public void WithConnection(string endpoint, Action<Stream> connected)
        {
            using (pc) connected(pc.GetStream());
        }
    }

    public static void Run(Action<bool,string> check)
    {
        var key = Enumerable.Range(1,32).Select(i => (byte)i).ToArray();
        using var wrong = new MemoryStream(new byte[32]);
        check(!CableProof.Authenticate(wrong, key) && wrong.Length == 32, "USB 错误证明不能获得回包");
        var (phone, pc) = Pair();
        var (usb, bridge) = Pair();
        using var computer = pc;
        using var handset = phone;
        using var wire = usb;
        using var radio = new UdpClient(new IPEndPoint(IPAddress.Loopback,0));
        radio.Client.ReceiveTimeout = 3000;
        var sink = new Sink();
        using var peer = new Peer(pc.GetStream(),new Receiver(sink,sink), new Cable(bridge))
            { Resolve = _ => (IPEndPoint)radio.Client.LocalEndPoint! };
        peer.Configure(true,true,1);
        var worker = Task.Run(peer.Run);
        var bt = phone.GetStream();
        var cable = usb.GetStream();
        ushort seq = Frame.WifiHello;
        Frame Next(byte kind, params byte[] data)
        {
            ushort n = seq++;
            return new Frame(Kind.Event, [1,kind,(byte)n,(byte)(n>>8),0,0,0,0,..data]);
        }
        bool Response(Stream s, ushort n, Reply status) =>
            Frame.Read(s).Body().SequenceEqual(Frame.Ack(n,status).Body());
        bt.Write(Next(3,6).Encode());
        check(Response(bt,Frame.HostInfo,Reply.Windows) && Response(bt,Frame.WifiHello,Reply.Wifi), "旧手机能跳过 Windows 标记再协商");
        var start = Next(3,2);
        bt.Write(start.Encode());
        check(Response(bt,start.Sequence,Reply.Ok) && peer.State.Running,"专用模式开启");

        using var aes = new WifiPackets(key,true);
        bt.Write(new Frame(Kind.Wifi,[127,0,0,1,24,0,..key]).Encode());
        IPEndPoint? target = null;
        byte[]? Read() => aes.Open(radio.Receive(ref target));
        check(Read() is [0], "加密挑战");
        radio.Send(aes.Seal([0]),target);
        check(Read() is [1] && peer.State.Channel=="Wi-Fi","加密通道建立");
        var press = Next(1,1,1);
        byte[] packet = aes.Seal(press.Body());
        byte[] ack = Frame.Ack(press.Sequence, Reply.Ok).Body();
        radio.Send(packet, target);
        check(Read()!.SequenceEqual(ack) && sink.Down,"无线点击");
        bt.Write(new Frame(Kind.WifiCopy, packet).Encode());
        radio.Send(packet,target);
        check(Read()!.SequenceEqual(ack) && sink.Presses==1,"副本和重试不重复点击");
        var release = Next(1,1,0);
        var copy = aes.Seal(release.Body());
        bt.Write(new Frame(Kind.WifiCopy,copy).Encode());
        check(Response(bt,release.Sequence,Reply.Ok) && !sink.Down && Read()!.SequenceEqual(Frame.Ack(release.Sequence,Reply.Ok).Body()),"蓝牙补偿松键");
        var inFlight = Next(1,1,1);
        var pending = aes.Seal(inFlight.Body());
        bt.Write(new Frame(Kind.Cable,key).Encode());
        cable.Write(HMACSHA256.HashData(key,"phone"u8));
        var proof = new byte[32];
        cable.ReadExactly(proof);
        check(proof.SequenceEqual(HMACSHA256.HashData(key,"mac"u8)), "USB 双向确认");
        radio.Send(pending,target);
        check(Read()!.SequenceEqual(Frame.Ack(inFlight.Sequence,Reply.Ok).Body()) && sink.Down, "插线时仍确认在途 Wi-Fi 按下");
        bt.Write(new Frame(Kind.WifiClose,[]).Encode());
        bool Send(Frame f)
        {
            cable.Write(f.Encode());
            return Response(cable,f.Sequence,Reply.Ok);
        }
        check(Send(Next(1,1,0)) && !sink.Down, "插线后用 USB 松键");
        check(Send(Next(7,0)) && Send(Next(7,[0x1c,0,0,..Encoding.UTF8.GetBytes("石墨金")])) &&
              Send(Next(7,2)) && sink.Text=="石墨金" && peer.State.Channel=="USB","切换 USB 后中文输入");
        check(Send(Next(3,2)) && Send(Next(1,1,1)) && sink.Down, "USB 按下");
        handset.Close();
        check(worker.Wait(3000) && !sink.Down && !peer.State.Connected, "蓝牙断开销毁派生通道并释放鼠标");
    }
}
