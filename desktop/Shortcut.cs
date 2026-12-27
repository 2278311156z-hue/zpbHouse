using System;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;

namespace Qiju
{
    internal static class Shortcut
    {
        // Invoke from the original launcher only. Cached releases must not become shortcut targets.
        internal static void Ensure()
        {
            try
            {
                Ensure(Assembly.GetEntryAssembly().Location,
                    Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory),
                    Environment.GetFolderPath(Environment.SpecialFolder.CommonDesktopDirectory));
            }
            catch (Exception) { /* An unavailable desktop must never block startup. */ }
        }

        static object Invoke(object instance, string name, BindingFlags operation, params object[] args)
        {
            return instance.GetType().InvokeMember(name, operation, null, instance, args);
        }

        static bool HasTarget(object shell, string desktop, string target)
        {
            if (!Directory.Exists(desktop))
                return false;
            try
            {
                foreach (string path in Directory.EnumerateFiles(desktop, "*.lnk"))
                {
                    object link = null;
                    try
                    {
                        link = Invoke(shell, "CreateShortcut", BindingFlags.InvokeMethod, path);
                        var destination = (string)Invoke(link, "TargetPath", BindingFlags.GetProperty);
                        if (String.Equals(destination, target, StringComparison.OrdinalIgnoreCase))
                            return true;
                    }
                    catch (Exception) { /* Ignore individual broken or unsupported shell links. */ }
                    finally { if (link != null) Marshal.ReleaseComObject(link); }
                }
            }
            catch (UnauthorizedAccessException) { }
            catch (IOException) { }
            return false;
        }

        // Separate paths allow isolated checks without touching a user's desktop.
        internal static void Ensure(string target, string desktop, string shared)
        {
            if (!Directory.Exists(desktop) || !File.Exists(target))
                return;
            string name = Path.GetFileNameWithoutExtension(target);
            if (name != "栖居房屋管理系统" && name != "栖居房屋管理服务端")
                return;
            string file = name + ".lnk";
            string shortcut = Path.Combine(desktop, file);
            if (File.Exists(shortcut) || Directory.Exists(shortcut) ||
                (!String.IsNullOrEmpty(shared) && File.Exists(Path.Combine(shared, file))))
                return;

            var type = Type.GetTypeFromProgID("WScript.Shell", false);
            if (type == null)
                return;
            object shell = Activator.CreateInstance(type);
            try
            {
                if (HasTarget(shell, desktop, target) || HasTarget(shell, shared, target))
                    return;
                // Save under a unique name first. File.Move cannot replace an existing desktop item.
                string stage = Path.Combine(desktop, Guid.NewGuid().ToString("N") + ".lnk");
                try
                {
                    object link = Invoke(shell, "CreateShortcut", BindingFlags.InvokeMethod, stage);
                    try
                    {
                        Invoke(link, "TargetPath", BindingFlags.SetProperty, target);
                        Invoke(link, "WorkingDirectory", BindingFlags.SetProperty, Path.GetDirectoryName(target));
                        Invoke(link, "Description", BindingFlags.SetProperty, name);
                        Invoke(link, "Save", BindingFlags.InvokeMethod);
                    }
                    finally { Marshal.ReleaseComObject(link); }
                    File.Move(stage, shortcut);
                }
                finally { if (File.Exists(stage)) File.Delete(stage); }
            }
            finally { Marshal.ReleaseComObject(shell); }
        }
    }
}
