using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Text;

namespace Hydra
{
    // Standard 3x-ui subscriptions are newline-separated share links, optionally base64 encoded.
    internal sealed class Subscription
    {
        const int Limit = 2 * 1024 * 1024;
        readonly List<Tunnel> nodes = new List<Tunnel>();
        internal int Skipped, Added, Updated, Missing;

        internal static Subscription Fetch(Uri source, string core)
        {
            if (source.Scheme != "https" && source.Scheme != "http" || source.UserInfo.Length != 0)
                throw new FormatException();
            ServicePointManager.SecurityProtocol |= SecurityProtocolType.Tls12;
            var url = source;
            for (int redirects = 0; redirects <= 3; redirects++)
            {
                var request = (HttpWebRequest)WebRequest.Create(url);
                request.UserAgent = "Hydra/" + Updater.CurrentVersion;
                request.Accept = "text/plain, application/octet-stream";
                request.Timeout = request.ReadWriteTimeout = 15000;
                request.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
                request.AllowAutoRedirect = false;
                using (var response = (HttpWebResponse)request.GetResponse())
                {
                    if ((int)response.StatusCode >= 300 && (int)response.StatusCode < 400)
                    {
                        Uri next;
                        if (!Uri.TryCreate(url, response.Headers["Location"], out next) ||
                            next.Scheme != source.Scheme || next.Authority != source.Authority || next.UserInfo.Length != 0)
                            throw new WebException();
                        url = next;
                        continue;
                    }
                    if (response.StatusCode != HttpStatusCode.OK || response.ContentLength > Limit)
                        throw new InvalidDataException();
                    using (var stream = response.GetResponseStream())
                    using (var data = new MemoryStream())
                    {
                        var buffer = new byte[8192];
                        int n;
                        while ((n = stream.Read(buffer, 0, buffer.Length)) != 0)
                        {
                            if (data.Length + n > Limit) throw new InvalidDataException();
                            data.Write(buffer, 0, n);
                        }
                        return Parse(new UTF8Encoding(false, true).GetString(data.ToArray()), core);
                    }
                }
            }
            throw new WebException();
        }

        internal static Subscription Parse(string body, string core)
        {
            body = body.TrimStart('\uFEFF').Trim();
            string decoded;
            if (!body.Contains("://") && LinkParser.TryB64(body, out decoded)) body = decoded.TrimStart('\uFEFF').Trim();
            if (body.StartsWith("<") || body.StartsWith("{") || body.StartsWith("[")) throw new InvalidDataException();
            var sub = new Subscription();
            var xhttp = LinkParser.XhttpSupport(core);
            var seen = new HashSet<string>();
            foreach (string raw in body.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries))
            {
                string link = raw.Trim();
                if (link.Length == 0 || link.StartsWith("#") || !seen.Add(link)) continue;
                if (seen.Count > 1024) throw new InvalidDataException();
                try
                {
                    var parsed = LinkParser.ParseForImport(link, xhttp);
                    var ob = parsed.Outbound;
                    string host = Convert.ToString(ob["server"]);
                    int port = (int)ob["server_port"];
                    if (Uri.CheckHostName(host.Trim('[', ']')) == UriHostNameType.Unknown || port < 1 || port > 65535)
                        throw new FormatException();
                    if (parsed.Type == "vmess" || parsed.Type == "vless")
                    {
                        Guid id;
                        if (!Guid.TryParse(Convert.ToString(ob["uuid"]), out id) || id == Guid.Empty) throw new FormatException();
                    }
                    if (ob.ContainsKey("password") && string.IsNullOrEmpty(Convert.ToString(ob["password"])))
                        throw new FormatException();
                    string name = parsed.Name.Replace('\r', ' ').Replace('\n', ' ').Trim();
                    if (name.Length == 0 || name.Length > 160) name = parsed.Type + " " + host;
                    if (name == I18n.L("Напрямую") || name == I18n.L("Блокировать")) name += "-1";
                    sub.nodes.Add(new Tunnel { Name = name, Server = parsed.Server, Type = parsed.Type, Link = link });
                }
                catch (Exception) { sub.Skipped++; } // Never include a share link or credentials in an error.
            }
            if (sub.nodes.Count == 0) throw new InvalidDataException();
            return sub;
        }

        // Match exact links first, then unambiguous endpoints or original panel names.
        // Never reassign a user's local name, ID, routing rules, DNS or enabled state.
        internal void Merge(Profile profile, string url)
        {
            var known = new List<Tunnel>();
            var sources = new Dictionary<string, string>();
            string source = null;
            foreach (var t in profile.Tunnels)
            {
                string key = t.SubscriptionUrlProtected;
                if (string.IsNullOrEmpty(key)) continue;
                if (!sources.ContainsKey(key)) sources[key] = Secret.Unprotect(key);
                if (sources[key] == url) { known.Add(t); source = key; }
            }
            if (source == null) source = Secret.Protect(url);
            var pending = new List<Tunnel>(nodes);
            Match(known, pending, t => t.Link);
            Match(known, pending, t => t.Type + "|" + t.Server + "|" + LinkParser.Parse(t.Link).Name);
            Match(known, pending, t => t.Type + "|" + t.Server);
            Match(known, pending, t => t.Type + "|" + LinkParser.Parse(t.Link).Name);
            Missing = known.Count;
            foreach (var t in pending)
            {
                t.SubscriptionUrlProtected = source;
                t.Name = profile.UniqueName(t.Name);
                profile.Tunnels.Add(t);
                Added++;
            }
        }

        static Dictionary<string, Tunnel> Unique(List<Tunnel> list, Func<Tunnel, string> key)
        {
            var result = new Dictionary<string, Tunnel>();
            foreach (var t in list)
            {
                string k = key(t);
                result[k] = result.ContainsKey(k) ? null : t;
            }
            return result;
        }

        void Match(List<Tunnel> known, List<Tunnel> pending, Func<Tunnel, string> key)
        {
            if (known.Count == 0 || pending.Count == 0) return;
            var old = Unique(known, key);
            foreach (var pair in Unique(pending, key))
            {
                Tunnel previous;
                var node = pair.Value;
                if (node == null || !old.TryGetValue(pair.Key, out previous) || previous == null) continue;
                if (previous.Link != node.Link)
                {
                    previous.Link = node.Link;
                    previous.Server = node.Server;
                    Updated++;
                }
                known.Remove(previous);
                pending.Remove(node);
            }
        }
    }
}
