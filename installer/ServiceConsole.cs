using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.ServiceProcess;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace Qiju
{
    // The installed console observes SCM. Closing it must never stop the background service.
    sealed partial class Server
    {
        const string ServiceName = "QijuHouseServer";
        const int StartupRowHeight = 36;
        Label startupState, sleepState, recoveryState;
        readonly string data = Path.Combine(Environment.GetFolderPath(
            Environment.SpecialFolder.CommonApplicationData), "QijuHouse");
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
            string text = "●  " + (enabled == true ? on : enabled == false ? off : unknown);
            var color = enabled == true ? Ui.Success : enabled == false ? Ui.Alert : Ui.Muted;
            if (label.Text != text) label.Text = text;
            if (label.ForeColor != color) label.ForeColor = color;
        }

        void ShowPolicies(bool? startup, bool? recovery)
        {
            Indicator(startupState, startup, "开机自启", "开机自启未启用", "开机自启未确认");
            Indicator(recoveryState, recovery, "异常自动恢复", "异常恢复未启用", "异常恢复未确认");
        }

        void ShowSleep(bool healthy, bool stopped = false)
        {
            bool? ac = healthy ? ServicePower.OnMains() : null;
            string idle = stopped ? "防睡眠已暂停" : ac == false ? "电池供电 · 可睡眠" : "防睡眠未确认";
            Indicator(sleepState, ac == true ? ServiceStatus.SleepBlocked() : null,
                "接电防睡眠", "防睡眠未生效", idle);
        }

        void WireEvents(ContextMenuStrip menu, bool quiet)
        {
            menu.Items.Add("退出控制台（服务继续运行）", null, delegate { Close(); });
            timer.Tick += ProbeService;
            Shown += delegate { timer.Start(); ProbeService(this, EventArgs.Empty); };
        }

        void Toggle(object sender, EventArgs args)
        {
            if (toggle.Text == "启动服务") ChangeService("start " + ServiceName);
            else if (ConfirmStop()) ChangeService("stop " + ServiceName);
        }

        // Only the OS service control operation requests elevation. The desktop client stays non-elevated.
        async void ChangeService(string command)
        {
            if (changing) return;
            changing = true;
            toggle.Enabled = false;
            try
            {
                using (var p = Process.Start(new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "sc.exe"), command) {
                    UseShellExecute = true, Verb = "runas", WindowStyle = ProcessWindowStyle.Hidden
                }))
                {
                    await Task.Run(() => p.WaitForExit());
                    if (p.ExitCode != 0) throw new InvalidOperationException("Windows 服务操作失败，错误码 " + p.ExitCode + "。请检查管理员权限和服务状态。");
                }
            }
            catch (Win32Exception ex) { if (ex.NativeErrorCode != 1223) MessageBox.Show(this, ex.Message, Text); }
            catch (Exception ex) { MessageBox.Show(this, ex.Message, Text); }
            finally
            {
                changing = false;
                if (!IsDisposed) { timer.Interval = 650; ProbeService(this, EventArgs.Empty); }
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
            if (probing || changing || IsDisposed) return;
            probing = true;
            try
            {
                ServiceControllerStatus state;
                using (var service = new ServiceController(ServiceName))
                {
                    state = service.Status;
                    ShowPolicies(ServiceStatus.AutoStart(service), ServiceStatus.Recovery(ServiceName));
                }
                bool stopped = state == ServiceControllerStatus.Stopped;
                bool running = state == ServiceControllerStatus.Running;
                toggle.Text = stopped ? "启动服务" : "停止服务";
                toggle.Enabled = stopped || running;
                if (!running)
                {
                    ShowSleep(false, stopped);
                    timer.Interval = stopped ? 2500 : 650;
                    started = DateTime.MinValue;
                    retrying = false;
                    if (stopped) Unavailable("服务已停止", "点击“启动服务”恢复访问。若启动失败，请查看数据目录中的 server.log。", true);
                    else if (state == ServiceControllerStatus.StopPending)
                        Unavailable("正在停止", "正在关闭数据库，请稍候。", false);
                    else Unavailable("正在启动", "正在等待后台服务就绪。", false);
                    return;
                }
                if (started == DateTime.MinValue) started = DateTime.Now;
                try
                {
                    var health = await Endpoint.Probe(new Uri(Endpoint.Local), 1800, probeCookies);
                    if (IsDisposed || changing) return;
                    if (health.demo == true) throw new InvalidDataException("检测到演示服务，请核对端口。");
                    retrying = false;
                    ApplyHealth(health);
                    ShowSleep(true);
                }
                catch (Exception ex)
                {
                    if (IsDisposed || changing) return;
                    ShowSleep(false);
                    timer.Interval = 1000;
                    if (enter.Enabled && !retrying) { retrying = true; return; }
                    if (enter.Enabled || (DateTime.Now - started).TotalSeconds > 45)
                        Unavailable("连接异常", ex.Message, true);
                }
            }
            catch (Exception)
            {
                if (IsDisposed) return;
                ShowPolicies(null, null);
                ShowSleep(false);
                timer.Interval = 4000;
                toggle.Enabled = false;
                Unavailable("无法读取服务", "请检查 Windows 服务“栖居管理服务端”，或重新运行安装程序进行修复。", true);
            }
            finally { probing = false; }
        }
    }
}
