using System.ComponentModel;
using System.Net.Sockets;
using System.Net.NetworkInformation;
using System.Security.Cryptography;

namespace WearShifter;

/// <summary>用户明确选择手机之后才发布服务。暂停、取消授权或切换手机立即终止旧会话。</summary>
internal sealed class Host(ulong allowed, string? adb, bool lan = false, string? pinned = null, string? adapterIp = null, string? phoneIp = null) : IDisposable
{
    private readonly object gate = new();
    private Bluetooth? listener;
    private Peer? peer;
    private bool stopped, pointer, voice;
    private double speed;
    private readonly CancellationTokenSource cancellation = new();
    private TaskCompletionSource<bool>? pending;
    public volatile string Status = lan ? "正在打开局域网" : "正在打开蓝牙";
    public volatile string? NetworkKey = pinned;
    public string? PhoneIp { get; } = phoneIp;
    public volatile string? Code;
    public volatile string? LocalAddress;
    public volatile bool ManualOnly;
    public volatile bool ChatMode;
    private volatile string? inputHint;
    private long hintUntil;
    public string? InputHint => Environment.TickCount64 < Interlocked.Read(ref hintUntil) ? inputHint : null;
    private void Feedback(VoiceOp operation, Reply reply, bool whole)
    {
        // 只记录处理结果，不保留输入内容或聊天窗口名称。
        inputHint = reply switch
        {
            Reply.Waiting or Reply.NoFocus => "请先点聊天输入框。若仍未识别，可开启「聊天兼容」后再点输入框。",
            Reply.Disabled => "请打开「接收语音和键盘输入」。",
            Reply.Password => "密码框不接收远程输入。",
            Reply.Permission => "无法向该窗口输入，请先在普通权限的应用里测试。",
            Reply.Moved or Reply.Selection => "输入位置已改变，已停止本次写入。请重新点输入框。",
            Reply.Unconfirmed => "无法确认写入结果，未重复输入。可试试「聊天兼容」。",
            Reply.Ok when whole && operation is VoiceOp.Single or VoiceOp.Last => "已收到文字，等待手机确认。旧版手机请点「完成」写入。",
            Reply.Ok when operation is VoiceOp.Seal or VoiceOp.End or VoiceOp.Send => "已处理手机输入，请在聊天框中核对。",
            Reply.Ok => null,
            _ => "输入中断，请重新点一下聊天输入框。"
        };
        Interlocked.Exchange(ref hintUntil, Environment.TickCount64+12000);
    }
    public bool Pairing => lan && NetworkKey == null;
    public long Until { get; } = Environment.TickCount64+(long)LanProtocol.PairingWindow.TotalMilliseconds;
    public void Answer(bool accept,string? displayed=null)
    {
        lock (gate) if (!accept || displayed!=null && displayed==Code) pending?.TrySetResult(accept);
    }

    private async Task<bool> Confirm(string code,CancellationToken token)
    {
        var result = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        lock (gate)
        {
            if (stopped || Environment.TickCount64>=Until) return false;
            pending=result;
            Code=code;
        }
        try { return await result.Task.WaitAsync(token); }
        finally { lock (gate) { Code=null; pending=null; } }
    }
    public LinkState State => Volatile.Read(ref peer)?.State ?? default;

    public void Start(Settings settings)
    {
        Configure(settings);
        if (lan) _ = Task.Run(RunLan);
        else _ = Task.Run(Run);
    }

    public void Configure(Settings settings)
    {
        lock (gate)
        {
            pointer = settings.Pointer;
            voice = settings.Typing;
            speed = settings.Speed/100d;
            peer?.Configure(pointer,voice,speed);
        }
    }

