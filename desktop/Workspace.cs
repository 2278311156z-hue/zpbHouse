using System;
using System.Drawing;
using System.IO;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace Qiju
{
    partial class Workspace : Form
    {
        readonly WebView2 view;
        readonly Uri origin;
        readonly string dataFolder;
        bool pendingManagement;
        ulong navigation;
        bool ready, prompting;
        public bool ChangeServer
        {
            get; private set;
        }

        readonly bool launchWithAddress;
        readonly SavedLogin login;
        internal Workspace(Uri server, bool demo, bool launchWithAddress, string instance, long initialTarget)
            : this(server, demo, Client.Data, instance)
        {
            this.launchWithAddress = launchWithAddress;
            if (login != null && ClientUpdate.Current > 0)
                EnableUpdates(instance, initialTarget);
        }

        protected Workspace(Uri server, bool demo, string dataFolder, string instance = null)
        {
            origin = server;
            this.dataFolder = dataFolder;
            if (!demo && ServerChoice.ValidId(instance))
                login = new SavedLogin(dataFolder, origin, instance);
            string title = "栖居房屋管理系统" + (demo ? "  |  本机演示" : "");
#if TEST_UPDATE
            if (Client.JustUpdated) title += "  |  升级测试成功 · " + ClientUpdate.Current;
#endif
            Ui.Window(this, title, 1350, 844);
            FormBorderStyle = FormBorderStyle.Sizable;
            MaximizeBox = true;
            MinimumSize = new Size(Ui.D(700), Ui.D(510));
            WindowState = FormWindowState.Maximized;
            BackColor = Color.FromArgb(243, 246, 251);
            WebViewLoader.Configure(dataFolder);
            view = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = BackColor };
            Controls.Add(view);

            Shown += StartView;
            FormClosed += delegate
            {
                ready = false;
                view.Dispose();
            };
        }

        internal void RequestManagement()
        {
            if (prompting || finishing || ChangeServer || IsDisposed || Disposing)
                return;
            pendingManagement = true;
            if (!ready || view.CoreWebView2 == null || !AtServer(view.CoreWebView2.Source))
                return;
            try
            {
                view.CoreWebView2.PostWebMessageAsJson("{\"kind\":\"house:manage-clients\"}");
                pendingManagement = false;
            }
            catch (InvalidOperationException) { /* 页面加载完成后重试。 */ }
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

        bool IsActivePage(CoreWebView2 browser, ulong navigationId)
        {
            return ready && Current(browser, navigationId) && AtServer(browser.Source);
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

        void Receive(object sender, CoreWebView2WebMessageReceivedEventArgs args)
        {
            var browser = (CoreWebView2)sender;
            ulong id = navigation;
            if (prompting || finishing || !IsActivePage(browser, id) || !AtServer(args.Source))
                return;
            if (args.WebMessageAsJson == "\"house:update-client\"")
            {
                prompting = true;
                BeginInvoke((Action)delegate
                {
                    CheckUpdate(browser, id);
                });
                return;
            }
            if (args.WebMessageAsJson != "\"house:change-server\"")
            {
                if (login != null && browser.Source == origin.AbsoluteUri && args.Source == browser.Source)
                {
                    try
                    {
                        login.Receive(args.WebMessageAsJson);
                    }
                    catch (Exception) { browser.PostWebMessageAsString("house:memory-error"); }
                }
                return;
            }
            if (Required)
                return;
            // 确认框延迟到 WebView 回调结束后再显示，弹窗前后都要确认页面仍然有效。
            prompting = true;
            BeginInvoke((Action)delegate
            {
                try
                {
                    if (!IsActivePage(browser, id))
                        return;
                    if (ConfirmChange() && IsActivePage(browser, id))
                        OpenSettings();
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
            if (!Current(browser, id))
                return;
            ready = args.IsSuccess && args.HttpStatusCode >= 200 && args.HttpStatusCode < 400 && AtServer(browser.Source);
            if (ready)
            {
                if (pendingManagement)
                    RequestManagement();
                if (login != null && browser.Source == origin.AbsoluteUri)
                {
                    var saved = login.Read();
                    if (saved != null)
                        browser.PostWebMessageAsJson(saved);
                }
                return;
            }
            BeginInvoke((Action)delegate
            {
                if (!Current(browser, id) || ready)
                    return;
                bool retry = RetryLoad();
                if (!Current(browser, id) || ready)
                    return;
                if (retry)
                    browser.Navigate(origin.AbsoluteUri);
                else
                    OpenSettings();
            });
        }

        async void StartView(object sender, EventArgs e)
        {
            try
            {
                // 高分屏下仅对本客户端的 WebView2 关闭 GPU 合成。
                var rendering = new CoreWebView2EnvironmentOptions { AdditionalBrowserArguments = "--disable-gpu" };
                var env = await CoreWebView2Environment.CreateAsync(null, Path.Combine(dataFolder, "WebView2"), rendering);
                if (IsDisposed || Disposing)
                    return;
                var options = env.CreateCoreWebView2ControllerOptions();
                options.ProfileName = "Qiju0";
                options.IsInPrivateModeEnabled = true;
                await view.EnsureCoreWebView2Async(env, options);
                if (IsDisposed || Disposing)
                    return;
                var browser = view.CoreWebView2;
                ConfigureBrowser(browser, env);
                await browser.AddScriptToExecuteOnDocumentCreatedAsync("window.qijuClientBuild=" + ClientUpdate.Current + ";" +
                    (login == null ? "" : "window.qijuRemember=true;") +
                    (heartbeat == null ? "" : "window.qijuFleet=true;") +
                    (Client.ManageClients && origin.IsLoopback ? "window.qijuManageClients=true;" : ""));
                if (!IsDisposed && !Disposing)
                    browser.Navigate(origin.AbsoluteUri);
            }
            catch (Exception ex)
            {
                if (IsDisposed || Disposing)
                    return;
                Client.ReportStartupFailure(ex);
                Close();
            }
        }

        void ConfigureBrowser(CoreWebView2 browser, CoreWebView2Environment env)
        {
            browser.Settings.IsGeneralAutofillEnabled = false;
            browser.Settings.IsPasswordAutosaveEnabled = false;
            browser.Settings.IsStatusBarEnabled = false;
            browser.Settings.AreDevToolsEnabled = false;
            browser.Settings.IsBuiltInErrorPageEnabled = false;
            browser.Settings.IsWebMessageEnabled = true;
            browser.AddWebResourceRequestedFilter("http://*/*", CoreWebView2WebResourceContext.All);
            browser.AddWebResourceRequestedFilter("https://*/*", CoreWebView2WebResourceContext.All);
            browser.WebResourceRequested += delegate (object s, CoreWebView2WebResourceRequestedEventArgs args)
            {
                if (!AtServer(args.Request.Uri))
                    args.Response = env.CreateWebResourceResponse(Stream.Null, 403, "Forbidden", "Cache-Control: no-store");
            };
            browser.NewWindowRequested += delegate (object s, CoreWebView2NewWindowRequestedEventArgs args)
            {
                args.Handled = true;
            };
            browser.LaunchingExternalUriScheme += delegate (object s, CoreWebView2LaunchingExternalUriSchemeEventArgs args)
            {
                args.Cancel = true;
            };
            browser.NavigationStarting += delegate (object s, CoreWebView2NavigationStartingEventArgs args)
            {
                if (!AtServer(args.Uri))
                {
                    args.Cancel = true;
                    return;
                }
                ready = false;
                navigation = args.NavigationId;
            };
            browser.NavigationCompleted += LoadedPage;
            browser.WebMessageReceived += Receive;
        }
    }
}
