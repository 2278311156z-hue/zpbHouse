using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.ServiceProcess;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

[assembly: System.Reflection.AssemblyCompany("栖居")]
[assembly: System.Reflection.AssemblyProduct("栖居房屋管理系统")]
[assembly: System.Reflection.AssemblyTitle("栖居房屋管理后台服务")]
[assembly: System.Reflection.AssemblyVersion("1.1.0.0")]
[assembly: System.Runtime.Versioning.TargetFramework(".NETFramework,Version=v4.8")]

namespace Qiju
{
    // Windows controls this process; the per-user tray application is only a console.
    internal sealed class ServiceHost : ServiceBase
    {
        HouseWorker worker;

        ServiceHost()
        {
            ServiceName = "QijuHouseServer";
            CanShutdown = true;
            CanHandlePowerEvent = true;
            AutoLog = false; // LocalService cannot create an event log source.
        }

        static void Main()
        {
            using (var service = new ServiceHost())
                Run(service);
        }

        protected override void OnStart(string[] args)
        {
            var data = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),
                "QijuHouse");
            worker = new HouseWorker(AppDomain.CurrentDomain.BaseDirectory, data, 9280);
            RequestAdditionalTime(30000);
            worker.Start(RequestAdditionalTime, delegate
            {
                // The child has exited and the worker cleaned up. Report a process failure
                // to SCM even before a new non-crash recovery flag takes effect at reboot.
                Environment.Exit(1067);
            });
        }

        protected override bool OnPowerEvent(PowerBroadcastStatus status)
        {
            if (status == PowerBroadcastStatus.PowerStatusChange)
                worker.PowerChanged(false);
            else if (status == PowerBroadcastStatus.ResumeAutomatic || status == PowerBroadcastStatus.ResumeSuspend ||
                     status == PowerBroadcastStatus.ResumeCritical)
                worker.PowerChanged(true);
            return true;
        }

        protected override void OnStop()
        {
            RequestAdditionalTime(25000);
            worker.Dispose();
        }

        protected override void OnShutdown()
        {
            worker.Dispose();
        }
    }

    internal sealed class HouseWorker : IDisposable
    {
        readonly string root, data;
        readonly int port;
        readonly object logLock = new object();
        Process child;
        ServicePower power;
        StreamWriter log;
        int stopping;

        internal HouseWorker(string root, string data, int port)
        {
            this.root = root;
            this.data = data;
            this.port = port;
        }

        // An isolated test host must never publish status for the installed service.
        internal string PowerEventName
        {
            get
            {
                return port == 9280 ? ServicePower.EventName : ServicePower.EventName + "." + port;
            }
        }

        // The Java LAN selector takes an interface snapshot during startup. Allow
        // DHCP a short window at boot, but never block an offline user indefinitely.
        static bool HasLan()
        {
            try
            {
                foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (nic.OperationalStatus != OperationalStatus.Up ||
                        nic.NetworkInterfaceType == NetworkInterfaceType.Loopback ||
                        nic.NetworkInterfaceType == NetworkInterfaceType.Tunnel)
                        continue;
                    foreach (var address in nic.GetIPProperties().UnicastAddresses)
                    {
                        if (address.Address.AddressFamily != AddressFamily.InterNetwork)
                            continue;
                        byte[] ip = address.Address.GetAddressBytes();
                        if (ip[0] == 10 || (ip[0] == 172 && ip[1] >= 16 && ip[1] <= 31)
                            || (ip[0] == 192 && ip[1] == 168))
                            return true;
                    }
                }
            }
            catch (NetworkInformationException) { }
            return false;
        }

        internal void Start(Action<int> extend, Action failed)
        {
            try
            {
                // The MSI creates this protected directory before starting LocalService.
                if (!Directory.Exists(data))
                    throw new DirectoryNotFoundException(data);
                var path = Path.Combine(data, "server.log");
                if (File.Exists(path) && new FileInfo(path).Length > 5 * 1024 * 1024)
                {
                    File.Copy(path, path + ".previous", true);
                    File.WriteAllText(path, "");
                }
                log = new StreamWriter(path, true, new UTF8Encoding(false)) { AutoFlush = true };
                foreach (var end in IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners())
                    if (end.Port == port)
                        throw new IOException("服务端口已被占用：" + port);

                // Temp uploads and the native SQLite DLL must be writable without
                // write access to Program Files or an interactive user's profile.
                Directory.CreateDirectory(Path.Combine(data, "backups"));
                string temp = Directory.CreateDirectory(Path.Combine(data, "temp")).FullName;
                string jar = Path.Combine(root, @"app\server.jar");
                var info = new ProcessStartInfo(Path.Combine(root, @"runtime\bin\java.exe"))
                {
                    Arguments = "-Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Dhouse.stdio=true "
                        + "-Dserver.port=" + port + (port == 9280 ? "" : " -Dserver.address=127.0.0.1")
                        + " \"-Djava.io.tmpdir=" + temp + "\" \"-Dhouse.dir=" + data + "\" -jar \"" + jar + "\"",
                    WorkingDirectory = root,
                    CreateNoWindow = true,
                    UseShellExecute = false,
                    RedirectStandardInput = true,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    StandardOutputEncoding = Encoding.UTF8,
                    StandardErrorEncoding = Encoding.UTF8
                };
                info.EnvironmentVariables["TMP"] = info.EnvironmentVariables["TEMP"] = temp;
                if (port == 9280)
                    for (int i = 0; i < 20 && !HasLan(); i++)
                        Thread.Sleep(500);

                child = Process.Start(info);
                child.OutputDataReceived += Capture;
                child.ErrorDataReceived += Capture;
                child.BeginOutputReadLine();
                child.BeginErrorReadLine();
                var clock = Stopwatch.StartNew();
                long nextHint = 8000;
                while (!Ready())
                {
                    if (child.WaitForExit(250))
                        throw new IOException("后台服务启动失败，退出码 " + child.ExitCode);
                    if (clock.ElapsedMilliseconds > 90000)
                        throw new System.TimeoutException("等待房管服务启动超时");
                    if (clock.ElapsedMilliseconds >= nextHint)
                    {
                        extend(30000);
                        nextHint += 8000;
                    }
                }
                power = new ServicePower(Write, PowerEventName, ServicePower.OnMains);
                child.Exited += delegate
                {
                    // Stop, upgrade and shutdown claim the worker before closing stdin.
                    if (Interlocked.Exchange(ref stopping, 1) != 0)
                        return;
                    Write(DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + " 后台服务异常退出，退出码 "
                        + child.ExitCode + "，将由 Windows 按服务恢复策略重启。");
                    try
                    {
                        Cleanup();
                    }
                    finally { failed(); }
                };
                child.EnableRaisingEvents = true;
            }
            catch (Exception ex)
            {
                Write(ex.ToString());
                Dispose();
                throw;
            }
        }

        internal void PowerChanged(bool resumed)
        {
            var guard = power;
            if (guard != null)
                guard.Refresh(resumed);
        }

        bool Ready()
        {
            var request = WebRequest.CreateHttp("http://127.0.0.1:" + port + "/api/session");
            request.AllowAutoRedirect = request.KeepAlive = false;
            request.Proxy = null;
            request.Timeout = request.ReadWriteTimeout = 1500;
            try
            {
                using (var response = (HttpWebResponse)request.GetResponse())
                using (var input = new StreamReader(response.GetResponseStream(), Encoding.UTF8))
                {
                    var chars = new char[32768];
                    int n = input.ReadBlock(chars, 0, chars.Length);
                    if (n == chars.Length)
                        throw new InvalidDataException("服务响应超长");
                    var state = new JavaScriptSerializer().Deserialize<Session>(new string(chars, 0, n));
                    return state != null && state.product == "qiju-house" && state.demo == false && state.local == true;
                }
            }
            catch (WebException ex)
            {
                if (ex.Response != null)
                    ex.Response.Dispose();
                return false;
            }
        }

        sealed class Session
        {
            public string product
            {
                get; set;
            }
            public bool? demo
            {
                get; set;
            }
            public bool? local
            {
                get; set;
            }
        }

        void Capture(object sender, DataReceivedEventArgs e)
        {
            if (e.Data != null)
                Write(e.Data);
        }

        void Write(string line)
        {
            lock (logLock)
            {
                try
                {
                    if (log != null)
                        log.WriteLine(line);
                }
                catch (IOException) { } // Continue draining the child's output even on a full disk.
            }
        }

        public void Dispose()
        {
            if (Interlocked.Exchange(ref stopping, 1) != 0)
                return;
            Cleanup();
        }

        void Cleanup()
        {
            try
            {
                if (power != null)
                    power.Dispose();
                if (child == null)
                    return;
                if (!child.HasExited)
                {
                    try
                    {
                        child.StandardInput.WriteLine("STOP");
                        child.StandardInput.Close();
                    }
                    catch (IOException) { }
                    if (!child.WaitForExit(20000))
                    {
                        Write("正常停止超时，正在终止本服务启动的 Java 进程。");
                        try
                        {
                            child.Kill();
                        }
                        catch (InvalidOperationException) { }
                    }
                }
                child.WaitForExit(); // Flush both redirected output streams.
            }
            finally
            {
                if (child != null)
                    child.Dispose();
                lock (logLock)
                {
                    try
                    {
                        if (log != null)
                            log.Dispose();
                    }
                    catch (IOException) { }
                    log = null;
                }
            }
        }
    }
}
