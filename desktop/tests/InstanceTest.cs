using System;
using System.Diagnostics;
using System.Drawing;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace Qiju
{
    // Only this harness is launched. Every run has its own session objects and no app profile.
    static class InstanceTest
    {
        static void Check(bool pass, string message)
        {
            if (!pass)
                throw new Exception(message);
        }

        static Process Launch(string name, string mode)
        {
            return Process.Start(new ProcessStartInfo(Application.ExecutablePath, name + " " + mode)
            {
                UseShellExecute = false,
                CreateNoWindow = true,
                WindowStyle = ProcessWindowStyle.Hidden
            });
        }

        static async Task WaitFor(Func<bool> done, string message)
        {
            var watch = Stopwatch.StartNew();
            while (!done())
            {
                Check(watch.ElapsedMilliseconds < 10000, message);
                await Task.Delay(40);
            }
        }

        static async Task Duplicate(string name, string mode)
        {
            using (var process = Launch(name, mode))
            {
                await WaitFor(() => process.HasExited, "Duplicate did not exit");
                Check(process.ExitCode == 0, "Duplicate claimed ownership or failed");
            }
        }

        [STAThread]
        static int Main(string[] args)
        {
            string name = args.Length == 0 ? @"Local\Qiju.InstanceTest." + Guid.NewGuid().ToString("N") : args[0];
            if (args.Length != 0)
            {
                bool update = args[1] == "update";
                using (var contender = new ClientInstance(name))
                {
                    if (update)
                        using (var signal = EventWaitHandle.OpenExisting(name + ".attempt"))
                            signal.Set();
                    return contender.Enter(args[1] == "manage", update) == update ? 0 : 2;
                }
            }

            Process updater = null;
            Exception error = null;
            try
            {
                using (var attempt = new EventWaitHandle(false, EventResetMode.ManualReset, name + ".attempt"))
                using (var instance = new ClientInstance(name))
                using (var window = new Form { StartPosition = FormStartPosition.Manual, Location = new Point(-12000, -12000), ShowInTaskbar = false })
                {
                    Check(instance.Enter(false, false), "First owner rejected");
                    int managed = 0;
                    var input = new TextBox();
                    window.Controls.Add(input);
                    instance.Attach(window, () => managed++);
                    window.Shown += async delegate
                    {
                        try
                        {
                            input.Text = "unsaved draft";
                            window.WindowState = FormWindowState.Minimized;
                            await WaitFor(() => window.WindowState == FormWindowState.Minimized, "Could not minimize");
                            await Task.WhenAll(Enumerable.Range(0, 6).Select(i => Duplicate(name, "open")));
                            await WaitFor(() => window.WindowState != FormWindowState.Minimized, "Window not restored");
                            Check(managed == 0, "Ordinary launch opened management");
                            await Duplicate(name, "manage");
                            await WaitFor(() => managed > 0, "Management signal lost");
                            Check(managed == 1 && input.Text == "unsaved draft", "Repeated request or lost input");

                            updater = Launch(name, "update");
                            await WaitFor(() => attempt.WaitOne(0), "Updater did not start");
                            await Task.Delay(350);
                            Check(!updater.HasExited, "Upgrade did not wait for the old client");
                        }
                        catch (Exception ex) { error = ex; }
                        finally { window.Close(); }
                    };
                    Application.Run(window);
                }
                if (error != null)
                    throw error;
                Check(updater != null && updater.WaitForExit(10000) && updater.ExitCode == 0, "Upgrade takeover failed");
                Console.WriteLine("PASS: six concurrent launches, restore, unsaved form, management forwarding and upgrade handoff.");
                return 0;
            }
            catch (Exception ex) { Console.Error.WriteLine(ex); return 1; }
            finally { if (updater != null) updater.Dispose(); }
        }
    }
}
