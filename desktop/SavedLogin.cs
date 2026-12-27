using System;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Web.Script.Serialization;

namespace Qiju
{
    // One opt-in account per Windows user and verified server. No credential is written to server.txt,
    // WebView storage, the program directory, or the client's update cache.
    internal sealed class SavedLogin
    {
        // Password policy belongs to the server. Bound the complete bridge message and DPAPI file
        // independently, allowing for UTF-8 expansion and the protection envelope.
        const int MaxRecordChars = 1024 * 1024;
        const int MaxProtectedBytes = MaxRecordChars * 3 + 64 * 1024;
        readonly string path;
        readonly byte[] scope;
        readonly JavaScriptSerializer json = new JavaScriptSerializer { MaxJsonLength = MaxRecordChars, RecursionLimit = 3 };

        internal SavedLogin(string root, Uri server, string id)
        {
            if (!ServerChoice.ValidId(id))
                throw new ArgumentException("Invalid server ID");
            scope = Encoding.UTF8.GetBytes("Qiju.Login.1|" + server.GetLeftPart(UriPartial.Authority) + "|" + id);
            using (var hash = SHA256.Create())
                path = Path.Combine(root, "logins", BitConverter.ToString(hash.ComputeHash(scope)).Replace("-", "") + ".bin");
        }

        sealed class Entry
        {
            public string kind
            {
                get; set;
            }
            public string phone
            {
                get; set;
            }
            public string password
            {
                get; set;
            }
        }

        Entry Parse(string text)
        {
            var item = json.Deserialize<Entry>(text);
            if (item == null || item.kind != "house:remember" || item.phone == null || item.phone.Length != 11 ||
                item.phone[0] != '1' || String.IsNullOrEmpty(item.password))
                return null;
            foreach (char c in item.phone)
                if (c < '0' || c > '9')
                    return null;
            return item;
        }

        // Only called from the top-level application's navigation-completed event.
        internal string Read()
        {
            try
            {
                var file = new FileInfo(path);
                if (!file.Exists || file.Length > MaxProtectedBytes)
                    return null;
                var bytes = ProtectedData.Unprotect(File.ReadAllBytes(path), scope, DataProtectionScope.CurrentUser);
                try
                {
                    var item = Parse(Encoding.UTF8.GetString(bytes));
                    return item == null ? null : json.Serialize(item);
                }
                finally { Array.Clear(bytes, 0, bytes.Length); }
            }
            catch (Exception) { return null; } // a damaged or foreign record must not block ordinary login
        }

        internal void Receive(string message)
        {
            if (message == "\"house:forget\"")
            {
                if (Directory.Exists(Path.GetDirectoryName(path)))
                    File.Delete(path);
                return;
            }
            if (!message.StartsWith("{\"kind\":\"house:remember\",", StringComparison.Ordinal))
                return;
            if (message.Length > MaxRecordChars)
                throw new InvalidDataException("Saved login message too large.");
            var item = Parse(message);
            if (item == null)
                return;
            var bytes = Encoding.UTF8.GetBytes(json.Serialize(item));
            byte[] encrypted;
            try
            {
                encrypted = ProtectedData.Protect(bytes, scope, DataProtectionScope.CurrentUser);
            }
            finally { Array.Clear(bytes, 0, bytes.Length); }
            if (encrypted.Length > MaxProtectedBytes)
                throw new InvalidDataException("Saved login file too large.");
            Directory.CreateDirectory(Path.GetDirectoryName(path));
            var next = path + "." + Guid.NewGuid().ToString("N");
            try
            {
                File.WriteAllBytes(next, encrypted);
                if (File.Exists(path))
                    File.Replace(next, path, null);
                else
                    File.Move(next, path);
            }
            finally { if (File.Exists(next)) File.Delete(next); }
        }
    }
}
