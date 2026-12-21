using System.Runtime.InteropServices;

namespace WearShifter;

internal sealed record Phone(ulong Address, string Name)
{
    public override string ToString() => $"{Name}   ·   {(Address & 65535):X4}";
}

internal static class PairedDevices
{
    [StructLayout(LayoutKind.Sequential)]
    private struct Search
    {
        public uint Size;
        public int Authenticated, Remembered, Unknown, Connected, Inquiry;
        public byte Timeout;
        public nint Radio;
    }
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct Device
    {
        public uint Size;
        public ulong Address;
        public uint Class;
        public int Connected, Remembered, Authenticated;
        public System.Runtime.InteropServices.ComTypes.FILETIME Seen1, Seen2, Used1, Used2;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 248)] public string Name;
    }

    [DllImport("bthprops.cpl", SetLastError = true)]
    private static extern nint BluetoothFindFirstDevice(ref Search search, ref Device device);
    [DllImport("bthprops.cpl", SetLastError = true)]
    private static extern bool BluetoothFindNextDevice(nint find, ref Device device);
    [DllImport("bthprops.cpl")]
    private static extern bool BluetoothFindDeviceClose(nint find);
    [DllImport("bthprops.cpl", SetLastError = true)]
    private static extern nint BluetoothFindFirstRadio(ref uint size, out nint radio);
    [DllImport("bthprops.cpl")]
    private static extern bool BluetoothFindRadioClose(nint find);
    [DllImport("kernel32.dll")]
    private static extern bool CloseHandle(nint handle);

    public static bool Available()
    {
        uint size = 4;
        var search = BluetoothFindFirstRadio(ref size, out var radio);
        if (search == 0) return false;
        CloseHandle(radio);
        BluetoothFindRadioClose(search);
        return true;
    }

    public static Phone[] List()
    {
        var search = new Search { Size = (uint)Marshal.SizeOf<Search>(), Authenticated = 1, Remembered = 1 };
        var device = new Device { Size = (uint)Marshal.SizeOf<Device>() };
        var handle = BluetoothFindFirstDevice(ref search, ref device);
        if (handle == 0) return [];
        var phones = new List<Phone>();
        try
        {
            do
            {
                if (device.Authenticated == 0 || device.Address == 0) continue;
                var name = new string(device.Name.Where(c => !char.IsControl(c)).Take(80).ToArray()).Trim();
                phones.Add(new Phone(device.Address, name.Length == 0 ? "已配对设备" : name));
            } while (BluetoothFindNextDevice(handle, ref device));
        }
        finally { BluetoothFindDeviceClose(handle); }
        return phones.DistinctBy(d=>d.Address).OrderBy(d=>d.Name).ToArray();
    }
}
