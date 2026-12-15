using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

namespace Hydra
{
    // Порядок запуска: sing-box (TUN + маршрутизация) → OpenVPN / AmneziaWG.
    // Процессы openvpn.exe и amneziawg-go.exe sing-box пускает напрямую, а их серверы исключены из TUN.
    public class Engine
    {
        public event Action<string> Log;
        public event Action<string, string> TunnelStatus;
        public event Action<string> StateChanged; // "connecting" | "connected" | "stopping" | "stopped"

        readonly object sync = new object();
        readonly object lifecycle = new object();
        volatile int generation;
        Process singbox;
        readonly List<IRunner> runners = new List<IRunner>();
        public volatile string State = "stopped";
        public event Action<bool> KillChanged;
        public bool KillActive;

        void SetKill(bool v) { KillActive = v; var h = KillChanged; if (h != null) h(v); }

        // Скорость: тег туннеля → {вверх, вниз} байт/с; ключ "" — всего
        public event Action<Dictionary<string, long[]>> Traffic;
        // Туннель много раз подряд выдаёт ошибки — похоже, сервер не отвечает
        public event Action<string, string> TunnelProblem;
        internal event Action<string, Func<bool>> VerifiedOpenVpnFailure;
        readonly Dictionary<string, List<DateTime>> tunnelErrors = new Dictionary<string, List<DateTime>>();
        readonly Dictionary<string, DateTime> tunnelAlerted = new Dictionary<string, DateTime>();
        HashSet<string> tunnelTags = new HashSet<string>();
        volatile Dictionary<string, PathRecovery> pathChecks = new Dictionary<string, PathRecovery>();
        volatile Dictionary<string, string> pathOwners = new Dictionary<string, string>();
        volatile Dictionary<string, OpenVpnProbe> openVpnProbes = new Dictionary<string, OpenVpnProbe>();
        Profile monitoredProfile;
        bool multipleTunnels;

        readonly Dictionary<string, DateTime> reestablished = new Dictionary<string, DateTime>();

        void WatchLine(string line) { WatchAt(line, DateTime.Now); }

        internal void PrepareWatch(Profile p, BuildResult res)
        {
            var checks = new Dictionary<string, PathRecovery>();
            var owners = new Dictionary<string, string>();
            foreach (var pair in res.PathPairs)
            {
                owners.Add(pair.Direct, pair.Group);
                owners.Add(pair.Relay, pair.Group);
                checks.Add(pair.Group, new PathRecovery(pair, ConfigBuilder.StatsPort, ConfigBuilder.StatsSecret,
                    () => pathChecks == checks && p.AutoReconnect && (State == "connected" || State == "connecting"), L));
            }
            var tags = new HashSet<string>();
            foreach (var t in p.Tunnels)
            {
                if (!t.Enabled) continue;
                tags.Add(t.Name);
                // Off the configured Wi-Fi there is no eligible relay. A timeout on this
                // profile must still never restart the user's other tunnels.
                if (t.HasWifiAlternate() && !checks.ContainsKey(t.Name)) checks.Add(t.Name, null);
            }
            lock (tunnelErrors)
            {
                EndPathMonitoring();
                tunnelErrors.Clear(); tunnelAlerted.Clear(); reestablished.Clear();
                tunnelTags = tags;
                multipleTunnels = tags.Count > 1;
                monitoredProfile = p;
                openVpnProbes = res.OpenVpnProbes;
                pathOwners = owners;
                pathChecks = checks;
                foreach (var check in checks.Values) if (check != null) check.StartMonitoring();
            }
        }

        void EndPathMonitoring()
        {
            var previous = pathChecks;
            pathChecks = new Dictionary<string, PathRecovery>();
            openVpnProbes = new Dictionary<string, OpenVpnProbe>();
            foreach (var check in previous.Values) if (check != null) check.Dispose();
        }

