using System.Diagnostics;
using System.Runtime.InteropServices;
using static WearShifter.Theme;

namespace WearShifter;

internal sealed class MainForm : Form
{
    private readonly Settings settings = Settings.Load();
    private readonly NotifyIcon tray = new();
    private readonly ContextMenuStrip menu = new();
    private readonly ContextMenuStrip devices = new();
    private readonly ToolStripMenuItem pause = new();
    private readonly System.Windows.Forms.Timer tick = new() { Interval=750 };
    private readonly Icon catIcon = CatIcon();
    private readonly Bitmap cat = Character("cat.png",274), mouse = Character("mouse.png",150);
    private readonly Label status, hint, detail, usb, speed;
    private readonly KeyButton chat, choose, changeUsb, enable, secondary, networkTab, bluetoothTab, scan;
    private readonly Switch pointer, typing, startup;
    private readonly SpeedSlider slider;
    private Host? host;
    private string? displayedCode;
    private bool exiting, updating, hasRadio, looking, trayStart, initializedMode;
    private long lastTime, lastPackets;
    private Phone[] phones = [];

    [DllImport("dwmapi.dll")] private static extern int DwmSetWindowAttribute(nint w,int attribute,ref int value,int size);

    public MainForm(bool hidden, EventWaitHandle show)
    {
        SuspendLayout();
        AutoScaleMode = AutoScaleMode.Dpi;
        AutoScaleDimensions = new SizeF(96,96);
        Text = "灵匣鼠标 · WearShifter";
        BackColor = Graphite;
        ForeColor = Ink;
        ClientSize = new Size(492,612);
        StartPosition = FormStartPosition.CenterScreen;
        FormBorderStyle = FormBorderStyle.FixedSingle;
        MaximizeBox = false;
        Icon = catIcon;
        DoubleBuffered = true;
        trayStart = hidden && settings.Authorized;
        if (trayStart) { ShowInTaskbar = false; Opacity = 0; }

        LabelAt("灵匣鼠标",28,20,225,39,18,Ink,true,Graphite);
        status = LabelAt("正在检查蓝牙",29,64,245,26,11,Gold,true,Graphite);
        detail = LabelAt("",29,92,248,23,9,Muted,false,Graphite);
        networkTab = ButtonAt("局域网直连",39,146,125,33,()=>SwitchMode(true));
        bluetoothTab = ButtonAt("蓝牙连接",170,146,115,33,()=>SwitchMode(false));
        scan = ButtonAt("刷新",348,146,105,33,RefreshMode);
        choose = ButtonAt("选择已配对的手机",39,186,260,41,ChoosePhone,true);
        secondary = ButtonAt("打开蓝牙设置",306,186,147,41,Secondary);
        hint = LabelAt("",40,234,414,42,9,Muted);
        pointer = Toggle("允许控制鼠标",298,settings.Pointer,()=>UpdateInput());
        typing = Toggle("接收语音和键盘输入",344,settings.Typing,()=>UpdateInput());
        chat = ButtonAt("聊天兼容",260,348,128,33,ToggleChat);
        chat.BringToFront();
        LabelAt("指针速度",40,397,105,32,10,Ink);
        speed = LabelAt("",390,397,63,32,10,Gold,true);
        speed.TextAlign = ContentAlignment.MiddleRight;
        slider = new SpeedSlider { Bounds=new Rectangle(157,396,218,34), Speed=settings.Speed };
        slider.Changed += () =>
        {
            settings.Speed = slider.Speed;
            speed.Text = settings.Speed + "%";
            host?.Configure(settings);
        };
        slider.MouseUp += (_,_) => Save();
        slider.KeyUp += (_,_) => Save();
        speed.Text = settings.Speed + "%";
        Controls.Add(slider);
        startup = Toggle("登录 Windows 后在托盘启动",442,ReadStartup(),ChangeStartup);
        usb = LabelAt("",40,495,277,36,9,Muted);
        changeUsb = ButtonAt("",317,495,136,35,ChangeUsb);
        LabelAt("关闭窗口后继续在托盘运行",25,557,272,38,9,Muted,false,Graphite);
        enable = ButtonAt("暂停接收",313,554,158,41,()=>{ if (settings.LocalNetwork && !settings.Authorized) Hide(); else ToggleHost(); },true);

        menu.Items.Add("打开灵匣鼠标",null,(_,_)=>Reveal());
        menu.Items.Add(pause);
        pause.Click += (_,_)=>ToggleHost();
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出",null,(_,_)=>{ exiting=true; Close(); });
        tray.Icon = catIcon;
        tray.Text = "灵匣鼠标";
        tray.ContextMenuStrip = menu;
        tray.MouseClick += (_,e)=>{ if (e.Button==MouseButtons.Left) Reveal(); };
        tray.Visible = true;
        tick.Tick += (_,_) => { if (show.WaitOne(0)) Reveal(); RenderState(); };
        Shown += (_,_) =>
        {
            if (trayStart) { Hide(); trayStart=false; Opacity=1; ShowInTaskbar=true; }
            RefreshPhones(false);
            Restart();
            tick.Start();
        };
        ResumeLayout();
    }

