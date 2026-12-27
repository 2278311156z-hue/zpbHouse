using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Security.AccessControl;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace Qiju
{
    internal static class HostTest
    {
        static readonly JavaScriptSerializer Json = new JavaScriptSerializer();

        sealed class State
        {
            public bool local
            {
                get; set;
            }
            public bool setup
            {
                get; set;
            }
            public bool demo
            {
                get; set;
            }
            public bool discovery
            {
                get; set;
            }
            public string instanceId
            {
                get; set;
            }
            public string csrf
            {
                get; set;
            }
            public string product
            {
                get; set;
            }
            public long clientBuild
            {
                get; set;
            }
        }

        static void Check(bool condition, string error)
        {
            if (!condition)
                throw new InvalidDataException(error);
        }

        static bool? ReadSignal(string name)
        {
            try
            {
                using (var signal = EventWaitHandle.OpenExisting(name, EventWaitHandleRights.Synchronize))
                    return signal.WaitOne(0);
            }
            catch (WaitHandleCannotBeOpenedException) { return null; }
        }

        static void TestPower()
        {
            string name = @"Global\Qiju.Test.Power." + Guid.NewGuid().ToString("N");
            bool? plugged = false;
            // Exercise real PowerSetRequest/ClearRequest and console-style status reads
            // with an isolated event and simulated supply changes, never edit a power plan.
            var power = new ServicePower(Console.WriteLine, name, delegate
            {
                return plugged;
            });
            using (power)
            {
                Check(ReadSignal(name) == false, "Battery must not prevent automatic sleep");
                plugged = true;
                power.Refresh(false);
                Check(ReadSignal(name) == true, "AC power request failed");
                power.Refresh(false);
                power.Refresh(true);
                Check(ReadSignal(name) == true, "Lost request after resume");
                plugged = false;
                power.Refresh(false);
                Check(ReadSignal(name) == false, "Did not release on battery");
                plugged = null;
                power.Refresh(false);
                Check(ReadSignal(name) == false, "Unknown supply must respect system settings");
                plugged = true;
                power.Refresh(false);
                Check(ReadSignal(name) == true, "Did not restore on reconnection");
            }
            power.Refresh(true);
            power.Dispose();
            Check(ReadSignal(name) == null, "Leaked power status after stop");
        }

        static string Api(int port, CookieContainer cookies, string method, string token = null)
        {
            var request = WebRequest.CreateHttp("http://127.0.0.1:" + port + "/api/" + method);
            request.CookieContainer = cookies;
            request.Proxy = null;
            request.Timeout = 6000;
            if (token != null)
            {
                request.Method = "POST";
                request.ContentType = "application/json";
                request.Headers["X-CSRF-TOKEN"] = token;
                var payload = Encoding.UTF8.GetBytes(Json.Serialize(new
                {
                    name = "Local test",
                    phone = "18000000005",
                    password = "Test-" + Guid.NewGuid().ToString("N")
                }));
                using (var stream = request.GetRequestStream())
                    stream.Write(payload, 0, payload.Length);
            }
            using (var response = request.GetResponse())
            using (var input = new StreamReader(response.GetResponseStream()))
                return input.ReadToEnd();
        }

        static void CheckClientDownload(int port, string root)
        {
            var url = "http://127.0.0.1:" + port + "/client/download.zip";
            using (var client = new WebClient { Proxy = null })
            using (var bytes = new MemoryStream(client.DownloadData(url)))
            using (var zip = new ZipArchive(bytes, ZipArchiveMode.Read))
            {
                var exe = zip.GetEntry("栖居房屋管理系统.exe");
                Check(exe != null && zip.GetEntry("WebView2Loader.dll") != null, "Incomplete employee download.");
                string path = Path.Combine(root, "DownloadedClient.exe");
                using (var source = exe.Open())
                using (var target = File.Create(path))
                    source.CopyTo(target);
                var expected = Environment.Is64BitProcess ? ProcessorArchitecture.MSIL : ProcessorArchitecture.X86;
                Check(AssemblyName.GetAssemblyName(path).ProcessorArchitecture == expected, "Wrong downloaded client architecture.");
                Console.WriteLine("Employee download verified: " + expected);
            }
        }

        static int Main(string[] args)
        {
            try
            {
                TestPower();
                var root = AppDomain.CurrentDomain.BaseDirectory;
                var listener = new TcpListener(IPAddress.Loopback, 0);
                listener.Start();
                int port = ((IPEndPoint)listener.LocalEndpoint).Port;
                Check(port != 9280, "Never exercise the production port");
                try
                {
                    using (var conflict = new HouseWorker(root, args[0], port))
                    {
                        try
                        {
                            conflict.Start(delegate
                            {
                            }, delegate
                            {
                            });
                            throw new Exception("Port conflict ignored");
                        }
                        catch (IOException ex) { Check(ex.Message.Contains(port.ToString()), "Wrong port error"); }
                        Check(ReadSignal(conflict.PowerEventName) == null, "Failed startup retained power guard");
                    }
                }
                finally { listener.Stop(); }

                string id = null;
                for (int pass = 0; pass < 2; pass++)
                {
                    var clock = Stopwatch.StartNew();
                    using (var exited = new ManualResetEvent(false))
                    {
                        string signalName;
                        using (var host = new HouseWorker(root, args[0], port))
                        {
                            signalName = host.PowerEventName;
                            host.Start(delegate
                            {
                            }, delegate
                            {
                                exited.Set();
                            });
                            host.PowerChanged(true);
                            Check(ReadSignal(signalName) == (ServicePower.OnMains() == true), "Worker power status mismatch");
                            var cookies = new CookieContainer();
                            var state = Json.Deserialize<State>(Api(port, cookies, "session"));
                            Check(state.local && !state.demo && !state.discovery && state.product == "qiju-house"
                                && state.clientBuild > 0, "Invalid local session or client bundle");
                            Check(Directory.Exists(Path.Combine(args[0], "backups")), "Missing backup directory");
                            Check(File.Exists(Path.Combine(args[0], "house.db")), "Missing SQLite database");
                            if (pass == 0)
                            {
                                Check(state.setup && !String.IsNullOrEmpty(state.instanceId), "Missing setup page");
                                CheckClientDownload(port, root);
                                id = state.instanceId;
                                Api(port, cookies, "setup", state.csrf);
                            }
                            else
                            {
                                Check(!state.setup && id == state.instanceId, "Lost administrator or instance ID");
                                // This is our isolated process only. End it without notifying the host.
                                var proc = (Process)typeof(HouseWorker).GetField("child",
                                    BindingFlags.Instance | BindingFlags.NonPublic).GetValue(host);
                                proc.StandardInput.Close();
                                Check(exited.WaitOne(15000), "Unexpected child exit not reported");
                                Check(ReadSignal(signalName) == null, "Child exit retained power guard");
                            }
                        }
                        Check(ReadSignal(signalName) == null, "Worker stop retained power guard");
                        Check(exited.WaitOne(0) == (pass == 1), "Normal stop reported as a crash");
                    }
                    Console.WriteLine("Worker pass {0} completed on localhost:{1} in {2} ms", pass + 1, port, clock.ElapsedMilliseconds);
                }
                Console.WriteLine("OK: AC, battery, resume, cleanup, port guard, isolated setup, normal stop, restart, persistent data and child-exit notification.");
                return 0;
            }
            catch (Exception ex) { Console.Error.WriteLine(ex); return 1; }
        }
    }
}
