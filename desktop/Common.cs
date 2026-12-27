using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;

[assembly: System.Reflection.AssemblyCompany("栖居")]
[assembly: System.Reflection.AssemblyProduct("栖居 · 房屋管理")]
[assembly: System.Reflection.AssemblyVersion("1.1.0.0")]
[assembly: System.Runtime.Versioning.TargetFramework(".NETFramework,Version=v4.8")]

namespace Qiju
{
    static class Endpoint
    {
        internal const int Port = 9280;
        internal const string Local = "http://127.0.0.1:9280/";

        internal static Uri Parse(string input)
        {
            string raw = (input ?? "").Trim();
            if (raw.Length == 0)
                throw new ArgumentException("请填写服务端窗口显示的内网地址。");
            bool shortForm = !raw.Contains("://");
            string address = shortForm ? "http://" + raw.TrimEnd('/') +
                (raw.Contains(":") ? "" : ":" + Port) : raw;
            Uri uri;
            if (!Uri.TryCreate(address, UriKind.Absolute, out uri)
                || (uri.Scheme != "http" && uri.Scheme != "https")
                || uri.UserInfo.Length > 0 || uri.Port < 1 || uri.PathAndQuery != "/" || uri.Fragment.Length > 0)
                throw new ArgumentException("地址示例：192.168.1.20:9280，请勿附加登录信息或页面路径。");
            if (uri.Host == "localhost")
                return new UriBuilder(uri) { Host = "127.0.0.1" }.Uri;
            if (uri.HostNameType != UriHostNameType.IPv4)
                throw new ArgumentException("请填写房管服务器的内网 IPv4 地址。");
            byte[] ip = IPAddress.Parse(uri.Host).GetAddressBytes();
            if (ip[0] == 10 || ip[0] == 127 || (ip[0] == 192 && ip[1] == 168)
                    || (ip[0] == 172 && ip[1] >= 16 && ip[1] <= 31))
                return uri;
            throw new ArgumentException("仅支持本机或内网地址，请核对服务端窗口中的地址。");
        }

        internal static string Display(string address)
        {
            return address.Replace("://127.0.0.1:", "://localhost:");
        }

        internal static string Connected(Uri target, State state)
        {
            if (state.demo == true)
                return "本机演示";
            if (!target.IsLoopback)
                return target.Authority;
            IPAddress ip;
            if (!IPAddress.TryParse(state.lan, out ip) || IPAddress.IsLoopback(ip))
                return "仅本机连接";
            return ip + ":" + target.Port;
        }

        public sealed class State
        {
            public bool? setup
            {
                get; set;
            }
            public bool? demo
            {
                get; set;
            }
            public bool? local
            {
                get; set;
            }
            public string lan
            {
                get; set;
            }
            public string product
            {
                get; set;
            }
            public string instanceId
            {
                get; set;
            }
            public bool? discovery
            {
                get; set;
            }
            public long clientBuild
            {
                get; set;
            }
            public bool clientForce
            {
                get; set;
            }
            public string csrf
            {
                get; set;
            }
            public string status
            {
                get; set;
            }
        }

        // A TCP connection alone is not enough: other applications can own the same port.
        internal static Task<State> Probe(Uri origin, int timeout, CookieContainer cookies = null)
        {
            return Task.Run(delegate
            {
                HttpWebRequest request = WebRequest.CreateHttp(new Uri(origin, "/api/session"));
                request.AllowAutoRedirect = false;
                request.CookieContainer = cookies;
                request.Proxy = null;
                request.KeepAlive = false;
                request.Timeout = request.ReadWriteTimeout = timeout;
                request.Accept = "application/json";
                const string invalid = "该端口没有返回栖居服务信息，请核对地址和端口。";
                try
                {
                    using (var rsp = (HttpWebResponse)request.GetResponse())
                    using (var read = new StreamReader(rsp.GetResponseStream(), Encoding.UTF8))
                    {
                        if (rsp.StatusCode != HttpStatusCode.OK)
                            throw new InvalidDataException(invalid);
                        var buf = new char[32768];
                        int n = read.ReadBlock(buf, 0, buf.Length);
                        if (n == buf.Length)
                            throw new InvalidDataException(invalid);
                        State state;
                        try
                        {
                            state = new JavaScriptSerializer().Deserialize<State>(new string(buf, 0, n));
                        }
                        catch { throw new InvalidDataException(invalid); }
                        if (state == null || !state.setup.HasValue || !state.demo.HasValue || !state.local.HasValue
                            || string.IsNullOrWhiteSpace(state.csrf))
                            throw new InvalidDataException(invalid);
                        return state;
                    }
                }
                catch (WebException ex)
                {
                    if (ex.Response != null)
                        ex.Response.Close();
                    if (ex.Status == WebExceptionStatus.TrustFailure)
                        throw new InvalidOperationException("证书校验失败，请确认服务器地址及证书。");
                    if (ex.Status == WebExceptionStatus.ProtocolError)
                        throw new InvalidDataException(invalid);
                    throw new InvalidOperationException("无法连接 " + origin.Authority + "，请检查服务是否启动、内网和防火墙。");
                }
            });
        }
    }

