using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.WinForms;

namespace Qiju
{
    // This fixture never starts a house server, touches ApplicationData or acquires a production mutex.
    sealed class ClientBridge : Workspace
    {
        static readonly string Root = AppDomain.CurrentDomain.BaseDirectory;
        static readonly TcpListener Listener = new TcpListener(IPAddress.Loopback, 0);
        static readonly TcpListener Foreign = new TcpListener(IPAddress.Loopback, 0);
        static volatile bool fail;
        int prompts, failures;
        bool approve;

        ClientBridge(Uri target) : base(target, false, Root, new string('a', 32))
        {
            WindowState = FormWindowState.Normal;
            StartPosition = FormStartPosition.Manual;
            Location = new Point(-12000, -12000);
            ShowInTaskbar = false;
        }

        protected override bool ConfirmChange()
        {
            prompts++;
            return approve;
        }
        protected override bool RetryLoad()
        {
            failures++;
            return false;
        }

        static Uri Origin(TcpListener host)
        {
            int port = ((IPEndPoint)host.LocalEndpoint).Port;
            if (port == Endpoint.Port)
                throw new Exception("Never test the production port.");
            return new Uri("http://127.0.0.1:" + port + "/");
        }

        static async Task Serve()
        {
            while (true)
            {
                using (var socket = await Listener.AcceptTcpClientAsync())
                using (var stream = socket.GetStream())
                using (var reader = new StreamReader(stream))
                {
                    string request = await reader.ReadLineAsync();
                    if (request == null)
                        continue;
                    while (!String.IsNullOrEmpty(await reader.ReadLineAsync()))
                    {
                    }
                    bool session = request.StartsWith("GET /api/session ");
                    string body = session ? "{\"setup\":false,\"demo\":true,\"local\":true,\"csrf\":\"client-test\"}" :
                        "<title>Client bridge test</title><input id=field value=unsaved>" +
                        "<script>chrome.webview.addEventListener('message',e=>window.filled=e.data)</script>";
                    string type = session ? "application/json" : "text/html";
                    byte[] bytes = Encoding.ASCII.GetBytes("HTTP/1.1 " + (fail ? "503 Unavailable" : "200 OK") +
                        "\r\nConnection: close\r\nContent-Type: " + type + "\r\nContent-Length: " + body.Length +
                        "\r\nCache-Control: no-store\r\n\r\n" + body);
                    await stream.WriteAsync(bytes, 0, bytes.Length);
                }
            }
        }

        static async Task Wait(Func<bool> ready)
        {
            var timer = Stopwatch.StartNew();
            while (!ready())
            {
                if (timer.ElapsedMilliseconds > 14000)
                    throw new Exception("Desktop action timed out.");
                await Task.Delay(100);
            }
        }

        static async Task WaitUi(WebView2 view, string condition)
        {
            var timer = Stopwatch.StartNew();
            while (timer.ElapsedMilliseconds < 10000)
            {
                if (view.CoreWebView2 != null && await view.ExecuteScriptAsync(condition) == "true")
                    return;
                await Task.Delay(100);
            }
            throw new Exception("Disposable login UI check timed out: " + condition);
        }

        // The optional loopback port belongs to tests/workflow.mjs and contains only its new QA administrator.
        static async Task LoginUi(int port)
        {
            if (port < 1024 || port == Endpoint.Port || port == 19280)
                throw new Exception("Expected an ephemeral QA port");
            var origin = new Uri("http://127.0.0.1:" + port + "/");
            var saved = new SavedLogin(Root, origin, new string('a', 32));
            using (var first = new ClientBridge(origin))
            {
                first.Show();
                var page = (WebView2)first.Controls[0];
                await WaitUi(page, "document.querySelector('.remember input')?.checked===false");
                await page.ExecuteScriptAsync(@"(()=>{
                    const input=(selector,value)=>{const field=document.querySelector(selector);field.value=value;field.dispatchEvent(new Event('input'))};
                    input('input[type=tel]','18000000005');
                    input('input[type=password]','LocalQA123');
                    document.querySelector('.remember input').click();
                    document.querySelector('.login-btn').click();
                })()");
                await WaitUi(page, "!!document.querySelector('.license')");
                await Wait(() => saved.Read() != null);
                first.Close();
            }
            await Task.Delay(500);
            using (var second = new ClientBridge(origin))
            {
                second.Show();
                var page = (WebView2)second.Controls[0];
                await WaitUi(page, "document.querySelector('.remember input')?.checked===true && " +
                    "document.querySelector('input[type=tel]').value==='18000000005' && document.querySelector('input[type=password]').value==='LocalQA123'");
                await page.ExecuteScriptAsync("document.querySelector('.remember input').click()");
                await Wait(() => saved.Read() == null);
                second.Close();
            }
            using (var third = new ClientBridge(origin))
            {
                third.Show();
                var page = (WebView2)third.Controls[0];
                await WaitUi(page, "document.querySelector('.remember input')?.checked===false && " +
                    "!document.querySelector('input[type=tel]').value && !document.querySelector('input[type=password]').value");
                third.Close();
            }
        }

