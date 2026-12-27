using System;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading.Tasks;

namespace Qiju
{
    // No production data path, WebView2 host or actual client startup in this test executable.
    static class Client
    {
        internal static string Data
        {
            get
            {
                throw new NotSupportedException();
            }
        }
    }
    static class Endpoint
    {
        internal static Uri Parse(string address)
        {
            throw new NotSupportedException();
        }
    }

    static class ClientUpdateTest
    {
        static void Check(bool condition, string message)
        {
            if (!condition)
                throw new Exception("Client update check failed: " + message);
        }

        static void Reject(Action action, string message)
        {
            try
            {
                action();
            }
            catch (InvalidDataException) { return; }
            throw new Exception("Expected refusal: " + message);
        }

        // Repack a modified entry in memory, so these checks exercise the verifier on a well-formed ZIP.
        static byte[] Alter(byte[] original, string entry)
        {
            using (var copy = new MemoryStream())
            {
                copy.Write(original, 0, original.Length);
                copy.Position = 0;
                using (var zip = new ZipArchive(copy, ZipArchiveMode.Update, true))
                using (var part = zip.GetEntry(entry).Open())
                {
                    int b = part.ReadByte();
                    Check(b >= 0, "empty entry");
                    part.Position = 0;
                    part.WriteByte((byte)(b ^ 1));
                }
                return copy.ToArray();
            }
        }

        // Use a single local request and a random port. No URL ACL or firewall changes.
        static ClientUpdate Download(byte[] bytes)
        {
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            try
            {
                var origin = new Uri("http://" + listener.LocalEndpoint + "/");
                var serve = Task.Run(() =>
                {
                    using (var peer = listener.AcceptTcpClient())
                    using (var stream = peer.GetStream())
                    using (var input = new StreamReader(stream, Encoding.ASCII))
                    {
                        stream.ReadTimeout = stream.WriteTimeout = 5000;
                        Check(input.ReadLine() == "GET /client/HouseClient.zip HTTP/1.1", "download path");
                        while (!String.IsNullOrEmpty(input.ReadLine()))
                        {
                        }
                        var headers = Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: "
                            + bytes.Length.ToString(CultureInfo.InvariantCulture) + "\r\n\r\n");
                        stream.Write(headers, 0, headers.Length);
                        stream.Write(bytes, 0, bytes.Length);
                    }
                });
                var package = ClientUpdate.Download(origin);
                serve.GetAwaiter().GetResult();
                return package;
            }
            finally { listener.Stop(); }
        }

        static void Main(string[] args)
        {
            var root = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "versions");
            Check(!Directory.Exists(root) && ClientUpdate.Cached(root) == null, "empty cache");
            var original = File.ReadAllBytes(args[0]);
            var package = Download(original);
            var build = package.Build;
            Check(build > 0 && build == ClientUpdate.Current, "embedded build matches signed package");

            Reject(() => package.Install(root, build), "same build");
            Reject(() => package.Install(root, build + 1), "older build");
            Check(!Directory.Exists(root), "no changes from a rejected version");
            package.Install(root, build - 1);
            var current = Path.Combine(root, "current.zip");
            Check(File.ReadAllBytes(current).SequenceEqual(original), "install published exact package");
            var cached = ClientUpdate.Cached(root);
            Check(cached != null && cached.Build == build, "startup reads installed version");
            var path = cached.VerifiedPath(root);
            Check(path == Path.Combine(root, build.ToString(CultureInfo.InvariantCulture), "栖居房屋管理系统.exe"),
                "startup path is the verified executable in this test cache");

            foreach (var previousName in new[] { "栖居管理系统.exe", "HouseClient.exe" })
            {
                var previous = Path.Combine(Path.GetDirectoryName(path), previousName);
                File.Move(path, previous);
                Check(cached.VerifiedPath(root) == previous, "legacy cache must still verify");
                File.Move(previous, path);
            }
            Reject(() => new ClientUpdate(Alter(original, "HouseClient.exe")), "changed executable in ZIP");
            Reject(() => new ClientUpdate(Alter(original, "manifest.sig")), "changed signature");
            Reject(() => new ClientUpdate(Alter(original, "manifest.txt")), "changed manifest");
            var contents = File.ReadAllBytes(path);
            var changed = (byte[])contents.Clone();
            changed[0] ^= 1;
            File.WriteAllBytes(path, changed);
            Reject(() => cached.VerifiedPath(root), "modified installed executable");
            File.WriteAllBytes(path, contents);
            File.WriteAllBytes(current, Alter(original, "manifest.sig"));
            Reject(() => ClientUpdate.Cached(root), "modified cache");
            package.Install(root, build - 1);
            Check(File.ReadAllBytes(current).SequenceEqual(original), "signed download repairs damaged cache");
            Check(ClientUpdate.Cached(root).VerifiedPath(root) == path, "startup after cache restored");
            if (args.Length > 1)
            {
                var update = Download(File.ReadAllBytes(args[1]));
                Check(update.Build > build, "the sample must upgrade the actual base");
                update.Install(root, build);
                var target = ClientUpdate.Cached(root).VerifiedPath(root);
                Check(Path.GetFileName(target) == "栖居房屋管理系统.exe", "test cache executable name");
                var assembly = System.Reflection.Assembly.ReflectionOnlyLoad(File.ReadAllBytes(target));
                using (var input = new StreamReader(assembly.GetManifestResourceStream("Qiju.Build")))
                    Check(Int64.Parse(input.ReadToEnd()) == update.Build, "test executable version");
                Reject(() => package.Install(root, build - 1), "decline downgrade after test");
                Console.WriteLine("PASS: signed sample " + build + " -> " + update.Build + " and downgrade refusal.");
            }
            Console.WriteLine("PASS: loopback client download, signed install, cache verification, version and corruption checks.");
        }
    }
}
