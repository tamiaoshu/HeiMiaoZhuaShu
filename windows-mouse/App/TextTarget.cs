using System.Globalization;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows.Automation;
using System.Windows.Automation.Text;
using Range = System.Windows.Automation.Text.TextPatternRange;
using Endpoint = System.Windows.Automation.Text.TextPatternRangeEndpoint;
using UiaType = System.Windows.Automation.ControlType;

namespace WearShifter;

internal sealed class TextTarget(bool allowOwnWindow = false, Func<bool>? chatMode = null) : ITextTarget
{
    [StructLayout(LayoutKind.Sequential)]
    private struct GuiThread
    {
        public int Size, Flags;
        public nint Active, Focus, Capture, Owner, Move, Caret;
        public int Left, Top, Right, Bottom;
    }
    [DllImport("user32.dll")] private static extern nint GetForegroundWindow();
    [DllImport("user32.dll")] private static extern bool GetGUIThreadInfo(uint thread, ref GuiThread info);
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(nint window, out int process);
    [DllImport("user32.dll", CharSet=CharSet.Unicode)]
    private static extern int GetClassNameW(nint window, StringBuilder name, int size);
    [DllImport("user32.dll")] private static extern int GetWindowLongW(nint window, int index);
    [DllImport("user32.dll")] private static extern bool IsWindowEnabled(nint window);
    [DllImport("user32.dll", SetLastError = true)]
    private static extern nint SendMessageTimeoutW(nint window, uint message, nint w, nint l, uint flags, uint timeout, out nuint result);

    private readonly record struct Focus(nint Window, nint Handle);
    private readonly record struct Position(int Start, int End);
    private Focus bound;
    private bool edit, compatible;
    public bool CommitWhole { get; private set; }
    private AutomationElement? element;
    private Position? expected;
    private Range? caret;

    private static Focus Current()
    {
        var gui = new GuiThread { Size = Marshal.SizeOf<GuiThread>() };
        var foreground = GetForegroundWindow();
        if (foreground == 0 || !GetGUIThreadInfo(0,ref gui) || gui.Active != foreground || gui.Focus == 0) return default;
        return new Focus(foreground,gui.Focus);
    }

    private static bool NativeEdit(nint control)
    {
        var name = new StringBuilder(256);
        GetClassNameW(control,name,name.Capacity);
        return name.ToString().Equals("Edit", StringComparison.OrdinalIgnoreCase) ||
            name.ToString().StartsWith("WindowsForms10.EDIT.", StringComparison.OrdinalIgnoreCase);
    }

    public void End()
    {
        bound = default;
        edit = compatible = false;
        CommitWhole = false;
        expected = null;
        element = null;
        caret = null;
    }

    private static Reply Guard(Func<Reply> action)
    {
        try { return action(); }
        catch (Exception e) when (e is ElementNotAvailableException or ElementNotEnabledException or COMException
            or InvalidOperationException or NotSupportedException or ArgumentException or TimeoutException)
        { return Reply.Unconfirmed; }
        catch (UnauthorizedAccessException) { return Reply.Permission; }
    }

    public Reply Begin(bool recheck) => Guard(() =>
    {
        End();
        bound = Current();
        if (bound == default) return Reply.Waiting;
        GetWindowThreadProcessId(bound.Window,out int pid);
        if (pid == Environment.ProcessId && !allowOwnWindow) return Reply.Waiting;
        edit = NativeEdit(bound.Handle);
        compatible = !edit && chatMode?.Invoke() == true;
        var status = Validate(out var selection);
        CommitWhole = status == Reply.Ok && !edit && (selection == null || compatible);
        return status == Reply.NoFocus ? Reply.Waiting : status;
    });

