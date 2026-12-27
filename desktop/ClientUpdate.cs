using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Security.Cryptography;
using System.Text;

namespace Qiju
{
    // Only the publisher can sign an update. The LAN server can distribute it, never supply a command or a path.
    internal sealed class ClientUpdate
    {
        static readonly string[] Files = { "HouseClient.exe", "Microsoft.Web.WebView2.Core.dll",
            "Microsoft.Web.WebView2.WinForms.dll", "WebView2Loader.dll", "WebView2-LICENSE.txt", "WebView2-NOTICE.txt" };
        // 旧启动器重启时按它认识的文件名校验，后续更新沿用该启动器的命名。
        const string LegacyName = "栖居管理系统.exe";
        const string CurrentName = "栖居房屋管理系统.exe";
        static readonly string ProgramName = CacheName(Path.GetFileName(typeof(ClientUpdate).Assembly.Location));

        static string CacheName(string launcher)
        {
            if (String.Equals(launcher, Files[0], StringComparison.OrdinalIgnoreCase))
                return Files[0];
            return String.Equals(launcher, LegacyName, StringComparison.OrdinalIgnoreCase) ? LegacyName : CurrentName;
        }

        const int Limit = 12 * 1024 * 1024;
        internal readonly long Build;
        readonly byte[] archive;
        readonly Dictionary<string, byte[]> files = new Dictionary<string, byte[]>();

        static string Resource(string name)
        {
            using (var stream = typeof(ClientUpdate).Assembly.GetManifestResourceStream("Qiju." + name))
            {
                if (stream == null)
                    return "0"; // isolated desktop test hosts
                using (var reader = new StreamReader(stream))
                    return reader.ReadToEnd().Trim();
            }
        }
        internal static readonly long Current = Int64.Parse(Resource("Build"), CultureInfo.InvariantCulture);

        static byte[] Read(Stream stream, int max)
        {
            using (var bytes = new MemoryStream())
            {
                var buffer = new byte[32768];
                int n;
                while ((n = stream.Read(buffer, 0, buffer.Length)) > 0)
                {
                    if (bytes.Length + n > max)
                        throw Invalid();
                    bytes.Write(buffer, 0, n);
                }
                if (bytes.Length == 0)
                    throw Invalid();
                return bytes.ToArray();
            }
        }

        static InvalidDataException Invalid()
        {
            return new InvalidDataException("客户端包不完整、版本不符或发布签名无效。");
        }

        static byte[] Part(ZipArchive zip, string name, int limit)
        {
            var entry = zip.GetEntry(name);
            if (entry == null || entry.Length > limit)
                throw Invalid();
            using (var stream = entry.Open())
                return Read(stream, limit);
        }

        internal ClientUpdate(byte[] bytes)
        {
            archive = bytes;
            if (bytes.Length > Limit)
                throw Invalid();
            using (var zip = new ZipArchive(new MemoryStream(bytes), ZipArchiveMode.Read))
            using (var hash = SHA256.Create())
            using (var rsa = new RSACryptoServiceProvider(new CspParameters(24) { Flags = CspProviderFlags.CreateEphemeralKey }))
            {
                if (zip.Entries.Count != Files.Length + 2)
                    throw Invalid();
                var manifest = Part(zip, "manifest.txt", 2048);
                var signature = Part(zip, "manifest.sig", 512);
                rsa.ImportParameters(new RSAParameters
                {
                    Modulus = Convert.FromBase64String(Resource("Publisher")),
                    Exponent = new byte[] { 1, 0, 1 }
                });
                if (!rsa.VerifyData(manifest, "SHA256", signature))
                    throw Invalid();
                var lines = Encoding.ASCII.GetString(manifest).Split('\n');
                if (lines.Length != Files.Length + 3 || lines[0] != "QIJU-HOUSE-CLIENT-1" || lines[1].Length != 14 ||
                    !Int64.TryParse(lines[1], NumberStyles.None, CultureInfo.InvariantCulture, out Build))
                    throw Invalid();
                int remaining = 2 * Limit;
                for (int i = 0; i < Files.Length; i++)
                {
                    var name = Files[i];
                    var content = Part(zip, name, remaining);
                    remaining -= content.Length;
                    var digest = BitConverter.ToString(hash.ComputeHash(content)).Replace("-", "");
                    if (lines[i + 2] != name + " " + digest)
                        throw Invalid();
                    files.Add(name, content);
                }
            }
        }

