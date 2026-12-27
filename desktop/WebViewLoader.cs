using System;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using Microsoft.Web.WebView2.Core;

namespace Qiju
{
    internal static class WebViewLoader
    {
        static bool configured;

        // 保留旧版签名清单中的 x64 DLL。32 位进程使用同一签名程序内的 x86 资源，
        // 不在安装目录或只允许六项文件的升级缓存中增加文件。
        internal static void Configure(string dataFolder)
        {
            if (Environment.Is64BitProcess || configured)
                return;

            byte[] bytes;
            using (var source = typeof(WebViewLoader).Assembly.GetManifestResourceStream("Qiju.Loader.x86"))
            using (var buffer = new MemoryStream())
            {
                if (source == null)
                    throw new InvalidDataException("缺少 32 位 WebView2 加载组件。");
                source.CopyTo(buffer);
                bytes = buffer.ToArray();
            }
            string version;
            using (var hash = SHA256.Create())
                version = BitConverter.ToString(hash.ComputeHash(bytes)).Replace("-", "");
            string folder = Path.Combine(dataFolder, "WebViewLoader", version);
            Directory.CreateDirectory(folder);
            string path = Path.Combine(folder, "WebView2Loader.dll");
            if (!File.Exists(path) || !Matches(path, bytes))
            {
                string stage = Path.Combine(folder, Guid.NewGuid().ToString("N") + ".tmp");
                try
                {
                    File.WriteAllBytes(stage, bytes);
                    if (File.Exists(path))
                        File.Replace(stage, path, null);
                    else
                        File.Move(stage, path);
                }
                finally
                {
                    if (File.Exists(stage))
                        File.Delete(stage);
                }
            }
            if (!Matches(path, bytes))
                throw new InvalidDataException("32 位 WebView2 加载组件校验失败。");
            CoreWebView2Environment.SetLoaderDllFolderPath(folder);
            configured = true;
        }

        static bool Matches(string path, byte[] bytes)
        {
            var file = new FileInfo(path);
            return (file.Attributes & FileAttributes.ReparsePoint) == 0 && file.Length == bytes.Length &&
                File.ReadAllBytes(path).SequenceEqual(bytes);
        }
    }
}
