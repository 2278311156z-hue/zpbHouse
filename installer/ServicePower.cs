using Microsoft.Win32.SafeHandles;
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Threading;

namespace Qiju
{
    // 服务持有防睡眠请求。各登录会话中的控制台仅通过事件读取状态。
    internal sealed class ServicePower : IDisposable
    {
        internal const string EventName = @"Global\Qiju.HouseServer.9280.SystemRequired";
        const int SystemRequired = 1; // PowerRequestSystemRequired，只保持系统运行，允许显示器息屏。
        const int CheckIntervalMilliseconds = 30000;
        const long ResumeGapTicks = 2L * CheckIntervalMilliseconds * TimeSpan.TicksPerMillisecond;
        readonly object gate = new object();
        readonly Func<bool?> readMainsStatus;
        readonly Action<string> log;
        readonly EventWaitHandle statusEvent;
        readonly Timer timer;
        SafeFileHandle request;
        bool disposed;
        string lastStatus;
        long lastCheckTicks;

        [StructLayout(LayoutKind.Sequential)]
        struct PowerStatus
        {
            internal byte ACLineStatus, BatteryFlag, BatteryLifePercent, SystemStatusFlag;
            internal uint BatteryLifeTime, BatteryFullLifeTime;
        }

        // REASON_CONTEXT 使用简单字符串分支，指针从偏移 8 开始，按 x64 最大布局预留 32 字节，兼容 x86。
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
            if (!GetSystemPowerStatus(out status) || status.ACLineStatus > 1)
                return null;
            return status.ACLineStatus == 1;
        }

        internal ServicePower(Action<string> log, string name, Func<bool?> readMainsStatus)
        {
            this.log = log;
            this.readMainsStatus = readMainsStatus;
            statusEvent = CreateStatusEvent(name);
            // 未登录或错过电源通知时也能定期重新检查，失败的请求将在下次重试。
            timer = new Timer(delegate
            {
                Refresh(false);
            }, null, CheckIntervalMilliseconds, CheckIntervalMilliseconds);
            Refresh(false);
        }

        EventWaitHandle CreateStatusEvent(string name)
        {
            // 仅服务账号可写，普通桌面会话只需等待权限。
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
                if (created)
                    return signal;
                signal.Dispose();
                log("无法发布防睡眠状态，状态事件已被占用。");
            }
            catch (Exception ex)
            {
                log("无法发布防睡眠状态：" + ex.Message);
            }
            // 控制台无法读取状态时，服务仍须独立执行防睡眠策略。
            return null;
        }

        internal void Refresh(bool resumed)
        {
            lock (gate)
            {
                if (disposed)
                    return;
                bool? pluggedIn = readMainsStatus();
                long now = DateTime.UtcNow.Ticks;
                // 手动睡眠会清除系统请求，显式唤醒或计时器长时间停顿后都要重建。
                bool mustRecreate = resumed || now - lastCheckTicks > ResumeGapTicks;
                lastCheckTicks = now;
                if (pluggedIn != true)
                {
                    Release();
                    Report(pluggedIn == false ? "使用电池，遵循系统睡眠设置。" : "无法确认供电状态，遵循系统睡眠设置。");
                    return;
                }
                if (mustRecreate)
                    Release();
                if (request == null)
                    Acquire();
            }
        }

        void Acquire()
        {
            var reason = new Reason { Flags = 1, Text = "栖居房屋管理服务端正在为局域网提供服务" };
            var handle = PowerCreateRequest(ref reason);
            if (handle.IsInvalid || !PowerSetRequest(handle, SystemRequired))
            {
                int code = Marshal.GetLastWin32Error();
                handle.Dispose();
                Report("接电防睡眠请求失败，将自动重试：" + new Win32Exception(code).Message);
                return;
            }
            request = handle;
            if (statusEvent != null)
                statusEvent.Set();
            Report("接通电源，已请求阻止系统自动睡眠。");
        }

        void Report(string message)
        {
            if (message != lastStatus)
                log(message);
            lastStatus = message;
        }

        void Release()
        {
            if (request == null)
                return;
            if (statusEvent != null)
                statusEvent.Reset();
            PowerClearRequest(request, SystemRequired);
            request.Dispose();
            request = null;
        }

        public void Dispose()
        {
            lock (gate)
            {
                if (disposed)
                    return;
                disposed = true;
                timer.Dispose();
                Release();
                if (statusEvent != null)
                    statusEvent.Dispose();
            }
        }
    }
}