    private Reply Validate(out Range? selection)
    {
        selection = null;
        if (bound == default || Current() != bound) return Reply.Moved;
        if (!IsWindowEnabled(bound.Handle)) return Reply.NoFocus;
        if (compatible && chatMode?.Invoke() != true) return Reply.Moved;
        if (edit)
        {
            var style = GetWindowLongW(bound.Handle,-16);
            if ((style & 0x20) != 0 || Message(0xd2) != 0) return Reply.Password; // ES_PASSWORD 和 EM_GETPASSWORDCHAR
            if ((style & 0x800) != 0) return Reply.NoFocus;
            return Reply.Ok;
        }
        var active = AutomationElement.FocusedElement;
        if (active == null || !active.Current.HasKeyboardFocus || !active.Current.IsEnabled) return Reply.NoFocus;
        if (active.Current.IsPassword) return Reply.Password;
        if (element != null && !Automation.Compare(element,active)) return Reply.Moved;
        var kind = active.Current.ControlType;
        var value = active.TryGetCurrentPattern(ValuePattern.Pattern,out var v) ? (ValuePattern)v : null;
        if (value?.Current.IsReadOnly == true) return Reply.NoFocus;
        if (active.TryGetCurrentPattern(TextPattern.Pattern,out var tp))
        {
            var pattern = (TextPattern)tp;
            if (pattern.SupportedTextSelection != SupportedTextSelection.None)
            {
                var ranges = pattern.GetSelection();
                if (ranges.Length > 1) return Reply.Selection;
                selection = ranges.FirstOrDefault();
            }
            if ((selection ?? pattern.DocumentRange).GetAttributeValue(TextPattern.IsReadOnlyAttribute) is true)
                return Reply.NoFocus;
        }
        // 自绘编辑器可以只有系统插入光标或可写的 ValuePattern，无需支持读取整段文字。
        // 焦点和光标必须属于同一个控件，不能把任意前台面板当作聊天框。
        var gui = new GuiThread { Size = Marshal.SizeOf<GuiThread>() };
        bool hasCaret = GetGUIThreadInfo(0,ref gui) && gui.Caret == bound.Handle && gui.Focus == bound.Handle;
        bool editor = kind == UiaType.Edit || kind == UiaType.Document && selection != null;
        bool custom = kind == UiaType.Document || kind == UiaType.Custom || kind == UiaType.Pane ||
            kind == UiaType.Group || kind == UiaType.Window || kind == UiaType.Text;
        bool writable = value != null || selection?.GetAttributeValue(TextPattern.IsReadOnlyAttribute) is false;
        // 需手动开启的兼容模式仅用于有键盘焦点却完全不提供文本接口的自绘容器。
        // 已声明只读、密码、其他前台进程和失去焦点的窗口仍不可写。
        GetWindowThreadProcessId(bound.Window, out int owner);
        bool opaque = compatible && active.Current.ProcessId == owner && selection == null &&
            (kind == UiaType.Document || kind == UiaType.Custom || kind == UiaType.Pane ||
             kind == UiaType.Group || kind == UiaType.Window);
        if (!editor && !opaque && !(custom && (hasCaret || writable))) return Reply.NoFocus;
        if (Current() != bound) return Reply.Moved;
        element = active;
        return Reply.Ok;
    }

    private nuint Message(uint id, nint w = 0, nint l = 0)
    {
        if (SendMessageTimeoutW(bound.Handle,id,w,l,0x22,150,out var result) != 0) return result;
        if (Marshal.GetLastWin32Error() == 5) throw new UnauthorizedAccessException();
        throw new TimeoutException();
    }
    private Position GetSelection()
    {
        nint memory = Marshal.AllocHGlobal(8);
        try
        {
            Message(0xb0,memory,memory+4);
            return new(Marshal.ReadInt32(memory),Marshal.ReadInt32(memory,4));
        }
        finally { Marshal.FreeHGlobal(memory); }
    }