    private Label LabelAt(string title,int x,int y,int w,int h,float size,Color color,bool bold=false,Color? bg=null)
    {
        var label = new Label { Bounds=new Rectangle(x,y,w,h), Text=title, Font=Theme.Font(size,bold),
            ForeColor=color, BackColor=bg ?? Surface, TextAlign=ContentAlignment.MiddleLeft, AutoEllipsis=true, UseMnemonic=false };
        Controls.Add(label);
        return label;
    }
    private KeyButton ButtonAt(string text,int x,int y,int w,int h,Action click,bool highlight=false)
    {
        var button = new KeyButton { Bounds=new Rectangle(x,y,w,h),Text=text,Highlight=highlight,BackColor=y>545?Graphite:Surface };
        button.Click += (_,_)=>click();
        Controls.Add(button);
        return button;
    }
    private Switch Toggle(string text,int top,bool initial,Action change)
    {
        var control = new Switch { Bounds=new Rectangle(40,top,413,41), Text=text, Checked=initial };
        control.CheckedChanged += (_,_)=>{if (!updating) change();};
        Controls.Add(control);
        return control;
    }

    protected override void OnPaint(PaintEventArgs e)
    {
        base.OnPaint(e);
        var g = e.Graphics;
        float scale = DeviceDpi/96f;
        g.ScaleTransform(scale,scale);
        g.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.AntiAlias;
        g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic;
        using var fill = new SolidBrush(Surface);
        using var line = new Pen(Color.FromArgb(52,59,69));
        using var phonesBox = Shape(new RectangleF(20,134,452,147),18);
        using var optionsBox = Shape(new RectangleF(20,291,452,251),18);
        g.FillPath(fill,phonesBox); g.FillPath(fill,optionsBox);
        g.DrawLine(line,42,390,450,390);
        g.DrawLine(line,42,489,450,489);
        g.DrawImage(mouse,281,62,71,47);
        g.DrawImage(cat,345,0,140,140);
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        int dark = 1;
        DwmSetWindowAttribute(Handle,20,ref dark,4);
    }

