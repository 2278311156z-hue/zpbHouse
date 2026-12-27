using System;
using System.Diagnostics;
using System.IO;
using System.Net.NetworkInformation;
using System.Text;
using System.Windows.Forms;
using Microsoft.Win32;

namespace Qiju
{
    // The portable edition owns Java directly and only runs while its Windows user is signed in.
    sealed partial class Server
    {
        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        const string RunName = "Qiju.HouseServer";
        readonly string data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".zpb", "house");
        readonly object logLock = new object();
        Process worker;
        StreamWriter log;
        bool stopping, quitting;

        partial void PrepareFolder(string path)
        {
            Directory.CreateDirectory(path);
        }

        const int StartupRowHeight = 34;

        partial void ConfigureStartup()
        {
            Shortcut.Ensure();
            var auto = Ui.At(this, new CheckBox
            {
                Text = "登录 Windows 时自动启动并最小化到托盘",
                Font = Ui.Face(13, false)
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
            auto.Click += delegate
            {
                ChangeAutostart(auto);
            };
        }

        void WireEvents(ContextMenuStrip menu, bool quiet)
        {
            menu.Items.Add("停止服务并退出", null, delegate
            {
                Restore();
                if (worker == null)
                {
                    Close();
                    return;
                }
                if (stopping || ConfirmStop())
                {
                    quitting = true;
                    StopWorker();
                }
            });
            timer.Tick += Probe;
            Shown += delegate
            {
                StartWorker();
                if (quiet && worker != null)
                    ToTray(false);
            };
            FormClosing += delegate (object sender, FormClosingEventArgs e)
            {
                if (worker != null && e.CloseReason == CloseReason.UserClosing)
                {
                    e.Cancel = true;
                    ToTray(true);
                }
                else if (worker != null)
                    StopWorker();
            };
            FormClosed += delegate
            {
                CloseLog();
            };
        }

        string Command
        {
            get
            {
                return "\"" + Application.ExecutablePath + "\" " + Autostart;
            }
        }
        string ReadRun()
        {
            return Registry.GetValue(@"HKEY_CURRENT_USER\" + RunKey, RunName, "") as string ?? "";
        }

        void ChangeAutostart(CheckBox box)
        {
            try
            {
                using (var key = Registry.CurrentUser.CreateSubKey(RunKey))
                {
                    if (box.Checked)
                        key.SetValue(RunName, Command);
                    else if (ReadRun() == Command)
                        key.DeleteValue(RunName, false);
                }
            }
            catch (Exception ex) { box.Checked = !box.Checked; MessageBox.Show(this, ex.Message, Text); }
        }

        void Toggle(object sender, EventArgs args)
        {
            if (worker == null)
                StartWorker();
            else if (ConfirmStop())
                StopWorker();
        }

        void OnOutput(object sender, DataReceivedEventArgs evt)
        {
            if (evt.Data == null)
                return;
            lock (logLock)
            {
                try
                {
                    if (log != null)
                        log.WriteLine(evt.Data);
                }
                catch (IOException) { /* Keep draining even if the log disk is full. */ }
            }
        }

        void CloseLog()
        {
            lock (logLock)
            {
                try
                {
                    if (log != null)
                        log.Dispose();
                }
                catch (IOException) { }
                log = null;
            }
        }

        void StartWorker()
        {
            if (worker != null)
                return;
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
                var info = new ProcessStartInfo(java)
                {
                    Arguments = "-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dhouse.stdio=true "
                        + "-Dserver.port=" + Endpoint.Port + " \"-Dhouse.dir=" + data + "\" -jar \"" + jar + "\"",
                    WorkingDirectory = root,
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    RedirectStandardInput = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8,
                    StandardErrorEncoding = Encoding.UTF8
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
                else
                {
                    CloseLog();
                    toggle.Text = "启动服务";
                }
                lan.Text = localAddress.Text = "服务未启动";
                SetStatus("启动失败", ex.Message, Ui.Alert);
            }
        }

        void StopWorker()
        {
            if (worker == null || stopping)
                return;
            stopping = true;
            toggle.Enabled = false;
            manageClients.Enabled = copyClient.Enabled = copy.Enabled = enter.Enabled = false;
            SetStatus("正在停止", "正在保存授权状态并关闭数据库…", Ui.Blue);
            timer.Interval = 250;
            try
            {
                worker.StandardInput.WriteLine("STOP");
            }
            catch (IOException) { }
            finally { try { worker.StandardInput.Close(); } catch (IOException) { } }
        }

        async void Probe(object sender, EventArgs args)
        {
            var child = worker;
            if (probing || child == null)
                return;
            if (child.HasExited)
            {
                child.WaitForExit();
                child.Dispose();
                worker = null;
                CloseLog();
                timer.Stop();
                if (quitting)
                {
                    Close();
                    return;
                }
                manageClients.Enabled = copyClient.Enabled = copy.Enabled = enter.Enabled = false;
                toggle.Enabled = true;
                toggle.Text = "启动服务";
                license.Text = "";
                lan.Text = localAddress.Text = "服务未启动";
                if (stopping)
                    SetStatus("服务已停止", "点击“启动服务”恢复访问。", Ui.Muted);
                else
                {
                    SetStatus("服务异常退出", "请在数据目录查看 server.log，检查数据权限和端口占用。", Ui.Alert);
                    if (!Visible)
                        Restore();
                }
                return;
            }
            if (stopping)
                return;
            probing = true;
            try
            {
                var state = await Endpoint.Probe(new Uri(Endpoint.Local), 1800, probeCookies);
                if (IsDisposed || stopping || child.HasExited)
                    return;
                retrying = false;
                ApplyHealth(state);
            }
            catch (Exception ex)
            {
                if (IsDisposed || stopping)
                    return;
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
                    if (copy.Enabled)
                        copyClient.Enabled = copy.Enabled = false;
                    if (enter.Enabled)
                        manageClients.Enabled = enter.Enabled = false;
                    if (timer.Interval != 1800)
                        timer.Interval = 1800;
                }
            }
            finally { probing = false; }
        }
    }
}
