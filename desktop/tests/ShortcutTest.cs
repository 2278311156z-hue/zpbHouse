using System;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;

namespace Qiju
{
    static class ShortcutTest
    {
        static void Check(bool condition, string description)
        {
            if (!condition)
                throw new InvalidOperationException(description);
        }

        [STAThread]
        static void Main()
        {
            // Synthetic files in a fresh test directory. No real user or shared desktop involved.
            string root = AppDomain.CurrentDomain.BaseDirectory;
            string desktop = Directory.CreateDirectory(Path.Combine(root, "用户桌面")).FullName;
            string shared = Directory.CreateDirectory(Path.Combine(root, "公共桌面")).FullName;
            string folder = Directory.CreateDirectory(Path.Combine(root, "房屋 管理")).FullName;
            dynamic shell = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell", true));
            foreach (string name in new[] { "栖居房屋管理系统", "栖居房屋管理服务端" })
            {
                string exe = Path.Combine(folder, name + ".exe");
                string link = Path.Combine(desktop, name + ".lnk");
                File.WriteAllText(exe, "test fixture");
                Shortcut.Ensure(exe, desktop, shared);
                Check(File.Exists(link), "missing shortcut");
                dynamic info = shell.CreateShortcut(link);
                Check(info.TargetPath == exe && info.WorkingDirectory == folder && info.Arguments == "", "unexpected shortcut configuration");
                Marshal.ReleaseComObject(info);
                var bytes = File.ReadAllBytes(link);
                var stamp = File.GetLastWriteTimeUtc(link);
                Shortcut.Ensure(exe, desktop, shared);
                Check(File.GetLastWriteTimeUtc(link) == stamp && File.ReadAllBytes(link).SequenceEqual(bytes), "overwrote shortcut");
                string alias = Path.Combine(desktop, name + " - 原名称.lnk");
                File.Move(link, alias);
                Shortcut.Ensure(exe, desktop, shared);
                Check(!File.Exists(link), "duplicated renamed link");
                File.Move(alias, Path.Combine(shared, Path.GetFileName(alias)));
                Shortcut.Ensure(exe, desktop, shared);
                Check(!File.Exists(link), "duplicated public link");
            }
            Marshal.ReleaseComObject(shell);
            Check(Directory.GetFiles(desktop).Length == 0, "left temporary files");
            string other = Directory.CreateDirectory(Path.Combine(root, "其他")).FullName;
            string unrelated = Path.Combine(desktop, "栖居房屋管理系统.lnk");
            File.WriteAllText(unrelated, "preserve");
            Shortcut.Ensure(Path.Combine(folder, "栖居房屋管理系统.exe"), desktop, other);
            Check(File.ReadAllText(unrelated) == "preserve", "overwrote unrelated file");
            Shortcut.Ensure(Path.Combine(root, "ShortcutTest.exe"), desktop, other);
            Check(Directory.GetFiles(desktop).Length == 1, "created link for wrong executable");
            Console.WriteLine("PASS: Chinese shortcut names, target, working directory, idempotence, renamed and public links, unrelated files.");
        }
    }
}
