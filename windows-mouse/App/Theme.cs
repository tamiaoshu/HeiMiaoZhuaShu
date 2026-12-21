using System.Drawing.Drawing2D;
using System.Reflection;
using System.Runtime.InteropServices;

namespace WearShifter;

internal static class Theme
{
    public static readonly Color Graphite = Color.FromArgb(26,30,37), Surface = Color.FromArgb(36,41,49),
        Ink = Color.FromArgb(241,243,246), Muted = Color.FromArgb(173,183,195), Gold = Color.FromArgb(247,199,102),
        Key = Color.FromArgb(56,63,73), Dark = Color.FromArgb(40,33,22);
    public static Font Font(float points, bool bold=false) => new("Microsoft YaHei UI",points,bold ? FontStyle.Bold : FontStyle.Regular);
    public static GraphicsPath Shape(RectangleF box,float r)
    {
        var path = new GraphicsPath();
        path.AddRoundedRectangle(box,new SizeF(r,r));
        return path;
    }

    public static Bitmap Character(string name, int width)
    {
        using var source = Assembly.GetExecutingAssembly().GetManifestResourceStream(name)!;
        using var image = new Bitmap(source);
        var src = name == "cat.png" ? new Rectangle(image.Width/2,image.Height/2,image.Width/2,image.Height/2) :
            new Rectangle(0,0,image.Width,image.Height);
        var result = new Bitmap(width,width*src.Height/src.Width);
        using var g = Graphics.FromImage(result);
        g.InterpolationMode = InterpolationMode.HighQualityBicubic;
        g.DrawImage(image,new Rectangle(Point.Empty,result.Size),src,GraphicsUnit.Pixel);
        return result;
    }

    [DllImport("user32.dll")] private static extern bool DestroyIcon(nint icon);
    public static Icon CatIcon()
    {
        using var image = Character("cat.png",48);
        var handle = image.GetHicon();
        try { return (Icon)Icon.FromHandle(handle).Clone(); }
        finally { DestroyIcon(handle); }
    }
}

internal sealed class KeyButton : Button
{
    [System.ComponentModel.DefaultValue(false)]
    public bool Highlight { get; set; }
    public KeyButton()
    {
        FlatStyle = FlatStyle.Flat;
        FlatAppearance.BorderSize = 0;
        UseVisualStyleBackColor = false;
        Cursor = Cursors.Hand;
        DoubleBuffered = true;
        Font = Theme.Font(9,true);
    }
    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(BackColor);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        var fill = Highlight && Enabled ? Theme.Gold : Theme.Key;
        var ink = !Enabled ? Theme.Muted : Highlight ? Theme.Dark : Theme.Ink;
        if (Enabled && ClientRectangle.Contains(PointToClient(Cursor.Position))) fill = ControlPaint.Light(fill,.12f);
        using var path = Theme.Shape(new RectangleF(1,1,Width-2,Height-2),10*DeviceDpi/96f);
        using var brush = new SolidBrush(fill);
        g.FillPath(brush,path);
        if (Focused && ShowFocusCues) g.DrawPath(Pens.White,path);
        TextRenderer.DrawText(g,Text,Font,ClientRectangle,ink,TextFormatFlags.HorizontalCenter|TextFormatFlags.VerticalCenter|
            TextFormatFlags.SingleLine|TextFormatFlags.EndEllipsis|TextFormatFlags.NoPrefix);
    }
}

internal sealed class Switch : CheckBox
{
    public Switch()
    {
        SetStyle(ControlStyles.UserPaint|ControlStyles.OptimizedDoubleBuffer|ControlStyles.ResizeRedraw,true);
        AutoSize = false;
        Cursor = Cursors.Hand;
        ForeColor = Theme.Ink;
        BackColor = Theme.Surface;
        Font = Theme.Font(10);
    }
    protected override void OnPaint(PaintEventArgs e)
    {
        var g = e.Graphics;
        g.Clear(BackColor);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        float s = DeviceDpi/96f, h = 22*s, w = 40*s;
        var box = new RectangleF(Width-w-2,(Height-h)/2,w,h);
        using var path = Theme.Shape(box, h/2);
        using var fill = new SolidBrush(Checked ? Theme.Gold : Color.FromArgb(83,91,105));
        using var knob = new SolidBrush(Checked ? Theme.Dark : Theme.Ink);
        g.FillPath(fill,path);
        g.FillEllipse(knob,Checked ? box.Right-h+3*s : box.X+3*s,box.Y+3*s,h-6*s,h-6*s);
        TextRenderer.DrawText(g,Text,Font,ClientRectangle,ForeColor,TextFormatFlags.Left|TextFormatFlags.VerticalCenter|TextFormatFlags.NoPrefix);
        if (Focused && ShowFocusCues) g.DrawPath(Pens.White,path);
    }
}

internal sealed class SpeedSlider : Control
{
    private int speed = 100;
    [System.ComponentModel.DefaultValue(100)]
    public int Speed
    {
        get => speed;
        set
        {
            int next = Math.Clamp(value,30,200);
            if (speed == next) return;
            speed = next;
            AccessibleDescription = speed+"%";
            Invalidate();
            Changed?.Invoke();
        }
    }
    public event Action? Changed;
    public SpeedSlider()
    {
        SetStyle(ControlStyles.OptimizedDoubleBuffer|ControlStyles.ResizeRedraw|ControlStyles.Selectable,true);
        AccessibleRole = AccessibleRole.Slider;
        AccessibleName = "指针速度";
        TabStop = true;
        BackColor = Theme.Surface;
        Cursor = Cursors.Hand;
    }
    private void Position(int x)
    {
        float r = 9*DeviceDpi/96f;
        Speed = 30+5*(int)Math.Round(34*(x-r)/(Width-2*r));
    }
    protected override void OnMouseDown(MouseEventArgs e) { base.OnMouseDown(e); if (e.Button==MouseButtons.Left) { Focus(); Position(e.X); } }
    protected override void OnMouseMove(MouseEventArgs e) { base.OnMouseMove(e); if (Capture && e.Button==MouseButtons.Left) Position(e.X); }
    protected override bool IsInputKey(Keys key) => key is Keys.Left or Keys.Right || base.IsInputKey(key);
    protected override void OnKeyDown(KeyEventArgs e)
    {
        base.OnKeyDown(e);
        if (e.KeyCode==Keys.Left) Speed-=5;
        if (e.KeyCode==Keys.Right) Speed+=5;
    }
    protected override void OnPaint(PaintEventArgs e)
    {
        float s = DeviceDpi/96f, r=9*s, y=Height/2f, x=r+(Width-2*r)*(Speed-30)/170f;
        var g = e.Graphics;
        g.Clear(BackColor);
        g.SmoothingMode = SmoothingMode.AntiAlias;
        using var track = new Pen(Theme.Key,5*s);
        using var done = new Pen(Theme.Gold,5*s);
        using var dot = new SolidBrush(Theme.Gold);
        g.DrawLine(track,r,y,Width-r,y);
        g.DrawLine(done,r,y,x,y);
        g.FillEllipse(dot,x-8*s,y-8*s,16*s,16*s);
        if (Focused && ShowFocusCues) g.DrawEllipse(Pens.White,x-r,y-r,2*r,2*r);
    }
}
