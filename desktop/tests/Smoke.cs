using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Threading.Tasks;
using System.Windows.Forms;

class Smoke
{
    static readonly string Root = AppDomain.CurrentDomain.BaseDirectory;
    const BindingFlags Internal = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance;

    static Form NewWindow(string path, string name, params object[] args)
    {
        var type = Assembly.LoadFrom(Path.Combine(Root, path)).GetType("Qiju." + name, true);
        Form form = (Form)Activator.CreateInstance(type, Internal, null, args, null);
        form.WindowState = FormWindowState.Normal;
        form.ShowInTaskbar = false;
        form.StartPosition = FormStartPosition.Manual;
        form.Location = new Point(-12000, -12000);
        return form;
    }

    static Control Get(Form form, string member)
    {
        return (Control)form.GetType().GetField(member, Internal).GetValue(form);
    }

    static void Snapshot(Form window, string name)
    {
        using (var bitmap = new Bitmap(window.Width, window.Height))
        {
            window.DrawToBitmap(bitmap, new Rectangle(0, 0, bitmap.Width, bitmap.Height));
            bitmap.Save(Path.Combine(Root, name + ".png"));
        }
    }

    static async Task WaitUntil(Func<bool> condition, string message)
    {
        var start = DateTime.UtcNow;
        while (!condition())
        {
            if ((DateTime.UtcNow - start).TotalSeconds > 25)
                throw new Exception(message);
            await Task.Delay(120);
        }
    }

    static async Task Check(Form server)
    {
        var data = Path.Combine(Root, "模拟 目录");
        var client = @"client\栖居房屋管理系统.exe";
        try
        {
            await WaitUntil(() => Get(server, "enter").Enabled, "Server did not become healthy.");
            Snapshot(server, "server");
            if (!File.Exists(Path.Combine(data, "house.db")))
                throw new Exception("Wrong data location.");
            var target = new Uri("http://127.0.0.1:9280/");
            using (var connect = NewWindow(client, "Connect", target.AbsoluteUri, false, false))
            {
                connect.Show();
                Snapshot(connect, "client");
                ((Button)Get(connect, "probe")).PerformClick();
                await WaitUntil(() => Get(connect, "hint").Text.Contains("连接成功"), "Connection test failed.");
                ((Button)Get(connect, "submit")).PerformClick();
                await WaitUntil(() => connect.DialogResult == DialogResult.OK, "Connection failed.");
                connect.Close();
            }
            var assembly = Assembly.LoadFrom(Path.Combine(Root, client));
            var native = assembly.GetType("Qiju.Client");
            native.GetField("Data", BindingFlags.NonPublic | BindingFlags.Static).SetValue(null, Path.Combine(Root, "web"));
            using (var work = NewWindow(client, "Workspace", target, false, true, null, 0L))
            {
                work.Show();
                await WaitUntil(() => (bool)work.GetType().GetField("ready", Internal).GetValue(work), "WebView2 navigation failed.");
                var web = Get(work, "view");
                if (work.Controls.Count != 1 || web.Bounds != work.ClientRectangle)
                    throw new Exception("Unexpected native toolbar or margins.");
                var title = await (Task<string>)web.GetType().GetMethod("ExecuteScriptAsync", new Type[] { typeof(string) })
                    .Invoke(web, new object[] { "document.title" });
                if (title != "\"Local smoke test\"")
                    throw new Exception("Unexpected document " + title);
                work.Close();
            }
            server.GetType().GetMethod("StopWorker", Internal).Invoke(server, null);
            await WaitUntil(() => Get(server, "status").Text.Contains("服务已停止"), "Service did not stop.");
            var log = File.ReadAllText(Path.Combine(data, "server.log"));
            if (log.IndexOf("Graceful shutdown complete", StringComparison.OrdinalIgnoreCase) < 0)
                throw new Exception("No successful shutdown in log.");
            File.WriteAllText("result.txt", "OK: LAN service, setup, desktop connection, WebView2, graceful shutdown.");
        }
        catch (Exception ex) { Report(ex); }
        finally { Application.ExitThread(); }
    }

    static void Report(Exception ex)
    {
        File.WriteAllText("result.txt", ex.ToString());
        Environment.ExitCode = 1;
    }

    [STAThread]
    static void Main()
    {
        try
        {
            Environment.SetEnvironmentVariable("SERVER_ADDRESS", "127.0.0.1");
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            using (var server = NewWindow("栖居房屋管理服务端.exe", "Server", false))
            {
                server.GetType().GetField("data", Internal).SetValue(server, Path.Combine(Root, "模拟 目录"));
                server.Shown += async delegate { await Check(server); };
                Application.Run(server);
            }
        }
        catch (Exception ex) { Report(ex); }
    }
}
