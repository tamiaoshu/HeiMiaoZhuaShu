using System.Diagnostics;
using System.Windows.Automation;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace WearShifter;

internal static class AppProbe
{
    [DllImport("user32.dll")] private static extern nint GetLastActivePopup(nint window);
    [DllImport("user32.dll")] private static extern bool PrintWindow(nint hwnd,nint dc,uint flags);
    [DllImport("user32.dll")] private static extern bool GetWindowRect(nint hwnd,out Rectangle rect);
    [DllImport("user32.dll")] private static extern bool PostMessageW(nint hwnd,uint message,nuint w,nint l);
    [DllImport("user32.dll")] private static extern bool IsWindowVisible(nint hwnd);

    private static bool Capture(nint window,string path)
    {
        if (!GetWindowRect(window,out var rect)) return false;
        using var image = new Bitmap(rect.Width-rect.X,rect.Height-rect.Y);
        using var graphics = Graphics.FromImage(image);
        var dc = graphics.GetHdc();
        bool captured = PrintWindow(window,dc,2);
        graphics.ReleaseHdc(dc);
        if (captured) image.Save(path,ImageFormat.Png);
        return captured;
    }

    // 只启动和检查本项目刚打包的接收器，不操作已经打开的用户窗口。
    internal static int Run(string arch)
    {
        if (arch is not ("arm64" or "x64") || Process.GetProcessesByName("WearShifter").Length > 0) return 2;
        string root = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory,".."));
        // 按用户使用方式在 Windows 本地目录运行，排除宿主机共享盘的文件锁。
        var folder = Directory.CreateTempSubdirectory("WearShifterTest-");
        string path = Path.Combine(folder.FullName,"WearShifter.exe");
        File.Copy(Path.Combine(root,"win-"+arch,"WearShifter.exe"),path);
        using var app = Process.Start(new ProcessStartInfo(path) { UseShellExecute=false })!;
        try
        {
            if (!SpinWait.SpinUntil(()=>{ app.Refresh(); return app.HasExited || app.MainWindowHandle!=0; },25000)
                || app.HasExited) { Console.WriteLine("No window"); return 3; }
            var h = app.MainWindowHandle;
            Thread.Sleep(1400);
            app.Refresh();
            Console.WriteLine($"Ready {arch} pid {app.Id} / {app.Responding}");
            bool captured=Capture(h,Path.Combine(root,"check-"+arch+".png"));
            var form=AutomationElement.FromHandle(h);
            var connect=form.FindFirst(TreeScope.Descendants,new PropertyCondition(AutomationElement.NameProperty,"输入手机 IP"));
            if (connect!=null)
            {
                var invoke=(InvokePattern)connect.GetCurrentPattern(InvokePattern.Pattern);
                var opening=Task.Run(invoke.Invoke);
                if (!SpinWait.SpinUntil(()=>GetLastActivePopup(h)!=h,3500)) return 10;
                var popup=GetLastActivePopup(h);
                Thread.Sleep(320);
                if (!Capture(popup,Path.Combine(root,"manual-"+arch+".png"))) return 11;
                PostMessageW(popup,0x112,0xf060,0);
                if (!opening.Wait(3000) || !SpinWait.SpinUntil(()=>!IsWindowVisible(popup),3000)) return 12;
                Console.WriteLine("PASS LAN manual address dialog");
            }
            else if (!PairedDevices.Available() && !Settings.Load().Authorized) return 13;
            // 标题栏 × 产生 SC_CLOSE。直接发 WM_CLOSE 在 WinForms 中属于任务管理器关闭。
            if (!PostMessageW(h,0x112,0xf060,0)) return 5;
            if (!SpinWait.SpinUntil(()=>!IsWindowVisible(h),3000) || app.HasExited) return 5;
            Thread.Sleep(1150);
            app.Refresh();
            if (app.HasExited) { Console.WriteLine("First process exited after X, exit code " + app.ExitCode); return 8; }
            Console.WriteLine($"PASS hide to tray, original process alive ({app.Id})");
            if (!EventWaitHandle.TryOpenExisting(@"Local\WearShifter.Show.74c8583e",out var test))
            {
                Console.WriteLine("Show event missing");
                return 9;
            }
            test.Dispose();
            using var again = Process.Start(new ProcessStartInfo(path) { UseShellExecute=false })!;
            Console.WriteLine($"Reopen pid {again.Id}");
            if (!again.WaitForExit(20000))
            {
                again.Refresh();
                Console.WriteLine($"Second process did not exit, title={again.MainWindowTitle}, first visible={IsWindowVisible(h)}");
                again.Kill(); again.WaitForExit(5000);
                return 6;
            }
            if (again.ExitCode!=0 || !SpinWait.SpinUntil(()=>IsWindowVisible(h),3000))
            {
                Console.WriteLine($"Window not restored, exit {again.ExitCode}, original alive {!app.HasExited}");
                return 6;
            }
            Console.WriteLine("PASS single instance and reopen");
            return captured ? 0 : 7;
        }
        finally
        {
            if (!app.HasExited) { app.Kill(); app.WaitForExit(3000); }
            for (int attempt = 0; attempt < 12; attempt++)
            {
                try { File.Delete(path); break; }
                catch (UnauthorizedAccessException) { Thread.Sleep(180); }
            }
            folder.Delete();
        }
    }
}