    private void Connected(Stream stream)
    {
        var target = new TextTarget(chatMode: () => ChatMode);
        var receiver = new Receiver(new WindowsInput(),target)
        {
            TextFeedback = (op,reply) => Feedback(op,reply,target.CommitWhole)
        };
        inputHint = null;
        using var link = new Peer(stream,receiver,adb==null ? null : new UsbCable(adb), lan);
        lock (gate)
        {
            if (stopped) return;
            peer = link;
            link.Configure(pointer,voice,speed);
        }
        Status = "正在确认连接";
        try { link.Run(); }
        finally { lock (gate) { peer=null; Status="等待手机连接"; } }
    }

    private async Task RunLan()
    {
        var token=cancellation.Token;
        while (!token.IsCancellationRequested)
        {
            try
            {
                var adapters=LanAdapter.List();
                var selected=adapters.FirstOrDefault(a=>a.Address.ToString()==adapterIp);
                if (selected==default) selected=adapters.FirstOrDefault();
                System.Net.IPAddress? remote=null;
                if (PhoneIp!=null && !System.Net.IPAddress.TryParse(PhoneIp,out remote))
                {
                    Status="请重新输入手机 IP";
                    return;
                }
                if (remote!=null) selected=adapters.FirstOrDefault(a=>a.Accepts(remote));
                if (selected==default) { Status=remote!=null ? "请核对手机 IP 和网段" : "请连接网线或 Wi-Fi"; LocalAddress=null; }
                else
                {
                    using var certificate=Settings.Certificate();
                    var server=new LanServer(selected,certificate,NetworkKey,remote);
                    using var network=CancellationTokenSource.CreateLinkedTokenSource(token);
                    // 网线重插或 DHCP 更换地址时，重建监听并让手机重新校验身份。
                    using var check=new System.Threading.Timer(_ =>
                    {
                        try { if (!LanAdapter.List().Contains(selected)) network.Cancel(); }
                        catch (Exception e) when (e is ObjectDisposedException or NetworkInformationException) { }
                    },null,3000,3000);
                    await server.Run(Connected,Confirm,key=>NetworkKey=key,automatic=>
                    {
                        LocalAddress=selected.Address.ToString();
                        ManualOnly=!automatic;
                        Status=remote!=null ? "正在连接手机" : Pairing ? "等待配对" : "等待手机连接";
                    },network.Token);
                }
            }
            catch (OperationCanceledException) { if (token.IsCancellationRequested) return; }
            catch (SocketException e) { Status=$"局域网不可用 · {e.NativeErrorCode}"; }
            catch (CryptographicException) { Status="无法读取本机证书"; }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException or NetworkInformationException or InvalidOperationException)
            { Status="局域网连接中断"; }
            LocalAddress=null;
            try { await Task.Delay(2500,token); }
            catch (OperationCanceledException) { return; }
        }
    }

    private async Task Run()
    {
        var token = cancellation.Token;
        while (!token.IsCancellationRequested)
        {
            try
            {
                if (!PairedDevices.Available()) Status = "请开启电脑蓝牙";
                else if (!PairedDevices.List().Any(p=>p.Address==allowed)) Status = "请重新配对手机";
                else
                {
                    using var server = new Bluetooth();
                    lock (gate)
                    {
                        if (stopped) return;
                        listener = server;
                    }
                    while (!token.IsCancellationRequested)
                    {
                        Status = "等待手机连接";
                        using var stream = server.Accept(allowed);
                        Connected(stream);
                    }
                }
            }
            catch (Win32Exception e) { Status = $"蓝牙暂不可用 · {e.NativeErrorCode}"; }
            catch (Exception e) when (e is IOException or ObjectDisposedException or InvalidOperationException)
            { Status = "连接中断，正在重试"; }
            finally { lock (gate) listener = null; }
            try { await Task.Delay(3200,token); }
            catch (OperationCanceledException) { return; }
        }
    }

    public void Dispose()
    {
        lock (gate)
        {
            if (stopped) return;
            stopped = true;
            cancellation.Cancel();
            peer?.Dispose();
            listener?.Dispose();
        }
    }
}
