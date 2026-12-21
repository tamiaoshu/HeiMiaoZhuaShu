using WearShifter;
using System.Net;
using System.Text;
using static System.Buffers.Binary.BinaryPrimitives;

if (args is ["--lan",var java,var classpath])
{
    await LanInterop.Run(java,classpath);
    return;
}
int passed = 0;
void Check(bool ok, string name)
{
    if (!ok) throw new Exception("失败：" + name);
    passed++;
}
void Reject(Action action, string label)
{
    try { action(); }
    catch (InvalidDataException) { passed++; return; }
    throw new Exception("未拒绝：" + label);
}
IEnumerable<string[]> Fixtures(string type) =>
    File.ReadLines(Path.Join(AppContext.BaseDirectory,"Fixtures",type+"-vectors.tsv"))
        .Where(l=>l.Length>0 && !l.StartsWith('#')).Select(l=>l.Split('\t'));
foreach (var v in Fixtures("classic"))
{
    var bytes = Convert.FromHexString(v[3]);
    var frame = Frame.Read(new MemoryStream(bytes));
    Check(frame.Kind == (Kind)int.Parse(v[1]) && frame.Payload.SequenceEqual(Convert.FromHexString(v[2]))
        && frame.Encode().SequenceEqual(bytes), v[0]);
}
foreach (var v in Fixtures("event"))
{
    var frame = new Frame(Kind.Event, Convert.FromHexString(v[1]));
    Check(frame.Valid() && (int)frame.Type == int.Parse(v[2]) && frame.Sequence == ushort.Parse(v[3])
        && frame.Time == uint.Parse(v[4]), v[0]);
}
foreach (var v in Fixtures("voice"))
{
    var frame = new Frame(Kind.Event, Convert.FromHexString(v[2]));
    Check(frame.Valid() && frame.Reliable && !frame.CanUseWifi &&
        frame.Payload[8..].SequenceEqual(Convert.FromHexString(v[1])), v[0]);
}
Console.WriteLine($"与安卓和 Mac 共用的协议样本通过 {passed} 条");
Reject(()=>Frame.Parse([1,1]), "短帧");
Reject(()=>Frame.Read(new MemoryStream([65,0])), "超长帧");
Reject(()=>Frame.Parse(Convert.FromHexString("0201041400fc0300000000c07f00002040")), "NaN");
var key = Enumerable.Range(0,32).Select(i=>(byte)i).ToArray();
using var wifi = new WifiPackets(key);
var encoded = Convert.FromHexString("000000010000000000000001a916c5cbcedde3dbea361ec38ac3f3dd6aed8693d65a99af7660ed");
var forged = encoded.ToArray();
forged[11] = 99;
Check(wifi.Open(forged)==null,"校验失败不推进计数器");
Check(Convert.ToHexString(wifi.Open(encoded)!).ToLowerInvariant()=="0201010500030000000101","手机 AES-GCM");
wifi.SaveAck(Frame.Ack(5,Reply.Ok));
Check(wifi.Open(encoded)==null && wifi.PreviousAck(encoded)!.SequenceEqual(Frame.Ack(5,Reply.Ok).Body()),"蓝牙补偿去重");
Check(Convert.ToHexString(wifi.Seal(Frame.Ack(5,Reply.Ok).Body())).ToLowerInvariant() ==
    "000000020000000000000001bdfd3fed6975d1d5bd0ac1a65cfd6a688301ca97","接收端 AES-GCM");
Check(LocalWifi.OnSubnet(0xc0a80103,0xc0a80101,0xffffff00) &&
    !LocalWifi.OnSubnet(0xc0a80203,0xc0a80101,0xffffff00) &&
    !LocalWifi.OnSubnet(0xc0a801ff,0xc0a80101,0xffffff00) &&
    !LocalWifi.OnSubnet(0x7f000002,0x7f000001,0xffffff00),"同网段限制");
