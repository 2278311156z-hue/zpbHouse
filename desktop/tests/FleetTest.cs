using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Windows.Forms;

namespace Qiju
{
    partial class Workspace
    {
        internal bool WaitForForce()
        {
            prompting = true;
            try
            {
                return !ConfirmUpdate(ClientUpdate.Current + 1) && Required;
            }
            finally { prompting = false; }
        }
    }

    // Exercise the real WebView timer, native HTTP client and signed installer in a disposable profile.
    // Stop at the launch boundary so the user's shortcuts, saved login and cached version are untouched.
    sealed class FleetTest : Workspace
    {
        static readonly string Folder = AppDomain.CurrentDomain.BaseDirectory;
        static long expected;
        static Uri server;
        static string instanceId;
        static bool success;
        readonly Stopwatch watch = Stopwatch.StartNew();
        bool sawBanner;
        readonly Timer timer = new Timer { Interval = 1000 };

        static void Check(bool ok, string reason)
        {
            if (!ok)
                throw new Exception(reason);
        }
        static void Log(string message)
        {
            File.AppendAllText(Path.Combine(Folder, "result.txt"), message + "\r\n");
        }

        FleetTest() : base(server, true, Folder, instanceId)
        {
            WindowState = FormWindowState.Normal;
            StartPosition = FormStartPosition.Manual;
            Location = new Point(-12000, -12000);
            ClientSize = new Size(1200, 780);
            ShowInTaskbar = false;
            // Enter the optional prompt before the first heartbeat. It must yield to a forced policy.
            Shown += delegate
            {
                BeginInvoke((Action)delegate
                {
                    if (!WaitForForce())
                    {
                        Log("Force did not override ordinary confirmation");
                        Close();
                    }
                    else
                        Log("Mandatory policy dismissed the optional confirmation");
                });
            };
            EnableUpdates(instanceId, 0);
            timer.Tick += delegate
            {
                var bar = Controls.OfType<Panel>().FirstOrDefault(p => p.Visible);
                if (bar != null && !sawBanner && Controls.Cast<Control>().Any(c => c.Dock == DockStyle.Fill && c.Enabled && c.Top >= bar.Bottom))
                {
                    sawBanner = true;
                    Log("Save notice and editable workspace visible");
                }
                if (watch.Elapsed.TotalSeconds > 83)
                {
                    Log("Timeout: " + (bar == null ? "no notice" : String.Join(" ", bar.Controls.Cast<Control>().Select(c => c.Text))));
                    Close();
                }
            };
            Shown += delegate
            {
                timer.Start();
            };
            FormClosed += delegate
            {
                timer.Dispose();
            };
        }

        protected override async void RestartClient(ClientUpdate update, string root)
        {
            try
            {
                Check(watch.Elapsed.TotalSeconds >= 60 && sawBanner, "Countdown or notice failed");
                Check(root == Path.Combine(Folder, "versions") && update.Build == expected && ClientUpdate.Cached(root).Build == expected, "Incorrect installation");
                var file = update.VerifiedPath(root);
                Check(Path.GetFileName(file) == "栖居房屋管理系统.exe", "Wrong executable");
                using (var reader = new StreamReader(System.Reflection.Assembly.LoadFile(file).GetManifestResourceStream("Qiju.Build")))
                    Check(Int64.Parse(reader.ReadToEnd()) == expected, "Incorrect installed version");
                var p = await new ClientHeartbeat(server, instanceId, Folder, expected).Send("updated");
                Check(p.force && p.build == expected, "Wrong final policy");
                Log("PASS 60s timer, signed install, launch target and simulated restart report: " + expected);
                success = true;
            }
            catch (Exception ex) { Log(ex.ToString()); }
            Close();
        }

        [STAThread]
        static int Main()
        {
            try
            {
                int port = Int32.Parse(Environment.GetEnvironmentVariable("QIJU_DISPOSABLE_QA_PORT"));
                Check(port > 1024 && port != 9280 && port != 19280 && Folder.Contains("fleet-"), "Must use disposable server and folder");
                server = new Uri("http://127.0.0.1:" + port + "/");
                expected = Int64.Parse(Environment.GetEnvironmentVariable("QIJU_QA_BUILD"));
                var info = Endpoint.Probe(server, 3000).GetAwaiter().GetResult();
                Check(info.demo == true && info.local == true && info.clientForce && info.clientBuild == expected && expected > ClientUpdate.Current, "Expected a forced demo policy");
                instanceId = info.instanceId;
                long now = 0;
                var policy = new ClientPolicy { build = expected, force = true };
                var plan = new UpdatePlan(ClientUpdate.Current, () => now);
                Check(plan.Apply(policy) && plan.Seconds == 60, "Arm timer");
                now = 59000;
                Check(!plan.Apply(policy) && plan.Seconds == 1, "No reset on repeat");
                policy.force = false;
                Check(plan.Apply(policy) && !plan.Required, "Cancel at 59s");
                policy.force = true;
                Check(plan.Apply(policy) && plan.Seconds == 60, "New countdown");
                now += 60000;
                Check(plan.Seconds == 0 && !new UpdatePlan(expected, () => now).Apply(policy), "Never reinstall");
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                using (var test = new FleetTest())
                    Application.Run(test);
            }
            catch (Exception ex) { Log(ex.ToString()); }
            return success ? 0 : 1;
        }
    }
}
