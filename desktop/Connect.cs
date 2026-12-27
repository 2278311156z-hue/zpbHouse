using System;
using System.Drawing;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace Qiju
{
    sealed class Connect : Form
    {
        readonly TextBox address;
        readonly ComboBox choices;
        readonly Label hint;
        readonly Button submit, local, probe, again;
        readonly string rememberedId;
        readonly bool switching;
        readonly CancellationTokenSource lifetime = new CancellationTokenSource();
        readonly Func<CancellationToken, Task<Discovery.Candidate[]>> discover;
        readonly Func<Uri, int, Task<Endpoint.State>> inspect;
        bool busy, selecting;
        public Uri Address
        {
            get; private set;
        }
        public string InstanceId
        {
            get; private set;
        }
        public bool Demo
        {
            get; private set;
        }
        public long InitialTarget
        {
            get; private set;
        }

        internal Connect(string saved, bool direct, bool temporary)
            : this(saved, direct, temporary, "") { }

        internal Connect(string saved, bool direct, bool temporary, string previous)
            : this(saved, direct, temporary, previous, Discovery.FindAsync,
                (uri, timeout) => Endpoint.Probe(uri, timeout))
        {
        }

        internal Connect(string saved, bool direct, bool temporary, string previous,
                         Func<CancellationToken, Task<Discovery.Candidate[]>> discover,
                         Func<Uri, int, Task<Endpoint.State>> inspect)
        {
            this.discover = discover;
            this.inspect = inspect;
            rememberedId = ServerChoice.ValidId(previous) ? previous : "";
            switching = !direct && !String.IsNullOrWhiteSpace(saved);
            Ui.Window(this, "栖居 · 房屋管理  |  连接设置", 526, 422);
            DoubleBuffered = true;
            Ui.Brand(this, switching ? "切换房管服务器" : "连接房管服务器",
                temporary ? "本次连接不会更改常用的服务器地址。" : "自动查找同一网段内的服务器，连接成功后记住选择。");
            Ui.Text(this, "发现的服务器", 26, 114, 250, 28, 14, true, Ui.Ink);
            choices = Ui.At(this, new ComboBox
            {
                DropDownStyle = ComboBoxStyle.DropDownList,
                Font = Ui.Face(16, false),
                IntegralHeight = true,
                AccessibleName = "发现的服务器",
                Enabled = false
            }, 28, 150, 357, 37);
            again = Ui.Action(this, "重新查找", 396, 145, 102, 39, false, delegate
            {
                Search();
            });
            Ui.Text(this, "服务器地址", 26, 198, 220, 28, 14, true, Ui.Ink);
            Ui.Text(this, "默认端口  9280", 391, 198, 113, 28, 13, false, Ui.Muted);
            var frame = Ui.At(this, new Panel { BackColor = Ui.Line }, 28, 232, 357, 43);
            var white = Ui.At(frame, new Panel { BackColor = Color.White }, 1, 1, 355, 41);
            address = Ui.At(white, new TextBox
            {
                Text = Endpoint.Display(saved),
                Font = Ui.Face(17, false),
                BorderStyle = BorderStyle.None,
                MaxLength = 160,
                ForeColor = Ui.Ink,
                AccessibleName = "服务器地址"
            }, 12, 8, 330, 25);
            address.Enter += delegate
            {
                frame.BackColor = Ui.Blue;
            };
            address.Leave += delegate
            {
                frame.BackColor = Ui.Line;
            };
            local = Ui.Action(this, "使用本机", 396, 232, 102, 43, false,
                delegate
                {
                    address.Text = Endpoint.Display(Endpoint.Local);
                    address.Focus();
                    address.SelectAll();
                });
            hint = Ui.Text(this, "", 26, 281, 475, 59, 13, false, Ui.Muted);
            address.TextChanged += delegate
            {
                if (selecting)
                    return;
                choices.SelectedIndex = -1;
                Note("手动连接时，请填写服务端显示的内网地址。", Ui.Muted);
            };
            choices.SelectedIndexChanged += delegate
            {
                var server = choices.SelectedItem as ServerChoice;
                if (server == null)
                    return;
                selecting = true;
                address.Text = Endpoint.Display(server.Address.AbsoluteUri);
                selecting = false;
                if (!busy)
                    Describe(server);
            };
            probe = Ui.Action(this, "测试连接", 28, 350, 133, 43, false, delegate
            {
                Check(false);
            });
            submit = Ui.Action(this, "连接服务器", 172, 350, 326, 43, true, delegate
            {
                Check(true);
            });
            AcceptButton = submit;

            // 已知地址直连成功时不闪现连接设置窗口。
            if (direct)
            {
                Opacity = 0;
                ShowInTaskbar = false;
            }
            FormClosed += delegate
            {
                lifetime.Cancel();
                lifetime.Dispose();
            };
            Shown += delegate
            {
                if (!direct)
                {
                    Search();
                    return;
                }
                var delay = new System.Windows.Forms.Timer { Interval = 450 };
                delay.Tick += delegate
                {
                    delay.Stop();
                    Reveal();
                };
                FormClosed += delegate
                {
                    delay.Dispose();
                };
                delay.Start();
                TrySaved(temporary);
            };
        }

        bool ClosedOrClosing
        {
            get
            {
                return IsDisposed || Disposing || lifetime.IsCancellationRequested || !Visible;
            }
        }

        void Note(string text, Color color)
        {
            hint.Text = text;
            hint.ForeColor = color;
        }

        void Reveal()
        {
            if (ClosedOrClosing || Opacity == 1)
                return;
            ShowInTaskbar = true;
            Opacity = 1;
        }

        void Busy(bool value)
        {
            busy = value;
            address.Enabled = local.Enabled = submit.Enabled = probe.Enabled = again.Enabled = !value;
            choices.Enabled = !value && choices.Items.Count > 0;
        }

        void Describe(ServerChoice server)
        {
            if (server.NeedsSetup)
                Note("请先在服务器本机创建管理员账号。", Ui.Alert);
            else if (rememberedId.Length != 0 && server.InstanceId != rememberedId)
                Note("这台服务器与上次连接的不同，请核对地址后再连接。", Ui.Alert);
            else
                Note("已找到 " + choices.Items.Count + " 台服务器，请核对后点击“连接服务器”。", Ui.Muted);
        }

        void Accept(ServerChoice server)
        {
            Address = server.Address;
            Demo = server.State.demo == true;
            InitialTarget = server.State.clientForce ? server.State.clientBuild : 0;
            InstanceId = server.InstanceId;
            DialogResult = DialogResult.OK;
        }

        static void VerifyServer(ServerChoice server, string expectedId, string identityError)
        {
            if (expectedId != null && (server.InstanceId != expectedId ||
                server.State.product != "qiju-house" || server.State.demo != false))
                throw new InvalidOperationException(identityError);
            if (server.NeedsSetup)
                throw new InvalidOperationException("请先在服务器本机创建管理员账号。");
        }

        async void TrySaved(bool temporary)
        {
            Busy(true);
            Note("正在连接服务器…", Ui.Blue);
            try
            {
                var uri = Endpoint.Parse(address.Text);
                var state = await inspect(uri, temporary ? 4000 : 1700);
                if (ClosedOrClosing)
                    return;
                var server = new ServerChoice(uri, state);
                VerifyServer(server, rememberedId.Length == 0 ? null : rememberedId, "服务器标识已变化。");
                Accept(server);
            }
            catch (Exception ex)
            {
                if (ClosedOrClosing)
                    return;
                Busy(false);
                // 启动参数指定的临时地址（含演示）失败时，不能自动切换到其他服务器。
                if (!temporary)
                {
                    Search();
                    return;
                }
                Note(ex.Message, Ui.Alert);
                Reveal();
            }
        }

        // 地址可以变化，已记住的实例不能被同网段的另一台服务器替换。
        ServerChoice PreferredServer(ServerChoice[] servers)
        {
            if (switching)
                return null;
            var preferred = Array.Find(servers, server => server.InstanceId == rememberedId);
            if (preferred == null && rememberedId.Length == 0 && servers.Length == 1)
                preferred = servers[0];
            if (preferred == null || preferred.NeedsSetup)
                return null;
            return preferred;
        }

        async void Search()
        {
            if (busy || ClosedOrClosing)
                return;
            Busy(true);
            choices.Items.Clear();
            Note("正在同一网段内查找房管服务器…", Ui.Blue);
            try
            {
                var servers = await ServerChoice.Find(discover, inspect, lifetime.Token);
                if (ClosedOrClosing)
                    return;
                var preferred = PreferredServer(servers);
                if (preferred != null)
                {
                    Accept(preferred);
                    return;
                }
                choices.Items.AddRange(servers);
                if (servers.Length == 0)
                    Note("未找到房管服务器。请确认服务已开启且在同一网段，或手动输入内网地址。", Ui.Muted);
                else
                {
                    choices.SelectedIndex = 0;
                    Describe(servers[0]);
                }
            }
            catch (OperationCanceledException) { }
            catch (Exception) { if (!ClosedOrClosing) Note("未能完成查找，请重试或手动填写内网地址。", Ui.Alert); }
            finally
            {
                if (!ClosedOrClosing && DialogResult != DialogResult.OK)
                {
                    Busy(false);
                    Reveal();
                    if (choices.Enabled)
                        choices.Focus();
                    else
                    {
                        address.Focus();
                        address.SelectAll();
                    }
                }
            }
        }

        async void Check(bool enter)
        {
            if (busy)
                return;
            Busy(true);
            Note("正在检测服务…", Ui.Blue);
            try
            {
                var uri = Endpoint.Parse(address.Text);
                var state = await inspect(uri, 4000);
                if (ClosedOrClosing)
                    return;
                var server = new ServerChoice(uri, state);
                var choice = choices.SelectedItem as ServerChoice;
                VerifyServer(server, choice == null ? null : choice.InstanceId, "查找到的服务器已变化，请重新查找。");
                Note("连接成功  ·  " + Endpoint.Connected(uri, state), Ui.Success);
                if (enter)
                    Accept(server);
            }
            catch (Exception ex)
            {
                if (!ClosedOrClosing)
                    Note(ex.Message, Ui.Alert);
            }
            finally
            {
                if (!ClosedOrClosing && DialogResult != DialogResult.OK)
                    Busy(false);
            }
        }
    }
}