var adapter = new LanAdapter(IPAddress.Parse("192.168.1.10"),0xffffff00,true);
Check(adapter.Accepts(IPAddress.Parse("192.168.1.41")), "接受同网段手机");
Check(!adapter.Accepts(adapter.Address) && !adapter.Accepts(IPAddress.IPv6Loopback) &&
    !adapter.Accepts(IPAddress.Parse("192.168.2.41")) && !adapter.Accepts(IPAddress.Parse("192.168.1.255")),
    "排除本机、异网段、广播和 IPv6");
byte[] query = [.. "LX-FIND1"u8, .. key[..16]];
var reply = LanProtocol.DiscoveryReply(query,"台式机",key);
Check(reply!=null && reply.AsSpan(0,8).SequenceEqual("LX-HOST1"u8) && reply.AsSpan(8,16).SequenceEqual(key.AsSpan(0,16))
    && reply.AsSpan(24,32).SequenceEqual(key) && Encoding.UTF8.GetString(reply[56..])=="台式机","发现回复绑定查询、证书及电脑名");
Check(LanProtocol.DiscoveryReply(query[..^1],"PC",key)==null && LanProtocol.DiscoveryReply(new byte[24],"PC",key)==null &&
    LanProtocol.DiscoveryReply(query,"PC",key[..31])==null,"丢弃格式错误的发现包和指纹");
var gap = new GapDetector();
Check(!gap.Record(0)&&!gap.Record(65)&&gap.Record(122)&&!gap.Record(6230)&&!gap.Assisting,"补偿开关");

Frame Event(ushort sequence, byte kind, params byte[] data) =>
    new(Kind.Event, [1,kind,(byte)sequence,(byte)(sequence>>8),0,0,0,0,..data]);
var sink = new Sink();
var rx = new Receiver(sink,sink);
rx.Configure(true, true, 1);
Reject(()=>rx.Receive(Event(0,1,1,1),1), "握手前禁止输入");
Reply Process(Frame message,long now=1)=> (Reply)(rx.Receive(message,now)?.Payload[2] ?? 0);
Check(Process(Event(Frame.WifiHello,3,6))==Reply.Wifi,"新安卓握手");
Check(Process(Event(Frame.HidHello,3,6))==Reply.Takeover,"通用握手");
rx.Configure(false,false,1);
Check(Process(Event(Frame.HidHello+1,3,0))==Reply.HidOnly,"停用后交回 HID");
rx.Configure(true,true,1);
Check(Process(Event(65534,3,6))==Reply.Ok,"旧握手");
Process(Event(65535,3,2));
Process(Event(0,1,1,1));
Check(sink.Down && rx.Running,"跨序号回绕按下");
Check(Process(Event(0,1,1,1))==Reply.Invalid && sink.Presses==1,"重复帧不再按下");
Check(!rx.Expire(1500) && rx.Expire(1501) && !sink.Down,"超时松键");
Reject(()=>rx.Receive(Event(1,3,1),1503),"心跳不能自行恢复");
Process(Event(Frame.WifiHello,3,6),1600);
Process(Event(Frame.WifiHello+1,3,2),1601);
Process(Event(Frame.WifiHello+2,1,1,1),1602);
rx.Configure(false,true,1);
Check(!rx.Running && !sink.Down,"关闭鼠标立即松键");
rx.Configure(true,true,1);
Check(rx.Running && !sink.Down,"恢复鼠标不重放旧按键");
Process(Event(Frame.WifiHello+3,3,3),1603);
rx.Configure(false,true,1);
rx.Configure(true,true,1);
Check(!rx.Running,"切换权限不覆盖手机暂停状态");
var mapper = new PointerMapper();
Check(mapper.Gyro(uint.MaxValue-5,1,1,1)==default &&
      mapper.Gyro(4,1,1,1)==(36,-36) && mapper.Gyro(400,1,1,1)==default, "角速度映射和断流");

