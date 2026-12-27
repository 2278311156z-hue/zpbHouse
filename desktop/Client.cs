using System;
using System.IO;
using System.Windows.Forms;

namespace Qiju
{
    static class Client
    {
        internal static readonly string Data = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Qiju", "HouseClient");

        internal static bool ManageClients
        {
            get; private set;
        }
        internal static bool JustUpdated
        {
            get; private set;
        }

        [STAThread]
        static void Main(string[] args)
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            bool cached = AppDomain.CurrentDomain.BaseDirectory.StartsWith(ClientUpdate.Root + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
            if (cached && args.Length != 0 && args[args.Length - 1] == "--updated")
            {
                JustUpdated = true;
                Array.Resize(ref args, args.Length - 1);
            }
            ManageClients = args.Length == 2 && args[0] == Endpoint.Local && args[1] == "--clients";
            if (!cached && (args.Length == 0 || args[0] == Endpoint.Local))
                Shortcut.Ensure();
            // 由实际运行的版本持有单实例锁，转发启动时不能让新进程等自己退出。
            if (TryLaunchNewerVersion(args.Length == 0 ? "" : args[0]))
                return;
            using (var instance = new ClientInstance(@"Local\Qiju.HouseClient.Interactive"))
            {
                if (instance.Enter(ManageClients, JustUpdated))
                    Run(args, instance);
            }
        }

        static bool TryLaunchNewerVersion(string address)
        {
            try
            {
                var installed = ClientUpdate.Cached(ClientUpdate.Root);
                if (installed == null || installed.Build <= ClientUpdate.Current)
                    return false;
                installed.Launch(ClientUpdate.Root, address, false, ManageClients);
                return true;
            }
            catch (Exception)
            {
                MessageBox.Show("更新文件不可用，将使用原客户端。", "栖居房屋管理系统");
                return false;
            }
        }

        static void Run(string[] args, ClientInstance instance)
        {
            bool temporary = args.Length != 0;
            string last = temporary ? args[0] : "";
            string remembered = "";
            if (!temporary)
                LoadServer(out last, out remembered);
            bool direct = !String.IsNullOrWhiteSpace(last);
            while (true)
            {
                Uri server;
                bool demo;
                long initialTarget;
                using (var setup = new Connect(last, direct, temporary, remembered))
                {
                    instance.Attach(setup, delegate
                    {
                        ManageClients = true;
                    });
                    if (setup.ShowDialog() != DialogResult.OK)
                        return;
                    server = setup.Address;
                    demo = setup.Demo;
                    initialTarget = setup.InitialTarget;
                    remembered = setup.InstanceId;
                }
                last = server.AbsoluteUri;
                bool launchWithAddress = temporary || !SaveServer(last, remembered);
                try
                {
                    using (var view = new Workspace(server, demo, launchWithAddress, remembered, initialTarget))
                    {
                        instance.Attach(view, view.RequestManagement);
                        Application.Run(view);
                        if (!view.ChangeServer)
                            return;
                    }
                }
                catch (Exception ex)
                {
                    ReportStartupFailure(ex);
                    return;
                }
                ManageClients = false;
                direct = false;
            }
        }

        static void LoadServer(out string address, out string instanceId)
        {
            address = "";
            instanceId = "";
            try
            {
                var path = Path.Combine(Data, "server.txt");
                if (!File.Exists(path))
                    return;
                // 老版本只保存地址；下次连接成功后再补上服务器标识。
                var lines = File.ReadAllLines(path);
                if (lines.Length > 0)
                    address = lines[0].Trim();
                if (lines.Length > 1 && ServerChoice.ValidId(lines[1]))
                    instanceId = lines[1];
            }
            catch (IOException) { /* 配置不可读时进入服务器发现。 */ }
            catch (UnauthorizedAccessException) { /* 无读取权限时也允许手动连接。 */ }
        }

        static bool SaveServer(string address, string instanceId)
        {
            try
            {
                Directory.CreateDirectory(Data);
                if (!String.IsNullOrEmpty(instanceId))
                    address += Environment.NewLine + instanceId;
                File.WriteAllText(Path.Combine(Data, "server.txt"), address);
                return true;
            }
            catch (Exception ex)
            {
                MessageBox.Show("已连接，但无法保存地址。\n" + ex.Message, "房管客户端");
                return false;
            }
        }

        internal static void ReportStartupFailure(Exception exception)
        {
            MessageBox.Show("桌面客户端启动失败，请检查程序是否完整，并安装或修复 Microsoft Edge WebView2 运行时后重试。\n\n"
                + exception.Message, "栖居房屋管理系统", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
    }
}