    // 标准 Edit 同步替换选区，保留撤销功能。自动回退只在原光标且后缀逐字相同时进行。
    private Reply EditReplace(string suffix,string text)
    {
        var pos = GetSelection();
        int start = pos.Start - suffix.Length;
        if (suffix.Length > 0)
        {
            if (pos.Start != pos.End || start < 0 || pos != expected || !HasSuffix(pos.Start,suffix)) return Reply.Moved;
            if (bound != Current()) return Reply.Moved;
            Message(0xb1,start,pos.End);
            if (GetSelection() != new Position(start,pos.End)) return Reply.Selection;
        }
        var data = Marshal.StringToHGlobalUni(text);
        try
        {
            if (Current() != bound) return Reply.Moved;
            Message(0xc2,1,data);
        }
        finally { Marshal.ZeroFreeGlobalAllocUnicode(data); }
        expected = GetSelection();
        return expected == new Position(start + text.Length,start + text.Length) ? Reply.Ok : Reply.Unconfirmed;
    }

    private bool HasSuffix(int end,string suffix)
    {
        // 单段听写不含换行。只读取光标所在行、到光标为止的有限前缀。
        int line = (int)Message(0xc9,end-1);
        int offset = (int)Message(0xbb,line);
        int size = end-offset;
        if (offset < 0 || size < suffix.Length || size > ushort.MaxValue) return false;
        var buffer = Marshal.AllocHGlobal(2*size);
        try
        {
            Marshal.WriteInt16(buffer,unchecked((short)size));
            int read = (int)Message(0xc4,line,buffer);
            return read == size && Marshal.PtrToStringUni(buffer+(size-suffix.Length)*2,suffix.Length) == suffix;
        }
        finally { Marshal.FreeHGlobal(buffer); }
    }

    private static bool Same(Range a, Range b) =>
        a.CompareEndpoints(Endpoint.Start,b,Endpoint.Start)==0 && a.CompareEndpoints(Endpoint.End,b,Endpoint.End)==0;

    private static Range? Prefix(Range position, string suffix)
    {
        if (position.CompareEndpoints(Endpoint.Start,position,Endpoint.End)!=0) return null;
        foreach (int count in new[] { StringInfo.ParseCombiningCharacters(suffix).Length, suffix.Length }.Distinct())
        {
            var region = position.Clone();
            region.MoveEndpointByUnit(Endpoint.Start,TextUnit.Character,-count);
            if (region.GetText(suffix.Length+1) == suffix) return region;
        }
        return null;
    }

    public Reply Replace(string suffix,string insertion) => Guard(() =>
    {
        var status = Validate(out var selection);
        if (status != Reply.Ok) return status;
        if (edit) return EditReplace(suffix,insertion);
        if (suffix.Length > 0)
        {
            if (selection == null || caret == null || !Same(selection,caret)) return Reply.Moved;
            var previous = Prefix(selection,suffix);
            if (previous == null) return Reply.Moved;
            previous.Select();
            status = Validate(out var selected);
            if (status != Reply.Ok) return status;
            if (selected == null || selected.GetText(suffix.Length+1) != suffix) return Reply.Selection;
        }
        if (Current() != bound) return Reply.Moved;
        if (!(insertion.Length == 0 ? WindowsInput.Edit(VoiceOp.Backspace,1) : WindowsInput.Write(insertion)))
            return Reply.Permission;
        // 浏览器的 UI Automation 文本树稍后更新。只确认本次写入，绝不重发。
        if (CommitWhole || selection == null) { caret = null; return Reply.Ok; }
        var until = Environment.TickCount64 + 190;
        do
        {
            Thread.Sleep(8);
            status = Validate(out var after);
            if (status != Reply.Ok) return status;
            if (after != null && (insertion.Length != 0 ? Prefix(after,insertion) != null :
                after.CompareEndpoints(Endpoint.Start,after,Endpoint.End) == 0 && !Same(after,selection)))
            {
                caret = after.Clone();
                return Reply.Ok;
            }
        } while (Environment.TickCount64 < until);
        return Reply.Unconfirmed;
    });

    public Reply Key(VoiceOp op,int count) => Guard(() =>
    {
        var status = Validate(out _);
        if (status != Reply.Ok) return status;
        caret = null;
        expected = null;
        if (!WindowsInput.Edit(op,count)) return Reply.Permission;
        // 手动按键遵循实际选区，不以本次听写的起点为边界。
        if (op != VoiceOp.Send) Thread.Sleep(10);
        return Reply.Ok;
    });
}
