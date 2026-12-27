using System;
using System.Threading.Tasks;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;

namespace Qiju
{
    partial class Workspace
    {
        Form updatePrompt;

        bool ConfirmUpdate(long build)
        {
            // 等待用户选择期间继续心跳，策略切换为强制更新时关闭可选更新提示。
            using (var dialog = new Form())
            {
                Ui.Window(dialog, "栖居 · 客户端更新", 454, 204);
                dialog.StartPosition = FormStartPosition.CenterParent;
                dialog.MinimizeBox = false;
                dialog.ShowInTaskbar = false;
                Ui.Text(dialog, "发现新版客户端", 24, 18, 400, 30, 18, true, Ui.Ink);
                Ui.Text(dialog, "当前版本  " + ClientUpdate.Current + "   →   " + build, 24, 56, 412, 26, 14, false, Ui.Muted);
                Ui.Text(dialog, "已验证发布签名。更新后将重启客户端，请先保存工作。", 24, 88, 412, 28, 14, false, Ui.Ink);
                var later = Ui.Action(dialog, "稍后再说", 200, 144, 104, 38, false, delegate
                {
                    dialog.DialogResult = DialogResult.Cancel;
                });
                Ui.Action(dialog, "立即更新", 316, 144, 114, 38, true, delegate
                {
                    dialog.DialogResult = DialogResult.OK;
                });
                dialog.CancelButton = later;
                updatePrompt = dialog;
                progress = "idle";
                try
                {
                    return dialog.ShowDialog(this) == DialogResult.OK;
                }
                finally { updatePrompt = null; }
            }
        }

        // 下载、上报期间可能收到强制更新，交给心跳任务接管重启。
        bool PrioritizeRequiredUpdate()
        {
            if (!Required)
                return false;
            restartNow = true;
            retryAt = 0;
            return true;
        }

        async void CheckUpdate(CoreWebView2 browser, ulong id)
        {
            try
            {
                if (!IsActivePage(browser, id))
                    return;
                if (PrioritizeRequiredUpdate())
                    return;
                await ReportManual("downloading");
                if (PrioritizeRequiredUpdate())
                    return;
                var next = await Task.Run(() => heartbeat == null ? ClientUpdate.Download(origin) : heartbeat.Download());
                if (!IsActivePage(browser, id))
                    return;
                if (next.Build <= ClientUpdate.Current)
                {
                    await ReportManual("idle");
                    MessageBox.Show(this, "当前已是最新客户端。\n版本 " + ClientUpdate.Current, "栖居 · 客户端更新");
                    return;
                }
                bool confirmed = ConfirmUpdate(next.Build);
                if (Required || Leaving)
                    return;
                if (!confirmed || !Current(browser, id) || !ready)
                {
                    await ReportManual("idle");
                    return;
                }
                // 确认窗口打开期间试点可能已被撤销，安装前核对目标版本。
                var policy = heartbeat == null ? null : await Report("installing");
                if (!Current(browser, id) || !ready)
                    return;
                if (PrioritizeRequiredUpdate())
                    return;
                if (policy != null && policy.build != next.Build)
                {
                    await ReportManual("idle");
                    MessageBox.Show(this, "发布计划已变化，请重新检查更新。", "栖居 · 客户端更新");
                    return;
                }
                await InstallAndRestart(next);
            }
            catch (Exception ex)
            {
                progress = "failed";
                nextReport = 0;
                if (Current(browser, id))
                    MessageBox.Show(this, "未能完成更新，当前窗口仍可使用。\n" + ex.Message, "栖居 · 客户端更新");
            }
            finally { prompting = false; }
        }

        async Task ReportManual(string state)
        {
            if (heartbeat == null || Leaving)
                return;
            try
            {
                await Report(state);
            }
            catch (Exception) { /* 状态上报失败不能阻止本机更新。 */ }
        }
    }
}
