using Microsoft.Win32.SafeHandles;
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Threading;

namespace Qiju
{
    // Only the Windows service holds the request. The console can observe it from any session.
    internal sealed class ServicePower : IDisposable
    {
        internal const string EventName = @"Global\Qiju.HouseServer.9280.SystemRequired";
        const int SystemRequired = 1; // PowerRequestSystemRequired, never DisplayRequired or AwayMode
        const int CheckInterval = 30000;
        readonly object gate = new object();
        readonly Func<bool?> mains;
        readonly Action<string> log;
        readonly EventWaitHandle active;
        readonly Timer timer;
        SafeFileHandle request;
        bool disposed;
        string lastStatus;
        long lastCheck;

        [StructLayout(LayoutKind.Sequential)]
        struct PowerStatus
        {
            internal byte ACLineStatus, BatteryFlag, BatteryLifePercent, SystemStatusFlag;
            internal uint BatteryLifeTime, BatteryFullLifeTime;
        }

        // REASON_CONTEXT with the simple-string arm of its union (32 bytes on x64).
        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode, Size = 32)]
        struct Reason
        {
            internal uint Version, Flags;
            [MarshalAs(UnmanagedType.LPWStr)] internal string Text;
        }

        [DllImport("kernel32.dll")]
        static extern bool GetSystemPowerStatus(out PowerStatus status);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern SafeFileHandle PowerCreateRequest(ref Reason reason);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool PowerSetRequest(SafeFileHandle handle, int type);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool PowerClearRequest(SafeFileHandle handle, int type);

        internal static bool? OnMains()
        {
            PowerStatus status;
            if (!GetSystemPowerStatus(out status) || status.ACLineStatus > 1) return null;
            return status.ACLineStatus == 1;
        }

        internal ServicePower(Action<string> log, string name, Func<bool?> mains)
        {
            this.log = log;
            this.mains = mains;
            // LocalService can change the signal. A desktop session only needs to wait on it.
            try
            {
                var acl = new EventWaitHandleSecurity();
                using (var identity = WindowsIdentity.GetCurrent())
                    acl.AddAccessRule(new EventWaitHandleAccessRule(identity.User,
                        EventWaitHandleRights.FullControl, AccessControlType.Allow));
                acl.AddAccessRule(new EventWaitHandleAccessRule(
                    new SecurityIdentifier(WellKnownSidType.AuthenticatedUserSid, null),
                    EventWaitHandleRights.Synchronize, AccessControlType.Allow));
                bool created;
                var signal = new EventWaitHandle(false, EventResetMode.ManualReset, name, out created, acl);
                if (created) active = signal;
                else { signal.Dispose(); log("无法发布防睡眠状态，状态事件已被占用。"); }
            }
            catch (Exception ex) { log("无法发布防睡眠状态：" + ex.Message); }
            // Catch missed power broadcasts and retry failed requests, even with no user logged in.
            timer = new Timer(delegate { Refresh(false); }, null, CheckInterval, CheckInterval);
            Refresh(false);
        }

        internal void Refresh(bool resumed)
        {
            lock (gate)
            {
                if (disposed) return;
                bool? pluggedIn = mains();
                long now = DateTime.UtcNow.Ticks;
                // Explicit sleep cancels Windows power requests. Recreate on wake or a long timer gap.
                if (pluggedIn != true || resumed || now - lastCheck > 2L * CheckInterval * TimeSpan.TicksPerMillisecond)
                    Release();
                lastCheck = now;
                if (pluggedIn != true)
                {
                    Report(pluggedIn == false ? "使用电池，遵循系统睡眠设置。" : "无法确认供电状态，遵循系统睡眠设置。");
                    return;
                }
                if (request != null) return;
                var reason = new Reason { Flags = 1, Text = "栖居管理服务端正在为局域网提供服务" };
                var handle = PowerCreateRequest(ref reason);
                if (handle.IsInvalid || !PowerSetRequest(handle, SystemRequired))
                {
                    int code = Marshal.GetLastWin32Error();
                    handle.Dispose();
                    Report("接电防睡眠请求失败，将自动重试：" + new Win32Exception(code).Message);
                    return;
                }
                request = handle;
                if (active != null) active.Set();
                Report("接通电源，已请求阻止系统自动睡眠。");
            }
        }

        void Report(string message)
        {
            if (message != lastStatus) log(message);
            lastStatus = message;
        }

        void Release()
        {
            if (request == null) return;
            if (active != null) active.Reset();
            PowerClearRequest(request, SystemRequired);
            request.Dispose();
            request = null;
        }

        public void Dispose()
        {
            lock (gate)
            {
                if (disposed) return;
                disposed = true;
                timer.Dispose();
                Release();
                if (active != null) active.Dispose();
            }
        }
    }
}
