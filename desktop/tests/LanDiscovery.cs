using System;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;

namespace Qiju
{
    // Run on the server PC. Check the LAN path independently of the loopback fallback.
    static class LanDiscovery
    {
        static int Main()
        {
            try
            {
                var state = Endpoint.Probe(new Uri(Endpoint.Local), 3000).GetAwaiter().GetResult();
                if (state.product != "qiju-house" || state.demo != false || state.discovery != true ||
                    !ServerChoice.ValidId(state.instanceId) || String.IsNullOrEmpty(state.lan))
                    throw new Exception("This host does not have a discoverable production server.");
                var lan = Endpoint.Parse(state.lan);
                using (var timeout = new CancellationTokenSource(9000))
                {
                    var found = ServerChoice.Find(Discovery.FindIncludingLocalAsync,
                        (uri, ms) =>
                        {
                            // Ignore all other hosts. Do not use a loopback session for the LAN result.
                            if (uri != lan)
                                throw new IOException("Not the local LAN interface.");
                            return Endpoint.Probe(uri, ms);
                        }, timeout.Token).GetAwaiter().GetResult();
                    if (found.Length != 1 || found[0].Address != lan || found[0].InstanceId != state.instanceId)
                        throw new Exception("No matching UDP reply with a verified HTTP session on this machine.");
                    Console.WriteLine("PASS: subnet broadcast -> unicast reply -> LAN HTTP probe -> instance ID matched.");
                }
                return 0;
            }
            catch (Exception ex)
            {
                Console.Error.WriteLine(ex.Message);
                return 1;
            }
        }
    }
}
