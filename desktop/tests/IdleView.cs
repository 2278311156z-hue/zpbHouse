using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Security.Cryptography;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace Qiju
{
    // Real Workspace, isolated in-private profile, local preview only. No frames are written to disk.
    sealed class IdleView : Workspace
    {
        static readonly Uri Demo = new Uri("http://127.0.0.1:19280/");
        static readonly string Root = AppDomain.CurrentDomain.BaseDirectory;
        int navigations, failures, bounds, pageReads, imageReads, sessions, revisions, other;
        bool sampling;

        IdleView() : base(Demo, true, Root)
        {
            WindowState = FormWindowState.Normal;
            StartPosition = FormStartPosition.Manual;
            Location = new Point(-12000, -12000);
            ClientSize = new Size(1280, 820);
            ShowInTaskbar = false;
        }

        protected override bool ShowWithoutActivation
        {
            get
            {
                return true;
            }
        }
        protected override bool RetryLoad()
        {
            failures++;
            return false;
        }
        protected override bool ConfirmChange()
        {
            return false;
        }

        static async Task WaitFor(WebView2 view, string condition)
        {
            var timer = Stopwatch.StartNew();
            while (timer.ElapsedMilliseconds < 13000)
            {
                if (view.IsDisposed)
                    throw new InvalidOperationException("Preview closed.");
                if (view.CoreWebView2 != null && await view.ExecuteScriptAsync(condition) == "true")
                    return;
                await Task.Delay(120);
            }
            throw new TimeoutException("Preview was not ready.");
        }

        void CountRequest(object sender, CoreWebView2WebResourceRequestedEventArgs args)
        {
            if (!sampling)
                return;
            var path = new Uri(args.Request.Uri).AbsolutePath;
            if (path == "/api/session")
                sessions++;
            else if (path == "/api/houses/revision")
                revisions++;
            else if (path.StartsWith("/api/houses/page"))
                pageReads++;
            else if (path.StartsWith("/api/photos/"))
                imageReads++;
            else
                other++;
        }

        async Task Measure()
        {
            Show();
            var view = (WebView2)Controls[0];
            await WaitFor(view, "!!document.querySelector('button.demo-entry')");
            if (view.Source != Demo)
                throw new InvalidOperationException("Unexpected origin.");
            var browser = view.CoreWebView2;
            browser.NavigationStarting += delegate
            {
                if (sampling)
                    navigations++;
            };
            browser.ProcessFailed += delegate
            {
                failures++;
            };
            browser.WebResourceRequested += CountRequest;
            view.SizeChanged += delegate
            {
                if (sampling)
                    bounds++;
            };
            await view.ExecuteScriptAsync("document.querySelector('button.demo-entry').click()");
            await WaitFor(view, "!!document.querySelector('table.houses tbody tr') && " +
                "!document.querySelector('.houses img,.houses .thumb,.page-title .refresh')");
            await view.ExecuteScriptAsync("document.activeElement?.blur()");
            await Task.Delay(1800);
            string visible = await view.ExecuteScriptAsync("!document.hidden");
            await view.ExecuteScriptAsync(@"(()=>{
                window.idle={mutations:0,shifts:0,resizes:0,focus:0,visibility:0};
                new MutationObserver(changes=>idle.mutations+=changes.length)
                  .observe(document.body,{subtree:true,childList:true,characterData:true,attributes:true});
                new PerformanceObserver(rows=>idle.shifts+=rows.getEntries().length).observe({type:'layout-shift'});
                addEventListener('resize',()=>idle.resizes++);
                addEventListener('focus',()=>idle.focus++);
                document.addEventListener('visibilitychange',()=>idle.visibility++);
            })()");
            int frames = 0, changes = 0, blanks = 0;
            string previous = null;
            var time = Stopwatch.StartNew();
            sampling = true;
            using (var hash = SHA256.Create())
            {
                while (time.ElapsedMilliseconds < 36500)
                {
                    using (var frame = new MemoryStream())
                    {
                        await browser.CapturePreviewAsync(CoreWebView2CapturePreviewImageFormat.Png, frame);
                        frame.Position = 0;
                        string digest = Convert.ToBase64String(hash.ComputeHash(frame));
                        if (digest != previous)
                        {
                            if (previous != null)
                                changes++;
                            frame.Position = 0;
                            using (var image = new Bitmap(frame))
                            {
                                // The blue application header should always be present on this fixed-size page.
                                var color = image.GetPixel(image.Width / 2, 12);
                                if (color.B - color.R < 60)
                                    blanks++;
                            }
                            previous = digest;
                        }
                    }
                    frames++;
                    await Task.Delay(130);
                }
            }
            sampling = false;
            string counters = await view.ExecuteScriptAsync("window.idle");
            File.WriteAllText(Path.Combine(Root, "result.txt"),
                "ms=" + time.ElapsedMilliseconds + " visible=" + visible + " frames=" + frames +
                " changes=" + changes + " headerMissing=" + blanks + " navigations=" + navigations +
                " failures=" + failures + " boundsChanges=" + bounds + " sessions=" + sessions +
                " revisions=" + revisions + " listReads=" + pageReads + " imageReads=" + imageReads +
                " otherRequests=" + other + " dom=" + counters);
            if (visible != "true" || frames < 20 || changes + blanks + navigations + failures + bounds + pageReads +
                imageReads > 0)
                Environment.ExitCode = 1;
        }

        static async Task Run(Form host)
        {
            try
            {
                if (!Demo.IsLoopback || Demo.Port != 19280 || Demo.Port == Endpoint.Port)
                    throw new InvalidOperationException("Only the local preview can be tested.");
                var state = await Endpoint.Probe(Demo, 3500);
                if (state.demo != true || state.local != true || state.setup != false)
                    throw new InvalidOperationException("Expected an initialized local preview.");
                using (var test = new IdleView())
                {
                    try
                    {
                        await test.Measure();
                    }
                    finally { if (!test.IsDisposed) test.Close(); }
                }
            }
            catch (Exception ex)
            {
                Environment.ExitCode = 1;
                File.WriteAllText(Path.Combine(Root, "result.txt"), "Idle view test failed: " +
                    ex.GetType().Name + " " + ex.StackTrace);
            }
            finally { host.Close(); }
        }

        [STAThread]
        static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            using (var host = new Form { ShowInTaskbar = false, Opacity = 0 })
            {
                host.Shown += async delegate { await Run(host); };
                Application.Run(host);
            }
        }
    }
}
