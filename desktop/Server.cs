using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Threading;
using System.Windows.Forms;

namespace Qiju
{
    sealed partial class Server : Form
    {
        const string Autostart = "--tray";
        readonly string root = AppDomain.CurrentDomain.BaseDirectory;
        readonly Label status, hint, lan, localAddress, license;
        readonly Button copy, enter, toggle, copyClient, manageClients;
        readonly NotifyIcon tray;
        readonly System.Windows.Forms.Timer timer = new System.Windows.Forms.Timer { Interval = 650 };
        // Reuse the launcher's anonymous session so probes do not create thousands of sessions.
        readonly System.Net.CookieContainer probeCookies = new System.Net.CookieContainer();
        bool probing, retrying;
        bool exiting;
        bool explainedTray;
        bool openingFolder;
        DateTime started;

        [STAThread]
        static void Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            bool created;
            using (var signal = new EventWaitHandle(false, EventResetMode.AutoReset, ActivationSignal, out created))
            {
                if (!created)
                {
                    signal.Set();
                    return;
                }
                using (var form = new Server(args.Length == 1 && args[0] == Autostart))
                {
                    var wait = ThreadPool.RegisterWaitForSingleObject(signal, delegate
                    {
                        if (form.IsHandleCreated && !form.IsDisposed)
                            form.BeginInvoke((Action)form.Restore);
                    }, null, Timeout.Infinite, false);
                    try
                    {
                        Application.Run(form);
                    }
                    finally { wait.Unregister(null); }
                }
            }
        }

        internal Server(bool quiet)
        {
            const int footerTop = 352 + StartupRowHeight;
            const int buttonTop = footerTop + 40;
            Ui.Window(this, "栖居房屋管理服务端", 584, buttonTop + 66);
            DoubleBuffered = true;
            Ui.Brand(this, "栖居房屋管理服务端", "统一管理局域网内的房源、图片与账号");
            status = Ui.Text(this, "正在启动", 27, 118, 270, 30, 18, true, Ui.Blue);
            hint = Ui.Text(this, "正在准备数据库和授权组件…", 27, 149, 530, 27, 13, false, Ui.Muted);
            license = Ui.Text(this, "", 320, 118, 236, 30, 13, false, Ui.Muted);
            license.TextAlign = ContentAlignment.MiddleRight;
            Separator(190);
            Ui.Text(this, "内网地址", 27, 202, 88, 38, 14, false, Ui.Muted);
            lan = Ui.Text(this, "等待服务启动", 117, 202, 323, 38, 15, true, Ui.Ink);
            copy = Ui.Action(this, "复制地址", 451, 203, 104, 34, false, Copy);
            Ui.Text(this, "本机地址", 27, 246, 88, 38, 14, false, Ui.Muted);
            localAddress = Ui.Text(this, "等待服务启动", 117, 246, 322, 38, 15, false, Ui.Ink);
            Ui.Text(this, "员工客户端", 27, 290, 88, 38, 14, false, Ui.Muted);
            copyClient = Ui.Action(this, "复制下载链接", 117, 291, 207, 34, true, delegate
            {
                try
                {
                    Clipboard.SetText(lan.Text + "client");
                    copyClient.Text = "已复制链接";
                }
                catch (Exception ex) { MessageBox.Show(this, ex.Message, Text); }
            });
            manageClients = Ui.Action(this, "客户端版本管理", 337, 291, 218, 34, false, OpenClient);
            manageClients.Enabled = copyClient.Enabled = false;
            Ui.Action(this, "备份目录", 451, 247, 104, 34, false, delegate
            {
                OpenFolder(Path.Combine(data, "backups"));
            });
            Separator(342);
            ConfigureStartup();
            Ui.Text(this, "关闭窗口会收起到托盘，服务继续运行。仅限可信局域网使用。", 27, footerTop, 529, 28, 13, false, Ui.Muted);
            toggle = Ui.Action(this, "停止服务", 28, buttonTop, 141, 42, false, Toggle);
            enter = Ui.Action(this, "打开客户端", 401, buttonTop, 154, 42, true, OpenClient);
            manageClients.Enabled = copyClient.Enabled = copy.Enabled = enter.Enabled = false;

            var menu = new ContextMenuStrip();
            menu.Items.Add("打开服务端", null, delegate
            {
                Restore();
            });
            FormClosing += HandleClose;
            WireEvents(menu, quiet);
            tray = new NotifyIcon { Icon = Icon, Text = "栖居房屋管理服务端", ContextMenuStrip = menu, Visible = true };
            tray.DoubleClick += delegate
            {
                Restore();
            };
            FormClosed += delegate
            {
                timer.Dispose();
                tray.Visible = false;
                tray.Dispose();
                menu.Dispose();
            };
        }

        void Separator(int top)
        {
            Ui.At(this, new Panel { BackColor = Ui.Line }, 28, top, 528, 1);
        }

        void HandleClose(object sender, FormClosingEventArgs args)
        {
            if (exiting || args.CloseReason != CloseReason.UserClosing)
                return;
            args.Cancel = true;
            ToTray(Visible && !explainedTray);
        }