        static async Task Run(Form host)
        {
            try
            {
                var testPort = Environment.GetEnvironmentVariable("QIJU_DISPOSABLE_QA_PORT");
                if (!String.IsNullOrEmpty(testPort))
                {
                    await LoginUi(Int32.Parse(testPort));
                    File.WriteAllText("result.txt", "OK: production Vue + WebView2, opt-in login, reopen with auto-fill, uncheck and reopen empty.");
                    return;
                }
                var origin = Origin(Listener);
                var lan = new Endpoint.State { lan = "192.168.10.2" };
                if (Endpoint.Connected(origin, lan) != "192.168.10.2:" + origin.Port ||
                    Endpoint.Connected(origin, new Endpoint.State()) != "仅本机连接" ||
                    Endpoint.Connected(origin, new Endpoint.State { demo = true }) != "本机演示" ||
                    Endpoint.Parse(Endpoint.Display(origin.AbsoluteUri)) != origin)
                    throw new Exception("LAN status label or local connection mismatch.");
                string foreign = Origin(Foreign).AbsoluteUri;
                using (var direct = new Connect(origin.AbsoluteUri, true, true))
                {
                    direct.StartPosition = FormStartPosition.Manual;
                    direct.Location = new Point(-12000, -12000);
                    direct.Show();
                    await Wait(() => direct.DialogResult == DialogResult.OK);
                    if (direct.Address != origin)
                        throw new Exception("Wrong setup result.");
                    direct.Close();
                }
                using (var work = new ClientBridge(origin))
                {
                    work.RequestManagement();
                    work.Show();
                    var view = (WebView2)work.Controls[0];
                    if (work.Controls.Count != 1 || view.Bounds != work.ClientRectangle)
                        throw new Exception("Unexpected footer.");
                    await Wait(() => view.CoreWebView2 != null && view.CoreWebView2.DocumentTitle == "Client bridge test");
                    await WaitUi(view, "window.filled?.kind==='house:manage-clients'");
                    await view.ExecuteScriptAsync("window.filled=null;document.getElementById('field').value='editing'");
                    work.RequestManagement();
                    await WaitUi(view, "window.filled?.kind==='house:manage-clients' && document.getElementById('field').value==='editing'");
                    await view.ExecuteScriptAsync("document.getElementById('field').value='unsaved'");
                    await view.ExecuteScriptAsync("window.chrome.webview.postMessage('house:other');" +
                        "window.chrome.webview.postMessage({action:'house:change-server'});" +
                        "window.open('" + foreign + "');location.assign('" + foreign + "')");
                    await Task.Delay(450);
                    // Chromium may open a speculative TCP socket before navigation is cancelled.
                    // A blocked destination must never receive an HTTP request.
                    while (Foreign.Pending())
                    {
                        using (var attempt = Foreign.AcceptTcpClient())
                        {
                            await Task.Delay(100);
                            if (attempt.Available > 0)
                                throw new Exception("A foreign HTTP request was sent: " + new StreamReader(attempt.GetStream()).ReadLine());
                        }
                    }
                    if (work.prompts != 0 || work.failures != 0 || view.Source != origin)
                        throw new Exception("Unexpected command or foreign navigation. confirmations=" + work.prompts +
                            " failures=" + work.failures + " view=" + view.Source + " expected=" + origin);
                    string command = "window.chrome.webview.postMessage('house:change-server');";
                    await view.ExecuteScriptAsync(command);
                    await Wait(() => work.prompts == 1);
                    if (work.ChangeServer || await view.ExecuteScriptAsync("document.getElementById('field').value") != "\"unsaved\"")
                        throw new Exception("Cancel lost an edit.");
                    work.approve = true;
                    await view.ExecuteScriptAsync(command);
                    await Wait(() => work.ChangeServer && work.IsDisposed);
                    if (work.prompts != 2)
                        throw new Exception("Unexpected duplicate prompt.");
                }
                var saved = new SavedLogin(Root, origin, new string('a', 32));
                const string longPassword = "('栖居'.repeat(4096)+String.fromCharCode(34,39,60,62,38,92))";
                using (var first = new ClientBridge(origin))
                {
                    first.Show();
                    var view = (WebView2)first.Controls[0];
                    await Wait(() => view.CoreWebView2 != null && view.CoreWebView2.DocumentTitle == "Client bridge test");
                    await Task.Delay(200);
                    await view.ExecuteScriptAsync("if(window.qijuRemember)chrome.webview.postMessage({kind:'house:remember',phone:'18000000008',password:'SampleOnly78'})");
                    await Wait(() => saved.Read() != null);
                    if (!saved.Read().Contains("SampleOnly78") ||
                        new SavedLogin(Root, origin, new string('b', 32)).Read() != null ||
                        new SavedLogin(Root, Origin(Foreign), new string('a', 32)).Read() != null)
                        throw new Exception("Login isolation failed");
                    var cipher = File.ReadAllBytes(Directory.GetFiles(Path.Combine(Root, "logins"))[0]);
                    if (Encoding.UTF8.GetString(cipher).Contains("SampleOnly78"))
                        throw new Exception("Login not encrypted");
                    first.Close();
                }
                using (var second = new ClientBridge(origin))
                {
                    second.Show();
                    var view = (WebView2)second.Controls[0];
                    await Wait(() => view.CoreWebView2 != null && view.CoreWebView2.DocumentTitle == "Client bridge test");
                    await Task.Delay(400);
                    if (await view.ExecuteScriptAsync("window.filled?.phone==='18000000008'&&window.filled.password==='SampleOnly78'") != "true")
                        throw new Exception("Saved login not delivered");
                    await view.ExecuteScriptAsync("chrome.webview.postMessage({kind:'house:remember',phone:'18000000008',password:" + longPassword + "})");
                    await Wait(() =>
                    {
                        string record = saved.Read();
                        return record != null && record.Length > 8192;
                    });
                    second.Close();
                }
                using (var third = new ClientBridge(origin))
                {
                    third.Show();
                    var view = (WebView2)third.Controls[0];
                    await WaitUi(view, "window.filled?.phone==='18000000008' && window.filled.password===" + longPassword);
                    await view.ExecuteScriptAsync("chrome.webview.postMessage('house:forget')");
                    await Wait(() => saved.Read() == null);
                    third.Close();
                }
                fail = true;
                using (var setup = new Connect(origin.AbsoluteUri, true, true))
                {
                    setup.StartPosition = FormStartPosition.Manual;
                    setup.Location = new Point(-12000, -12000);
                    setup.Show();
                    await Wait(() => setup.Opacity == 1 && setup.Visible && setup.ShowInTaskbar);
                    if (setup.DialogResult == DialogResult.OK)
                        throw new Exception("Rejected service opened a workspace.");
                    setup.Close();
                }
                using (var work = new ClientBridge(origin))
                {
                    work.Show();
                    await Wait(() => work.failures == 1 && work.ChangeServer && work.IsDisposed);
                }
                File.WriteAllText("result.txt", "OK " + (IntPtr.Size * 8) + "-bit: encrypted remember, isolation, long Unicode password, reopen and forget, isolated setup, full layout, blocked popup/navigation, invalid messages, cancel retained unsaved input, switch, saved server unavailable, offline recovery.");
            }
            catch (Exception ex)
            {
                Environment.ExitCode = 1;
                File.WriteAllText("result.txt", ex.ToString());
            }
            finally { host.Close(); }
        }

        [STAThread]
        static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Listener.Start();
            Foreign.Start();
            try
            {
                Task.Run((Func<Task>)Serve);
                using (var host = new Form { ShowInTaskbar = false, Opacity = 0 })
                {
                    host.Shown += async delegate { await Run(host); };
                    Application.Run(host);
                }
            }
            finally { Listener.Stop(); Foreign.Stop(); }
        }
    }
}
