using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;

namespace Hydra
{
    // Test a TCP handshake through the same endpoint, including split-tunnel
    // networks that only provide RDP or have no public HTTPS or DNS service.
    internal sealed class OpenVpnProbe
    {
        internal const string InboundTag = "hydra-ovpn-check";
        readonly int port;
        readonly string user, password;
        readonly List<IPEndPoint> peers = new List<IPEndPoint>();
        readonly List<DateTime> seen = new List<DateTime>();
        internal volatile int Revision;
        internal bool Checking;

        OpenVpnProbe(int port, string user, string password)
        {
            this.port = port;
            this.user = user;
            this.password = password;
        }

        internal static void Configure(List<string> tags, Dictionary<string, OpenVpnProbe> probes,
            List<object> inbounds, List<object> rules, int controllerPort)
        {
            int port;
            do { port = Proc.FreePort(); } while (port == controllerPort);
            var users = new List<object>();
            var routes = new List<object>();
            foreach (string tag in tags)
            {
                string user = Guid.NewGuid().ToString("N"), password = Guid.NewGuid().ToString("N");
                probes.Add(tag, new OpenVpnProbe(port, user, password));
                users.Add(D.New("username", user, "password", password));
                routes.Add(D.New("inbound", InboundTag, "auth_user", user, "network", "tcp", "outbound", tag));
            }
            routes.Add(D.New("inbound", InboundTag, "action", "reject"));
            rules.InsertRange(0, routes);
            inbounds.Add(D.New("type", "socks", "tag", InboundTag, "listen", "127.0.0.1",
                "listen_port", port, "users", users));
        }

        // Only retain destinations that sent application data through this
        // endpoint. A logged outbound dial alone does not establish reachability.
        internal void Observe(Dictionary<string, object> meta, DateTime now)
        {
            if (Convert.ToString(meta["network"]) != "tcp" ||
                Convert.ToString(meta["type"]) == "socks/" + InboundTag) return;
            IPAddress ip;
            int service;
            if (!IPAddress.TryParse(Convert.ToString(meta["destinationIP"]), out ip) ||
                IPAddress.IsLoopback(ip) || ip.Equals(IPAddress.Any) || ip.Equals(IPAddress.IPv6Any) ||
                !int.TryParse(Convert.ToString(meta["destinationPort"]), out service) ||
                service < 1 || service > 65535 || service == 7680) return;
            var peer = new IPEndPoint(ip, service);
            lock (peers)
            {
                int index = peers.IndexOf(peer);
                if (index >= 0) { peers.RemoveAt(index); seen.RemoveAt(index); }
                peers.Insert(0, peer); seen.Insert(0, now);
                if (peers.Count > 3) { peers.RemoveAt(3); seen.RemoveAt(3); }
            }
        }

        internal bool? Check(Func<bool> current)
        {
            var targets = new List<IPEndPoint>();
            lock (peers)
                for (int i = 0; i < peers.Count; i++)
                    if ((DateTime.UtcNow - seen[i]).TotalMinutes <= 30) targets.Add(peers[i]);
            if (targets.Count == 0) return null;
            for (int pass = 0; pass < 2; pass++)
            {
                if (pass > 0) Thread.Sleep(1000);
                bool uncertain = false;
                foreach (var target in targets)
                {
                    if (!current()) return null;
                    bool? ok = Connect(target);
                    if (ok == true) return true;
                    if (!ok.HasValue) uncertain = true;
                }
                if (uncertain) return null;
            }
            return false;
        }

        // null means that the local authenticated listener could not be used.
        bool? Connect(IPEndPoint target)
        {
            using (var client = new TcpClient(AddressFamily.InterNetwork))
            {
                try
                {
                    client.ReceiveTimeout = client.SendTimeout = 3500;
                    client.Connect(IPAddress.Loopback, port);
                    using (var stream = client.GetStream())
                    {
                        stream.Write(new byte[] { 5, 1, 2 }, 0, 3);
                        if (stream.ReadByte() != 5 || stream.ReadByte() != 2) return null;
                        var auth = new List<byte> { 1, (byte)user.Length };
                        auth.AddRange(Encoding.ASCII.GetBytes(user));
                        auth.Add((byte)password.Length);
                        auth.AddRange(Encoding.ASCII.GetBytes(password));
                        stream.Write(auth.ToArray(), 0, auth.Count);
                        if (stream.ReadByte() != 1 || stream.ReadByte() != 0) return null;
                        var request = new List<byte> { 5, 1, 0,
                            (byte)(target.AddressFamily == AddressFamily.InterNetwork ? 1 : 4) };
                        request.AddRange(target.Address.GetAddressBytes());
                        request.Add((byte)(target.Port >> 8)); request.Add((byte)(target.Port & 255));
                        stream.Write(request.ToArray(), 0, request.Count);
                        try
                        {
                            if (stream.ReadByte() != 5) return null;
                            int status = stream.ReadByte();
                            if (status == 0) return true;
                            if (status == 5) return null; // A closed service does not establish a tunnel outage.
                            if (status >= 1 && status <= 6) return false;
                            return null;
                        }
                        catch (IOException ex)
                        {
                            var socket = ex.InnerException as SocketException;
                            if (socket != null && socket.SocketErrorCode == SocketError.TimedOut) return false;
                            return null;
                        }
                    }
                }
                catch (IOException) { return null; }
                catch (SocketException) { return null; }
            }
        }
    }
}
