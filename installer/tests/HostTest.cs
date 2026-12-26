using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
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
            public bool local { get; set; }
            public bool setup { get; set; }
            public bool demo { get; set; }
            public bool discovery { get; set; }
            public string instanceId { get; set; }
            public string csrf { get; set; }
            public string product { get; set; }
            public long clientBuild { get; set; }
        }

        static void Check(bool condition, string error)
        {
            if (!condition) throw new InvalidDataException(error);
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
                var payload = Encoding.UTF8.GetBytes(Json.Serialize(new { name = "Local test", phone = "18000000005",
                    password = "Test-" + Guid.NewGuid().ToString("N") }));
                using (var stream = request.GetRequestStream()) stream.Write(payload, 0, payload.Length);
            }
            using (var response = request.GetResponse())
            using (var input = new StreamReader(response.GetResponseStream())) return input.ReadToEnd();
        }

        static int Main(string[] args)
        {
            try
            {
                var root = AppDomain.CurrentDomain.BaseDirectory;
                var listener = new TcpListener(IPAddress.Loopback, 0);
                listener.Start();
                int port = ((IPEndPoint)listener.LocalEndpoint).Port;
                Check(port != 9280, "Never exercise the production port");
                try
                {
                    using (var conflict = new HouseWorker(root, args[0], port))
                    {
                        try { conflict.Start(delegate { }, delegate { }); throw new Exception("Port conflict ignored"); }
                        catch (IOException ex) { Check(ex.Message.Contains(port.ToString()), "Wrong port error"); }
                    }
                }
                finally { listener.Stop(); }

                string id = null;
                for (int pass = 0; pass < 2; pass++)
                {
                    var clock = Stopwatch.StartNew();
                    using (var exited = new ManualResetEvent(false))
                    {
                        using (var host = new HouseWorker(root, args[0], port))
                        {
                            host.Start(delegate { }, delegate { exited.Set(); });
                            var cookies = new CookieContainer();
                            var state = Json.Deserialize<State>(Api(port, cookies, "session"));
                            Check(state.local && !state.demo && !state.discovery && state.product == "qiju-house"
                                && state.clientBuild > 0, "Invalid local session or client bundle");
                            Check(Directory.Exists(Path.Combine(args[0], "backups")), "Missing backup directory");
                            Check(File.Exists(Path.Combine(args[0], "house.db")), "Missing SQLite database");
                            if (pass == 0)
                            {
                                Check(state.setup && !String.IsNullOrEmpty(state.instanceId), "Missing setup page");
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
                            }
                        }
                        Check(exited.WaitOne(0) == (pass == 1), "Normal stop reported as a crash");
                    }
                    Console.WriteLine("Worker pass {0} completed on localhost:{1} in {2} ms", pass + 1, port, clock.ElapsedMilliseconds);
                }
                Console.WriteLine("OK: port guard, isolated setup, normal stop, restart, persistent data and child-exit notification.");
                return 0;
            }
            catch (Exception ex) { Console.Error.WriteLine(ex); return 1; }
        }
    }
}
