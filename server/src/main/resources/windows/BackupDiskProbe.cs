using Microsoft.Win32.SafeHandles;
using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

namespace Qiju
{
    // Windows PowerShell 5.1 内置 Add-Type 编译。只用零访问权限句柄查询元数据，不打开业务文件。
    public static class BackupDiskProbe
    {
        const uint OpenExisting = 3;
        const uint Shared = 7;
        const uint DirectoryHandle = 0x02000000;
        const uint VolumeNameGuid = 1;
        const uint ReadOnlyVolume = 0x00080000;
        const uint DiskExtents = 0x00560000;
        const uint StorageProperty = 0x002D1400;
        const uint IsWritable = 0x00070024;

        [DllImport("kernel32.dll")]
        static extern uint SetErrorMode(uint mode);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        static extern SafeFileHandle CreateFile(string path, uint access, uint share, IntPtr attributes,
            uint disposition, uint flags, IntPtr template);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        static extern uint GetFinalPathNameByHandle(SafeFileHandle handle, StringBuilder path, int capacity, uint mode);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        static extern bool GetVolumeInformation(string root, IntPtr name, int size, out uint serial,
            IntPtr maximumLength, out uint flags, IntPtr fileSystem, int capacity);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        static extern bool GetDiskFreeSpaceEx(string root, out long available, IntPtr total, IntPtr free);

        [DllImport("kernel32.dll")]
        static extern bool DeviceIoControl(SafeFileHandle handle, uint code, byte[] input, int inputSize,
            [Out] byte[] output, int outputSize, out int count, IntPtr overlapped);

        static Guid ResolveVolume(string directory, bool requireRoot)
        {
            // 直接跟随联接点、符号链接及目录挂载点，源盘不能按数据路径开头的盘符推断。
            using (var handle = CreateFile(directory, 0, Shared, IntPtr.Zero, OpenExisting, DirectoryHandle, IntPtr.Zero))
            {
                if (handle.IsInvalid)
                    return Guid.Empty;
                var path = new StringBuilder(32768);
                uint size = GetFinalPathNameByHandle(handle, path, path.Capacity, VolumeNameGuid);
                const string prefix = @"\\?\Volume{";
                int rootLength = prefix.Length + 36 + 2;
                if (size < rootLength || size >= path.Capacity || (requireRoot && size != rootLength))
                    return Guid.Empty;
                var text = path.ToString();
                if (!text.StartsWith(prefix, StringComparison.OrdinalIgnoreCase) || text.Substring(rootLength - 2, 2) != @"}\")
                    return Guid.Empty;
                Guid id;
                return Guid.TryParseExact(text.Substring(prefix.Length, 36), "D", out id) ? id : Guid.Empty;
            }
        }

        static bool IsPhysicalModel(byte[] descriptor, int length)
        {
            // STORAGE_DEVICE_DESCRIPTOR 的 ProductIdOffset。某些模拟磁盘也会宣称使用 SATA 等物理总线。
            int product = BitConverter.ToInt32(descriptor, 16);
            if (product < 36 || product >= length)
                return false;
            var model = Encoding.ASCII.GetString(descriptor, product, length - product).Split('\0')[0].Trim();
            if (model.Length == 0)
                return false;
            foreach (string marker in new[] { "virtual", "vbox", "vmware", "qemu", "virtio", "xen disk" })
            {
                if (model.IndexOf(marker, StringComparison.OrdinalIgnoreCase) >= 0)
                    return false;
            }
            return true;
        }

        static bool Describe(string directory, string role)
        {
            bool source = role == "*";
            Guid id = ResolveVolume(directory, !source);
            if (id == Guid.Empty)
                return false;
            string device = @"\\?\Volume{" + id + "}";
            using (var handle = CreateFile(device, 0, Shared, IntPtr.Zero, OpenExisting, 0, IntPtr.Zero))
            {
                if (handle.IsInvalid)
                    return false;
                // VOLUME_DISK_EXTENTS 的首个 DISK_EXTENT 在偏移 8。多段卷及无法确定物理盘号的卷均跳过。
                int count;
                var extents = new byte[32];
                if (!DeviceIoControl(handle, DiskExtents, null, 0, extents, extents.Length, out count, IntPtr.Zero)
                    || count < 32 || BitConverter.ToUInt32(extents, 0) != 1)
                    return false;
                int disk = BitConverter.ToInt32(extents, 8);
                var descriptor = new byte[4096];
                // 全零 STORAGE_PROPERTY_QUERY 表示查询设备描述符；偏移 28 是 STORAGE_BUS_TYPE。
                if (disk < 0 || !DeviceIoControl(handle, StorageProperty, new byte[12], 12, descriptor,
                    descriptor.Length, out count, IntPtr.Zero) || count < 36 || descriptor[8] != 0 || !IsPhysicalModel(descriptor, count))
                    return false;
                int bus = BitConverter.ToInt32(descriptor, 28);
                long available = 0;
                uint serial = 0;
                bool writable = false;
                if (!source)
                {
                    uint flags;
                    string root = device + @"\";
                    if (!GetVolumeInformation(root, IntPtr.Zero, 0, out serial, IntPtr.Zero, out flags, IntPtr.Zero, 0)
                        || !GetDiskFreeSpaceEx(root, out available, IntPtr.Zero, IntPtr.Zero) || available < 0)
                        return false;
                    writable = (flags & ReadOnlyVolume) == 0
                        && DeviceIoControl(handle, IsWritable, null, 0, null, 0, out count, IntPtr.Zero);
                    if (ResolveVolume(directory, true) != id)
                        return false;
                }
                Console.WriteLine("{0} {1} {2} {3} {4} {5} {6}", role, id, disk, bus, available, writable ? "W" : "R", serial);
                return true;
            }
        }

        public static void Run(string dataDirectory)
        {
            SetErrorMode(0x0001 | 0x8000); // 无媒体或设备已拔出时直接失败，禁止弹窗。
            if (!Describe(dataDirectory, "*"))
                return;
            foreach (var drive in DriveInfo.GetDrives())
            {
                if (drive.DriveType != DriveType.Fixed && drive.DriveType != DriveType.Removable)
                    continue;
                Describe(drive.Name, drive.Name.Substring(0, 1));
            }
        }
    }
}
