namespace WearShifter;

internal static class LanProbe
{
    // 只记录测试事件，不调用系统输入接口。两端用临时测试目录比对一次性的测试码。
    private sealed class Desktop : IDesktop,ITextTarget
    {
        public int Clicks, Sends;
        public string Content="";
        public void Move(int x,int y) { }
        public void Button(int button,bool pressed) { if (pressed) Clicks++; }
        public void Scroll(int x,int y) { }
        public void Action(int action) { }
        public void Center() { }
        public Reply Begin(bool recheck) => Reply.Ok;
        public Reply Replace(string suffix,string text) { Content+=text; return Reply.Ok; }
        public Reply Key(VoiceOp op,int count) { if (op==VoiceOp.Send) Sends++; return Reply.Ok; }
        public void End() { }
    }

    internal static async Task<int> Run(string? phone = null)
    {
        System.Diagnostics.Trace.Listeners.Add(new System.Diagnostics.ConsoleTraceListener());
        System.Diagnostics.Trace.AutoFlush=true;
        var folder=Directory.CreateTempSubdirectory("WearShifterLan-");
        var comparison=Path.Join(AppContext.BaseDirectory,"compare.test");
        var ready=Path.Join(AppContext.BaseDirectory,"ready.test");
        using var stopped=new CancellationTokenSource(TimeSpan.FromSeconds(25));
        int sessions=0;
        try
        {
            using var first=Settings.Certificate(folder.FullName);
            using var cert=Settings.Certificate(folder.FullName);
            if (!first.RawData.SequenceEqual(cert.RawData) || !cert.HasPrivateKey) return 2;
            Console.WriteLine("PASS Windows protected identity");
            var adapter=LanAdapter.List().First(a=>a.Gateway);
            Console.WriteLine($"Mask {adapter.Mask:X8} / adapter {adapter.Address}");
            var server=new LanServer(adapter,cert,null,phone==null ? null : System.Net.IPAddress.Parse(phone));
            await server.Run(stream=>
            {
                var sink=new Desktop();
                using var peer=new Peer(stream,new Receiver(sink,sink),lan:true);
                peer.Configure(true,true,1);
                peer.Run();
                if (sink.Clicks!=1 || sink.Sends!=1 || sink.Content!=string.Concat(Enumerable.Repeat("手机直连台式机",4)))
                    throw new Exception("输入内容验证失败");
                Console.WriteLine("PASS network session "+ ++sessions);
                if (sessions==2) stopped.Cancel();
            }, async (code,ct)=>
            {
                while (!File.Exists(comparison)) await Task.Delay(30,ct);
                return await File.ReadAllTextAsync(comparison,ct)==code;
            }, _=>Console.WriteLine("PASS code"), udp=>
            {
                Console.WriteLine("Windows listener "+adapter.Address+" discovery="+udp);
                File.WriteAllText(ready,adapter.Address.ToString());
            },stopped.Token);
        }
        catch (OperationCanceledException) { }
        finally
        {
            File.Delete(comparison);
            File.Delete(ready);
            File.Delete(Path.Join(folder.FullName,"receiver.bin"));
            folder.Delete();
        }
        return sessions==2 ? 0 : 3;
    }
}