var voice = new VoiceSession(sink);
Reply Input(params byte[] v) => voice.Accept(v);
Check(Input(0) == Reply.Ok && Input(0x1c,0,0) != Reply.Ok, "空文本片段");
Check(Input(0)==Reply.Ok && Input(0x14,0,0,0xe4)==Reply.Ok && sink.Text=="" &&
    Input(0x18,0,0,0xb8,0xad)==Reply.Ok && sink.Text=="中","分片中文原子输入");
Check(Input([0x1c,1,0,.. Encoding.UTF8.GetBytes("小鼠👩‍💻")])==Reply.Ok && sink.Text=="小鼠👩‍💻","纠错");
Check(Input(0x1c,1,0)==Reply.Ok && sink.Text=="小鼠","组合表情");
Check(Input(1)==Reply.Ok && Input(0x1c,1,0)==Reply.Rejected && sink.Text=="小鼠","不能自动删已封存内容");
Check(Input(0)==Reply.Ok && Input(7)==Reply.Ok && Input(3)==Reply.Ok && sink.Text=="","全选后删除");
Check(Input(4,12)==Reply.Ok && sink.Count==12 && Input(5,13)==Reply.Rejected,"长按上限");
Check(Input(0)==Reply.Ok && Input(0x1c,0,0,13)==Reply.Rejected,"禁止隐式发送");
Check(Input(0)==Reply.Ok && Input(0x1c,0,0,0xe4)==Reply.Rejected,"无效 UTF-8");
Check(Input(0)==Reply.Ok && Input(0x14,0,0,65)==Reply.Ok && Input(8)==Reply.Rejected,"未完分片不发送");
Check(Input(0)==Reply.Ok && Input(8)==Reply.Ok && Input(8)==Reply.Rejected && sink.Enters==1,"显式发送一次");
var chat = new Sink { CommitWhole=true, Text="桌面原文" };
var buffer = new VoiceSession(chat);
Reply Chat(params byte[] v) => buffer.Accept(v);
Check(Chat(0)==Reply.Ok && Chat([0x1c,0,0,..Encoding.UTF8.GetBytes("口述草稿")])==Reply.Ok &&
    Chat([0x1c,2,0,..Encoding.UTF8.GetBytes("定稿")])==Reply.Ok && chat.Writes==0 && chat.Text=="桌面原文",
    "自绘输入在内存合并预览，不在聊天框退格");
Check(Chat(1)==Reply.Ok && Chat(1)==Reply.Ok && chat.Writes==1 && chat.Text=="桌面原文口述定稿",
    "封段只输入一次");
Check(Chat(0x1c,0,0,65)==Reply.Ok && Chat(4)==Reply.Ok && chat.Text.EndsWith("A") &&
    Chat(0x1c,0,0,66)==Reply.Ok && Chat(8)==Reply.Ok && chat.Text.EndsWith("AB") && chat.Enters==1,
    "聊天键盘文本先于移动和发送");
Check(Chat(0)==Reply.Ok && Chat(0x1c,0,0,67)==Reply.Ok && Chat(0x1c,1,0)==Reply.Ok &&
    Chat(2)==Reply.Ok && chat.Text.EndsWith("AB") && chat.Writes==3, "取消听写不产生文字");
Check(Chat(0)==Reply.Ok && Chat(0x1c,0,0,68)==Reply.Ok,"新一轮聊天");
chat.FocusLost=true;
Check(Chat(8)==Reply.Moved && chat.Enters==1 && chat.Writes==3 && Chat(8)==Reply.Rejected, "焦点变化不写入也不发送");
chat.FocusLost=false;
Check(Chat(0)==Reply.Ok && Chat(0x1c,0,0,69)==Reply.Ok && Chat(2)==Reply.Ok &&
    chat.Writes==4 && chat.Text.EndsWith("ABE") && chat.Enters==1, "兼容旧手机完成，不重放丢弃内容");
ConnectionTests.Run(Check);
Console.WriteLine($"合计通过 {passed} 项检查");
