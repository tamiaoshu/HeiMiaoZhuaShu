using System.Runtime.InteropServices;

namespace WearShifter;

internal sealed class WindowsInput : IDesktop
{
    [StructLayout(LayoutKind.Sequential)]
    private struct MouseData
    {
        public int X, Y, Data;
        public uint Flags, Time;
        public nuint Extra;
    }
    [StructLayout(LayoutKind.Sequential)]
    private struct KeyData
    {
        public ushort Key, Scan;
        public uint Flags, Time;
        public nuint Extra;
    }
    [StructLayout(LayoutKind.Explicit)]
    private struct Union
    {
        [FieldOffset(0)] public MouseData Mouse;
        [FieldOffset(0)] public KeyData Key;
    }
    [StructLayout(LayoutKind.Sequential)]
    private struct Input { public uint Type; public Union Value; }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint count, Input[] inputs, int size);
    [DllImport("user32.dll")] private static extern bool GetCursorPos(out Point p);
    [DllImport("user32.dll")] private static extern int GetSystemMetrics(int index);
    [DllImport("user32.dll")] private static extern short GetAsyncKeyState(int key);

    private static bool Submit(params Input[] batch) =>
        batch.Length == 0 || SendInput((uint)batch.Length,batch,Marshal.SizeOf<Input>()) == batch.Length;

    private static Input Mouse(uint flags, int data = 0, int x = 0, int y = 0) =>
        new() { Value = new Union { Mouse = new MouseData { Flags = flags, Data = data, X = x, Y = y } } };

    private static Input Key(int code, bool up, bool unicode = false) => new()
    {
        Type = 1, Value = new Union { Key = new KeyData
        {
            Key = unicode ? (ushort)0 : (ushort)code,
            Scan = unicode ? (ushort)code : (ushort)0,
            Flags = (up ? 2u : 0u) | (unicode ? 4u : code is 0x25 or 0x27 or 0x5b ? 1u : 0u)
        } }
    };
    private static bool ModifiersFree =>
        GetAsyncKeyState(0x10) >= 0 && GetAsyncKeyState(0x11) >= 0 && GetAsyncKeyState(0x12) >= 0 &&
        GetAsyncKeyState(0x5b) >= 0 && GetAsyncKeyState(0x5c) >= 0;

    private static bool Chord(params int[] keys) => ModifiersFree &&
        Submit([..keys.Select(k=>Key(k,false)),..keys.Reverse().Select(k=>Key(k,true))]);

    public static bool Edit(VoiceOp op, int count)
    {
        if (op == VoiceOp.SelectAll) return Chord(0x11,0x41);
        int vk = op switch { VoiceOp.Backspace => 8, VoiceOp.Left => 0x25, VoiceOp.Right => 0x27, VoiceOp.Send => 13, _ => 0 };
        if (vk == 0 || !ModifiersFree) return false;
        var batch = new Input[count * 2];
        for (int i = 0; i < count; i++) { batch[i*2] = Key(vk,false); batch[i*2+1] = Key(vk,true); }
        return Submit(batch);
    }

    public static bool Write(string text)
    {
        if (!ModifiersFree) return false;
        var batch = new Input[text.Length * 2];
        for (int i = 0; i < text.Length; i++)
        {
            batch[i*2] = Key(text[i],false,true);
            batch[i*2+1] = Key(text[i],true,true);
        }
        return Submit(batch);
    }

    // 绝对坐标避开系统的二次加速。虚拟桌面左上角可能是负数。
    private static void PointTo(int x,int y)
    {
        static int Normalize(int value,int origin,int size) =>
            (int)Math.Clamp(((long)(value-origin) * 65536 + size/2) / Math.Max(1,size),0,65535);
        Submit(Mouse(0xC001,0, Normalize(x,GetSystemMetrics(76),GetSystemMetrics(78)),
            Normalize(y,GetSystemMetrics(77),GetSystemMetrics(79))));
    }
    public void Move(int x,int y)
    {
        if (GetCursorPos(out var p)) PointTo(p.X+x,p.Y+y);
    }
    public void Center()
    {
        if (!GetCursorPos(out var p)) return;
        var screen = Screen.FromPoint(p).Bounds;
        PointTo(screen.Left+screen.Width/2,screen.Top+screen.Height/2);
    }
    public void Button(int button,bool pressed) =>
        Submit(Mouse(button == 1 ? pressed ? 2u : 4u : pressed ? 8u : 16u));

    public void Scroll(int vertical,int horizontal)
    {
        if (vertical != 0) Submit(Mouse(0x800,vertical));
        if (horizontal != 0) Submit(Mouse(0x1000,horizontal));
    }
    public void Action(int action)
    {
        switch (action)
        {
            case 1: Chord(0x5b,9); break;        // 任务视图
            case 2: Chord(0x5b,0x44); break;     // 显示桌面
            case 3: Chord(0x11,0x5b,0x25); break;
            case 4: Chord(0x11,0x5b,0x27); break;
            case 5: Chord(0x11,0xbb); break;
            case 6: Chord(0x11,0xbd); break;
            case 7: Chord(0x12,0x25); break;
            case 8: Chord(0x12,0x27); break;
        }
    }
}
