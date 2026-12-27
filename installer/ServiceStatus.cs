using System;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.ServiceProcess;
using System.Threading;

namespace Qiju
{
    // Read SCM with query-only access, even when the console runs without elevation.
    internal static class ServiceStatus
    {
        const int ScManagerConnect = 1, ServiceQueryConfig = 1;
        const int FailureActions = 2, FailureActionsFlag = 4, RestartService = 1;

        [StructLayout(LayoutKind.Sequential)]
        struct Actions
        {
            internal uint ResetPeriod;
            internal IntPtr RebootMessage, Command;
            internal uint Count;
            internal IntPtr Items;
        }

        [DllImport("advapi32.dll", CharSet = CharSet.Unicode)]
        static extern IntPtr OpenSCManager(string machine, string database, int access);
        [DllImport("advapi32.dll", CharSet = CharSet.Unicode)]
        static extern IntPtr OpenService(IntPtr manager, string name, int access);
        [DllImport("advapi32.dll")]
        static extern bool CloseServiceHandle(IntPtr handle);
        [DllImport("advapi32.dll", CharSet = CharSet.Unicode)]
        static extern bool QueryServiceConfig2(IntPtr service, int level, IntPtr buffer, int size, out int needed);

        internal static bool? AutoStart(ServiceController service)
        {
            try
            {
                return service.StartType == ServiceStartMode.Automatic;
            }
            catch (InvalidOperationException) { return null; }
            catch (System.ComponentModel.Win32Exception) { return null; }
            catch (System.Security.SecurityException) { return null; }
        }

        internal static bool? Recovery(string name)
        {
            var manager = OpenSCManager(null, null, ScManagerConnect);
            if (manager == IntPtr.Zero)
                return null;
            IntPtr service = IntPtr.Zero, buffer = IntPtr.Zero;
            try
            {
                service = OpenService(manager, name, ServiceQueryConfig);
                if (service == IntPtr.Zero)
                    return null;
                const int capacity = 8192; // Maximum QueryServiceConfig2 buffer.
                buffer = Marshal.AllocHGlobal(capacity);
                int needed;
                if (!QueryServiceConfig2(service, FailureActionsFlag, buffer, capacity, out needed))
                    return null;
                // Require recovery for reported non-zero stops as well as process crashes.
                if (Marshal.ReadInt32(buffer) == 0)
                    return false;
                if (!QueryServiceConfig2(service, FailureActions, buffer, capacity, out needed))
                    return null;
                var actions = (Actions)Marshal.PtrToStructure(buffer, typeof(Actions));
                if (actions.Count == 0)
                    return false;
                // SC_ACTION contains two DWORDs (type and delay). Windows repeats the last action.
                const int stride = 8;
                long offset = actions.Items.ToInt64() - buffer.ToInt64();
                if (offset < 0 || offset > capacity || actions.Count > (capacity - offset) / stride)
                    return null;
                for (int i = 0; i < actions.Count; i++)
                    if (Marshal.ReadInt32(actions.Items, i * stride) != RestartService)
                        return false;
                return true;
            }
            finally
            {
                if (buffer != IntPtr.Zero)
                    Marshal.FreeHGlobal(buffer);
                if (service != IntPtr.Zero)
                    CloseServiceHandle(service);
                CloseServiceHandle(manager);
            }
        }

        internal static bool? SleepBlocked()
        {
            try
            {
                using (var signal = EventWaitHandle.OpenExisting(ServicePower.EventName, EventWaitHandleRights.Synchronize))
                    return signal.WaitOne(0);
            }
            catch (WaitHandleCannotBeOpenedException) { return null; }
            catch (UnauthorizedAccessException) { return null; }
            catch (System.IO.IOException) { return null; }
        }
    }
}
