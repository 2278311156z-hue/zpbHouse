using System;
using System.Collections.Generic;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Qiju
{
    // Pure protocol tests. No network enumeration, socket creation, or running installation required.
    static class DiscoveryProtocol
    {
        const string Id = "abcdef0123456789abcdef0123456789";
        const string Local = "192.168.33.17";
        const string Mask = "255.255.252.0";
        static int checks;

        static Discovery.Exchange Plan(string ip, string mask)
        {
            return Discovery.Exchange.Create(IPAddress.Parse(ip), IPAddress.Parse(mask));
        }

        static void Check(bool ok, string name)
        {
            if (!ok)
                throw new Exception("Failed: " + name);
            checks++;
        }

        static void Main()
        {
            var plan = Plan(Local, Mask);
            Check(plan.Broadcast.ToString() == "192.168.35.255:9281", "22-bit subnet");
            Check(Plan("10.20.1.132", "255.255.255.240").Broadcast.ToString() == "10.20.1.143:9281", "28-bit subnet");
            Check(Plan("172.17.9.69", "255.240.0.0").Broadcast.ToString() == "172.31.255.255:9281", "12-bit subnet");
            foreach (string mask in new[] { "0.0.0.0", "255.0.0.0", "255.255.255.254", "255.255.255.255", "255.0.255.0" })
                Check(Plan(Local, mask) == null, "bad netmask " + mask);
            foreach (string ip in new[] { "192.168.32.0", "192.168.35.255", "127.0.0.1", "172.32.1.42",
                                          "169.254.17.9", "192.0.2.10", "2001:db8::1", "0.0.0.0" })
                Check(Plan(ip, Mask) == null, "ignored binding " + ip);

            string outgoing = Encoding.ASCII.GetString(plan.Request);
            var match = Regex.Match(outgoing, @"\AQIJU-HOUSE/1 DISCOVER ([0-9a-f]{32})\z");
            Check(match.Success, "exact request grammar");
            Check(outgoing != Encoding.ASCII.GetString(Plan(Local, Mask).Request), "independent nonce");
            string nonce = match.Groups[1].Value;
            string reply = "QIJU-HOUSE/1 HERE " + nonce + " " + Id + " 9280";
            var own = new HashSet<IPAddress> { IPAddress.Parse(Local), IPAddress.Parse("192.168.34.1") };
            var found = new Dictionary<IPAddress, Discovery.Candidate>();
            string peer = "192.168.35.9";
            Action<string, int, string> receive = (ip, port, message) =>
            {
                byte[] bytes = Encoding.UTF8.GetBytes(message);
                plan.Read(bytes, bytes.Length, new IPEndPoint(IPAddress.Parse(ip), port), own, found);
            };
            string wrong = (nonce[0] == '0' ? "1" : "0") + nonce.Substring(1);
            foreach (string text in new[] {
                reply.Replace(nonce, wrong), reply.Replace("9280", "9281"), reply.Replace(Id, Id.ToUpperInvariant()),
                reply.Replace(Id, "z" + Id.Substring(1)), reply.Replace("HERE", "here"), reply.Replace("/1", "/2"),
                reply + "\n", reply + "\r\n", reply + "\0", reply + " http://192.168.33.1/", reply + " ",
                " " + reply, reply.Replace("HERE ", "HERE  "), reply.Replace(Id, "192.168.33.1"), outgoing
            })
            {
                receive(peer, 9281, text);
                Check(found.Count == 0, "invalid reply");
            }
            foreach (string source in new[] { Local, "192.168.34.1", "192.168.36.9", "192.168.32.0", "192.168.35.255",
                                              "10.40.2.3", "2001:db8::1", "192.0.2.19" })
            {
                receive(source, 9281, reply);
                Check(found.Count == 0, "ignored source " + source);
            }
            receive(peer, 9282, reply);
            Check(found.Count == 0, "wrong UDP source port");
            receive(peer, 9281, reply);
            receive(peer, 9281, reply);
            receive(peer, 9281, reply.Replace(Id, new string('1', 32)));
            Check(found.Count == 1, "deduplicate by response source");
            var first = found[IPAddress.Parse(peer)];
            Check(first.Address.AbsoluteUri == "http://192.168.35.9:9280/" && first.InstanceId == Id, "bind HTTP target to UDP source");
            own.Clear();
            receive(Local, 9281, reply);
            Check(found.Count == 2, "include own address when requested");
            for (int i = 1; i <= 30; i++)
                receive("192.168.33." + i, 9281, reply);
            Check(found.Count == 16, "bounded response count");

            var cancelled = new CancellationToken(true);
            foreach (var operation in new[] { Discovery.FindAsync(cancelled), Discovery.FindIncludingLocalAsync(cancelled) })
            {
                try
                {
                    operation.GetAwaiter().GetResult();
                }
                catch (TaskCanceledException) { }
                Check(operation.IsCanceled, "cancellation before network access");
            }
            Console.WriteLine("Passed " + checks + " isolated discovery protocol checks.");
        }
    }
}
