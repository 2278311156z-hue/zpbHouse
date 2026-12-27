using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace Qiju
{
    // The server supplies a version and policy only. Download URL, file names, publisher and launch
    // arguments stay under native client control. The heartbeat uses a dedicated anonymous session.
    internal sealed class ClientPolicy
    {
        public long build
        {
            get; set;
        }
        public bool force
        {
            get; set;
        }
    }

    internal sealed class ClientHeartbeat
    {
        readonly Uri origin;
        readonly string instance, device;
        readonly long build;
        readonly CookieContainer cookies = new CookieContainer();
        readonly System.Threading.SemaphoreSlim gate = new System.Threading.SemaphoreSlim(1);
        string csrf;

        internal ClientHeartbeat(Uri server, string instance, string root, long version)
        {
            this.origin = server;
            this.instance = instance;
            build = version;
            device = Device(root, instance);
        }

        static string Device(string root, string instance)
        {
            // A random installation ID, independent of the user account, business data and network address.
            string seed = Environment.MachineName;
            try
            {
                Directory.CreateDirectory(root);
                var file = Path.Combine(root, "computer.id");
                if (!File.Exists(file))
                {
                    try
                    {
                        using (var writer = new StreamWriter(new FileStream(file, FileMode.CreateNew, FileAccess.Write)))
                            writer.Write(Guid.NewGuid().ToString("N"));
                    }
                    catch (IOException) { }
                }
                var info = new FileInfo(file);
                if (info.Exists && info.Length < 128)
                {
                    string text = File.ReadAllText(file).Trim();
                    if (ServerChoice.ValidId(text))
                        seed = text;
                }
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
            using (var sha = SHA256.Create())
                return BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(instance + "|" + seed)), 0, 16)
                    .Replace("-", "").ToLowerInvariant();
        }

        ClientPolicy Report(string state)
        {
            var json = new JavaScriptSerializer { MaxJsonLength = 2048 };
            var data = Encoding.UTF8.GetBytes(json.Serialize(new
            {
                id = device,
                name = Environment.MachineName,
                build,
                state
            }));
            var request = WebRequest.CreateHttp(new Uri(origin, "/api/client-release/heartbeat"));
            request.Method = "POST";
            request.AllowAutoRedirect = false;
            request.KeepAlive = false;
            request.Proxy = null;
            request.CookieContainer = cookies;
            request.Timeout = request.ReadWriteTimeout = 3000;
            request.ContentType = "application/json";
            request.Headers["X-CSRF-TOKEN"] = csrf;
            request.Headers["X-Qiju-Pilot"] = "1";
            request.ContentLength = data.Length;
            try
            {
                using (var stream = request.GetRequestStream())
                    stream.Write(data, 0, data.Length);
                using (var res = (HttpWebResponse)request.GetResponse())
                using (var reader = new StreamReader(res.GetResponseStream(), Encoding.UTF8))
                {
                    if (res.StatusCode != HttpStatusCode.OK)
                        throw new InvalidDataException();
                    var buffer = new char[2048];
                    int n = reader.ReadBlock(buffer, 0, buffer.Length);
                    if (n == buffer.Length)
                        throw new InvalidDataException();
                    var policy = json.Deserialize<ClientPolicy>(new string(buffer, 0, n));
                    if (policy == null || policy.build < 0)
                        throw new InvalidDataException();
                    return policy;
                }
            }
            catch (WebException ex)
            {
                if (ex.Response != null)
                    ex.Response.Dispose();
                throw;
            }
        }

        // 下载沿用独立心跳会话，未选中的设备和旧服务端仍返回全员包。
        internal ClientUpdate Download()
        {
            return ClientUpdate.Download(origin, cookies);
        }

        internal async Task<ClientPolicy> Send(string state)
        {
            await gate.WaitAsync();
            try
            {
                if (csrf == null)
                {
                    var info = await Endpoint.Probe(origin, 3000, cookies);
                    if (info.product != "qiju-house" || info.instanceId != instance)
                        throw new InvalidDataException("服务器标识已变更，请重新连接。");
                    csrf = info.csrf;
                }
                return await Task.Run(() => Report(state));
            }
            catch (Exception) { csrf = null; throw; }
            finally { gate.Release(); }
        }
    }

    // All transitions run on the UI thread. A busy form, minimized window, login page or sleeping
    // WebView does not pause this timer. Only a freshly rechecked, signed build can trigger a restart.
    internal sealed class UpdatePlan
    {
        internal const int GraceSeconds = 60;
        readonly long current;
        readonly Func<long> now;
        long deadline;
        internal long Target
        {
            get; private set;
        }
        internal bool Required
        {
            get
            {
                return Target != 0;
            }
        }
        internal int Seconds
        {
            get
            {
                return (int)Math.Max(0, (deadline - now() + 999) / 1000);
            }
        }
        internal UpdatePlan(long current, Func<long> now)
        {
            this.current = current;
            this.now = now;
        }

        internal bool Apply(ClientPolicy policy)
        {
            long target = policy.force && policy.build > current ? policy.build : 0;
            if (target == Target)
                return false;
            Target = target;
            deadline = target == 0 ? 0 : now() + GraceSeconds * 1000L;
            return true;
        }

        internal bool Matches(ClientUpdate update)
        {
            return Required && update != null && update.Build == Target && update.Build > current;
        }
    }

    partial class Workspace
    {
        readonly Stopwatch elapsed = Stopwatch.StartNew();
        ClientHeartbeat heartbeat;
        UpdatePlan plan;
        Timer pulse;
        Panel notice;
        Label countdown, instruction;
        Button updateNow;
        long nextReport, retryAt;
        bool running, failed, lockAtStartup, restartNow, finishing;
        ClientUpdate prepared;
        string progress;
        long reportedBuild = -1;
        bool reportedForce;

        bool Leaving
        {
            get
            {
                return IsDisposed || Disposing || ChangeServer || !IsHandleCreated;
            }
        }
        bool Required
        {
            get
            {
                return plan != null && plan.Required;
            }
        }

        protected void EnableUpdates(string instance, long initialTarget)
        {
            heartbeat = new ClientHeartbeat(origin, instance, dataFolder, ClientUpdate.Current);
            progress = Client.JustUpdated ? "updated" : "idle";
            plan = new UpdatePlan(ClientUpdate.Current, () => elapsed.ElapsedMilliseconds);
            lockAtStartup = initialTarget > ClientUpdate.Current;
            if (lockAtStartup)
            {
                plan.Apply(new ClientPolicy { build = initialTarget, force = true });
                progress = "countdown";
            }
            pulse = new Timer { Interval = 400 };
            pulse.Tick += delegate
            {
                TickPolicy();
            };
            Shown += delegate
            {
                pulse.Start();
                TickPolicy();
            };
            FormClosed += delegate
            {
                pulse.Stop();
                pulse.Dispose();
            };
        }

        void CreateNotice()
        {
            notice = new Panel { Dock = DockStyle.Top, Height = Ui.D(66), BackColor = Color.FromArgb(255, 246, 224) };
            countdown = Ui.Text(notice, "", 24, 6, 510, 27, 15, true, Color.FromArgb(143, 63, 7));
            instruction = Ui.Text(notice, "", 24, 32, 520, 25, 13, false, Color.FromArgb(127, 80, 30));
            updateNow = Ui.Action(notice, "立即更新", 0, 14, 112, 38, true, delegate
            {
                if (!Required || finishing)
                    return;
                retryAt = 0;
                restartNow = true;
                TickPolicy();
            });
            notice.Resize += delegate
            {
                updateNow.Left = notice.Width - Ui.D(136);
            };
            Controls.Add(notice);
            notice.SendToBack();
            updateNow.Left = notice.Width - Ui.D(136);
        }

        static void LabelText(Control label, string value)
        {
            if (label.Text != value)
                label.Text = value;
        }

        void RenderNotice()
        {
            if (Leaving)
                return;
            if (!Required)
            {
                if (notice != null)
                    notice.Visible = false;
                if (!view.Enabled)
                    view.Enabled = true;
                return;
            }
            if (notice == null)
                CreateNotice();
            if (!notice.Visible)
                notice.Visible = true;
            int seconds = plan.Seconds;
            bool block = lockAtStartup || seconds == 0 || finishing;
            if (view.Enabled == block)
                view.Enabled = !block;
            string title = "管理员要求更新客户端  ·  " + (seconds == 0 ? "正在更新" : seconds + " 秒后自动重启");
            string hint = lockAtStartup ? "请先完成更新，重启后即可登录。" : "请尽快保存正在编辑的内容，更新后需要重新登录。";
            if (failed)
            {
                title = "更新未完成  ·  " + (seconds > 0 ? "请及时保存工作" : "正在等待重试");
                hint = "原程序已保留，请检查连接或联系管理员。客户端将自动重试。";
            }
            if (finishing)
            {
                title = "正在安装并重启客户端";
                hint = "已验证发布签名，请稍候。";
            }
            LabelText(countdown, title);
            LabelText(instruction, hint);
            LabelText(updateNow, failed ? "重新尝试" : restartNow || finishing ? "更新中…" : "立即更新");
            updateNow.Enabled = !finishing && !restartNow;
        }

        void ApplyPolicy(ClientPolicy policy)
        {
            if (plan.Apply(policy))
            {
                failed = restartNow = false;
                retryAt = 0;
                prepared = null;
                progress = Required ? "countdown" : "idle";
                if (!Required)
                    lockAtStartup = false;
                else if (updatePrompt != null)
                    updatePrompt.DialogResult = DialogResult.Cancel;
                RenderNotice();
            }
            else if (!Required && lockAtStartup)
                lockAtStartup = false;
            if (ready && (reportedBuild != policy.build || reportedForce != policy.force) && !Leaving)
            {
                var browser = view.CoreWebView2;
                if (browser != null && AtServer(browser.Source))
                {
                    browser.PostWebMessageAsJson(new JavaScriptSerializer().Serialize(
                        new
                        {
                            kind = "house:policy",
                            clientBuild = policy.build,
                            clientForce = policy.force
                        }));
                    reportedBuild = policy.build;
                    reportedForce = policy.force;
                }
            }
        }

        async Task<ClientPolicy> Report(string state)
        {
            progress = state;
            nextReport = elapsed.ElapsedMilliseconds + 12000;
            var result = await heartbeat.Send(state);
            if (!Leaving)
                ApplyPolicy(result);
            return result;
        }

        async void TickPolicy()
        {
            if (Leaving || finishing || plan == null)
                return;
            if (Required)
                RenderNotice();
            if (running || (prompting && updatePrompt == null))
                return;
            running = true;
            try
            {
                if (elapsed.ElapsedMilliseconds >= nextReport)
                    await Report(progress);
                if (Leaving || !Required || elapsed.ElapsedMilliseconds < retryAt || prompting)
                    return;
                if (!plan.Matches(prepared))
                {
                    await Report("downloading");
                    if (Leaving || !Required)
                        return;
                    prepared = await Task.Run(() => heartbeat.Download());
                    if (Leaving)
                        return;
                    await Report("countdown");
                    if (Leaving || !Required)
                        return;
                    if (!plan.Matches(prepared))
                        throw new InvalidDataException();
                    failed = false;
                }
                if (!restartNow && plan.Seconds > 0)
                    return;
                // A local administrator may have switched back to ordinary mode during the countdown.
                await Report("installing");
                if (Leaving || !plan.Matches(prepared) || prompting)
                    return;
                finishing = true;
                RenderNotice();
                await InstallAndRestart(prepared);
            }
            catch (Exception)
            {
                if (Leaving)
                    return;
                if (Required)
                {
                    failed = true;
                    retryAt = elapsed.ElapsedMilliseconds + 15000;
                    finishing = restartNow = false;
                    prepared = null;
                    progress = "failed";
                    nextReport = elapsed.ElapsedMilliseconds + 3000;
                    RenderNotice();
                }
                else
                    nextReport = elapsed.ElapsedMilliseconds + 5000;
            }
            finally { running = false; }
        }

        async Task InstallAndRestart(ClientUpdate update)
        {
            var root = Path.Combine(dataFolder, "versions");
            await Task.Run(() => update.Install(root, ClientUpdate.Current));
            if (Leaving)
                return;
            if (heartbeat != null)
            {
                progress = "restarting";
                try
                {
                    await heartbeat.Send(progress);
                }
                catch (Exception) { }
            }
            if (Leaving)
                return;
            RestartClient(update, root);
        }

        protected virtual void RestartClient(ClientUpdate update, string root)
        {
            update.Launch(root, launchWithAddress ? origin.AbsoluteUri : "", true, Client.ManageClients);
            Close();
        }
    }
}
