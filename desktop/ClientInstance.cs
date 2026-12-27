using System;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;

namespace Qiju
{
    // One interactive client for the entire Windows session, including connecting and changing servers.
    // The message-only window lives across those forms. No address, path or other input crosses processes.
    internal sealed class ClientInstance : NativeWindow, IDisposable
    {
        static readonly IntPtr Messages = new IntPtr(-3); // HWND_MESSAGE
        const int Wake = 0x8000 + 0x51; // WM_APP
        const int Restore = 9; // SW_RESTORE preserves the pre-minimize maximized state.
        readonly string name;
        readonly Mutex gate;
        bool owner;
        Form current;
        Action manageClients;

        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        static extern IntPtr FindWindowEx(IntPtr parent, IntPtr after, string className, string caption);
        [DllImport("user32.dll")]
        static extern uint GetWindowThreadProcessId(IntPtr window, out uint pid);
        [DllImport("user32.dll")]
        static extern bool AllowSetForegroundWindow(uint pid);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        static extern bool PostMessage(IntPtr window, int msg, IntPtr value, IntPtr data);
        [DllImport("user32.dll")]
        static extern bool ShowWindow(IntPtr window, int command);
        [DllImport("user32.dll")]
        static extern IntPtr GetLastActivePopup(IntPtr window);
        [DllImport("user32.dll")]
        static extern bool SetForegroundWindow(IntPtr window);

        internal ClientInstance(string name)
        {
            this.name = name;
            gate = new Mutex(false, name);
        }

        bool Acquire(int timeout)
        {
            try
            {
                return gate.WaitOne(timeout);
            }
            catch (AbandonedMutexException) { return true; }
        }

        internal bool Enter(bool manage, bool updating)
        {
            // A verified upgrade starts the replacement just before closing the old workspace.
            // Wait for the old UI to finish disposing its WebView before starting the new one.
            owner = Acquire(updating ? 15000 : 0);
            for (int attempts = 0; !owner && attempts < 80; attempts++)
            {
                var target = FindWindowEx(Messages, IntPtr.Zero, null, name);
                if (target != IntPtr.Zero)
                {
                    uint pid;
                    if (GetWindowThreadProcessId(target, out pid) != 0)
                        AllowSetForegroundWindow(pid);
                    if (PostMessage(target, Wake, manage ? new IntPtr(1) : IntPtr.Zero, IntPtr.Zero))
                        return false;
                }
                // A concurrent first launch may still be creating the receiver, or just closing it.
                owner = Acquire(25);
            }
            if (!owner)
                return false;
            CreateHandle(new CreateParams { Parent = Messages, Caption = name });
            return true;
        }

        internal void Attach(Form window, Action onManage)
        {
            current = window;
            manageClients = onManage;
        }

        protected override void WndProc(ref Message message)
        {
            if (message.Msg != Wake)
            {
                base.WndProc(ref message);
                return;
            }
            var form = current;
            if (form == null || form.IsDisposed || form.Disposing)
                return;
            if (form.IsHandleCreated && form.Visible && form.Opacity > 0)
            {
                var handle = form.Handle;
                if (form.WindowState == FormWindowState.Minimized)
                    ShowWindow(handle, Restore);
                var popup = GetLastActivePopup(handle);
                SetForegroundWindow(popup == IntPtr.Zero ? handle : popup);
            }
            if (message.WParam == new IntPtr(1) && manageClients != null)
                manageClients();
        }

        public void Dispose()
        {
            if (Handle != IntPtr.Zero)
                DestroyHandle();
            if (owner)
                gate.ReleaseMutex();
            gate.Dispose();
        }
    }
}