        internal static ClientUpdate Download(Uri origin, CookieContainer heartbeatCookies = null)
        {
            var request = WebRequest.CreateHttp(new Uri(origin, "/client/HouseClient.zip"));
            if (heartbeatCookies != null)
            {
                request.CookieContainer = heartbeatCookies;
                request.Headers["X-Qiju-Pilot"] = "1";
            }
            request.AllowAutoRedirect = false;
            request.Proxy = null;
            request.Timeout = request.ReadWriteTimeout = 15000;
            using (var response = (HttpWebResponse)request.GetResponse())
            {
                if (response.StatusCode != HttpStatusCode.OK || response.ContentLength > Limit)
                    throw Invalid();
                using (var stream = response.GetResponseStream())
                    return new ClientUpdate(Read(stream, Limit));
            }
        }

        string DirectoryFor(string root)
        {
            return Path.Combine(root, Build.ToString(CultureInfo.InvariantCulture));
        }

        // Stage side-by-side, keeping the program folder and open executables untouched.
        internal void Install(string root, long current)
        {
            if (Build <= current)
                throw Invalid();
            Directory.CreateDirectory(root);
            using (var handle = new FileStream(Path.Combine(root, "publish.lock"), FileMode.OpenOrCreate, FileAccess.Write, FileShare.None))
            {
                string pointer = Path.Combine(root, "current.zip");
                ClientUpdate installed = null;
                try
                {
                    installed = Cached(root);
                }
                catch (InvalidDataException)
                {
                    // A damaged pointer can be replaced after a fresh signed download. Do not
                    // downgrade below any version already staged in this user's update folder.
                    foreach (var directory in Directory.GetDirectories(root))
                    {
                        long previous;
                        if (Int64.TryParse(Path.GetFileName(directory), NumberStyles.None,
                                CultureInfo.InvariantCulture, out previous) && previous > Build)
                            throw Invalid();
                    }
                }
                if (installed != null && installed.Build > Build)
                    throw Invalid();
                var destination = DirectoryFor(root);
                if (!Directory.Exists(destination))
                {
                    string stage = Path.Combine(root, Guid.NewGuid().ToString("N"));
                    Directory.CreateDirectory(stage);
                    foreach (var f in files)
                        File.WriteAllBytes(Path.Combine(stage, f.Key == Files[0] ? ProgramName : f.Key), f.Value);
                    Directory.Move(stage, destination);
                }
                VerifiedPath(root);
                string next = Path.Combine(root, Guid.NewGuid().ToString("N") + ".zip");
                File.WriteAllBytes(next, archive);
                if (File.Exists(pointer))
                    File.Replace(next, pointer, null);
                else
                    File.Move(next, pointer);
            }
        }

        internal string VerifiedPath(string root)
        {
            string path = DirectoryFor(root);
            if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0 ||
                Directory.GetFileSystemEntries(path).Length != files.Count)
                throw Invalid();
            string exe = Array.Find(new[] { CurrentName, LegacyName, Files[0] },
                name => File.Exists(Path.Combine(path, name)));
            if (exe == null)
                throw Invalid();
            foreach (var f in files)
            {
                var file = new FileInfo(Path.Combine(path, f.Key == Files[0] ? exe : f.Key));
                if ((file.Attributes & FileAttributes.ReparsePoint) != 0 || file.Length != f.Value.Length ||
                    !System.Linq.Enumerable.SequenceEqual(File.ReadAllBytes(file.FullName), f.Value))
                    throw Invalid();
            }
            return Path.Combine(path, exe);
        }

        internal static ClientUpdate Cached(string root)
        {
            string path = Path.Combine(root, "current.zip");
            if (!File.Exists(path))
                return null;
            using (var stream = File.OpenRead(path))
                return new ClientUpdate(Read(stream, Limit));
        }

        internal static string Root
        {
            get
            {
                return Path.Combine(Client.Data, "versions");
            }
        }
        internal void Launch(string root, string address, bool updated = false, bool manage = false)
        {
            if (Build <= Current)
                throw Invalid();
            string exe = VerifiedPath(root);
            var start = new ProcessStartInfo(exe) { UseShellExecute = false, WorkingDirectory = Path.GetDirectoryName(exe) };
            if (!String.IsNullOrEmpty(address))
                start.Arguments = Endpoint.Parse(address).AbsoluteUri;
            if (manage && !String.IsNullOrEmpty(start.Arguments))
                start.Arguments += " --clients";
            if (updated)
                start.Arguments = (String.IsNullOrEmpty(start.Arguments) ? "" : start.Arguments + " ") + "--updated";
            Process.Start(start);
        }
    }
}
