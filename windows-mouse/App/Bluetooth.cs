using System.ComponentModel;
using System.Runtime.InteropServices;
using Microsoft.Win32.SafeHandles;

namespace WearShifter;

/// <summary>使用 Windows 自带 RFCOMM 和 SDP，手机通过已有的服务 UUID 查找端口。</summary>
internal sealed class Bluetooth : IDisposable
{
    [StructLayout(LayoutKind.Sequential, Pack = 1)]
    private struct Address
    {
        public ushort Family;
        public ulong Device;
        public Guid Service;
        public uint Port;
    }
    [StructLayout(LayoutKind.Sequential)]
    private struct SocketAddress { public nint Data; public int Size; }
    [StructLayout(LayoutKind.Sequential)]
    private struct Connection
    {
        public SocketAddress Local, Remote;
        public int Type, Protocol;
    }
    [StructLayout(LayoutKind.Sequential)]
    private struct Query
    {
        public uint Size;
        public nint Name, Service, Version, Comment;
        public uint Namespace;
        public nint Provider, Context;
        public uint ProtocolCount;
        public nint Protocols, QueryString;
        public uint AddressCount;
        public nint Addresses;
        public uint Flags;
        public nint Blob;
    }

    private const string Dll = "ws2_32.dll";
    [DllImport(Dll)] private static extern int WSAStartup(ushort version, nint data);
    [DllImport(Dll)] private static extern int WSAGetLastError();
    [DllImport(Dll)] private static extern nint socket(int family, int type, int protocol);
    [DllImport(Dll)] private static extern int setsockopt(nint s, int level, uint option, ref int value, int length);
    [DllImport(Dll)] private static extern int bind(nint s, ref Address addr, int length);
    [DllImport(Dll)] private static extern int getsockname(nint s, ref Address addr, ref int length);
    [DllImport(Dll)] private static extern int listen(nint s, int backlog);
    [DllImport(Dll)] private static extern nint accept(nint s, out Address addr, ref int length);
    [DllImport(Dll)] private static extern int WSASetServiceW(ref Query query, int operation, uint flags);
    [DllImport(Dll)] private static extern int closesocket(nint s);
    [DllImport(Dll)] private static extern int shutdown(Handle s, int how);
    [DllImport(Dll)] private static extern int recv(Handle s, [Out] byte[] data, int length, int flags);
    [DllImport(Dll)] private static extern int send(Handle s, byte[] data, int length, int flags);

    private static readonly Lazy<int> Startup = new(() =>
    {
        nint data = Marshal.AllocHGlobal(512);
        try { return WSAStartup(0x202, data); }
        finally { Marshal.FreeHGlobal(data); }
    });
    private static void Check(int result)
    {
        if (result != 0) throw new Win32Exception(WSAGetLastError());
    }
    private nint server = -1;
    private Query registration;
    private nint address;
    private bool published;

    private static nint Native<T>(T value) where T : struct
    {
        var p = Marshal.AllocHGlobal(Marshal.SizeOf<T>());
        Marshal.StructureToPtr(value,p,false);
        return p;
    }

    public Bluetooth()
    {
        if (Startup.Value != 0) throw new Win32Exception(Startup.Value);
        server = socket(32,1,3);
        if (server == -1) throw new Win32Exception(WSAGetLastError());
        try
        {
            int enabled = 1;
            Check(setsockopt(server,3,0x80000001,ref enabled,4));
            Check(setsockopt(server,3,2,ref enabled,4));
            var local = new Address { Family = 32, Port = uint.MaxValue };
            var size = Marshal.SizeOf<Address>();
            Check(bind(server,ref local,size));
            Check(getsockname(server,ref local,ref size));
            Check(listen(server,1));
            address = Native(local);
            registration.Size = (uint)Marshal.SizeOf<Query>();
            registration.Name = Marshal.StringToHGlobalUni("WearShifter");
            registration.Service = Native(new Guid(Frame.Service));
            registration.Namespace = 16;
            registration.AddressCount = 1;
            registration.Addresses = Native(new Connection
            {
                Local = new SocketAddress { Data = address, Size = size }, Type = 1, Protocol = 3
            });
            Check(WSASetServiceW(ref registration,0,0));
            published = true;
        }
        catch { Dispose(); throw; }
    }

    public Stream Accept(ulong allowed)
    {
        while (true)
        {
            int size = Marshal.SizeOf<Address>();
            nint s = accept(server, out var remote, ref size);
            if (s == -1) throw new Win32Exception(WSAGetLastError());
            if (allowed != 0 && remote.Device == allowed && PairedDevices.List().Any(d => d.Address == allowed))
            {
                int timeout = 1000;
                setsockopt(s,0xffff,0x1005,ref timeout,4);
                return new SerialStream(s);
            }
            closesocket(s);
        }
    }

    public void Dispose()
    {
        nint old = Interlocked.Exchange(ref server,-1);
        if (old == -1) return;
        if (published) WSASetServiceW(ref registration,2,0);
        closesocket(old);
        Marshal.FreeHGlobal(registration.Addresses);
        Marshal.FreeHGlobal(registration.Service);
        Marshal.FreeHGlobal(registration.Name);
        Marshal.FreeHGlobal(address);
    }

    private sealed class Handle : SafeHandleMinusOneIsInvalid
    {
        public Handle(nint s) : base(true) => SetHandle(s);
        protected override bool ReleaseHandle() => closesocket(handle) == 0;
    }

    private sealed class SerialStream(nint s) : Stream
    {
        private readonly Handle handle = new(s);
        public override bool CanRead => !handle.IsClosed;
        public override bool CanWrite => !handle.IsClosed;
        public override bool CanSeek => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override void Flush() { }
        public override long Seek(long offset, SeekOrigin origin) => throw new NotSupportedException();
        public override void SetLength(long value) => throw new NotSupportedException();

        public override int Read(byte[] buffer, int offset, int count)
        {
            ValidateBufferArguments(buffer,offset,count);
            if (count == 0) return 0;
            var bytes = offset == 0 ? buffer : new byte[count];
            int n = recv(handle,bytes,count,0);
            if (n < 0) throw new IOException("蓝牙连接已断开");
            if (offset != 0) Buffer.BlockCopy(bytes,0,buffer,offset,n);
            return n;
        }
        public override void Write(byte[] buffer, int offset, int count)
        {
            ValidateBufferArguments(buffer,offset,count);
            while (count > 0)
            {
                var bytes = offset == 0 ? buffer : buffer.AsSpan(offset,count).ToArray();
                int n = send(handle,bytes,count,0);
                if (n <= 0) throw new IOException("蓝牙发送失败");
                count -= n;
                offset += n;
            }
        }
        protected override void Dispose(bool disposing)
        {
            if (disposing && !handle.IsClosed)
            {
                shutdown(handle,2);
                handle.Dispose();
            }
            base.Dispose(disposing);
        }
    }
}
