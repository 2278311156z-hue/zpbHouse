using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net.NetworkInformation;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace Qiju
{
    sealed class Server : Form
    {
        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        const string RunName = "Qiju.HouseServer";
        const string Autostart = "--tray";
        readonly string root = AppDomain.CurrentDomain.BaseDirectory;
        readonly string data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".zpb", "house");
        readonly Label status, hint, lan, localAddress, license;
        readonly Button copy, enter, toggle, copyClient, manageClients;
        readonly NotifyIcon tray;
        readonly System.Windows.Forms.Timer timer = new System.Windows.Forms.Timer { Interval = 650 };
        readonly object logLock = new object();
        // Reuse the launcher's anonymous session so probes do not create thousands of sessions.
        readonly System.Net.CookieContainer probeCookies = new System.Net.CookieContainer();
        Process worker;
        StreamWriter log;
        bool stopping, probing, quitting, retrying;
        DateTime started;

        [STAThread]
        static void Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            bool created;
            using (var signal = new EventWaitHandle(false, EventResetMode.AutoReset, @"Local\Qiju.HouseServer.9280", out created))
            {
                if (!created) { signal.Set(); return; }
                Shortcut.Ensure();
                using (var form = new Server(args.Length == 1 && args[0] == Autostart))
                {
                    var wait = ThreadPool.RegisterWaitForSingleObject(signal, delegate
                    {
                        if (form.IsHandleCreated && !form.IsDisposed) form.BeginInvoke((Action)form.Restore);
                    }, null, Timeout.Infinite, false);
                    try { Application.Run(form); }
                    finally { wait.Unregister(null); }
                }
            }
        }

        internal Server(bool quiet)
        {
            Ui.Window(this, "栖居管理服务端", 584, 492);
            DoubleBuffered = true;
            Ui.Brand(this, "栖居管理服务端", "统一管理局域网内的房源、图片与账号");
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
            Ui.Action(this, "数据目录", 451, 247, 104, 34, false, delegate
            {
                try { Directory.CreateDirectory(data); Process.Start(new ProcessStartInfo(data) { UseShellExecute = true }); }
                catch (Exception ex) { MessageBox.Show(this, ex.Message, Text); }
            });
            Ui.Text(this, "员工客户端", 27, 290, 88, 38, 14, false, Ui.Muted);
            copyClient = Ui.Action(this, "复制下载链接", 117, 291, 138, 34, true, delegate
            {
                try { Clipboard.SetText(lan.Text + "client"); copyClient.Text = "已复制链接"; }
                catch (Exception ex) { MessageBox.Show(this, ex.Message, Text); }
            });
            manageClients = Ui.Action(this, "客户端版本管理", 268, 291, 166, 34, false, OpenClient);
            manageClients.Enabled = copyClient.Enabled = false;
            Ui.Action(this, "备份目录", 451, 291, 104, 34, false, delegate
            {
                try
                {
                    string backups = Path.Combine(data, "backups");
                    Directory.CreateDirectory(backups);
                    Process.Start(new ProcessStartInfo(backups) { UseShellExecute = true });
                }
                catch (Exception ex) { MessageBox.Show(this, ex.Message, Text); }
            });
            Separator(342);
            var auto = Ui.At(this, new CheckBox {
                Text = "登录 Windows 时自动启动并最小化到托盘", Font = Ui.Face(13, false)
            }, 31, 352, 418, 33);
            try
            {
                // Keep an existing opt-in for this exact installation when upgrading the original launcher.
                var previous = "\"" + Path.Combine(root, "HouseServer.exe") + "\" " + Autostart;
                if (String.Equals(ReadRun(), previous, StringComparison.OrdinalIgnoreCase))
                    Registry.SetValue(@"HKEY_CURRENT_USER\" + RunKey, RunName, Command);
                auto.Checked = String.Equals(ReadRun(), Command, StringComparison.OrdinalIgnoreCase);
            }
            catch { auto.Enabled = false; }
            auto.Click += delegate { ChangeAutostart(auto); };
            Ui.Text(this, "关闭此窗口后服务继续运行。HTTP 仅限可信局域网使用。", 27, 386, 529, 28, 13, false, Ui.Muted);
            toggle = Ui.Action(this, "停止服务", 28, 426, 141, 42, false, Toggle);
            Ui.Action(this, "收起到托盘", 264, 426, 127, 42, false, delegate { ToTray(false); });
            enter = Ui.Action(this, "打开客户端", 401, 426, 154, 42, true, OpenClient);
            manageClients.Enabled = copyClient.Enabled = copy.Enabled = enter.Enabled = false;

            var menu = new ContextMenuStrip();
            menu.Items.Add("打开服务端", null, delegate { Restore(); });
            menu.Items.Add("停止服务并退出", null, delegate
            {
                Restore();
                if (worker == null) { Close(); return; }
                if (stopping || ConfirmStop()) { quitting = true; StopWorker(); }
            });
            tray = new NotifyIcon { Icon = Icon, Text = "栖居管理服务端", ContextMenuStrip = menu, Visible = true };
            tray.DoubleClick += delegate { Restore(); };
            timer.Tick += Probe;
            Shown += delegate { StartWorker(); if (quiet && worker != null) ToTray(false); };
            FormClosing += delegate(object sender, FormClosingEventArgs e)
            {
                if (worker != null && e.CloseReason == CloseReason.UserClosing)
                {
                    e.Cancel = true;
                    ToTray(true);
                }
                else if (worker != null) StopWorker();
            };
            FormClosed += delegate
            {
                timer.Dispose();
                tray.Visible = false;
                tray.Dispose();
                menu.Dispose();
                CloseLog();
            };
        }

        void Separator(int top) { Ui.At(this, new Panel { BackColor = Ui.Line }, 28, top, 528, 1); }
        void ToTray(bool explain)
        {
            Hide();
            if (explain) tray.ShowBalloonTip(2400, Text, "双击托盘图标恢复窗口，右键可停止服务并退出。", ToolTipIcon.Info);
        }

        void Restore()
        {
            Show();
            WindowState = FormWindowState.Normal;
            Activate();
        }

        string Command { get { return "\"" + Application.ExecutablePath + "\" " + Autostart; } }
        string ReadRun() { return Registry.GetValue(@"HKEY_CURRENT_USER\" + RunKey, RunName, "") as string ?? ""; }

        void ChangeAutostart(CheckBox box)
        {
            try
            {
                using (var key = Registry.CurrentUser.CreateSubKey(RunKey))
                {
                    if (box.Checked) key.SetValue(RunName, Command);
                    else if (ReadRun() == Command) key.DeleteValue(RunName, false);
                }
            }
            catch (Exception ex) { box.Checked = !box.Checked; MessageBox.Show(this, ex.Message, Text); }
        }

        void Copy(object sender, EventArgs args)
        {
            try { Clipboard.SetText(lan.Text); copy.Text = "已复制"; }
            catch { MessageBox.Show(this, "剪贴板暂时不可用，请手动输入内网地址。", Text); }
        }

        void OpenClient(object sender, EventArgs args)
        {
            try
            {
                var app = Path.Combine(root, "client", "栖居管理系统.exe");
                if (File.Exists(app)) Process.Start(app, Endpoint.Local + (sender == manageClients ? " --clients" : ""));
                else Process.Start(new ProcessStartInfo(Endpoint.Local) { UseShellExecute = true });
            }
            catch (Exception ex) { MessageBox.Show(this, ex.Message, Text); }
        }

        void Toggle(object sender, EventArgs args)
        {
            if (worker == null) StartWorker();
            else if (ConfirmStop()) StopWorker();
        }

        bool ConfirmStop()
        {
            return MessageBox.Show(this, "停止服务将断开所有客户端，确定继续吗？", Text,
                MessageBoxButtons.YesNo, MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2) == DialogResult.Yes;
        }

        void OnOutput(object sender, DataReceivedEventArgs evt)
        {
            if (evt.Data == null) return;
            lock (logLock)
            {
                try { if (log != null) log.WriteLine(evt.Data); }
                catch (IOException) { /* Keep draining even if the log disk is full. */ }
            }
        }

        void CloseLog()
        {
            lock (logLock)
            {
                try { if (log != null) log.Dispose(); } catch (IOException) { }
                log = null;
            }
        }

        void StartWorker()
        {
            if (worker != null) return;
            var java = Path.Combine(root, @"runtime\bin\java.exe");
            var jar = Path.Combine(root, @"app\server.jar");
            try
            {
                if (!File.Exists(java) || !File.Exists(jar))
                    throw new FileNotFoundException("缺少 runtime 或 app/server.jar，请完整解压服务端。");
                foreach (var end in IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners())
                    if (end.Port == Endpoint.Port)
                        throw new IOException("端口 " + Endpoint.Port + " 已被占用，请先关闭占用该端口的程序。");
                Directory.CreateDirectory(data);
                string path = Path.Combine(data, "server.log");
                if (File.Exists(path) && new FileInfo(path).Length > 5 * 1024 * 1024)
                {
                    File.Copy(path, path + ".previous", true);
                    File.WriteAllText(path, "");
                }
                log = new StreamWriter(path, true, new UTF8Encoding(false)) { AutoFlush = true };
                var info = new ProcessStartInfo(java) {
                    Arguments = "-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dhouse.stdio=true "
                        + "-Dserver.port=" + Endpoint.Port + " \"-Dhouse.dir=" + data + "\" -jar \"" + jar + "\"",
                    WorkingDirectory = root, CreateNoWindow = true, UseShellExecute = false,
                    RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8, StandardErrorEncoding = Encoding.UTF8
                };
                var child = new Process { StartInfo = info };
                child.OutputDataReceived += OnOutput;
                child.ErrorDataReceived += OnOutput;
                child.Start();
                worker = child;
                child.BeginOutputReadLine();
                child.BeginErrorReadLine();
                started = DateTime.Now;
                stopping = retrying = false;
                timer.Interval = 650;
                timer.Start();
                toggle.Enabled = true;
                toggle.Text = "停止服务";
                lan.Text = localAddress.Text = "等待服务启动";
                SetStatus("正在启动", "正在准备数据库和授权组件…", Ui.Blue);
            }
            catch (Exception ex)
            {
                if (worker != null)
                {
                    timer.Start();
                    StopWorker();
                }
                else { CloseLog(); toggle.Text = "启动服务"; }
                lan.Text = localAddress.Text = "服务未启动";
                SetStatus("启动失败", ex.Message, Ui.Alert);
            }
        }

        void StopWorker()
        {
            if (worker == null || stopping) return;
            stopping = true;
            toggle.Enabled = false;
            manageClients.Enabled = copyClient.Enabled = copy.Enabled = enter.Enabled = false;
            SetStatus("正在停止", "正在保存授权状态并关闭数据库…", Ui.Blue);
            timer.Interval = 250;
            try { worker.StandardInput.WriteLine("STOP"); }
            catch (IOException) { }
            finally { try { worker.StandardInput.Close(); } catch (IOException) { } }
        }

        void SetStatus(string text, string info, Color color)
        {
            if (status.Text != text) status.Text = text;
            if (status.ForeColor != color) status.ForeColor = color;
            if (hint.Text != info) hint.Text = info;
            string tooltip = "栖居 · " + text;
            if (tray.Text != tooltip) tray.Text = tooltip;
        }

        void ApplyHealth(Endpoint.State state)
        {
            string ip = state.lan;
            if (ip == "localhost" || ip == "127.0.0.1") ip = null;
            bool network = !String.IsNullOrWhiteSpace(ip);
            bool setup = state.setup == true;
            string address = network ? Endpoint.Parse(ip).AbsoluteUri : "无可用内网地址，仅本机可用";
            string licenseText = setup ? "待初始化" : state.status == "ACTIVE" ? "软件已授权"
                : state.status == "UNLICENSED" ? "待激活" : state.status == "EXPIRED" ? "授权已过期" : "请检查授权";
            // No invalidation or tray update for an unchanged heartbeat.
            if (lan.Text != address) { lan.Text = address; copy.Text = "复制地址"; copyClient.Text = "复制下载链接"; }
            // Display the same network interface used for LAN clients. Local initialization still uses loopback.
            string displayIp = network ? ip : "未检测到可用内网 IP";
            if (localAddress.Text != displayIp) localAddress.Text = displayIp;
            bool canShare = network && state.clientBuild > 0;
            if (manageClients.Enabled != (!setup && state.status == "ACTIVE")) manageClients.Enabled = !setup && state.status == "ACTIVE";
            if (copyClient.Enabled != canShare) copyClient.Enabled = canShare;
            if (copy.Enabled != network) copy.Enabled = network;
            if (!enter.Enabled) enter.Enabled = true;
            if (license.Text != licenseText) license.Text = licenseText;
            SetStatus("●  服务运行中", setup ? "首次使用，请在本机打开客户端，创建管理员。"
                : !network ? "请检查本机网络后重新启动服务。"
                : state.discovery == true ? "同网段客户端可自动发现此服务器，也可以手动填写内网地址。"
                : "自动发现暂不可用，请在客户端手动填写内网地址。", Ui.Success);
            if (timer.Interval != 6000) timer.Interval = 6000;
        }

        async void Probe(object sender, EventArgs args)
        {
            var child = worker;
            if (probing || child == null) return;
            if (child.HasExited)
            {
                child.WaitForExit();
                child.Dispose();
                worker = null;
                CloseLog();
                timer.Stop();
                if (quitting) { Close(); return; }
                manageClients.Enabled = copyClient.Enabled = copy.Enabled = enter.Enabled = false;
                toggle.Enabled = true;
                toggle.Text = "启动服务";
                license.Text = "";
                lan.Text = localAddress.Text = "服务未启动";
                if (stopping) SetStatus("服务已停止", "点击“启动服务”恢复访问。", Ui.Muted);
                else
                {
                    SetStatus("服务异常退出", "请在数据目录查看 server.log，检查数据权限和端口占用。", Ui.Alert);
                    if (!Visible) Restore();
                }
                return;
            }
            if (stopping) return;
            probing = true;
            try
            {
                var state = await Endpoint.Probe(new Uri(Endpoint.Local), 1800, probeCookies);
                if (IsDisposed || stopping || child.HasExited) return;
                retrying = false;
                ApplyHealth(state);
            }
            catch (Exception ex)
            {
                if (IsDisposed || stopping) return;
                if (enter.Enabled && !retrying)
                {
                    // A single slow probe should not redraw a healthy console.
                    retrying = true;
                    timer.Interval = 1800;
                    return;
                }
                if (enter.Enabled || (DateTime.Now - started).TotalSeconds > 30)
                {
                    SetStatus("连接异常", ex.Message, Ui.Alert);
                    if (copy.Enabled) copyClient.Enabled = copy.Enabled = false;
                    if (enter.Enabled) manageClients.Enabled = enter.Enabled = false;
                    if (timer.Interval != 1800) timer.Interval = 1800;
                }
            }
            finally { probing = false; }
        }
    }
}