    private void Reveal()
    {
        Show();
        WindowState = FormWindowState.Normal;
        Activate();
        RefreshPhones(false);
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        if (WindowState==FormWindowState.Minimized && !exiting) Hide();
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!exiting && e.CloseReason==CloseReason.UserClosing)
        {
            e.Cancel=true;
            Hide();
            return;
        }
        base.OnFormClosing(e);
    }

    protected override void Dispose(bool disposing)
    {
        if (disposing)
        {
            exiting=true;
            tick.Dispose();
            host?.Dispose();
            tray.Visible=false;
            tray.Dispose();
            menu.Dispose();
            devices.Dispose();
            catIcon.Dispose();
            cat.Dispose();
            mouse.Dispose();
        }
        base.Dispose(disposing);
    }

    private async void RefreshPhones(bool retry)
    {
        if (looking || exiting) return;
        looking=true;
        try
        {
            var found = await Task.Run(()=> (Radio:PairedDevices.Available(), Phones:PairedDevices.List()));
            if (exiting) return;
            hasRadio = found.Radio;
            phones = found.Phones;
            if (!initializedMode && settings.Phone==0 && !hasRadio) settings.LocalNetwork=true;
            initializedMode=true;
            if (retry && !settings.LocalNetwork && host?.State.Connected!=true) Restart();
        }
        catch (Exception e) when (e is DllNotFoundException or EntryPointNotFoundException)
        { hasRadio=false; phones=[]; }
        finally { looking=false; }
        if (!exiting) RenderState();
    }

    private void SwitchMode(bool lan)
    {
        initializedMode=true;
        if (settings.LocalNetwork==lan) return;
        settings.LocalNetwork=lan;
        Restart();
        Save();
    }

    private void RefreshMode()
    {
        if (!settings.LocalNetwork) { RefreshPhones(true); return; }
        if (host?.Pairing==true) return;
        devices.Items.Clear();
        devices.Items.Add("自动选择网卡",null,(_,_)=>SelectAdapter(null));
        try
        {
            foreach (var entry in LanAdapter.List())
            {
                var address=entry.Address.ToString();
                var item=new ToolStripMenuItem(address) { Checked=address==settings.AdapterIp };
                item.Click+=(_,_)=>SelectAdapter(address);
                devices.Items.Add(item);
            }
        }
        catch (System.Net.NetworkInformation.NetworkInformationException) { Alert("未找到可用的网卡。"); return; }
        devices.Show(scan,new Point(0,scan.Height));
    }

    private void SelectAdapter(string? address)
    {
        settings.AdapterIp=address;
        Restart();
        Save();
    }

    private void ChoosePhone()
    {
        if (!settings.LocalNetwork) { ShowDevices(); return; }
        if (displayedCode!=null || host?.Code!=null) { host?.Answer(true,displayedCode); return; }
        if (host?.Pairing==true) { Restart(); return; }
        if (settings.NetworkKey!=null) { if (settings.PhoneIp==null) ShowAddresses(); else EnterPhone(); return; }
        settings.Enabled=true;
        Restart(true);
    }

    private void EnterPhone()
    {
        if (host?.Pairing==true) Restart();
        using var dialog=new Form
        {
            Text="连接手机", FormBorderStyle=FormBorderStyle.FixedDialog, StartPosition=FormStartPosition.CenterParent,
            ClientSize=new Size(412,225), AutoScaleDimensions=new SizeF(96,96), AutoScaleMode=AutoScaleMode.Dpi,
            BackColor=Graphite, ForeColor=Ink, ShowInTaskbar=false, MaximizeBox=false, MinimizeBox=false, Icon=catIcon
        };
        var info=new Label { Text="在手机「局域网直连」里点「由电脑连接」，再输入手机显示的 IP 地址。",
            Bounds=new Rectangle(22,16,372,53), Font=Theme.Font(10), ForeColor=Ink };
        var input=new TextBox { Bounds=new Rectangle(24,78,362,38), BackColor=Surface, ForeColor=Gold,
            Font=Theme.Font(14,true), MaxLength=15, Text=settings.PhoneIp ?? "", PlaceholderText="192.168.1.10", AccessibleName="手机 IP" };
        var comment=new Label { ForeColor=Muted, Font=Theme.Font(9), Bounds=new Rectangle(22,124,370,30),
            Text="手机与电脑需要在同一局域网。" };
        var cancel=new KeyButton { Bounds=new Rectangle(125,163,120,40), Text="取消", DialogResult=DialogResult.Cancel,BackColor=Graphite };
        var connect=new KeyButton { Bounds=new Rectangle(254,163,132,40), Text="连接手机", Highlight=true, BackColor=Graphite };
        string? confirmed=null;
        connect.Click+=(_,_)=>
        {
            var ip=input.Text.Trim();
            if (!System.Net.IPAddress.TryParse(ip,out var parsed) || parsed.ToString()!=ip ||
                parsed.AddressFamily!=System.Net.Sockets.AddressFamily.InterNetwork)
            { comment.Text="请填写完整的 IPv4 地址。"; return; }
            try
            {
                if (!LanAdapter.List().Any(adapter=>adapter.Accepts(parsed)))
                { comment.Text="不在同一网段，请核对手机 Wi-Fi 和 IP。"; return; }
            }
            catch (System.Net.NetworkInformation.NetworkInformationException) { comment.Text="暂时无法读取网卡，请检查网络。"; return; }
            confirmed=ip;
            dialog.DialogResult=DialogResult.OK;
        };
        dialog.Controls.AddRange([info,input,comment,cancel,connect]);
        dialog.AcceptButton=connect;
        dialog.CancelButton=cancel;
        if (dialog.ShowDialog(this)!=DialogResult.OK || confirmed==null) return;
        settings.Enabled=true;
        if (settings.NetworkKey==null) Restart(true,confirmed);
        else { settings.PhoneIp=confirmed; Restart(); Save(); }
    }

    private void ShowAddresses()
    {
        try
        {
            var list=LanAdapter.List();
            Alert(list.Length==0 ? "请先连接网线或 Wi-Fi。" :
                "本机局域网地址\n"+string.Join("\n",list.Select(a=>a.Address))+"\n\n可通过「选择网卡」更改连接地址。");
        }
        catch (System.Net.NetworkInformation.NetworkInformationException) { Alert("暂时无法读取本机地址。"); }
    }

    private void Secondary()
    {
        if (!settings.LocalNetwork) { OpenPairing(); return; }
        if (host?.Code!=null || displayedCode!=null) { host?.Answer(false); Restart(); return; }
        if (settings.NetworkKey==null) { EnterPhone(); return; }
        if (MessageBox.Show(this,"取消当前局域网手机的授权？下次连接需要重新核对配对码。",Text,
            MessageBoxButtons.OKCancel,MessageBoxIcon.Question)!=DialogResult.OK) return;
        settings.NetworkKey=null;
        settings.PhoneIp=null;
        Restart();
        Save();
    }

    private void OpenPairing()
    {
        try { Process.Start(new ProcessStartInfo("ms-settings:bluetooth") { UseShellExecute=true }); }
        catch (System.ComponentModel.Win32Exception) { Alert("请在系统设置中打开「蓝牙和设备」。"); }
    }

    private void ShowDevices()
    {
        devices.Items.Clear();
        foreach (var phone in phones)
        {
            var item = new ToolStripMenuItem(phone.ToString().Replace("&","&&")) { Checked=settings.Phone==phone.Address };
            item.Click += (_,_) =>
            {
                if (settings.Phone==phone.Address) return;
                string description = $"允许「{phone}」连接这台电脑？\n\n连接后，手机将可以使用下方已开启的功能。";
                if (MessageBox.Show(this,description,Text,MessageBoxButtons.OKCancel,MessageBoxIcon.Question)!=DialogResult.OK) return;
                settings.Phone=phone.Address;
                settings.Enabled=true;
                Restart();
                Save();
            };
            devices.Items.Add(item);
        }
        if (phones.Length==0)
            devices.Items.Add("去 Windows 蓝牙设置配对",null,(_,_)=>OpenPairing());
        if (settings.Phone!=0)
        {
            devices.Items.Add(new ToolStripSeparator());
            devices.Items.Add("取消当前手机授权",null,(_,_)=>{settings.Phone=0; Restart(); Save();});
        }
        devices.Show(choose,new Point(0,choose.Height));
    }

    private void ToggleChat()
    {
        if (host == null || !settings.Typing) return;
        host.ChatMode = !host.ChatMode;
        RenderState();
        if (host.ChatMode) hint.Text = "已开启聊天兼容。请重新点击微信或 QQ 输入框，再用手机输入。";
    }

    private void UpdateInput()
    {
        settings.Pointer=pointer.Checked;
        settings.Typing=typing.Checked;
        if (!settings.Typing && host!=null) host.ChatMode=false;
        host?.Configure(settings);
        Save();
        RenderState();
    }

    private void ToggleHost()
    {
        if (!settings.Authorized)
        {
            Reveal();
            if (host?.Pairing==true) Restart(); else ChoosePhone();
            return;
        }
        settings.Enabled=!settings.Enabled;
        Restart();
        Save();
    }

    private void ChangeUsb()
    {
        if (settings.AdbPath!=null) settings.AdbPath=null;
        else
        {
            using var picker = new OpenFileDialog { Title="选择 Android 平台工具中的 adb.exe", Filter="Android 调试桥|adb.exe",
                FileName="adb.exe", CheckFileExists=true, RestoreDirectory=true };
            var sdk = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"Android","Sdk","platform-tools");
            if (Directory.Exists(sdk)) picker.InitialDirectory=sdk;
            if (picker.ShowDialog(this)!=DialogResult.OK) return;
            if (!Path.GetFileName(picker.FileName).Equals("adb.exe",StringComparison.OrdinalIgnoreCase)) { Alert("请选择 adb.exe。"); return; }
            settings.AdbPath=picker.FileName;
        }
        Restart();
        Save();
    }

    private static bool ReadStartup()
    {
        try { return Settings.Startup; }
        catch (Exception e) when (e is UnauthorizedAccessException or System.Security.SecurityException or IOException) { return false; }
    }
    private void ChangeStartup()
    {
        try { Settings.Startup=startup.Checked; }
        catch (Exception e) when (e is UnauthorizedAccessException or System.Security.SecurityException or IOException)
        {
            updating=true;
            startup.Checked=ReadStartup();
            updating=false;
            Alert("Windows 未允许更改登录启动设置。");
        }
    }

    private void Save()
    {
        try { settings.Save(); }
        catch (Exception e) when (e is UnauthorizedAccessException or IOException)
        { Alert("本次设置已生效，但未能保存。请检查当前用户的本地应用目录。"); }
    }
    private void Alert(string message) => MessageBox.Show(this,message,Text,MessageBoxButtons.OK,MessageBoxIcon.Information);

    private void Restart(bool pairing=false,string? connectTo=null)
    {
        host?.Dispose();
        host = null;
        if (settings.Enabled && (settings.Authorized || pairing))
        {
            host = new Host(settings.Phone,settings.AdbPath,settings.LocalNetwork,settings.NetworkKey,settings.AdapterIp,pairing ? connectTo : settings.PhoneIp);
            host.Start(settings);
        }
        lastPackets=0;
        lastTime=Environment.TickCount64;
        RenderState();
    }

    private void RenderState()
    {
        var now = Environment.TickCount64;
        bool network=settings.LocalNetwork;
        if (network && host?.NetworkKey is string key && key!=settings.NetworkKey)
        {
            settings.NetworkKey=key;
            settings.PhoneIp=host.PhoneIp;
            Save();
        }
        if (host?.Pairing==true && now>=host.Until) { Restart(); return; }
        if (networkTab.Highlight!=network || bluetoothTab.Highlight==network)
        {
            networkTab.Highlight=network;
            bluetoothTab.Highlight=!network;
            networkTab.Invalidate();
            bluetoothTab.Invalidate();
        }
        var state = host?.State ?? default;
        var approved = phones.FirstOrDefault(p=>p.Address==settings.Phone);
        bool assigned=settings.Authorized;
        bool pairing=host?.Pairing==true;
        displayedCode=host?.Code;
        scan.Text=network ? "选择网卡" : "刷新";
        scan.Enabled=!pairing;
        choose.Text=network ? displayedCode!=null ? $"一致，允许  ·  {displayedCode}" :
            pairing ? $"取消配对  ·  {(host!.Until-now+999)/1000} 秒" :
            assigned ? settings.PhoneIp!=null ? "已授权  ·  更改手机 IP" : "已授权  ·  查看本机 IP" : "开始配对" :
            approved?.ToString() ?? (assigned ? $"已授权 · {settings.Phone & 65535:X4}" : "选择已配对的手机");
        secondary.Text=!network ? "打开蓝牙设置" : displayedCode!=null ? "拒绝" :
            assigned ? "取消授权" : "输入手机 IP";
        long rate = (long)Math.Round(1000d*Math.Max(0,state.Packets-lastPackets)/Math.Max(1,now-lastTime));
        lastPackets=state.Packets;
        lastTime=now;
        string title = state.Connected ? "已连接 · "+state.Channel : assigned && !settings.Enabled ? "接收已暂停" :
            displayedCode!=null ? "请核对手机配对码" : host?.Status ?? (network ? "局域网 · 无需蓝牙" :
            looking ? "正在检查蓝牙" : !hasRadio ? "未检测到蓝牙适配器" : "请先授权手机");
        status.Text=title;
        tray.Text="灵匣鼠标 · "+title;
        detail.Text = state.Connected ? (state.Running ? $"控制中    {rate} 次/秒" : "已就绪") :
            network ? host?.LocalAddress ?? "Windows 接收端   /   1.1.1" : "Windows 接收端   /   1.1.1";
        hint.Text = !assigned ? "先在系统蓝牙设置中配对手机，再点「刷新」选择要授权的手机。" :
            !settings.Enabled ? "接收已暂停。重新开启后，只有你授权的手机可以连接。" :
            state.Connected ? "听写由手机本地识别。请先在电脑上点选要输入文字的位置。" :
            $"在手机「专用方式」里选择这台电脑  ·  {Environment.MachineName}";
        if (network)
        {
            hint.Text=displayedCode!=null ? "确认电脑和手机的六位码一致后，在两端点允许。" :
                pairing && host?.PhoneIp!=null ? $"正在连接 {host.PhoneIp}。请在手机上保持「由电脑连接」页面。" :
                pairing ? host?.ManualOnly==true ? "请在手机上手动输入上方显示的本机 IP 地址。" :
                "手机点左上角 → 局域网直连，选择本机或输入上方 IP。" :
                !assigned ? "电脑可接网线，手机连同一路由器的 Wi-Fi。搜不到电脑时，手机点「由电脑连接」，这里点「输入手机 IP」。" :
                !settings.Enabled ? "接收已暂停。恢复后只有已授权的手机可以连接。" :
                state.Connected ? "已通过局域网加密连接。语音由手机识别，文字写入当前输入框。" :
                settings.PhoneIp!=null ? $"等待手机 {settings.PhoneIp}，手机换地址后请点「更改手机 IP」。" :
                "等待已授权手机。若电脑地址发生变化，请在手机上重新搜索。";
        }
        chat.Enabled = assigned && settings.Typing && host != null;
        chat.Highlight = host?.ChatMode == true;
        chat.Text = chat.Highlight ? "聊天兼容 · 开" : "聊天兼容";
        if (state.Connected && host?.InputHint is string notice) hint.Text=notice;
        else if (state.Connected && chat.Highlight) hint.Text="聊天兼容已开。先点微信或 QQ 输入框，再打字或说话。发送键会按一次回车。";
        usb.Text=settings.AdbPath == null ? network ? "局域网加密连接  ·  无需蓝牙" :
            "无线优先 Wi-Fi，蓝牙补偿" : "已启用 USB 优先，断线后切回无线";
        changeUsb.Text=settings.AdbPath==null ? "配置 USB 加速" : "关闭 USB 加速";
        enable.Text=network && !assigned ? "收起到托盘" : !assigned ? "选择手机" : settings.Enabled ? "暂停接收" : "恢复接收";
        pause.Text=network && !assigned ? pairing ? "取消配对" : "开始配对" : enable.Text;
    }
}
