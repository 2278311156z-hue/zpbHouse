using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace Qiju
{
    static class Client
    {
        internal static readonly string Data = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Qiju", "HouseClient");

        internal static bool ManageClients { get; private set; }
        internal static bool JustUpdated { get; private set; }

        [STAThread]
        static void Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            bool cached = AppDomain.CurrentDomain.BaseDirectory.StartsWith(ClientUpdate.Root + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
            if (cached && args.Length != 0 && args[args.Length - 1] == "--updated")
            {
                JustUpdated = true;
                Array.Resize(ref args, args.Length - 1);
            }
            ManageClients = args.Length == 2 && args[0] == Endpoint.Local && args[1] == "--clients";
            if (!cached && (args.Length == 0 || args[0] == Endpoint.Local)) Shortcut.Ensure();
            try
            {
                var installed = ClientUpdate.Cached(ClientUpdate.Root);
                if (installed != null && installed.Build > ClientUpdate.Current)
                {
                    installed.Launch(ClientUpdate.Root, args.Length == 0 ? "" : args[0], false, ManageClients);
                    return;
                }
            }
            catch (Exception) { MessageBox.Show("更新文件不可用，将使用原客户端。", "栖居 · 房屋管理"); }
            // The installed build handles the lock. A forwarding launcher must never block its own child.
            using (var instance = new ClientInstance(@"Local\Qiju.HouseClient.Interactive"))
            {
                if (instance.Enter(ManageClients, JustUpdated)) Run(args, instance);
            }
        }

        static void Run(string[] args, ClientInstance instance)
        {
            var config = Path.Combine(Data, "server.txt");
            bool temporary = args.Length != 0;
            string last = "", remembered = "";
            try
            {
                if (temporary) last = args[0];
                else if (File.Exists(config))
                {
                    // Original installations stored only the address. Add the ID after the next successful connection.
                    var lines = File.ReadAllLines(config);
                    if (lines.Length > 0) last = lines[0].Trim();
                    if (lines.Length > 1 && ServerChoice.ValidId(lines[1])) remembered = lines[1];
                }
            }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
            bool direct = !String.IsNullOrWhiteSpace(last);
            while (true)
            {
                Uri server;
                bool demo;
                long initialTarget;
                using (var setup = new Connect(last, direct, temporary, remembered))
                {
                    instance.Attach(setup, delegate { ManageClients = true; });
                    if (setup.ShowDialog() != DialogResult.OK) return;
                    server = setup.Address;
                    demo = setup.Demo;
                    initialTarget = setup.InitialTarget;
                    remembered = setup.InstanceId;
                }
                last = server.AbsoluteUri;
                bool launchWithAddress = temporary;
                if (!temporary)
                {
                    try { Directory.CreateDirectory(Data); File.WriteAllText(config, last + (String.IsNullOrEmpty(remembered) ? "" : Environment.NewLine + remembered)); }
                    catch (Exception ex) { launchWithAddress = true; MessageBox.Show("已连接，但无法保存地址。\n" + ex.Message, "房管客户端"); }
                }
                try
                {
                    using (var view = new Workspace(server, demo, launchWithAddress, remembered, initialTarget))
                    {
                        instance.Attach(view, view.RequestManagement);
                        Application.Run(view);
                        if (!view.ChangeServer) return;
                    }
                }
                catch (Exception ex) { Fallback(server, ex); return; }
                ManageClients = false;
                direct = false;
            }
        }

        internal static void Fallback(Uri server, Exception exception)
        {
            if (MessageBox.Show("未能初始化桌面视图，请检查 Microsoft Edge WebView2 运行时。\n"
                + exception.Message + "\n\n现在使用默认浏览器打开房管服务吗？", "栖居 · 房屋管理",
                MessageBoxButtons.YesNo, MessageBoxIcon.Information) != DialogResult.Yes) return;
            try { Process.Start(new ProcessStartInfo(server.AbsoluteUri) { UseShellExecute = true }); }
            catch { MessageBox.Show("请在浏览器中打开 " + server.AbsoluteUri); }
        }
    }

    sealed class Connect : Form
    {
        readonly TextBox address;
        readonly ComboBox choices;
        readonly Label hint;
        readonly Button submit, local, probe, again;
        readonly string rememberedId;
        readonly bool switching;
        readonly CancellationTokenSource lifetime = new CancellationTokenSource();
        readonly Func<CancellationToken, Task<Discovery.Candidate[]>> discover;
        readonly Func<Uri, int, Task<Endpoint.State>> inspect;
        bool busy, selecting;
        public Uri Address { get; private set; }
        public string InstanceId { get; private set; }
        public bool Demo { get; private set; }
        public long InitialTarget { get; private set; }

        internal Connect(string saved, bool direct, bool temporary)
            : this(saved, direct, temporary, "") {}

        internal Connect(string saved, bool direct, bool temporary, string previous)
            : this(saved, direct, temporary, previous, Discovery.FindAsync,
                (uri, timeout) => Endpoint.Probe(uri, timeout)) {}

        internal Connect(string saved, bool direct, bool temporary, string previous,
                         Func<CancellationToken, Task<Discovery.Candidate[]>> discover,
                         Func<Uri, int, Task<Endpoint.State>> inspect)
        {
            this.discover = discover;
            this.inspect = inspect;
            rememberedId = ServerChoice.ValidId(previous) ? previous : "";
            switching = !direct && !String.IsNullOrWhiteSpace(saved);
            Ui.Window(this, "栖居 · 房屋管理  |  连接设置", 526, 422);
            DoubleBuffered = true;
            Ui.Brand(this, switching ? "切换房管服务器" : "连接房管服务器",
                temporary ? "本次连接不会更改常用的服务器地址。" : "自动查找同一网段内的服务器，连接成功后记住选择。");
            Ui.Text(this, "发现的服务器", 26, 114, 250, 28, 14, true, Ui.Ink);
            choices = Ui.At(this, new ComboBox {
                DropDownStyle = ComboBoxStyle.DropDownList, Font = Ui.Face(16, false), IntegralHeight = true,
                AccessibleName = "发现的服务器", Enabled = false
            }, 28, 150, 357, 37);
            again = Ui.Action(this, "重新查找", 396, 145, 102, 39, false, delegate { Search(); });
            Ui.Text(this, "服务器地址", 26, 198, 220, 28, 14, true, Ui.Ink);
            Ui.Text(this, "默认端口  9280", 391, 198, 113, 28, 13, false, Ui.Muted);
            var frame = Ui.At(this, new Panel { BackColor = Ui.Line }, 28, 232, 357, 43);
            var white = Ui.At(frame, new Panel { BackColor = Color.White }, 1, 1, 355, 41);
            address = Ui.At(white, new TextBox { Text = Endpoint.Display(saved), Font = Ui.Face(17, false), BorderStyle = BorderStyle.None,
                MaxLength = 160, ForeColor = Ui.Ink, AccessibleName = "服务器地址" }, 12, 8, 330, 25);
            address.Enter += delegate { frame.BackColor = Ui.Blue; };
            address.Leave += delegate { frame.BackColor = Ui.Line; };
            local = Ui.Action(this, "使用本机", 396, 232, 102, 43, false,
                delegate { address.Text = Endpoint.Display(Endpoint.Local); address.Focus(); address.SelectAll(); });
            hint = Ui.Text(this, "", 26, 281, 475, 59, 13, false, Ui.Muted);
            address.TextChanged += delegate
            {
                if (selecting) return;
                choices.SelectedIndex = -1;
                Note("手动连接时，请填写服务端显示的内网地址。", Ui.Muted);
            };
            choices.SelectedIndexChanged += delegate
            {
                var server = choices.SelectedItem as ServerChoice;
                if (server == null) return;
                selecting = true;
                address.Text = Endpoint.Display(server.Address.AbsoluteUri);
                selecting = false;
                if (!busy) Describe(server);
            };
            probe = Ui.Action(this, "测试连接", 28, 350, 133, 43, false, delegate { Check(false); });
            submit = Ui.Action(this, "连接服务器", 172, 350, 326, 43, true, delegate { Check(true); });
            AcceptButton = submit;

            // Fast direct connections do not need to show the settings window.
            if (direct) { Opacity = 0; ShowInTaskbar = false; }
            FormClosed += delegate { lifetime.Cancel(); lifetime.Dispose(); };
            Shown += delegate
            {
                if (!direct) { Search(); return; }
                var delay = new System.Windows.Forms.Timer { Interval = 450 };
                delay.Tick += delegate { delay.Stop(); Reveal(); };
                FormClosed += delegate { delay.Dispose(); };
                delay.Start();
                TrySaved(temporary);
            };
        }

        bool ClosedOrClosing { get { return IsDisposed || Disposing || lifetime.IsCancellationRequested || !Visible; } }

        void Note(string text, Color color)
        {
            hint.Text = text;
            hint.ForeColor = color;
        }

        void Reveal()
        {
            if (ClosedOrClosing || Opacity == 1) return;
            ShowInTaskbar = true;
            Opacity = 1;
        }

        void Busy(bool value)
        {
            busy = value;
            address.Enabled = local.Enabled = submit.Enabled = probe.Enabled = again.Enabled = !value;
            choices.Enabled = !value && choices.Items.Count > 0;
        }

        void Describe(ServerChoice server)
        {
            if (server.NeedsSetup) Note("请先在服务器本机创建管理员账号。", Ui.Alert);
            else if (rememberedId.Length != 0 && server.InstanceId != rememberedId)
                Note("这台服务器与上次连接的不同，请核对地址后再连接。", Ui.Alert);
            else Note("已找到 " + choices.Items.Count + " 台服务器，请核对后点击“连接服务器”。", Ui.Muted);
        }

        void Accept(ServerChoice server)
        {
            Address = server.Address;
            Demo = server.State.demo == true;
            InitialTarget = server.State.clientForce ? server.State.clientBuild : 0;
            InstanceId = server.InstanceId;
            DialogResult = DialogResult.OK;
        }

        async void TrySaved(bool temporary)
        {
            Busy(true);
            Note("正在连接服务器…", Ui.Blue);
            try
            {
                var uri = Endpoint.Parse(address.Text);
                var state = await inspect(uri, temporary ? 4000 : 1700);
                if (ClosedOrClosing) return;
                var server = new ServerChoice(uri, state);
                if (rememberedId.Length > 0 && (server.InstanceId != rememberedId || state.product != "qiju-house" || state.demo != false))
                    throw new InvalidOperationException("服务器标识已变化。");
                if (server.NeedsSetup) throw new InvalidOperationException("请先在服务器本机创建管理员账号。");
                Accept(server);
            }
            catch (Exception ex)
            {
                if (ClosedOrClosing) return;
                Busy(false);
                // A launcher-provided address, including a preview, must not cause a LAN search.
                if (!temporary) { Search(); return; }
                Note(ex.Message, Ui.Alert);
                Reveal();
            }
        }

        async void Search()
        {
            if (busy || ClosedOrClosing) return;
            Busy(true);
            choices.Items.Clear();
            Note("正在同一网段内查找房管服务器…", Ui.Blue);
            try
            {
                var servers = await ServerChoice.Find(discover, inspect, lifetime.Token);
                if (ClosedOrClosing) return;
                // A previously selected instance may have moved to a new IP. Never silently switch identities.
                var known = Array.Find(servers, s => s.InstanceId == rememberedId);
                var auto = known ?? (rememberedId.Length == 0 && servers.Length == 1 ? servers[0] : null);
                if (!switching && auto != null && !auto.NeedsSetup)
                {
                    Accept(auto);
                    return;
                }
                choices.Items.AddRange(servers);
                if (servers.Length == 0)
                    Note("未找到房管服务器。请确认服务已开启且在同一网段，或手动输入内网地址。", Ui.Muted);
                else
                {
                    choices.SelectedIndex = 0;
                    Describe(servers[0]);
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception) { if (!ClosedOrClosing) Note("未能完成查找，请重试或手动填写内网地址。", Ui.Alert); }
            finally
            {
                if (!ClosedOrClosing && DialogResult != DialogResult.OK)
                {
                    Busy(false);
                    Reveal();
                    if (choices.Enabled) choices.Focus();
                    else { address.Focus(); address.SelectAll(); }
                }
            }
        }

        async void Check(bool enter)
        {
            if (busy) return;
            Busy(true);
            Note("正在检测服务…", Ui.Blue);
            try
            {
                var uri = Endpoint.Parse(address.Text);
                var state = await inspect(uri, 4000);
                if (ClosedOrClosing) return;
                var server = new ServerChoice(uri, state);
                var choice = choices.SelectedItem as ServerChoice;
                if (choice != null && (choice.InstanceId != server.InstanceId || state.product != "qiju-house" || state.demo != false))
                    throw new InvalidOperationException("查找到的服务器已变化，请重新查找。");
                if (server.NeedsSetup) throw new InvalidOperationException("请先在服务器本机创建管理员账号。");
                Note("连接成功  ·  " + Endpoint.Connected(uri, state), Ui.Success);
                if (enter) Accept(server);
            }
            catch (Exception ex)
            {
                if (!ClosedOrClosing) Note(ex.Message, Ui.Alert);
            }
            finally
            {
                if (!ClosedOrClosing && DialogResult != DialogResult.OK) Busy(false);
            }
        }
    }

    partial class Workspace : Form
    {
        readonly WebView2 view;
        readonly Uri origin;
        readonly string dataFolder;
        bool pendingManagement;
        ulong navigation;
        bool ready, prompting;
        public bool ChangeServer { get; private set; }

        readonly bool launchWithAddress;
        readonly SavedLogin login;
        internal Workspace(Uri server, bool demo, bool launchWithAddress, string instance, long initialTarget)
            : this(server, demo, Client.Data, instance)
        {
            this.launchWithAddress = launchWithAddress;
            if (login != null && ClientUpdate.Current > 0) EnableUpdates(instance, initialTarget);
        }

        protected Workspace(Uri server, bool demo, string dataFolder, string instance = null)
        {
            origin = server;
            this.dataFolder = dataFolder;
            if (!demo && ServerChoice.ValidId(instance)) login = new SavedLogin(dataFolder, origin, instance);
            string title = "栖居管理系统" + (demo ? "  |  本机演示" : "");
#if TEST_UPDATE
            if (Client.JustUpdated) title += "  |  升级测试成功 · " + ClientUpdate.Current;
#endif
            Ui.Window(this, title, 1350, 844);
            FormBorderStyle = FormBorderStyle.Sizable;
            MaximizeBox = true;
            MinimumSize = new Size(Ui.D(700), Ui.D(510));
            WindowState = FormWindowState.Maximized;
            BackColor = Color.FromArgb(243, 246, 251);
            view = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = BackColor };
            Controls.Add(view);

            Shown += StartView;
            FormClosed += delegate { ready = false; view.Dispose(); };
        }

        internal void RequestManagement()
        {
            if (prompting || finishing || ChangeServer || IsDisposed || Disposing) return;
            pendingManagement = true;
            if (!ready || view.CoreWebView2 == null || !AtServer(view.CoreWebView2.Source)) return;
            try
            {
                view.CoreWebView2.PostWebMessageAsJson("{\"kind\":\"house:manage-clients\"}");
                pendingManagement = false;
            }
            catch (InvalidOperationException) { /* Retry when the next navigation completes. */ }
        }

        bool AtServer(string address)
        {
            Uri target;
            return Uri.TryCreate(address, UriKind.Absolute, out target)
                && target.Scheme == origin.Scheme && target.Host == origin.Host && target.Port == origin.Port
                && target.UserInfo.Length == 0;
        }

        bool Current(CoreWebView2 browser, ulong id)
        {
            return !IsDisposed && !Disposing && IsHandleCreated && !ChangeServer && navigation == id
                && !view.IsDisposed && ReferenceEquals(view.CoreWebView2, browser);
        }

        protected virtual bool ConfirmChange()
        {
            return MessageBox.Show(this, "确定要切换服务器吗？",
                "切换服务器", MessageBoxButtons.OKCancel, MessageBoxIcon.Question, MessageBoxDefaultButton.Button2)
                == DialogResult.OK;
        }

        void OpenSettings()
        {
            ChangeServer = true;
            Close();
        }

        Form updatePrompt;

        bool ConfirmUpdate(long build)
        {
            // Keep the message loop and heartbeat alive. A forced policy dismisses this optional prompt.
            using (var dialog = new Form())
            {
                Ui.Window(dialog, "栖居 · 客户端更新", 454, 204);
                dialog.StartPosition = FormStartPosition.CenterParent;
                dialog.MinimizeBox = false;
                dialog.ShowInTaskbar = false;
                Ui.Text(dialog, "发现新版客户端", 24, 18, 400, 30, 18, true, Ui.Ink);
                Ui.Text(dialog, "当前版本  " + ClientUpdate.Current + "   →   " + build, 24, 56, 412, 26, 14, false, Ui.Muted);
                Ui.Text(dialog, "已验证发布签名。更新后将重启客户端，请先保存工作。", 24, 88, 412, 28, 14, false, Ui.Ink);
                var later = Ui.Action(dialog, "稍后再说", 200, 144, 104, 38, false, delegate { dialog.DialogResult = DialogResult.Cancel; });
                Ui.Action(dialog, "立即更新", 316, 144, 114, 38, true, delegate { dialog.DialogResult = DialogResult.OK; });
                dialog.CancelButton = later;
                updatePrompt = dialog;
                progress = "idle";
                try { return dialog.ShowDialog(this) == DialogResult.OK; }
                finally { updatePrompt = null; }
            }
        }

        async void CheckUpdate(CoreWebView2 browser, ulong id)
        {
            try
            {
                if (!ready || !Current(browser, id) || !AtServer(browser.Source)) return;
                if (Required) { restartNow = true; retryAt = 0; return; }
                await ReportManual("downloading");
                if (Required) { restartNow = true; retryAt = 0; return; }
                var next = await Task.Run(() => ClientUpdate.Download(origin));
                if (!ready || !Current(browser, id) || !AtServer(browser.Source)) return;
                if (next.Build <= ClientUpdate.Current)
                {
                    await ReportManual("idle");
                    MessageBox.Show(this, "当前已是最新客户端。\n版本 " + ClientUpdate.Current, "栖居 · 客户端更新");
                    return;
                }
                bool confirmed = ConfirmUpdate(next.Build);
                if (Required || Leaving) return;
                if (!confirmed || !Current(browser, id) || !ready)
                {
                    await ReportManual("idle");
                    return;
                }
                await ReportManual("installing");
                if (!Current(browser, id) || !ready) return;
                if (Required) { restartNow = true; retryAt = 0; return; }
                await InstallAndRestart(next);
            }
            catch (Exception ex)
            {
                progress = "failed";
                nextReport = 0;
                if (Current(browser, id)) MessageBox.Show(this, "未能完成更新，当前窗口仍可使用。\n" + ex.Message, "栖居 · 客户端更新");
            }
            finally { prompting = false; }
        }

        async Task ReportManual(string state)
        {
            if (heartbeat == null || Leaving) return;
            try { await Report(state); } catch (Exception) { }
        }

        void Receive(object sender, CoreWebView2WebMessageReceivedEventArgs args)
        {
            var browser = (CoreWebView2)sender;
            ulong id = navigation;
            if (prompting || !ready || !Current(browser, id) || !AtServer(args.Source)
                || !AtServer(browser.Source) || finishing) return;
            if (args.WebMessageAsJson == "\"house:update-client\"")
            {
                prompting = true;
                BeginInvoke((Action)delegate { CheckUpdate(browser, id); });
                return;
            }
            if (args.WebMessageAsJson != "\"house:change-server\"")
            {
                if (login != null && browser.Source == origin.AbsoluteUri && args.Source == browser.Source)
                {
                    try { login.Receive(args.WebMessageAsJson); }
                    catch (Exception) { browser.PostWebMessageAsString("house:memory-error"); }
                }
                return;
            }
            if (Required) return;
            // Modal UI must run outside the WebView callback. Reject stale events before and after the prompt.
            prompting = true;
            BeginInvoke((Action)delegate
            {
                try
                {
                    if (!ready || !Current(browser, id) || !AtServer(browser.Source)) return;
                    if (ConfirmChange() && ready && Current(browser, id) && AtServer(browser.Source)) OpenSettings();
                }
                finally { prompting = false; }
            });
        }

        protected virtual bool RetryLoad()
        {
            return MessageBox.Show(this, "房管页面未能加载。点击“重试”重新连接，或点击“取消”更换服务器。",
                "服务器连接失败", MessageBoxButtons.RetryCancel, MessageBoxIcon.Warning) == DialogResult.Retry;
        }

        void LoadedPage(object sender, CoreWebView2NavigationCompletedEventArgs args)
        {
            var browser = (CoreWebView2)sender;
            ulong id = args.NavigationId;
            if (!Current(browser, id)) return;
            ready = args.IsSuccess && args.HttpStatusCode >= 200 && args.HttpStatusCode < 400 && AtServer(browser.Source);
            if (ready)
            {
                if (pendingManagement) RequestManagement();
                if (login != null && browser.Source == origin.AbsoluteUri)
                {
                    var saved = login.Read();
                    if (saved != null) browser.PostWebMessageAsJson(saved);
                }
                return;
            }
            BeginInvoke((Action)delegate
            {
                if (!Current(browser, id) || ready) return;
                bool retry = RetryLoad();
                if (!Current(browser, id) || ready) return;
                if (retry) browser.Navigate(origin.AbsoluteUri);
                else OpenSettings();
            });
        }

        async void StartView(object sender, EventArgs e)
        {
            try
            {
                // Keep the desktop client off the GPU compositing path on high-DPI Windows displays.
                // Only this app's WebView2 process is affected.
                var rendering = new CoreWebView2EnvironmentOptions { AdditionalBrowserArguments = "--disable-gpu" };
                var env = await CoreWebView2Environment.CreateAsync(null, Path.Combine(dataFolder, "WebView2"), rendering);
                if (IsDisposed || Disposing) return;
                var options = env.CreateCoreWebView2ControllerOptions();
                options.ProfileName = "Qiju0";
                options.IsInPrivateModeEnabled = true;
                await view.EnsureCoreWebView2Async(env, options);
                if (IsDisposed || Disposing) return;
                var browser = view.CoreWebView2;
                browser.Settings.IsGeneralAutofillEnabled = false;
                browser.Settings.IsPasswordAutosaveEnabled = false;
                browser.Settings.IsStatusBarEnabled = false;
                browser.Settings.AreDevToolsEnabled = false;
                browser.Settings.IsBuiltInErrorPageEnabled = false;
                browser.Settings.IsWebMessageEnabled = true;
                browser.AddWebResourceRequestedFilter("http://*/*", CoreWebView2WebResourceContext.All);
                browser.AddWebResourceRequestedFilter("https://*/*", CoreWebView2WebResourceContext.All);
                browser.WebResourceRequested += delegate(object s, CoreWebView2WebResourceRequestedEventArgs args)
                {
                    if (!AtServer(args.Request.Uri))
                        args.Response = env.CreateWebResourceResponse(Stream.Null, 403, "Forbidden", "Cache-Control: no-store");
                };
                browser.NewWindowRequested += delegate(object s, CoreWebView2NewWindowRequestedEventArgs args) { args.Handled = true; };
                browser.LaunchingExternalUriScheme += delegate(object s, CoreWebView2LaunchingExternalUriSchemeEventArgs args) { args.Cancel = true; };
                browser.NavigationStarting += delegate(object s, CoreWebView2NavigationStartingEventArgs args)
                {
                    if (!AtServer(args.Uri)) { args.Cancel = true; return; }
                    ready = false;
                    navigation = args.NavigationId;
                };
                browser.NavigationCompleted += LoadedPage;
                browser.WebMessageReceived += Receive;
                await browser.AddScriptToExecuteOnDocumentCreatedAsync("window.qijuClientBuild=" + ClientUpdate.Current + ";" +
                    (login == null ? "" : "window.qijuRemember=true;") +
                    (heartbeat == null ? "" : "window.qijuFleet=true;") +
                    (Client.ManageClients && origin.IsLoopback ? "window.qijuManageClients=true;" : ""));
                if (!IsDisposed && !Disposing) browser.Navigate(origin.AbsoluteUri);
            }
            catch (Exception ex)
            {
                if (IsDisposed || Disposing) return;
                Client.Fallback(origin, ex);
                Close();
            }
        }
    }
}