    static class Ui
    {
        internal static readonly Color Ink = Color.FromArgb(27, 47, 74);
        internal static readonly Color Muted = Color.FromArgb(85, 106, 132);
        internal static readonly Color Line = Color.FromArgb(210, 221, 236);
        internal static readonly Color Blue = Color.FromArgb(26, 105, 223);
        internal static readonly Color Alert = Color.FromArgb(185, 61, 43);
        internal static readonly Color Success = Color.FromArgb(9, 126, 87);
        static readonly float Scale;

        static Ui()
        {
            using (var graphics = Graphics.FromHwnd(IntPtr.Zero))
                Scale = graphics.DpiX / 96f;
        }

        internal static int D(int logical)
        {
            return (int)Math.Round(logical * Scale);
        }
        internal static Font Face(int pixels, bool strong)
        {
            return new Font("Microsoft YaHei UI", D(pixels), strong ? FontStyle.Bold : FontStyle.Regular, GraphicsUnit.Pixel);
        }

        internal static void Window(Form form, string caption, int width, int height)
        {
            form.Text = caption;
            // A test host can load both applications. Use the form's own assembly for title and tray icons.
            var icon = Icon.ExtractAssociatedIcon(typeof(Ui).Assembly.Location);
            form.Icon = icon ?? SystemIcons.Application;
            if (icon != null)
                form.Disposed += delegate
                {
                    icon.Dispose();
                };
            form.StartPosition = FormStartPosition.CenterScreen;
            form.FormBorderStyle = FormBorderStyle.FixedSingle;
            form.MaximizeBox = false;
            form.AutoScaleMode = AutoScaleMode.None;
            form.ClientSize = new Size(D(width), D(height));
            form.BackColor = Color.White;
            form.ForeColor = Ink;
            form.Font = Face(14, false);
        }

        internal static T At<T>(Control parent, T child, int x, int y, int width, int height) where T : Control
        {
            child.SetBounds(D(x), D(y), D(width), D(height));
            parent.Controls.Add(child);
            return child;
        }

        internal static Label Text(Control panel, string content, int x, int y, int w, int h, int size, bool strong, Color color)
        {
            return At(panel, new Label
            {
                Text = content,
                TextAlign = ContentAlignment.MiddleLeft,
                UseMnemonic = false,
                AutoEllipsis = true,
                Font = Face(size, strong),
                ForeColor = color,
                BackColor = Color.Transparent
            }, x, y, w, h);
        }

        internal static Button Action(Control panel, string title, int x, int y, int width, int height, bool main, EventHandler click)
        {
            var button = new Button
            {
                FlatStyle = FlatStyle.Flat,
                ForeColor = main ? Color.White : Blue,
                BackColor = main ? Blue : Color.White,
                Cursor = Cursors.Hand,
                Font = Face(14, true),
                Text = title,
                UseVisualStyleBackColor = false,
                TabStop = true
            };
            button.FlatAppearance.BorderColor = main ? Blue : Line;
            button.FlatAppearance.MouseOverBackColor = main ? Color.FromArgb(18, 85, 193) : Color.AliceBlue;
            button.FlatAppearance.MouseDownBackColor = main ? Color.FromArgb(15, 70, 166) : Color.FromArgb(223, 238, 255);
            button.Click += click;
            return At(panel, button, x, y, width, height);
        }

        internal static void Brand(Form form, string title, string hint)
        {
            var pane = new Banner { Dock = DockStyle.Top, Height = D(100) };
            form.Controls.Add(pane);
            // Render the full-resolution artwork instead of enlarging the small shell icon on high-DPI screens.
            Bitmap logo;
            using (var source = typeof(Ui).Assembly.GetManifestResourceStream("Qiju.Header.png"))
            {
                if (source == null)
                    logo = form.Icon.ToBitmap();
                else
                    using (var decoded = Image.FromStream(source))
                        logo = new Bitmap(decoded);
            }
            var picture = At(pane, new PictureBox
            {
                Image = logo,
                SizeMode = PictureBoxSizeMode.Zoom,
                BackColor = Color.Transparent
            }, 28, 26, 48, 48);
            picture.Disposed += delegate
            {
                logo.Dispose();
            };
            Text(pane, title, 90, 18, 360, 36, 22, true, Ink);
            Text(pane, hint, 91, 54, 380, 25, 13, false, Muted);
        }

        sealed class Banner : Panel
        {
            public Banner()
            {
                DoubleBuffered = true;
            }

            protected override void OnPaintBackground(PaintEventArgs e)
            {
                if (Width <= 0 || Height <= 0)
                    return;
                using (var brush = new LinearGradientBrush(ClientRectangle, Color.FromArgb(246, 250, 255),
                    Color.FromArgb(222, 237, 255), 0f))
                    e.Graphics.FillRectangle(brush, ClientRectangle);
                e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
                using (var pen = new Pen(Color.FromArgb(192, 216, 248), D(1)))
                {
                    for (int i = 0; i < 3; ++i)
                    {
                        int x = Width - D(148 - 50 * i);
                        int y = D(i == 1 ? 15 : i == 0 ? 58 : 39);
                        e.Graphics.DrawRectangle(pen, x, y, D(42), Height);
                        for (int dy = D(10); y + dy < Height; dy += D(14))
                            for (int c = 0; c < 3; ++c)
                                e.Graphics.DrawLine(pen, x + D(7 + c * 11), y + dy, x + D(12 + c * 11), y + dy);
                    }
                }
            }
        }
    }
}
