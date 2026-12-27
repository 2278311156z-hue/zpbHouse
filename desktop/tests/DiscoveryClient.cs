using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace Qiju
{
    // Exercise the real connection form with in-memory discovery and HTTP replies.
    // Never run Client.Main, launch WebView2, open sockets, or read the user's settings.
    static class DiscoveryClient
    {
        const string A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        const string B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        static readonly Uri Local = new Uri(Endpoint.Local);
        static readonly Uri First = new Uri("http://192.168.91.11:9280/");
        static readonly Uri Second = new Uri("http://192.168.91.12:9280/");
        static readonly Point Offscreen = new Point(-12000, -12000);
        static readonly StringBuilder Results = new StringBuilder();

        static Discovery.Candidate Candidate(Uri uri, string id)
        {
            return new Discovery.Candidate { Address = uri, InstanceId = id };
        }

        static Endpoint.State State(Uri uri, string id)
        {
            return new Endpoint.State
            {
                product = "qiju-house",
                instanceId = id,
                lan = uri.Host,
                csrf = "test",
                status = "ACTIVE",
                setup = false,
                local = uri.IsLoopback,
                demo = false,
                discovery = true
            };
        }

        sealed class Scenario
        {
            internal readonly Dictionary<Uri, Endpoint.State> Replies = new Dictionary<Uri, Endpoint.State>();
            internal readonly List<Uri> Probes = new List<Uri>();
            internal Discovery.Candidate[] Broadcast;
            internal int Scans;
            internal bool Hold;
            internal CancellationToken ScanToken;

            internal Scenario(params Discovery.Candidate[] items)
            {
                Broadcast = items;
                foreach (var item in items)
                    Replies[item.Address] = State(item.Address, item.InstanceId);
            }

            async Task<Discovery.Candidate[]> Discover(CancellationToken token)
            {
                Scans++;
                ScanToken = token;
                if (Hold)
                    await Task.Delay(Timeout.Infinite, token);
                await Task.Yield();
                token.ThrowIfCancellationRequested();
                return Broadcast;
            }

            async Task<Endpoint.State> Inspect(Uri uri, int timeout)
            {
                lock (Probes)
                    Probes.Add(uri);
                await Task.Yield();
                Endpoint.State state;
                if (!Replies.TryGetValue(uri, out state))
                    throw new IOException("模拟服务器不可用");
                return state;
            }

            internal Task<ServerChoice[]> Find()
            {
                return ServerChoice.Find(Discover, Inspect, CancellationToken.None);
            }

            internal Connect Show(string saved = "", bool direct = false, bool temporary = false, string id = "")
            {
                var form = new Connect(saved, direct, temporary, id, Discover, Inspect);
                form.StartPosition = FormStartPosition.Manual;
                form.Location = Offscreen;
                form.ShowInTaskbar = false;
                form.Show();
                return form;
            }
        }

        static T Field<T>(Connect form, string name) where T : Control
        {
            var field = typeof(Connect).GetField(name, BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public);
            if (field == null)
                throw new Exception("Missing form control: " + name);
            return (T)field.GetValue(form);
        }

        static void Check(bool ok, string reason)
        {
            if (!ok)
                throw new Exception(reason);
        }

        static async Task Until(Connect form, Func<bool> ready, string description)
        {
            var clock = Stopwatch.StartNew();
            while (!ready())
            {
                if (clock.ElapsedMilliseconds > 5000 || form.IsDisposed)
                    throw new Exception(description + ". Result=" + form.DialogResult + ", hint=" +
                        Field<Label>(form, "hint").Text);
                await Task.Delay(30);
            }
        }

        static async Task Accepted(Connect form, Uri expected, string id)
        {
            await Until(form, () => form.DialogResult == DialogResult.OK, "Expected connection to " + expected);
            Check(form.Address == expected, "Selected " + form.Address + ", expected " + expected);
            if (id != null)
                Check(form.InstanceId == id, "Wrong persisted instance ID");
        }

        static async Task<Button> AwaitChoice(Connect form, int count)
        {
            var submit = Field<Button>(form, "submit");
            var choices = Field<ComboBox>(form, "choices");
            var again = Field<Button>(form, "again");
            // Before WinForms dispatches Shown the list is empty and both buttons are enabled.
            var hint = Field<Label>(form, "hint");
            await Until(form, () => form.DialogResult == DialogResult.OK ||
                (hint.Text.Length > 0 && form.Visible && form.Opacity == 1 && submit.Enabled && again.Enabled &&
                    choices.Items.Count == count),
                "Expected " + count + " selectable servers");
            Check(form.DialogResult != DialogResult.OK, "Connected without explicit confirmation");
            if (count > 0)
                Check(choices.Visible && choices.SelectedIndex == 0, "First choice should be preselected");
            return submit;
        }

        static async Task FirstLaunch()
        {
            var one = new Scenario(Candidate(First, A));
            using (var form = one.Show())
            {
                await Accepted(form, First, A);
                Check(one.Probes.Contains(Local) && one.Probes.Contains(First), "Skipped local or HTTP validation");
            }
            var two = new Scenario(Candidate(First, A), Candidate(Second, B));
            using (var form = two.Show())
            {
                var submit = await AwaitChoice(form, 2);
                var choices = Field<ComboBox>(form, "choices");
                var before = Field<TextBox>(form, "address").Text;
                choices.SelectedIndex = 1;
                string address = Field<TextBox>(form, "address").Text;
                Check(before != address && (address.Contains(First.Host) || address.Contains(Second.Host)),
                    "Switching servers did not update the address");
                bool second = address.Contains(Second.Host);
                submit.PerformClick();
                await Accepted(form, second ? Second : First, second ? B : A);
            }
            var empty = new Scenario();
            using (var form = empty.Show())
            {
                var submit = await AwaitChoice(form, 0);
                var address = Field<TextBox>(form, "address");
                Check(address.Visible && address.Enabled, "No manual connection fallback");
                empty.Replies[First] = State(First, A);
                address.Text = First.Host;
                submit.PerformClick();
                await Accepted(form, First, A);
            }
            Results.AppendLine("PASS first run: one server, choose among two, manual fallback.");
        }

        static async Task Remembered()
        {
            var old = new Scenario();
            old.Replies[First] = new Endpoint.State { csrf = "test", setup = false, local = false, demo = false };
            using (var form = old.Show(First.AbsoluteUri, true))
            {
                await Accepted(form, First, null);
                Check(old.Scans == 0, "A valid legacy address should connect directly");
            }
            var moved = new Scenario(Candidate(First, B), Candidate(Second, A));
            using (var form = moved.Show(First.AbsoluteUri, true, false, A))
            {
                await Accepted(form, Second, A);
                Check(moved.Scans > 0, "Must rediscover when the previous IP belongs to another server");
            }
            var changed = new Scenario(Candidate(Second, B));
            using (var form = changed.Show(First.AbsoluteUri, true, false, A))
            {
                var submit = await AwaitChoice(form, 1);
                submit.PerformClick();
                await Accepted(form, Second, B);
            }
            var manual = new Scenario(Candidate(First, A));
            using (var form = manual.Show(First.AbsoluteUri, false, false, A))
            {
                var submit = await AwaitChoice(form, 1);
                manual.Replies[First] = State(First, B);
                submit.PerformClick();
                await Until(form, () => submit.Enabled && Field<Label>(form, "hint").Text.Contains("重新查找"),
                    "Selected instance changed after discovery");
                Check(form.DialogResult != DialogResult.OK, "Accepted another identity during final confirmation");
                manual.Replies[First] = State(First, A);
                submit.PerformClick();
                await Accepted(form, First, A);
            }
            var cancelled = new Scenario { Hold = true };
            using (var form = cancelled.Show())
            {
                await Until(form, () => cancelled.Scans == 1, "No discovery request");
                form.Close();
                Check(cancelled.ScanToken.IsCancellationRequested, "Closing the form did not cancel discovery");
            }
            Results.AppendLine("PASS remembered address: legacy, IP change, identity change, manual switch.");
        }

        static async Task Validation()
        {
            var foreign = new Scenario(Candidate(First, A), Candidate(Second, B));
            foreign.Replies[First].product = "other-product";
            foreign.Replies[Second].lan = First.Host;
            Check((await foreign.Find()).Length == 0, "Foreign product or mismatched LAN IP accepted");
            foreign.Replies[First] = State(First, A);
            foreign.Replies[First].demo = true;
            foreign.Replies[Second] = State(Second, B);
            foreign.Replies[Second].local = true;
            Check((await foreign.Find()).Length == 0, "Remote preview or invalid locality accepted");

            var disabled = new Scenario(Candidate(First, A));
            disabled.Replies[First].discovery = false;
            Check((await disabled.Find()).Length == 0, "Remote discovery disabled but still offered");
            disabled.Replies[Local] = State(Local, A);
            disabled.Replies[Local].discovery = false;
            var localOnly = await disabled.Find();
            Check(localOnly.Length == 1 && localOnly[0].Address == Local, "Local setup must work without UDP");

            var duplicate = new Scenario(Candidate(First, A), Candidate(Second, B));
            duplicate.Replies[Local] = State(Local, A);
            duplicate.Replies[Local].lan = First.Host;
            var found = await duplicate.Find();
            Check(found.Length == 2 && found[0].Address == Local && found[1].Address == Second,
                "A local server must appear only once, using the loopback endpoint");

            var mismatch = new Scenario(Candidate(First, A));
            mismatch.Replies[First] = State(First, B);
            using (var form = mismatch.Show())
            {
                await AwaitChoice(form, 0);
                Check(mismatch.Probes.Contains(First), "Discovery reply was not verified");
                mismatch.Replies[First] = State(First, A);
                Field<Button>(form, "again").PerformClick();
                await Accepted(form, First, A);
                Check(mismatch.Scans == 2, "Retry did not refresh discovery");
            }
            var demo = new Scenario();
            var preview = new Uri("http://127.0.0.1:19280/");
            demo.Replies[preview] = new Endpoint.State { demo = true, local = true, setup = false, csrf = "test" };
            using (var form = demo.Show(preview.AbsoluteUri, true, true))
            {
                await Accepted(form, preview, null);
                Check(form.Demo && demo.Scans == 0 && demo.Probes.Count == 1, "Preview must never start discovery");
            }
            var unavailable = new Scenario(Candidate(First, A));
            using (var form = unavailable.Show(preview.AbsoluteUri, true, true))
            {
                await AwaitChoice(form, 0);
                Check(unavailable.Scans == 0 && unavailable.Probes.Count == 1,
                    "A failed preview must not open an unrelated production server");
            }
            var setup = new Scenario();
            var local = State(Local, A);
            local.lan = First.Host;
            local.setup = true;
            local.status = "UNLICENSED";
            setup.Replies[Local] = local;
            using (var form = setup.Show())
                await Accepted(form, Local, A);
            var uninitialized = new Scenario(Candidate(First, A));
            uninitialized.Replies[First].setup = true;
            using (var form = uninitialized.Show())
            {
                var submit = await AwaitChoice(form, 1);
                submit.PerformClick();
                await Until(form, () => submit.Enabled && Field<Label>(form, "hint").Text.Contains("管理员"),
                    "No explanation for remote setup");
                Check(form.DialogResult != DialogResult.OK, "Remote setup must be completed locally");
            }
            Results.AppendLine("PASS validation: product, host, locality, duplicates, IDs, retry, demo, local setup.");
        }

        static async Task Run(Form host)
        {
            try
            {
                await FirstLaunch();
                await Remembered();
                await Validation();
            }
            catch (Exception ex)
            {
                Environment.ExitCode = 1;
                Results.AppendLine(ex.ToString());
            }
            finally
            {
                File.WriteAllText("result.txt", Results.ToString());
                host.Close();
            }
        }

        [STAThread]
        static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            using (var host = new Form
            {
                StartPosition = FormStartPosition.Manual,
                Location = Offscreen,
                ShowInTaskbar = false,
                Opacity = 0
            })
            {
                host.Shown += async delegate { await Run(host); };
                Application.Run(host);
            }
        }
    }
}
