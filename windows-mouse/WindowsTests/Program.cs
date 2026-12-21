using System.Runtime.InteropServices;

namespace WearShifter;

internal static class Program
{
    [DllImport("user32.dll")] private static extern nint GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool SetForegroundWindow(nint window);
    [DllImport("user32.dll")] private static extern nint WindowFromPoint(Point point);
    private static int checks;
    private static void Check(bool value, string name)
    {
        if (!value) throw new Exception(name);
        Console.WriteLine("PASS " + name);
        checks++;
    }

    [STAThread]
    private static int Main(string[] args)
    {
        ApplicationConfiguration.Initialize();
        if (args is ["--external"]) return ExternalTextProbe.Run();
        if (args is ["--writer",var windowId,var mode]) return Task.Run(()=>ExternalTextProbe.Write(nint.Parse(windowId),mode)).GetAwaiter().GetResult();
        if (args is ["--tls",var java,var classpath])
        {
            var temp=Directory.CreateTempSubdirectory("WearShifterTest-");
            try
            {
                using var cert=Settings.Certificate(temp.FullName);
                LanInterop.Run(java,classpath,cert).GetAwaiter().GetResult();
                return 0;
            }
            finally { File.Delete(Path.Combine(temp.FullName,"receiver.bin")); temp.Delete(); }
        }
        if (args is ["--network"]) return Task.Run(()=>LanProbe.Run()).GetAwaiter().GetResult();
        if (args is ["--network",var address]) return Task.Run(()=>LanProbe.Run(address)).GetAwaiter().GetResult();
        if (args is [var arch]) return AppProbe.Run(arch);
        Console.WriteLine($"Windows {RuntimeInformation.ProcessArchitecture} / Bluetooth={PairedDevices.Available()} / phones={PairedDevices.List().Length}");
        if (PairedDevices.Available())
        {
            using var server = new Bluetooth();
            Check(true,"RFCOMM and SDP");
        }
        using var window = new Form { Text="WearShifter · 输入自检", StartPosition=FormStartPosition.Manual, Location=new Point(45,45),
            ClientSize=new Size(550,470), TopMost=true };
        var box = new TextBox { Text="原有文字", Bounds=new Rectangle(28,36,490,36) };
        var other = new TextBox { Bounds=new Rectangle(28,91,490,36) };
        var password = new TextBox { Bounds=new Rectangle(28,150,490,36), UseSystemPasswordChar=true };
        var locked = new TextBox { Bounds=new Rectangle(28,205,490,36), ReadOnly=true };
        var rich = new RichTextBox { Bounds=new Rectangle(28,265,490,75), Text="富文本" };
        var pad = new Button { Bounds=new Rectangle(28,354,490,90), Text="鼠标测试区" };
        int pressed=0, released=0, wheel=0;
        bool dragged=false;
        pad.MouseDown += (_,e)=>pressed|=(int)e.Button;
        pad.MouseUp += (_,e)=>released|=(int)e.Button;
        pad.MouseMove += (_,e)=>dragged|=e.Button==MouseButtons.Left;
        pad.MouseWheel += (_,e)=>wheel+=e.Delta;
        window.Controls.AddRange([box,other,password,locked,rich,pad]);
        int enter = 0, code = 1;
        box.KeyDown += (_,e)=>{ if (e.KeyCode==Keys.Enter) { enter++; e.SuppressKeyPress=true; } };
        var handle = window.Handle;
        var original = Cursor.Position;
        window.Shown += async (_,_) =>
        {
            window.Activate();
            SetForegroundWindow(handle);
            box.Focus();
            box.Select(box.TextLength,0);
            await Task.Delay(350);
            try
            {
                await Task.Run(() =>
                {
                    void Active()
                    {
                        if (GetForegroundWindow()!=handle) throw new Exception("Owned window does not have focus");
                    }
                    void Ui(Action action) { Active(); window.Invoke(action); }
                    string Value()
                    {
                        Thread.Sleep(60);
                        return (string)window.Invoke(()=>box.Text)!;
                    }
                    Active();
                    var target = new TextTarget(true);
                    var input = new WindowsInput();
                    Check(target.Begin(false)==Reply.Ok,"focus");
                    var inserted = target.Replace("","听写文字");
                    Check(inserted==Reply.Ok && Value()=="原有文字听写文字","insert "+inserted);
                    var fixedText = target.Replace("文字","成功");
                    Check(fixedText==Reply.Ok && Value()=="原有文字听写成功","correct "+fixedText);
                    Ui(()=>box.Select(0,0));
                    Check(target.Replace("成功","无效")==Reply.Moved && Value()=="原有文字听写成功","stale cursor");
                    Ui(()=>box.SelectAll());
                    Check(target.Key(VoiceOp.Backspace,1)==Reply.Ok && Value()=="","delete existing selection");
                    Check(target.Replace("","甲乙丙丁")==Reply.Ok,"insert again");
                    Check(target.Key(VoiceOp.Left,2)==Reply.Ok && target.Key(VoiceOp.Right,1)==Reply.Ok &&
                        target.Key(VoiceOp.Backspace,2)==Reply.Ok && Value()=="甲丁","repeat edit keys");
                    Check(target.Key(VoiceOp.SelectAll,1)==Reply.Ok && target.Key(VoiceOp.Backspace,1)==Reply.Ok && Value()=="","select all and clear");
                    Check(target.Key(VoiceOp.Send,1)==Reply.Ok && Value()=="" && enter==1,"single enter");
                    Ui(()=>other.Focus());
                    Check(target.Replace("","错误窗口")==Reply.Moved,"reject switched field");
                    Ui(()=>password.Focus());
                    Check(target.Begin(false)==Reply.Password,"password");
                    Ui(()=>locked.Focus());
                    Check(target.Begin(false)==Reply.Waiting,"read only");
                    Active();
                    Ui(()=>{ rich.Focus(); rich.Select(rich.TextLength,0); });
                    Thread.Sleep(100);
                    var begin = target.Begin(false);
                    Check(begin==Reply.Ok,"UI Automation focus " + begin);
                    var richText = target.Replace("","中文输入");
                    Check(richText==Reply.Ok && (string)window.Invoke(()=>rich.Text)! == "富文本中文输入","UI Automation insert " + richText);
                    var corrected = target.Replace("输入","修改");
                    Check(corrected==Reply.Ok && (string)window.Invoke(()=>rich.Text)! == "富文本中文修改","UI Automation revision " + corrected);
                    Active();
                    input.Center();
                    Thread.Sleep(80);
                    var center = Cursor.Position;
                    Check(Math.Abs(center.X-Screen.PrimaryScreen!.Bounds.Width/2)<2,"center");
                    Active();
                    input.Move(34,-18);
                    Thread.Sleep(80);
                    Check(Cursor.Position == new Point(center.X+34,center.Y-18),"relative motion");
                    var padHandle = (nint)window.Invoke(()=>pad.Handle)!;
                    Rectangle area=default;
                    Point destination=default;
                    Ui(()=>
                    {
                        pad.Focus();
                        area=pad.RectangleToScreen(pad.ClientRectangle);
                        // 防止系统浮层覆盖目标。只在命中自检按钮本身的位置开始拖动。
                        destination=new[] { .5, .25, .75 }.Select(f=>new Point(area.X+(int)(area.Width*f),area.Y+area.Height/2))
                            .FirstOrDefault(p=>WindowFromPoint(p)==padHandle && WindowFromPoint(new Point(p.X+14,p.Y+5))==padHandle);
                        if (destination==default) throw new Exception("测试区域被遮挡，已停止点击。");
                        Cursor.Position=destination;
                    });
                    void CheckPad()
                    {
                        Active();
                        if (WindowFromPoint(Cursor.Position)!=padHandle) throw new Exception($"Pointer outside owned test area, actual {Cursor.Position}, expected {destination}, inside bounds {area.Contains(Cursor.Position)}");
                    }
                    Thread.Sleep(80);
                    CheckPad();
                    input.Button(1,true);
                    try { Thread.Sleep(50); input.Move(14,5); Thread.Sleep(50); }
                    finally { input.Button(1,false); }
                    Thread.Sleep(50);
                    CheckPad();
                    input.Button(2,true);
                    input.Button(2,false);
                    Thread.Sleep(50);
                    CheckPad();
                    input.Scroll(120,0);
                    Thread.Sleep(100);
                    var both = (int)(MouseButtons.Left | MouseButtons.Right);
                    Check(pressed==both && released==both,"left and right clicks");
                    Check(dragged,"drag");
                    Check(wheel==120,"wheel");
                });
                code = 0;
                Console.WriteLine("TOTAL " + checks);
            }
            catch (Exception e) { Console.Error.WriteLine(e); }
            finally
            {
                if (GetForegroundWindow()==handle) Cursor.Position=original;
                window.Close();
            }
        };
        Application.Run(window);
        return code;
    }
}