        void ExitConsole()
        {
            exiting = true;
            Close();
        }

        void ToTray(bool explain)
        {
            Hide();
            if (explain)
            {
                explainedTray = true;
                tray.ShowBalloonTip(2400, Text, "双击托盘图标恢复窗口，右键可退出控制台。", ToolTipIcon.Info);
            }
        }

        void Restore()
        {
            Show();
            WindowState = FormWindowState.Normal;
            Activate();
        }

        partial void ConfigureStartup();

        async void OpenFolder(string path)
        {
            if (openingFolder)
                return;
            openingFolder = true;
            try
            {
                if (!await PrepareFolder(path) || IsDisposed)
                    return;
                Process window = Process.Start(new ProcessStartInfo(
                    Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "explorer.exe"),
                    "\"" + path + "\"")
                {
                    UseShellExecute = true
                });
                if (window != null)
                    window.Dispose();
            }
            catch (Exception ex)
            {
                if (!IsDisposed)
                    MessageBox.Show(this, "无法打开目录 " + path + "\n" + ex.Message, Text);
            }
            finally
            {
                openingFolder = false;
            }
        }

        void Copy(object sender, EventArgs args)
        {
            try
            {
                Clipboard.SetText(lan.Text);
                copy.Text = "已复制";
            }
            catch { MessageBox.Show(this, "剪贴板暂时不可用，请手动输入内网地址。", Text); }
        }

        static ProcessStartInfo ClientStartInfo(string serverRoot, bool manage)
        {
            string directory = Path.Combine(serverRoot, "client");
            string app = Path.Combine(directory, "栖居房屋管理系统.exe");
            if (!File.Exists(app))
                throw new FileNotFoundException("未找到桌面客户端，请修复安装或重新解压完整服务端。\n" + app, app);
            return new ProcessStartInfo(app, Endpoint.Local + (manage ? " --clients" : ""))
            {
                WorkingDirectory = directory,
                UseShellExecute = false
            };
        }

        void OpenClient(object sender, EventArgs args)
        {
            try
            {
                var start = ClientStartInfo(root, sender == manageClients);
                using (Process client = Process.Start(start))
                {
                    if (client == null)
                        throw new InvalidOperationException("客户端未启动，请检查安装是否完整。");
                }
            }
            catch (Exception ex)
            {
                MessageBox.Show(this, ex.Message, "无法打开桌面客户端", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }

        bool ConfirmStop()
        {
            return MessageBox.Show(this, "停止服务将断开所有客户端，确定继续吗？", Text,
                MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) == DialogResult.Yes;
        }

        void SetStatus(string text, string info, Color color)
        {
            if (status.Text != text)
                status.Text = text;
            if (status.ForeColor != color)
                status.ForeColor = color;
            if (hint.Text != info)
                hint.Text = info;
            string tooltip = "栖居 · " + text;
            if (tray.Text != tooltip)
                tray.Text = tooltip;
        }

        void ApplyHealth(Endpoint.State state)
        {
            string ip = state.lan;
            if (ip == "localhost" || ip == "127.0.0.1")
                ip = null;
            bool network = !String.IsNullOrWhiteSpace(ip);
            bool setup = state.setup == true;
            string address = network ? Endpoint.Parse(ip).AbsoluteUri : "无可用内网地址，仅本机可用";
            string licenseText = setup ? "待初始化" : state.status == "ACTIVE" ? "软件已授权"
                : state.status == "UNLICENSED" ? "待激活" : state.status == "EXPIRED" ? "授权已过期" : "请检查授权";
            // No invalidation or tray update for an unchanged heartbeat.
            if (lan.Text != address)
            {
                lan.Text = address;
                copy.Text = "复制地址";
                copyClient.Text = "复制下载链接";
            }
            // Display the same network interface used for LAN clients. Local initialization still uses loopback.
            string displayIp = network ? ip : "未检测到可用内网 IP";
            if (localAddress.Text != displayIp)
                localAddress.Text = displayIp;
            bool canShare = network && state.clientBuild > 0;
            if (manageClients.Enabled != (!setup && state.status == "ACTIVE"))
                manageClients.Enabled = !setup && state.status == "ACTIVE";
            if (copyClient.Enabled != canShare)
                copyClient.Enabled = canShare;
            if (copy.Enabled != network)
                copy.Enabled = network;
            if (!enter.Enabled)
                enter.Enabled = true;
            if (license.Text != licenseText)
                license.Text = licenseText;
            SetStatus("●  服务运行中", setup ? "首次使用，请在本机打开客户端，创建管理员。"
                : !network ? "当前仅本机可用。连接内网后将自动更新地址，无需重启服务。"
                : state.discovery == true ? "同网段客户端可自动发现此服务器，也可以手动填写内网地址。"
                : "自动发现暂不可用，请在客户端手动填写内网地址。", Ui.Success);
            if (timer.Interval != 6000)
                timer.Interval = 6000;
        }
    }
}
