using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;

namespace WearShifter;

// 输入框在另一个进程。只能在本次测试创建的窗口有焦点时发送无害的预设文本。
internal static class ExternalTextProbe
{
    [DllImport("user32.dll")] private static extern nint GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(nint window);
    [DllImport("user32.dll",CharSet=CharSet.Unicode)] private static extern int GetWindowTextW(nint window, StringBuilder title, int len);
    internal static int Write(nint window, string mode)
    {
        bool Ready()
        {
            var title=new StringBuilder(80);
            GetWindowTextW(window,title,title.Capacity);
            return window==GetForegroundWindow() && title.ToString()=="WearShifter · 文字跨进程自检";
        }
        bool manual=mode=="chat";
        var target = new TextTarget(chatMode: () => manual);
        var receiver = new Receiver(new Sink(),target);
        receiver.Configure(true,true,1);
        ushort seq = Frame.WifiHello;
        receiver.Receive(new Frame(Kind.Event,[1,3,(byte)(seq & 255),(byte)(seq>>8),0,0,0,0,6]),Environment.TickCount64);

        Reply Op(byte[] op)
        {
            if (!Ready()) throw new Exception("测试框失去焦点");
            seq++;
            var input = new Frame(Kind.Event,[1,7,(byte)(seq & 255),(byte)(seq>>8),0,0,0,0,..op]);
            var reply=(Reply)receiver.Receive(input,Environment.TickCount64)!.Value.Payload[2];
            Console.WriteLine("command "+op[0]+" result "+reply);
            return reply;
        }
        var result=Op([0]);
        for (var i=0; i<4 && result==Reply.Waiting;i++) {Thread.Sleep(160);result=Op([6]);}
        if (mode=="blocked") return result==Reply.Waiting ? 0 : 6;
        if (result!=Reply.Ok) return 1;
        if (Op([0x1c,0,0,..Encoding.UTF8.GetBytes("测试语音")])!=Reply.Ok) return 2;
        if (Op([0x1c,2,0,..Encoding.UTF8.GetBytes("输入")])!=Reply.Ok) return 3;
        if (Op([1])!=Reply.Ok) return 4;
        if (Op([0x1c,0,0,..Encoding.UTF8.GetBytes("键盘")])!=Reply.Ok || Op([1])!=Reply.Ok) return 5;
        return Op([2])==Reply.Ok ? 0 : 6;
    }
    // 自绘编辑控件：有真实的系统插入光标，可接收 WM_CHAR，不提供 UIA TextPattern。
    private sealed class CustomEditor(bool caret = true) : Control
    {
        [DllImport("user32.dll")] private static extern bool CreateCaret(nint owner,nint bitmap,int width,int height);
        [DllImport("user32.dll")] private static extern bool ShowCaret(nint owner);
        [DllImport("user32.dll")] private static extern bool DestroyCaret();
        protected override void OnGotFocus(EventArgs e)
        {
            base.OnGotFocus(e);
            if (!caret) return;
            CreateCaret(Handle,0,2,18);
            ShowCaret(Handle);
        }
        protected override void OnLostFocus(EventArgs e) { if (caret) DestroyCaret(); base.OnLostFocus(e); }
        protected override void OnKeyPress(KeyPressEventArgs e)
        {
            if (e.KeyChar == 8) Text=Text.Length>0? Text[..^1] : Text;
            else if (!char.IsControl(e.KeyChar)) Text+=e.KeyChar;
            e.Handled=true;
            Invalidate();
        }
        protected override void OnPaint(PaintEventArgs e) => TextRenderer.DrawText(e.Graphics,Text,Font,ClientRectangle,Color.Black);
    }

    internal static int Run()
    {
        using var form = new Form { Text="WearShifter · 文字跨进程自检", Width=560, Height=440, TopMost=true };
        var plain = new TextBox { Bounds=new Rectangle(20,20,485,40), Text="前文" };
        var rich = new RichTextBox { Bounds=new Rectangle(20,90,485,110), Text="富文本" };
        var custom = new CustomEditor { Bounds=new Rectangle(20,225,485,60), Text="自绘输入",
            AccessibleRole=AccessibleRole.Document, BackColor=Color.White, TabStop=true };
        var opaque = new CustomEditor(false) { Bounds=new Rectangle(20,300,485,60), Text="兼容输入",
            AccessibleRole=AccessibleRole.Pane, BackColor=Color.White, TabStop=true };
        form.Controls.AddRange([plain,rich,custom,opaque]);
        int code = 1;
        form.Shown += async (_,_) =>
        {
            try
            {
                foreach (var (box, mode) in new (Control,string)[] {
                    (plain,"native"),(rich,"rich"),(custom,"caret"),(opaque,"blocked"),(opaque,"chat") })
                {
                    form.Activate();
                    SetForegroundWindow(form.Handle);
                    box.Focus();
                    if (box is TextBoxBase text) text.Select(text.TextLength,0);
                    var before=box.Text;
                    await Task.Delay(180);
                    Console.WriteLine("External "+box.GetType().Name+" "+mode);
                    using var writer=Process.Start(new ProcessStartInfo(Environment.ProcessPath!,
                        $"--writer {form.Handle} {mode}") { UseShellExecute=false, CreateNoWindow=true, RedirectStandardOutput=true })!;
                    var output = writer.StandardOutput.ReadToEndAsync();
                    await writer.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(20));
                    Console.WriteLine(await output);
                    await Task.Delay(70);
                    var expected = mode=="blocked" ? before : before+"测试输入键盘";
                    if (writer.ExitCode!=0 || box.Text!=expected)
                        throw new Exception($"跨进程写入失败 {writer.ExitCode} chars={box.Text.Length}");
                    Console.WriteLine("PASS external "+box.GetType().Name+" "+mode);
                }
                code=0;
            }
            catch (Exception ex) { Console.WriteLine(ex); }
            finally { form.Close(); }
        };
        Application.Run(form);
        return code;
    }
}
