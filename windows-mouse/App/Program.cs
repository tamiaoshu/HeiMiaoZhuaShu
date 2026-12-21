namespace WearShifter;

internal static class Program
{
    [STAThread]
    private static void Main(string[] args)
    {
        using var show = new EventWaitHandle(false,EventResetMode.AutoReset,@"Local\WearShifter.Show.74c8583e",out var first);
        if (!first) { show.Set(); return; }
        ApplicationConfiguration.Initialize();
        using var form = new MainForm(args.Contains("--tray"),show);
        Application.Run(form);
    }
}
