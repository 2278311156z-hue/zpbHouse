using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Security.Principal;
using System.ServiceProcess;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace Qiju
{
    // 安装版控制台只监控 Windows 服务，关闭窗口不会停止后台服务。
    sealed partial class Server
    {
        const string ServiceName = "QijuHouseServer";
        const int StartupRowHeight = 36;
        Label startupState, sleepState, recoveryState;
        readonly ServiceFolders folders = new ServiceFolders(Path.Combine(Environment.GetFolderPath(
            Environment.SpecialFolder.CommonApplicationData), "QijuHouse"));
        string data
        {
            get
            {
                return folders.Data;
            }
        }
        bool changing;

        partial void ConfigureStartup()
        {
            Ui.Text(this, "运行保障", 27, 352, 88, 30, 14, false, Ui.Muted);
            startupState = Ui.Text(this, "开机自启检测中", 117, 352, 135, 30, 13, false, Ui.Muted);
            sleepState = Ui.Text(this, "防睡眠检测中", 260, 352, 150, 30, 13, false, Ui.Muted);
            recoveryState = Ui.Text(this, "异常恢复检测中", 420, 352, 135, 30, 13, false, Ui.Muted);
        }

        static void Indicator(Label label, bool? enabled, string on, string off, string unknown)
        {
            if (!enabled.HasValue)
            {
                SetIndicator(label, unknown, Ui.Muted);
                return;
            }
            if (enabled.Value)
                SetIndicator(label, on, Ui.Success);
            else
                SetIndicator(label, off, Ui.Alert);
        }

        static void SetIndicator(Label label, string message, System.Drawing.Color color)
        {
            string text = "●  " + message;
            if (label.Text != text)
                label.Text = text;
            if (label.ForeColor != color)
                label.ForeColor = color;
        }

        void ShowPolicies(bool? startup, bool? recovery)
        {
            Indicator(startupState, startup, "开机自启", "开机自启未启用", "开机自启未确认");
            Indicator(recoveryState, recovery, "异常自动恢复", "异常恢复未启用", "异常恢复未确认");
        }

        void ShowPowerStatus()
        {
            // 电池供电时允许系统睡眠，只有确认接电后才检查服务是否持有防睡眠请求。
            bool? onMains = ServicePower.OnMains();
            if (onMains == true)
                Indicator(sleepState, ServiceStatus.SleepBlocked(), "接电防睡眠", "防睡眠未生效", "防睡眠未确认");
            else
                SetIndicator(sleepState, onMains == false ? "电池供电 · 可睡眠" : "防睡眠未确认", Ui.Muted);
        }

        void WireEvents(ContextMenuStrip menu, bool quiet)
        {
            menu.Items.Add("退出控制台（服务继续运行）", null, delegate
            {
                ExitConsole();
            }).Name = "exit";
            timer.Tick += ProbeService;
            Shown += delegate
            {
                if (quiet)
                    ToTray(false);
                timer.Start();
                ProbeService(this, EventArgs.Empty);
            };
        }

        async Task<bool> PrepareFolder(string path)
        {
            if (ServiceFolders.CanList(path))
                return true;

            // Windows 管理员的普通桌面进程同样会受到 UAC 令牌过滤。
            // 不提升控制台或客户端，读权限只授予当前交互账号。
            SecurityIdentifier user;
            string account;
            using (WindowsIdentity identity = WindowsIdentity.GetCurrent())
            {
                user = identity.User;
                account = identity.Name;
            }
            string notice = "是否允许 Windows 账号 " + account + " 长期只读访问以下目录？\n\n"
                + path + "\n权限范围包括该目录中的所有备份。\n\n"
                + "包含账号和业务数据，请仅授权给可信的维护人员。确认后需由 Windows 管理员批准。";
            if (MessageBox.Show(this, notice, "申请目录只读权限", MessageBoxButtons.YesNo,
                MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) != DialogResult.Yes)
                return false;
            try
            {
                using (var process = Process.Start(folders.ReadGrant(path, user)))
                {
                    await Task.Run(() => process.WaitForExit());
                    if (process.ExitCode != 0 || !ServiceFolders.CanList(path))
                        throw new UnauthorizedAccessException("未取得读取权限，请联系 Windows 管理员检查该目录的安全设置。");
                }
            }
            catch (Win32Exception ex)
            {
                if (ex.NativeErrorCode != 1223)
                    throw;
                return false;
            }
            return true;
        }

        void Toggle(object sender, EventArgs args)
        {
            if (toggle.Text == "启动服务")
                ChangeService("start " + ServiceName);
            else if (ConfirmStop())
                ChangeService("stop " + ServiceName);
        }

        // 启动和停止服务时仅提升 sc.exe 权限，客户端仍以普通用户运行。
        async void ChangeService(string command)
        {
            if (changing)
                return;
            changing = true;
            toggle.Enabled = false;
            try
            {
                using (var process = Process.Start(new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "sc.exe"), command)
                {
                    UseShellExecute = true,
                    Verb = "runas",
                    WindowStyle = ProcessWindowStyle.Hidden
                }))
                {
                    await Task.Run(() => process.WaitForExit());
                    if (process.ExitCode != 0)
                        throw new InvalidOperationException("Windows 服务操作失败，错误码 " + process.ExitCode + "。请检查管理员权限和服务状态。");
                }
            }
            catch (Win32Exception ex) { if (ex.NativeErrorCode != 1223) MessageBox.Show(this, ex.Message, Text); }
            catch (Exception ex) { MessageBox.Show(this, ex.Message, Text); }
            finally
            {
                changing = false;
                if (!IsDisposed)
                {
                    timer.Interval = 650;
                    ProbeService(this, EventArgs.Empty);
                }
            }
        }

        void Unavailable(string title, string detail, bool error)
        {
            copyClient.Enabled = manageClients.Enabled = copy.Enabled = enter.Enabled = false;
            license.Text = "";
            lan.Text = localAddress.Text = "—";
            SetStatus(title, detail, error ? Ui.Alert : Ui.Blue);
        }

        async void ProbeService(object sender, EventArgs args)
        {
            if (probing || changing || IsDisposed)
                return;
            probing = true;
            try
            {
                ServiceControllerStatus state;
                using (var service = new ServiceController(ServiceName))
                {
                    state = service.Status;
                    ShowPolicies(ServiceStatus.AutoStart(service), ServiceStatus.Recovery(ServiceName));
                }
                if (!ShowServiceState(state))
                    return;
                await ProbeApplication();
            }
            catch (Exception)
            {
                if (IsDisposed)
                    return;
                ShowPolicies(null, null);
                SetIndicator(sleepState, "防睡眠未确认", Ui.Muted);
                timer.Interval = 4000;
                toggle.Enabled = false;
                Unavailable("无法读取服务", "请检查 Windows 服务“栖居房屋管理服务端”，或重新运行安装程序进行修复。", true);
            }
            finally { probing = false; }
        }

        // Windows 服务已运行只表示进程已启动，房管接口仍可能正在初始化。
        bool ShowServiceState(ServiceControllerStatus state)
        {
            bool stopped = state == ServiceControllerStatus.Stopped;
            bool running = state == ServiceControllerStatus.Running;
            toggle.Text = stopped ? "启动服务" : "停止服务";
            toggle.Enabled = stopped || running;
            if (running)
                return true;

            SetIndicator(sleepState, stopped ? "防睡眠已暂停" : "防睡眠未确认", Ui.Muted);
            timer.Interval = stopped ? 2500 : 650;
            started = DateTime.MinValue;
            retrying = false;
            if (stopped)
                Unavailable("服务已停止", "点击“启动服务”恢复访问。若启动失败，请联系管理员检查 %ProgramData%\\QijuHouse\\server.log。", true);
            else if (state == ServiceControllerStatus.StopPending)
                Unavailable("正在停止", "正在关闭数据库，请稍候。", false);
            else
                Unavailable("正在启动", "正在等待后台服务就绪。", false);
            return false;
        }

        async Task ProbeApplication()
        {
            if (started == DateTime.MinValue)
                started = DateTime.Now;
            try
            {
                var health = await Endpoint.Probe(new Uri(Endpoint.Local), 1800, probeCookies);
                if (IsDisposed || changing)
                    return;
                if (health.demo == true)
                    throw new InvalidDataException("检测到演示服务，请核对端口。");
                retrying = false;
                ApplyHealth(health);
                ShowPowerStatus();
            }
            catch (Exception ex)
            {
                if (IsDisposed || changing)
                    return;
                SetIndicator(sleepState, "防睡眠未确认", Ui.Muted);
                timer.Interval = 1000;
                // 运行中首次超时先重试，启动中则允许后台进行数据库初始化。
                if (enter.Enabled && !retrying)
                {
                    retrying = true;
                    return;
                }
                if (enter.Enabled || (DateTime.Now - started).TotalSeconds > 45)
                    Unavailable("连接异常", ex.Message, true);
            }
        }
    }

    internal sealed class ServiceFolders
    {
        internal readonly string Data;
        readonly string backups;

        internal ServiceFolders(string data)
        {
            Data = Path.GetFullPath(data);
            backups = Path.Combine(Data, "backups");
        }

        internal static bool CanList(string path)
        {
            try
            {
                // Directory.Exists 并不表示资源管理器能列出目录内容。
                using (var entries = Directory.EnumerateFileSystemEntries(path).GetEnumerator())
                    entries.MoveNext();
                return true;
            }
            catch (UnauthorizedAccessException)
            {
                return false;
            }
        }

        internal ProcessStartInfo ReadGrant(string path, SecurityIdentifier user)
        {
            string target = Path.GetFullPath(path);
            if (!string.Equals(target, backups, StringComparison.OrdinalIgnoreCase))
                throw new InvalidOperationException("仅可授权栖居的备份目录。");
            if ((File.GetAttributes(Data) & FileAttributes.ReparsePoint) != 0 ||
                (File.GetAttributes(backups) & FileAttributes.ReparsePoint) != 0)
                throw new IOException("目录为链接，请联系管理员核对实际存储位置。");

            // 只允许当前账号读取备份目录及其后代，不给数据库、日志授予权限。
            return new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "icacls.exe"),
                "\"" + target + "\" /grant *" + user.Value + ":(OI)(CI)R /L")
            {
                UseShellExecute = true,
                Verb = "runas",
                WindowStyle = ProcessWindowStyle.Hidden
            };
        }
    }
}
