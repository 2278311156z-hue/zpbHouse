using System;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.ServiceProcess;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Win32;

namespace Qiju
{
    // The installed console observes SCM. Closing it must never stop the background service.
    sealed partial class Server
    {
        const string ServiceName = "QijuHouseServer";
        readonly string data = Path.Combine(Environment.GetFolderPath(
            Environment.SpecialFolder.CommonApplicationData), "QijuHouse");
        CheckBox startOnBoot;
        bool changing;

        void WireEvents(ContextMenuStrip menu, bool quiet)
        {
            menu.Items.Add("退出控制台（服务继续运行）", null, delegate { Close(); });
            timer.Tick += ProbeService;
            Shown += delegate { timer.Start(); ProbeService(this, EventArgs.Empty); };
        }

        void ConfigureStartup()
        {
            startOnBoot = Ui.At(this, new CheckBox {
                Text = "开机自动启动服务（无需登录 Windows）", Font = Ui.Face(13, false),
                Enabled = false, AutoCheck = false
            }, 31, 352, 475, 33);
            startOnBoot.Click += delegate {
                ChangeService(startOnBoot.Checked ? "config " + ServiceName + " start= demand"
                    : "config " + ServiceName + " start= auto");
            };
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
            startOnBoot.Enabled = toggle.Enabled = false;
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
                using (var service = new ServiceController(ServiceName)) state = service.Status;
                var mode = Registry.GetValue(@"HKEY_LOCAL_MACHINE\SYSTEM\CurrentControlSet\Services\" + ServiceName, "Start", null);
                startOnBoot.Checked = Object.Equals(mode, 2);
                startOnBoot.Enabled = mode != null;
                bool stopped = state == ServiceControllerStatus.Stopped;
                bool running = state == ServiceControllerStatus.Running;
                toggle.Text = stopped ? "启动服务" : "停止服务";
                toggle.Enabled = stopped || running;
                if (!running)
                {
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
                }
                catch (Exception ex)
                {
                    if (IsDisposed || changing) return;
                    timer.Interval = 1000;
                    if (enter.Enabled && !retrying) { retrying = true; return; }
                    if (enter.Enabled || (DateTime.Now - started).TotalSeconds > 45)
                        Unavailable("连接异常", ex.Message, true);
                }
            }
            catch (Exception)
            {
                if (IsDisposed) return;
                timer.Interval = 4000;
                startOnBoot.Enabled = toggle.Enabled = false;
                Unavailable("无法读取服务", "请检查 Windows 服务“栖居管理服务端”，或重新运行安装程序进行修复。", true);
            }
            finally { probing = false; }
        }
    }
}
