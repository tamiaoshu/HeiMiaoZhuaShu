using System.Diagnostics;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using WearShifter;

internal static class LanInterop
{
    public static async Task Run(string java,string classpath,System.Security.Cryptography.X509Certificates.X509Certificate2? windows=null)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(35));
        var token = timeout.Token;
        using var server = new TcpListener(IPAddress.Loopback,0);
        server.Start();
        using var certificate=windows ?? LanProtocol.NewCertificate();
        var launch = new ProcessStartInfo(java) { UseShellExecute=false, RedirectStandardInput=true, RedirectStandardOutput=true };
        foreach (var arg in new[] { "-cp",classpath,"local.wearshifter.core.LanProbe",((IPEndPoint)server.LocalEndpoint).Port.ToString() })
            launch.ArgumentList.Add(arg);
        using var phone = System.Diagnostics.Process.Start(launch)!;
        try
        {
            string? trusted = null;
            for (int test=0; test<6; test++)
            {
                using var client=await server.AcceptTcpClientAsync(token);
                using var stream=new SslStream(client.GetStream());
                async Task<bool> Match(string code,CancellationToken ct)
                {
                    if (test==4) return true;
                    if (await phone.StandardOutput.ReadLineAsync(ct)!=code) throw new Exception("两端配对码不一致");
                    await phone.StandardInput.WriteLineAsync("match");
                    return test!=5;
                }

                string key;
                try
                {
                    key = await LanProtocol.Authenticate(stream,certificate,test>=4 ? null : trusted,
                        test is 0 or >=4 ? Match : null,token);
                }
                catch (Exception e) when (test>=2 && e is AuthenticationException or IOException or OperationCanceledException)
                {
                    Console.WriteLine($"拒绝未授权会话 {test-1} / 4");
                    continue;
                }
                if (test>=2) throw new Exception("错误接受未授权连接");
                trusted=key;
                var desktop=new Sink { CommitWhole = test==1 };
                var writtenOnRelease=false;
                var receiver = new Receiver(desktop,desktop)
                {
                    TextFeedback=(op,reply) => {
                        if (op==VoiceOp.Seal && reply==Reply.Ok)
                            writtenOnRelease = desktop.Writes==1 && desktop.Enters==0 &&
                                desktop.Text==string.Concat(Enumerable.Repeat("手机直连台式机",4));
                    }
                };
                using var peer=new Peer(stream,receiver,lan:true);
                peer.Configure(true,true,1);
                peer.Run();
                if (!writtenOnRelease || desktop.Writes!=1 || desktop.Presses!=1 || desktop.Down || desktop.Enters!=1 || desktop.Text!=string.Concat(Enumerable.Repeat("手机直连台式机",4)))
                    throw new Exception("接收内容与原始操作不一致");
                Console.WriteLine(test==0 ? "首次配对、点击、中文分片和回车通过" : "重连、自绘聊天框松手写入、手动回车通过");
            }
            await phone.WaitForExitAsync(token);
            if (phone.ExitCode!=0 || await phone.StandardOutput.ReadLineAsync(token)!="done")
                throw new Exception("手机测试程序失败");
        }
        finally { if (!phone.HasExited) phone.Kill(); }
    }
}
