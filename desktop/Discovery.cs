using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace Qiju
{
    // Discovery is a hint only. The client verifies the instance ID through the proposed HTTP endpoint.
    internal static class Discovery
    {
        const int UdpPort = 9281;
        const int Maximum = 16;
        const int WindowMs = 1650;
        const int RetryMs = 700;

        internal sealed class Candidate
        {
            internal Uri Address;
            internal string InstanceId;
        }

        // Match the server's exclusion of virtual switches, packet capture and tunnel interfaces.
        static readonly Regex Virtual = new Regex(
            @"virtual|hyper[- ]?v|wsl|vethernet|veth|vmware|vmnet|vbox|virbr|bridge|docker|podman|container|" +
            @"vpn|tunnel|wireguard|wintun|tailscale|zerotier|hamachi|anyconnect|globalprotect|fortinet|" +
            @"clash|mihomo|loopback|miniport|npcap|wi-fi direct|虚拟|回环|隧道|网桥|" +
            @"(?:^|\s)(?:u?tun|tap|wg|br-|cni|ppp)(?:\d|\s|-|$)",
            RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

        static bool Eligible(NetworkInterface nic)
        {
            if (nic.OperationalStatus != OperationalStatus.Up)
                return false;
            switch (nic.NetworkInterfaceType)
            {
                case NetworkInterfaceType.Ethernet:
                case NetworkInterfaceType.GigabitEthernet:
                case NetworkInterfaceType.FastEthernetT:
                case NetworkInterfaceType.FastEthernetFx:
                case NetworkInterfaceType.Wireless80211:
                    return !Virtual.IsMatch(nic.Name + " " + nic.Description);
                default:
                    return false;
            }
        }

        // One exchange per IPv4 binding. Use a separate nonce for each socket, including on multihomed hosts.
        internal sealed class Exchange
        {
            const string Suffix = " 9280";
            internal readonly IPAddress Local;
            internal readonly IPEndPoint Broadcast;
            internal readonly byte[] Request;
            readonly uint mask, network;
            readonly string prefix;

            static uint Bits(IPAddress address)
            {
                byte[] a = address.GetAddressBytes();
                return (uint)a[0] << 24 | (uint)a[1] << 16 | (uint)a[2] << 8 | a[3];
            }

            internal static Exchange Create(IPAddress local, IPAddress netmask)
            {
                if (local == null || netmask == null || local.AddressFamily != AddressFamily.InterNetwork
                        || netmask.AddressFamily != AddressFamily.InterNetwork)
                    return null;
                uint ip = Bits(local), mask = Bits(netmask), hosts = ~mask;
                // No broadcast on /31 and /32. Reject noncontiguous masks and broadcasts beyond RFC1918.
                if (mask == 0 || hosts < 3 || (hosts & (hosts + 1)) != 0)
                    return null;
                if ((ip & hosts) == 0 || (ip & hosts) == hosts)
                    return null;
                if (!(((ip & 0xff000000u) == 0x0a000000u && mask >= 0xff000000u)
                    || ((ip & 0xfff00000u) == 0xac100000u && mask >= 0xfff00000u)
                    || ((ip & 0xffff0000u) == 0xc0a80000u && mask >= 0xffff0000u)))
                    return null;
                return new Exchange(local, ip, mask);
            }

            Exchange(IPAddress local, uint ip, uint netmask)
            {
                Local = local;
                mask = netmask;
                network = ip & mask;
                uint target = network | ~mask;
                Broadcast = new IPEndPoint(new IPAddress(new byte[] {
                    (byte)(target >> 24), (byte)(target >> 16), (byte)(target >> 8), (byte)target
                }), UdpPort);
                byte[] bytes = new byte[16];
                using (var random = RandomNumberGenerator.Create())
                    random.GetBytes(bytes);
                string nonce = BitConverter.ToString(bytes).Replace("-", "").ToLowerInvariant();
                Request = Encoding.ASCII.GetBytes("QIJU-HOUSE/1 DISCOVER " + nonce);
                prefix = "QIJU-HOUSE/1 HERE " + nonce + " ";
            }

            internal void Read(byte[] bytes, int length, IPEndPoint source, HashSet<IPAddress> excluded,
                               Dictionary<IPAddress, Candidate> found)
            {
                if (source == null || source.Port != UdpPort || source.AddressFamily != AddressFamily.InterNetwork
                    || length != prefix.Length + 32 + Suffix.Length || length > bytes.Length
                    || found.Count >= Maximum || found.ContainsKey(source.Address) || excluded.Contains(source.Address))
                    return;
                uint ip = Bits(source.Address);
                if ((ip & mask) != network || ip == network || ip == (network | ~mask))
                    return;
                string line = Encoding.ASCII.GetString(bytes, 0, length);
                if (!line.StartsWith(prefix, StringComparison.Ordinal) || !line.EndsWith(Suffix, StringComparison.Ordinal))
                    return;
                string id = line.Substring(prefix.Length, 32);
                foreach (char c in id)
                    if (!(c >= '0' && c <= '9') && !(c >= 'a' && c <= 'f'))
                        return;
                found.Add(source.Address, new Candidate
                {
                    Address = new UriBuilder("http", source.Address.ToString(), 9280).Uri,
                    InstanceId = id
                });
            }
        }

        internal static Task<Candidate[]> FindAsync(CancellationToken token)
        {
            return Task.Run<Candidate[]>(() => Search(false, token), token);
        }

        internal static Task<Candidate[]> FindIncludingLocalAsync(CancellationToken token)
        {
            return Task.Run<Candidate[]>(() => Search(true, token), token);
        }

        static List<Exchange> Bindings(HashSet<IPAddress> excluded, bool includeLocal, CancellationToken token)
        {
            var plans = new List<Exchange>();
            NetworkInterface[] interfaces;
            try
            {
                interfaces = NetworkInterface.GetAllNetworkInterfaces();
            }
            catch (NetworkInformationException) { return plans; }
            foreach (var nic in interfaces)
            {
                token.ThrowIfCancellationRequested();
                try
                {
                    bool eligible = Eligible(nic);
                    foreach (var assigned in nic.GetIPProperties().UnicastAddresses)
                    {
                        IPAddress local = assigned.Address;
                        if (local.AddressFamily != AddressFamily.InterNetwork)
                            continue;
                        if (!includeLocal)
                            excluded.Add(local);
                        if (!eligible || plans.Count >= Maximum)
                            continue;
                        Exchange plan = Exchange.Create(local, assigned.IPv4Mask);
                        if (plan != null)
                            plans.Add(plan);
                    }
                }
                catch (NetworkInformationException) { } // An adapter may disappear during enumeration.
                catch (SocketException) { }
            }
            return plans;
        }

        static Socket Open(Exchange plan)
        {
            var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            try
            {
                socket.EnableBroadcast = true;
                socket.Ttl = 1;
                socket.Bind(new IPEndPoint(plan.Local, 0));
                socket.Blocking = false;
                socket.SendTo(plan.Request, plan.Broadcast);
                return socket;
            }
            catch { socket.Dispose(); throw; }
        }

        static async Task<Candidate[]> Search(bool includeLocal, CancellationToken token)
        {
            var excluded = new HashSet<IPAddress>();
            var found = new Dictionary<IPAddress, Candidate>();
            var sockets = new Dictionary<Socket, Exchange>();
            var watch = Stopwatch.StartNew();
            try
            {
                foreach (var plan in Bindings(excluded, includeLocal, token))
                {
                    token.ThrowIfCancellationRequested();
                    try
                    {
                        sockets.Add(Open(plan), plan);
                    }
                    catch (SocketException) { } // A blocked or disconnected interface must not suppress others.
                }
                var buffer = new byte[128];
                bool retried = false;
                while (sockets.Count != 0 && watch.ElapsedMilliseconds < WindowMs && found.Count < Maximum)
                {
                    bool retry = !retried && watch.ElapsedMilliseconds >= RetryMs;
                    foreach (var channel in sockets)
                    {
                        token.ThrowIfCancellationRequested();
                        Socket socket = channel.Key;
                        Exchange plan = channel.Value;
                        try
                        {
                            if (retry)
                                socket.SendTo(plan.Request, plan.Broadcast);
                            // Cap work even if a network is noisy. No blocking ReceiveFrom on the UI thread.
                            for (int n = 0; n < Maximum && socket.Poll(0, SelectMode.SelectRead); ++n)
                            {
                                EndPoint sender = new IPEndPoint(IPAddress.Any, 0);
                                int length = socket.ReceiveFrom(buffer, ref sender);
                                plan.Read(buffer, length, sender as IPEndPoint, excluded, found);
                            }
                        }
                        catch (SocketException) { } // Includes oversize datagrams and transient ICMP errors.
                    }
                    retried |= retry;
                    await Task.Delay(40, token).ConfigureAwait(false);
                }
                token.ThrowIfCancellationRequested();
                var result = new Candidate[found.Count];
                found.Values.CopyTo(result, 0);
                return result;
            }
            finally
            {
                foreach (var socket in sockets.Keys)
                    socket.Dispose();
            }
        }
    }
}
