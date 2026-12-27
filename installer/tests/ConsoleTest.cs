using System;
using System.Diagnostics;
using System.IO;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Windows.Forms;

namespace Qiju
{
    // 仅在隔离测试进程中编译。不显示窗口、不启动服务、不弹 UAC。
    sealed partial class Server
    {
        static void CheckConsole(bool condition, string reason)
        {
            if (!condition)
                throw new InvalidDataException(reason);
        }

        internal static void CheckTray()
        {
            using (var window = new Server(false))
            {
                window.tray.Visible = false;
                CheckConsole(window.Handle != IntPtr.Zero, "Missing console handle.");
                int backupButtons = 0;
                foreach (Control control in window.Controls)
                {
                    CheckConsole(control.Text != "收起到托盘" && control.Text != "数据目录", "Redundant console button.");
                    if (control.Text == "备份目录")
                        backupButtons++;
                }
                CheckConsole(backupButtons == 1, "Expected one direct backup button.");
                CheckConsole(ActivationSignal.EndsWith(typeof(Server).Module.ModuleVersionId.ToString("N")),
                    "The installed console must not wake another build or the portable server.");
                window.Close();
                CheckConsole(!window.IsDisposed && !window.Visible, "Close must keep the console in the tray.");
                window.tray.ContextMenuStrip.Items["exit"].PerformClick();
                CheckConsole(window.IsDisposed, "The tray exit command must close the console.");
            }
        }

        internal static void CheckClient(string testRoot)
        {
            string directory = Directory.CreateDirectory(Path.Combine(testRoot, "服务 端", "client")).FullName;
            string rootPath = Path.GetDirectoryName(directory);
            string app = Path.Combine(directory, "栖居房屋管理系统.exe");
            try
            {
                ClientStartInfo(rootPath, false);
                throw new InvalidDataException("Missing EXE must not fall back to a browser.");
            }
            catch (FileNotFoundException ex)
            {
                CheckConsole(ex.FileName == app, "Unexpected missing client.");
            }
            File.WriteAllText(app, "fixture");
            foreach (bool manage in new[] { false, true })
            {
                var info = ClientStartInfo(rootPath, manage);
                CheckConsole(!info.UseShellExecute && info.FileName == app && info.WorkingDirectory == directory,
                    "Only the packaged desktop application should be launched.");
                CheckConsole(info.Arguments == Endpoint.Local + (manage ? " --clients" : ""), "Wrong client arguments.");
            }
        }

        static void VerifyGrant(ServiceFolders folders, string path, SecurityIdentifier user, string rights)
        {
            // 仅对测试进程刚创建的目录追加本账号读取权限，不触及正式目录或请求提升。
            ProcessStartInfo info = folders.ReadGrant(path, user);
            CheckConsole(info.UseShellExecute && info.Verb == "runas", "Missing UAC.");
            CheckConsole(info.Arguments == "\"" + path + "\" /grant *" + user.Value + ":" + rights + " /L",
                "Only allow the specified user to read the selected folder.");
            info.UseShellExecute = false;
            info.Verb = "";
            info.CreateNoWindow = true;
            using (var grant = Process.Start(info))
            {
                grant.WaitForExit();
                CheckConsole(grant.ExitCode == 0, "Unable to add a read-only grant.");
            }
        }

        internal static void CheckFolder(string testRoot)
        {
            string path = Directory.CreateDirectory(Path.Combine(testRoot, "模拟数据")).FullName;
            string backups = Directory.CreateDirectory(Path.Combine(path, "backups")).FullName;
            string photo = Path.Combine(backups, "photo.jpg");
            File.WriteAllText(photo, "test");
            var folders = new ServiceFolders(path);
            var original = Directory.GetAccessControl(path);
            using (WindowsIdentity current = WindowsIdentity.GetCurrent())
            {
                SecurityIdentifier user = current.User;
                try
                {
                    folders.ReadGrant(Path.Combine(path, "backups", ".."), user);
                    throw new InvalidDataException("Off-scope grants must be rejected.");
                }
                catch (InvalidOperationException) { }
                var limited = new DirectorySecurity();
                limited.SetAccessRuleProtection(true, false);
                limited.AddAccessRule(new FileSystemAccessRule(user, FileSystemRights.ReadPermissions
                    | FileSystemRights.ChangePermissions, InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit,
                    PropagationFlags.None, AccessControlType.Allow));
                try
                {
                    // 模拟管理员操作：icacls 打开子目录需要能读取父目录，批准后再模拟令牌受限的控制台。
                    VerifyGrant(folders, backups, user, "(OI)(CI)R");
                    Directory.SetAccessControl(path, limited);
                    CheckConsole(!ServiceFolders.CanList(path), "Backup access must not grant parent access.");
                    CheckConsole(ServiceFolders.CanList(backups) && Directory.Exists(backups), "Cannot open backups without parent access.");
                    CheckConsole(File.ReadAllText(photo) == "test", "Missing backup file access.");
                    try
                    {
                        File.WriteAllText(photo, "unexpected");
                        throw new InvalidDataException("The grant allowed writes.");
                    }
                    catch (UnauthorizedAccessException) { }
                }
                finally
                {
                    // SetAccessControl 仅写回已标记修改的部分，显式还原隔离目录的访问控制表。
                    var restored = new DirectorySecurity();
                    restored.SetSecurityDescriptorBinaryForm(original.GetSecurityDescriptorBinaryForm(),
                        AccessControlSections.Access);
                    Directory.SetAccessControl(path, restored);
                }
                CheckConsole(ServiceFolders.CanList(path), "Temporary folder permissions were not restored.");
            }
        }
    }

    internal static class ConsoleTest
    {
        [STAThread]
        static int Main(string[] args)
        {
            try
            {
                Server.CheckTray();
                Server.CheckClient(args[0]);
                Server.CheckFolder(args[0]);
                Console.WriteLine("OK: build-specific console, desktop launch, tray, restricted folder and inherited read-only access.");
                return 0;
            }
            catch (Exception ex)
            {
                Console.Error.WriteLine(ex);
                return 1;
            }
        }
    }
}
