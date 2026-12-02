using System;
using System.Collections.Generic;
using System.Reflection;
using System.Threading;
using Hydra;

public static class OpenVpnWatch
{
    const string Tag = "Office test";
    const string Restored = "INFO endpoint/openvpn-client[Office test]: tunnel re-established to test";
    static string Error(string age)
    {
        return "ERROR [12 " + age + "] connection: open connection using outbound/openvpn-client[Office test]: connection timed out";
    }

    public static void Check(BuildResult config, bool outage, bool mixed)
    {
        var binding = BindingFlags.Instance | BindingFlags.NonPublic;
        var engine = new Engine { State = "connected" };
        var profile = new Profile();
        profile.Tunnels.Add(new Tunnel { Name = Tag, Type = TunnelTypes.OpenVpn });
        if (mixed) profile.Tunnels.Add(new Tunnel { Name = "Unrelated" });
        typeof(Engine).GetMethod("PrepareWatch", binding).Invoke(engine, new object[] {profile, config});
        var tags = new HashSet<string> {Tag};
        int restarts = 0, legacy = 0;
        Func<bool> pending = null;
        Action<string, Func<bool>> verified = (tag, current) => { pending = current; Interlocked.Increment(ref restarts); };
        typeof(Engine).GetEvent("VerifiedOpenVpnFailure", binding).GetAddMethod(true).Invoke(engine, new object[] {verified});
        engine.TunnelProblem += (tag, error) => Interlocked.Increment(ref legacy);
        using (var decision = new ManualResetEvent(false))
        {
            engine.Log += line => { if (line.Contains(Tag + " · ")) decision.Set(); };
            DateTime now = DateTime.Now;
            for (int i = 0; i < 4; i++) engine.ReplayLine(Error("4s"), now.AddSeconds(-1), tags);
            engine.ReplayLine(Restored, now, tags);
            for (int i = 0; i < 6; i++) engine.ReplayLine(Error("2m7s"), now.AddSeconds(35), tags);
            var alerts = (Dictionary<string,DateTime>)typeof(Engine).GetField("tunnelAlerted",binding).GetValue(engine);
            if (alerts.Count != 0) throw new Exception("Stale errors triggered a check");
            for (int i = 0; i < 5; i++) engine.ReplayLine(Error("4.25s"), now.AddSeconds(40), tags);
            if (!decision.WaitOne(22000)) throw new Exception("No live probe decision");
            // Wait for the worker to finish its decision and release the monitor.
            object gate = typeof(Engine).GetField("tunnelErrors",binding).GetValue(engine);
            lock (gate) {
                if (legacy != 0 || restarts != (outage && !mixed ? 1 : 0))
                    throw new Exception("Unexpected restart decision");
            }
            if (pending != null) {
                if (!pending()) throw new Exception("Current failure lost");
                engine.ReplayLine(Restored, now.AddMinutes(1), tags);
                if (pending()) throw new Exception("Obsolete queued restart after recovery");
            }
        }
    }
}