        // Для проверки на старых журналах: те же правила, но со временем из журнала
        public string ReplayLine(string line, DateTime at, HashSet<string> tags)
        {
            tunnelTags = tags;
            string fired = null;
            Action<string, string> probe = (t, m) => fired = t;
            TunnelProblem += probe;
            WatchAt(line, at);
            TunnelProblem -= probe;
            return fired;
        }

        void WatchAt(string line, DateTime now)
        {
            if (line.Contains("]: tunnel re-established to ") || line.Contains("]: tunnel established to "))
            {
                foreach (string tag in tunnelTags)
                    if (line.Contains("endpoint/openvpn-client[" + tag + "]: tunnel "))
                        lock (tunnelErrors)
                        {
                            reestablished[tag] = now;
                            tunnelErrors.Remove(tag);
                            tunnelAlerted.Remove(tag);
                            OpenVpnProbe probe;
                            if (openVpnProbes.TryGetValue(tag, out probe)) probe.Revision++;
                        }
                return;
            }
            if (line.IndexOf("ERROR", StringComparison.Ordinal) < 0) return;
            // Считаем только «туннель не довёз»: таймауты. Шум не считаем: служба обновлений Windows (порт 7680)
            // стучится в соседей по локальной сети, а «no route to host» — это просто адрес вне сетей сервера.
            if (line.IndexOf("timed out", StringComparison.Ordinal) < 0 &&
                line.IndexOf("i/o timeout", StringComparison.Ordinal) < 0 &&
                line.IndexOf("timeout: no recent network activity", StringComparison.Ordinal) < 0 &&
                line.IndexOf("context deadline exceeded", StringComparison.Ordinal) < 0) return;
            if (line.IndexOf(":7680", StringComparison.Ordinal) >= 0) return;
            // The core can report either the selected Hysteria2 member or the selector.
            foreach (var member in pathOwners)
                if (line.Contains("[" + member.Key + "]"))
                {
                    line = line.Replace("[" + member.Key + "]", "[" + member.Value + "]");
                    break;
                }
            foreach (var tag in tunnelTags)
            {
                if (line.IndexOf("[" + tag + "]", StringComparison.Ordinal) < 0) continue;
                List<DateTime> list;
                lock (tunnelErrors)
                {
                    DateTime restored;
                    if (reestablished.TryGetValue(tag, out restored) &&
                        StartedBeforeRecovery(line, (now - restored).TotalSeconds)) continue;
                    if (!tunnelErrors.TryGetValue(tag, out list)) tunnelErrors[tag] = list = new List<DateTime>();
                    list.Add(now);
                    list.RemoveAll(t => (now - t).TotalSeconds > 60);
                    DateTime last;
                    PathRecovery recovery;
                    bool scoped = pathChecks.TryGetValue(tag, out recovery);
                    int cooldown = recovery == null ? 180 : 30;
                    if (list.Count >= 5 && (!tunnelAlerted.TryGetValue(tag, out last) || (now - last).TotalSeconds >= cooldown))
                    {
                        tunnelAlerted[tag] = now;
                        list.Clear();
                        string msg = line.Length > 200 ? line.Substring(line.Length - 200) : line;
                        OpenVpnProbe probe;
                        if (openVpnProbes.TryGetValue(tag, out probe))
                        {
                            if (!monitoredProfile.AutoReconnect)
                                History.Add(History.TunnelError, I18n.L("Туннель «") + tag + I18n.L("» не отвечает"), msg.Trim());
                            else if (!probe.Checking) VerifyOpenVpn(tag, probe, msg);
                            continue;
                        }
                        History.Add(History.TunnelError, I18n.L("Туннель «") + tag + I18n.L("» не отвечает"), msg.Trim());
                        if (recovery != null) recovery.Check();
                        else if (!scoped) { var h = TunnelProblem; if (h != null) h(tag, msg); }
                    }
                }
            }
        }

