using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;

namespace Qiju
{
    // Only the IP source of a matching UDP reply can become a candidate. Check it against
    // the application over HTTP before displaying or remembering it. The ID is not a secret.
    internal sealed class ServerChoice
    {
        internal readonly Uri Address;
        internal readonly Endpoint.State State;
        internal string InstanceId
        {
            get
            {
                return ValidId(State.instanceId) ? State.instanceId : "";
            }
        }
        internal bool NeedsSetup
        {
            get
            {
                return State.setup == true && State.local != true;
            }
        }

        internal ServerChoice(Uri address, Endpoint.State state)
        {
            Address = address;
            State = state;
        }

        internal static bool ValidId(string id)
        {
            return id != null && id.Length == 32 &&
                id.All(ch => (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f'));
        }

        public override string ToString()
        {
            var name = Endpoint.Connected(Address, State);
            if (Address.IsLoopback && !String.IsNullOrEmpty(State.lan))
                name += "  ·  本机";
            if (InstanceId.Length > 0)
                name += "  ·  " + InstanceId.Substring(0, 8);
            if (NeedsSetup)
                name += "  ·  待初始化";
            return name;
        }

        internal static async Task<ServerChoice[]> Find(
            Func<CancellationToken, Task<Discovery.Candidate[]>> discover,
            Func<Uri, int, Task<Endpoint.State>> inspect, CancellationToken token)
        {
            var local = Validate(new Uri(Endpoint.Local), null, inspect, token);
            Discovery.Candidate[] candidates;
            try
            {
                candidates = await discover(token);
            }
            catch (OperationCanceledException) { throw; }
            catch (Exception) { candidates = new Discovery.Candidate[0]; }
            token.ThrowIfCancellationRequested();
            var checks = new List<Task<ServerChoice>> { local };
            foreach (var item in candidates.Take(16))
            {
                if (item == null || item.Address == null || !ValidId(item.InstanceId))
                    continue;
                if (item.Address.IsLoopback || item.Address.Port != Endpoint.Port ||
                    item.Address.Scheme != "http" || item.Address.HostNameType != UriHostNameType.IPv4)
                    continue;
                checks.Add(Validate(item.Address, item.InstanceId, inspect, token));
            }
            var found = await Task.WhenAll(checks);
            token.ThrowIfCancellationRequested();
            return found.Where(x => x != null)
                .GroupBy(x => x.InstanceId).Select(group => group.First())
                .OrderByDescending(x => x.Address.IsLoopback).ThenBy(x => x.Address.Host).ToArray();
        }

        private static async Task<ServerChoice> Validate(Uri uri, string expected,
            Func<Uri, int, Task<Endpoint.State>> inspect, CancellationToken token)
        {
            if (token.IsCancellationRequested)
                return null;
            try
            {
                var state = await inspect(uri, 1650);
                if (state == null || state.product != "qiju-house" || state.demo != false ||
                    state.local != uri.IsLoopback || !ValidId(state.instanceId))
                    return null;
                if (!uri.IsLoopback && (state.discovery != true || state.instanceId != expected || state.lan != uri.Host))
                    return null;
                return new ServerChoice(uri, state);
            }
            catch (Exception) { return null; } // Offline, unavailable or not a house server.
        }
    }
}