        static readonly Regex FlowAge = new Regex(@"\bERROR \[\d+ (?:(?<n>\d+(?:\.\d+)?)(?<u>ms|[µμu]s|ns|h|m|s))+\]");

        static bool StartedBeforeRecovery(string line, double secondsSinceRecovery)
        {
            var age = FlowAge.Match(line);
            if (!age.Success) return false;
            double seconds = 0;
            var numbers = age.Groups["n"].Captures;
            var units = age.Groups["u"].Captures;
            for (int i = 0; i < numbers.Count; i++)
            {
                double value;
                if (!double.TryParse(numbers[i].Value, NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out value))
                    return false;
                switch (units[i].Value)
                {
                    case "h": seconds += 3600 * value; break;
                    case "m": seconds += 60 * value; break;
                    case "s": seconds += value; break;
                    case "ms": seconds += value / 1000; break;
                    case "ns": seconds += value / 1000000000; break;
                    default: seconds += value / 1000000; break;
                }
            }
            // Both the log timestamp and multi-minute duration are rounded to seconds.
            return seconds + 1 >= secondsSinceRecovery;
        }

        void VerifyOpenVpn(string tag, OpenVpnProbe probe, string detail)
        {
            int session = generation, revision = probe.Revision;
            probe.Checking = true;
            var profile = monitoredProfile;
            Func<bool> current = () => generation == session && probe.Revision == revision &&
                State == "connected" && profile.AutoReconnect;
            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    bool? ok = probe.Check(current);
                    lock (tunnelErrors)
                    {
                        if (!current()) return;
                        if (ok == true) { L(tag + " · " + I18n.L("Новое соединение через OpenVPN прошло.")); return; }
                        string reason = !ok.HasValue ? I18n.L("Недостаточно данных для проверки OpenVPN.") :
                            I18n.L("Повторная проверка OpenVPN не прошла.");
                        L(tag + " · " + reason);
                        History.Add(History.TunnelError, tag + " · " + reason, detail);
                        // Embedded OpenVPN already retries its own session. Do not interrupt
                        // unrelated tunnels or restart on an inconclusive local probe.
                        if (!ok.HasValue || multipleTunnels) return;
                        var h = VerifiedOpenVpnFailure; if (h != null) h(tag, current);
                    }
                }
                finally { lock (tunnelErrors) probe.Checking = false; }
            });
        }

        // Опрос локального API sing-box раз в секунду
        void StatsLoop(int session, int port, string secret)
        {
            var probes = openVpnProbes;
            var prev = new Dictionary<string, long[]>();
            long prevUp = -1, prevDown = -1;
            var elapsed = Stopwatch.StartNew();
            double previousSample = 0;
            var ser = new System.Web.Script.Serialization.JavaScriptSerializer { MaxJsonLength = int.MaxValue };
            while (session == generation && (State == "connected" || State == "connecting"))
            {
                Thread.Sleep(1000);
                if (session != generation) break;
                try
                {
                    var req = (System.Net.HttpWebRequest)System.Net.WebRequest.Create("http://127.0.0.1:" + port + "/connections");
                    req.Headers["Authorization"] = "Bearer " + secret;
                    req.Timeout = 2000;
                    req.ReadWriteTimeout = 2000;
                    req.Proxy = null;
                    string json;
                    using (var resp = req.GetResponse())
                    using (var sr = new StreamReader(resp.GetResponseStream())) json = sr.ReadToEnd();
                    var o = ser.DeserializeObject(json) as Dictionary<string, object>;
                    if (o == null) continue;

                    var rates = new Dictionary<string, long[]>();
                    var seen = new Dictionary<string, long[]>();
                    var conns = o.ContainsKey("connections") ? o["connections"] as object[] : null;
                    if (conns != null)
                        foreach (var co in conns)
                        {
                            var c = co as Dictionary<string, object>;
                            if (c == null) continue;
                            string id = Convert.ToString(c["id"]);
                            long up = Convert.ToInt64(c["upload"]), down = Convert.ToInt64(c["download"]);
                            var chains = c.ContainsKey("chains") ? c["chains"] as object[] : null;
                            string tag = chains != null && chains.Length > 0 ? Convert.ToString(chains[0]) : "direct";
                            string owner;
                            if (pathOwners.TryGetValue(tag, out owner)) tag = owner;
                            long[] p;
                            long du = 0, dd = 0;
                            if (prev.TryGetValue(id, out p)) { du = Math.Max(0, up - p[0]); dd = Math.Max(0, down - p[1]); }
                            else if (prevUp >= 0) { du = up; dd = down; } // новое соединение после первого опроса
                            OpenVpnProbe probe;
                            object metadata;
                            if (dd > 0 && probes.TryGetValue(tag, out probe) &&
                                c.TryGetValue("metadata", out metadata) && metadata is Dictionary<string, object>)
                                probe.Observe((Dictionary<string, object>)metadata, DateTime.UtcNow);
                            seen[id] = new[] { up, down };
                            long[] r;
                            if (!rates.TryGetValue(tag, out r)) rates[tag] = r = new long[2];
                            r[0] += du; r[1] += dd;
                        }
                    prev = seen;

                    long totUp = Convert.ToInt64(o["uploadTotal"]), totDown = Convert.ToInt64(o["downloadTotal"]);
                    if (prevUp >= 0) rates[""] = new[] { Math.Max(0, totUp - prevUp), Math.Max(0, totDown - prevDown) };
                    double now = elapsed.Elapsed.TotalSeconds;
                    double seconds = now - previousSample;
                    previousSample = now;
                    if (seconds > 0) foreach (var rate in rates.Values)
                    {
                        rate[0] = (long)(rate[0] / seconds);
                        rate[1] = (long)(rate[1] / seconds);
                    }
                    prevUp = totUp; prevDown = totDown;
                    var h = Traffic; if (h != null && session == generation) h(rates);
                }
                catch { }
            }
        }

        // для истории: начало сессии и последние строки sing-box
        DateTime sessionStart;
        bool sessionActive;
        readonly Queue<string> singboxTail = new Queue<string>();

        long SessionSeconds() { return sessionActive ? (long)(DateTime.Now - sessionStart).TotalSeconds : 0; }

        // Снять блокировку kill switch вручную (когда VPN уже не работает)
        public void ReleaseKill()
        {
            var th = new Thread(() =>
            {
                lock (lifecycle)
                    if (State == "stopped" && TryReleaseKill())
                        History.Add(History.KillRelease, I18n.L("Блокировка kill switch снята вручную"));
            });
            th.IsBackground = true;
            th.Start();
        }

        bool TryReleaseKill()
        {
            try { KillSwitch.Disable(L); SetKill(false); return true; }
            catch (Exception ex) { L(ex.Message); History.Add(History.Error, I18n.L("Не удалось применить правила брандмауэра."), ex.Message); return false; }
        }

        public void SyncKillState()
        {
            var th = new Thread(() => { int n = KillSwitch.ActiveRules(); if (n > 0 && State == "stopped") { L(I18n.L("Kill switch удерживает блокировку с прошлого раза (") + n + I18n.L(" правил).")); SetKill(true); } });
            th.IsBackground = true;
            th.Start();
        }

        void L(string s) { var h = Log; if (h != null) h(DateTime.Now.ToString("HH:mm:ss") + "  " + s); }
        void Status(string name, string st) { var h = TunnelStatus; if (h != null) h(name, st); }
        void SetState(string s) { State = s; var h = StateChanged; if (h != null) h(s); }

        public void Start(Profile p)
        {
            int session;
            lock (sync)
            {
                if (State != "stopped") return;
                session = ++generation;
                SetState("connecting");
            }
            new Thread(() => { lock (lifecycle) StartSession(p, session, false); }) { IsBackground = true }.Start();
        }

        void StartSession(Profile p, int session, bool keepKill)
        {
            if (session != generation) return;
            string cfg = Path.Combine(AppPaths.RunDir, "session.json");
            try
            {
                try { DoStart(p, session, cfg); }
                finally { try { File.Delete(cfg); } catch (IOException) { } catch (UnauthorizedAccessException) { } }
                lock (sync)
                {
                    if (session != generation) return;
                    if (singbox == null || singbox.HasExited) throw new Exception(I18n.L("sing-box неожиданно завершился"));
                    sessionStart = DateTime.Now;
                    sessionActive = true;
                    var names = new List<string>();
                    foreach (var t in p.Tunnels) if (t.Enabled) names.Add(t.Name);
                    History.Add(History.Connected, I18n.L("VPN подключён"), string.Join(", ", names.ToArray()) + (KillActive ? "  ·  kill switch" : ""));
                    SetState("connected");
                }
            }
            catch (Exception ex)
            {
                if (session != generation) return;
                L(I18n.L("ОШИБКА: ") + ex.Message);
                History.Add(History.Error, I18n.L("Не удалось подключиться"), ex.Message);
                DoStop(keepKill || p.KillSwitch);
            }
        }

        int RequestStop()
        {
            lock (sync)
            {
                int session = ++generation;
                if (State != "stopped" && State != "stopping") SetState("stopping");
                return session;
            }
        }

        public void Stop()
        {
            int session = RequestStop();
            new Thread(() => { lock (lifecycle) if (generation == session) DoStop(false); }) { IsBackground = true }.Start();
        }

        public static string WriteConfig(Profile p, bool resolve, out BuildResult res)
        {
            res = ConfigBuilder.Build(p, resolve);
            Directory.CreateDirectory(AppPaths.RunDir);
            string path = Path.Combine(AppPaths.RunDir, "config.json");
            File.WriteAllText(path, Json.Serialize(res.Config), new UTF8Encoding(false));
            return path;
        }

        void DoStart(Profile p, int session, string cfg)
        {
            string sb = AppPaths.SingBox(p);
            if (sb == null) throw new Exception(I18n.L("sing-box.exe не найден. Положите его в папку cores\\ или укажите путь в настройках"));

            foreach (var t in p.Tunnels) Status(t.Name, t.Enabled ? I18n.L("ожидание") : I18n.L("выключен"));

            L(I18n.L("Собираю конфигурацию…"));
            ConfigBuilder.StatsPort = Proc.FreePort();
            ConfigBuilder.StatsSecret = Guid.NewGuid().ToString("N");
            BuildResult res = ConfigBuilder.Build(p, true, true);
            if (session != generation) return;
            Directory.CreateDirectory(AppPaths.RunDir);
            File.WriteAllText(cfg, Json.Serialize(res.Config), new UTF8Encoding(false));
            PrepareWatch(p, res);
            foreach (var w in res.Warnings) L("! " + w);

            string outp;
            int code = Proc.Run(sb, "check -c \"" + cfg + "\" --disable-color", out outp, 30000);
            if (code != 0) throw new Exception(I18n.L("sing-box отклонил конфигурацию:\n") + outp.Trim());

            // Kill switch: пути программ и IP сервисов определяем до запуска TUN
            List<string> killApps = null, killIps = null;
            if (p.KillSwitch)
            {
                if (!KillSwitch.FirewallEnabled()) L(I18n.L("! Брандмауэр Windows выключен в одном из профилей — kill switch не сработает"));
                killApps = KillSwitch.ExpandApps(p.KillApps ?? new List<string>());
                killIps = KillSwitch.ResolveDomains(ConfigBuilder.SplitValues(p.KillDomains));
                L(I18n.L("Kill switch: программ найдено ") + killApps.Count + I18n.L(", адресов ") + killIps.Count);
                foreach (var a in killApps) L("   · " + a);
            }

            L(I18n.L("Запускаю sing-box (TUN «") + ConfigBuilder.TunName + I18n.L("»)…"));
            if (session != generation) return;
            var started = new System.Threading.Tasks.TaskCompletionSource<bool>();
            var sessionChecks = pathChecks;
            lock (singboxTail) singboxTail.Clear();
            singbox = Proc.Start(sb, "run -c \"" + cfg + "\" -D \"" + AppPaths.RunDir.TrimEnd('\\') + "\" --disable-color", AppPaths.RunDir, line =>
            {
                L("[sing-box] " + line);
                lock (singboxTail) { singboxTail.Enqueue(line); while (singboxTail.Count > 80) singboxTail.Dequeue(); }
                if (pathChecks == sessionChecks) WatchLine(line);
                if (line.Contains("sing-box started")) started.TrySetResult(true);
            }, null);
            var proc = singbox;
            singbox.Exited += (s, e) =>
            {
                started.TrySetResult(false);
                // Process can raise Exited under its own lock while Stop holds lifecycle and waits for it.
                ThreadPool.QueueUserWorkItem(_ => HandleCoreExit(proc, session));
            };
            var wait = Stopwatch.StartNew();
            while (!proc.HasExited && !started.Task.Wait(100) && wait.ElapsedMilliseconds < 20000)
                if (session != generation) return;
            if (session != generation) return;
            if (proc.HasExited || !started.Task.IsCompleted || !started.Task.Result) throw new Exception(I18n.L("sing-box не запустился (см. лог выше)"));
            // В конфиге могут быть пароли — после запуска он не нужен
            try { File.Delete(cfg); } catch { }
            int port = ConfigBuilder.StatsPort;
            string secret = ConfigBuilder.StatsSecret;
            var stats = new Thread(() => StatsLoop(session, port, secret)) { IsBackground = true };
            stats.Start();

            if (killApps != null)
            {
                int n;
                try { n = KillSwitch.Enable(killApps, killIps, res.Addresses, L); }
                catch { SetKill(KillActive || KillSwitch.ActiveRules() > 0); throw; }
                if (n > 0) L(I18n.L("Kill switch включён: ") + n + I18n.L(" правил брандмауэра. Без VPN эти программы и адреса не выйдут в интернет."));
                else L(I18n.L("Нет доступных программ или адресов для kill switch."));
                SetKill(n > 0);
            }

            foreach (var t in p.Tunnels)
                if (t.Enabled && (TunnelTypes.IsLink(t.Type) || t.Type == TunnelTypes.WireGuard || t.Type == TunnelTypes.OpenVpn && ConfigBuilder.IsNativeOvpn(t)))
                    Status(t.Name, I18n.L("готов"));

            foreach (var ext in res.Externals)
            {
                if (State != "connecting") return;
                Func<bool> cancelled = () => generation != session;
                IRunner r = ext.Kind == TunnelTypes.OpenVpn
                    ? (IRunner)new OpenVpnRunner(p, ext, L) { Cancelled = cancelled }
                    : new AwgRunner(p, ext, L) { Cancelled = cancelled };
                Status(r.Name, I18n.L("подключение…"));
                L(I18n.L("Поднимаю ") + ext.Kind + I18n.L(" «") + r.Name + I18n.L("» на адаптере ") + ext.Interface);
                try
                {
                    r.Start();
                    lock (sync) runners.Add(r);
                    Status(r.Name, I18n.L("подключён"));
                }
                catch (Exception ex)
                {
                    try { r.Stop(); } catch (Exception cleanup) { L(r.Name + ": " + cleanup.Message); }
                    if (cancelled()) return;
                    Status(r.Name, I18n.L("ошибка"));
                    L(I18n.L("Туннель «") + r.Name + I18n.L("»: ") + ex.Message);
                    History.Add(History.TunnelError, I18n.L("Туннель «") + r.Name + I18n.L("» не поднялся"), ex.Message);
                }
            }
            L(I18n.L("Готово. Трафик распределяется по правилам."));
        }

        // Автопереподключение: гасим и поднимаем всё заново, не снимая kill switch (защищённые программы не проскочат напрямую)
        public void Restart(Profile p, string reason)
        {
            int session;
            lock (sync)
            {
                if (State != "connected") return;
                session = ++generation;
                SetState("stopping");
            }
            var th = new Thread(() =>
            {
                lock (lifecycle)
                {
                    if (session != generation) return;
                    L(I18n.L("Автопереподключение: ") + reason);
                    History.Add(History.Reconnect, I18n.L("Автопереподключение VPN"), reason, SessionSeconds());
                    DoStop(true, true);
                    for (int i = 0; i < 15 && session == generation; i++) Thread.Sleep(100);
                    lock (sync)
                    {
                        if (session != generation) return;
                        SetState("connecting");
                    }
                    StartSession(p, session, true);
                }
            });
            th.IsBackground = true;
            th.Start();
        }

        void HandleCoreExit(Process proc, int session)
        {
            lock (lifecycle)
            {
                if (session != generation || State != "connected" || singbox != proc) return;
                int exitCode = -1;
                try { exitCode = proc.ExitCode; } catch { }
                L(I18n.L("sing-box неожиданно завершился"));
                string tail;
                lock (singboxTail) tail = string.Join(Environment.NewLine, singboxTail.ToArray());
                string lastErr = "";
                foreach (var l in tail.Split('\n')) if (l.Contains("FATAL") || l.Contains("ERROR") || l.Contains("panic")) lastErr = l.Trim();
                string report = CrashReport.Write(I18n.L("обрыв VPN: sing-box завершился с кодом ") + exitCode, tail);
                History.Add(History.Dropped, I18n.L("VPN оборвался: sing-box завершился с кодом ") + exitCode,
                    lastErr.Length > 0 ? lastErr : null, SessionSeconds(), report);
                sessionActive = false;
                DoStop(true);
            }
        }

        // keepKill = true: VPN упал сам — блокировку kill switch оставляем
        // quiet = true: это переподключение, а не обрыв — без записей «kill switch сработал»
        void DoStop(bool keepKill, bool quiet = false)
        {
            lock (sync)
            {
                if (State == "stopped") return;
                if (State != "stopping") SetState("stopping");
                lock (tunnelErrors) EndPathMonitoring();
            }
            List<IRunner> rs;
            lock (sync) { rs = new List<IRunner>(runners); runners.Clear(); }
            rs.Reverse();
            foreach (var r in rs)
            {
                try { r.Stop(); Status(r.Name, I18n.L("отключён")); } catch (Exception ex) { L(r.Name + ": " + ex.Message); }
            }
            if (singbox != null)
            {
                Proc.Kill(singbox, 0);
                singbox = null;
            }
            if (KillActive)
            {
                if (keepKill && !quiet)
                {
                    L(I18n.L("Kill switch держит блокировку: защищённые программы не выйдут в интернет, пока VPN не поднимется или вы не снимете блокировку."));
                    History.Add(History.KillHold, I18n.L("Kill switch заблокировал защищённые программы"));
                }
                else if (keepKill) { /* переподключение: правила остаются, через секунду поднимем заново */ }
                else TryReleaseKill();
            }
            if (!keepKill && sessionActive)
                History.Add(History.Disconnected, I18n.L("VPN отключён"), null, SessionSeconds());
            sessionActive = false;
            L(I18n.L("Отключено."));
            var traffic = Traffic; if (traffic != null) traffic(new Dictionary<string, long[]>());
            if (!quiet) SetState("stopped");
        }

        public void StopBlocking()
        {
            int session = RequestStop();
            lock (lifecycle) if (session == generation) DoStop(false);
        }
    }
}
