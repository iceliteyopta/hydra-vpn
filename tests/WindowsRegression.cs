using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Hydra;

// Compile against the built Hydra.exe. All test files and child processes are
// isolated in a fresh directory. The fixture core never installs a TUN.
internal static class WindowsRegression
{
    static string root;
    static string Marker(string name) { return Path.Combine(root, name + ".marker"); }
    static void Check(bool value, string what) { if (!value) throw new Exception(what); }
    static void Until(Func<bool> done, string what)
    {
        var clock = Stopwatch.StartNew();
        while (!done())
        {
            if (clock.ElapsedMilliseconds > 12000) throw new TimeoutException(what);
            Thread.Sleep(20);
        }
    }

    static int Core(string mode)
    {
        File.WriteAllText(Marker(mode), Process.GetCurrentProcess().Id.ToString());
        if (mode == "check") { Thread.Sleep(400); return File.Exists(Marker("reject")) ? 1 : 0; }
        Console.WriteLine("sing-box started");
        Until(() => File.Exists(Marker("exit")), "fixture lifetime");
        return 7;
    }

    static void Lifecycle(Profile p)
    {
        var engine = new Engine();
        engine.Start(p);
        Until(() => File.Exists(Marker("check")), "check did not start");
        engine.StopBlocking();
        Thread.Sleep(650);
        Check(engine.State == "stopped" && !File.Exists(Marker("run")), "cancelled startup launched a core");
        Check(!History.Load().Any(e => e.Kind == History.Connected), "cancelled startup reported connected");
        File.WriteAllText(Marker("reject"), "");
        engine.Start(p);
        Until(() => engine.State == "stopped", "validation failure");
        Check(!Directory.GetFiles(AppPaths.RunDir, "*.json").Any(), "failed start left a runtime configuration");
        File.Delete(Marker("reject"));
        engine.Start(p);
        Until(() => engine.State == "connected", "first connection");
        engine.Restart(p, "fixture");
        Until(() => History.Load().Any(e => e.Kind == History.Reconnect), "restart did not begin");
        engine.StopBlocking();
        Thread.Sleep(1700);
        Check(engine.State == "stopped" && History.Load().Count(e => e.Kind == History.Connected) == 1, "restart overrode manual stop");
        engine.Start(p);
        Until(() => engine.State == "connected", "second connection");
        File.WriteAllText(Marker("exit"), "");
        Until(() => engine.State == "stopped", "unexpected core exit");
        Check(History.Load().Count(e => e.Kind == History.Dropped) == 1, "unexpected exit history");
        Console.WriteLine("PASS cancellation, retry, manual stop during recovery, real child exit");
    }

    static void ProfileWrites(ProfileStore store)
    {
        string before = File.ReadAllText(AppPaths.ProfileFile);
        using (File.Open(AppPaths.ProfileFile, FileMode.Open, FileAccess.Read, FileShare.Read))
        {
            try { store.Save(); throw new Exception("expected denied replace"); }
            catch (IOException) { }
        }
        Check(File.ReadAllText(AppPaths.ProfileFile) == before, "failed write changed saved profile");
        Check(!Directory.GetFiles(AppPaths.DataDir, "*.tmp").Any(), "orphaned temporary profile");
        store.Profile.StrictRoute = !store.Profile.StrictRoute;
        store.Save();
        Check(ProfileStore.Load().Profile.StrictRoute == store.Profile.StrictRoute, "save and reopen");
        Console.WriteLine("PASS failed replacement and profile round trip");
    }

    const BindingFlags Private = BindingFlags.NonPublic | BindingFlags.Instance;
    static Control FindText(Control parent, string text)
    {
        if (parent.Text == text) return parent;
        foreach (Control child in parent.Controls)
        {
            var found = FindText(child, text);
            if (found != null) return found;
        }
        return null;
    }

    static void Press(Control control)
    {
        Check(control != null, "button missing");
        typeof(Control).GetMethod("OnClick", Private).Invoke(control, new object[] { EventArgs.Empty });
    }

    static void InvokeEditor(MainForm form, string button, Action<Form> edit)
    {
        bool invoked = false;
        Exception error = null;
        using (var timer = new System.Windows.Forms.Timer { Interval = 40 })
        {
            timer.Tick += (s, e) =>
            {
                timer.Stop();
                var dialog = Application.OpenForms.Cast<Form>().First(f => f != form);
                try { invoked = true; edit(dialog); }
                catch (Exception ex) { error = ex; }
                finally { if (dialog.DialogResult == DialogResult.None) dialog.DialogResult = DialogResult.Cancel; }
            };
            timer.Start();
            Press(FindText(form, I18n.L(button)));
        }
        if (error != null) throw error;
        Check(invoked, "editor did not open");
    }

    static void RulesUi(ProfileStore fixture)
    {
        var p = fixture.Profile;
        p.Tunnels.Add(new Tunnel { Name = "Example", Type = "vless" });
        for (int i = 0; i < 17; i++)
            p.Rules.Add(new Rule { Kind = "ip_cidr", Values = "192.0.2." + i, Target = "direct" });
        fixture.Save();
        using (var form = new MainForm())
        {
            form.StartPosition = FormStartPosition.Manual;
            form.Location = new Point(-4000, 0);
            form.ShowInTaskbar = false;
            form.Size = form.MinimumSize;
            form.Show();
            form.ShowPageForTest("rules");
            Application.DoEvents();
            var grid = (DataGridView)typeof(MainForm).GetField("grid", Private).GetValue(form);
            Check(grid.DefaultCellStyle.SelectionBackColor.A == 255, "selection lets stale text show through");
            Check(grid.Columns.Cast<DataGridViewColumn>().All(c => c.SortMode == DataGridViewColumnSortMode.NotSortable), "route order is sortable");
            grid.CurrentCell = grid.Rows[16].Cells[2];
            string before = File.ReadAllText(AppPaths.ProfileFile);
            InvokeEditor(form, "Добавить правило", dialog =>
            {
                var tb = dialog.Controls.Find("ruleValues", true).Single();
                tb.Text = ", ;  ";
                Press(FindText(dialog, I18n.L("Добавить правило")));
                Check(dialog.DialogResult == DialogResult.None, "accepted empty rule");
                tb.Text = "cancel.example";
                Press(FindText(dialog, I18n.L("Отмена")));
            });
            Check(File.ReadAllText(AppPaths.ProfileFile) == before && grid.Rows.Count == 17, "cancel changed profile");
            InvokeEditor(form, "Добавить правило", dialog =>
            {
                ((ComboBox)dialog.Controls.Find("ruleKind", true).Single()).SelectedItem = RuleKinds.Display("domain");
                dialog.Controls.Find("ruleValues", true).Single().Text = "a.example\r\nb.example";
                Press(FindText(dialog, I18n.L("Добавить правило")));
            });
            Application.DoEvents();
            var added = ProfileStore.Load().Profile.Rules.Last();
            Check(grid.CurrentRow.Index == 17 && grid.CurrentRow.Displayed && added.Kind == "domain" &&
                added.Target == "Example" && added.Values == "a.example\r\nb.example", "new row lost or not visible");
            InvokeEditor(form, "Изменить", dialog =>
            {
                ((ComboBox)dialog.Controls.Find("ruleTarget", true).Single()).SelectedItem = I18n.L("Напрямую");
                dialog.Controls.Find("ruleValues", true).Single().Text = "edited.example";
                Press(FindText(dialog, I18n.L("Сохранить")));
            });
            typeof(MainForm).GetMethod("MoveRule", Private).Invoke(form, new object[] { -1 });
            typeof(MainForm).GetMethod("ToggleRule", Private).Invoke(form, new object[] { 16 });
            var changed = ProfileStore.Load().Profile.Rules[16];
            Check(!changed.Enabled && changed.Values == "edited.example" && changed.Target == "direct", "edit/move/toggle lost");
            typeof(MainForm).GetMethod("DeleteRule", Private).Invoke(form, null);
            var restored = ProfileStore.Load().Profile.Rules;
            Check(restored.Count == 17 && restored.Last().Values == "192.0.2.16", "delete changed routing order");
            form.ForceClose();
        }
        Console.WriteLine("PASS rule selection, empty input, cancel, add, edit, move, toggle, delete and reopen");
    }

    static void Subscriptions()
    {
        const string first = "vless://11111111-2222-3333-4444-555555555555@a.example:443?security=tls&type=ws#A";
        const string second = "hysteria2://example@b.example:443?sni=b.example#B";
        var type = typeof(MainForm).Assembly.GetType("Hydra.Subscription", true);
        var fetch = type.GetMethod("Fetch", BindingFlags.Static | BindingFlags.NonPublic);
        var merge = type.GetMethod("Merge", Private);
        var server = new TcpListener(IPAddress.Loopback, 0);
        server.Start();
        try
        {
            string url = "http://" + server.LocalEndpoint + "/sub/fixture";
            var store = new ProfileStore { Profile = new Profile() };
            Action<string> refresh = body =>
            {
                var serving = System.Threading.Tasks.Task.Factory.StartNew(() =>
                {
                    using (var client = server.AcceptTcpClient())
                    using (var stream = client.GetStream())
                    using (var reader = new StreamReader(stream))
                    {
                        string headers = "", line;
                        while (!string.IsNullOrEmpty(line = reader.ReadLine())) headers += line + "\n";
                        byte[] payload = Encoding.UTF8.GetBytes(body);
                        byte[] header = Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: " + payload.Length + "\r\n\r\n");
                        stream.Write(header, 0, header.Length);
                        stream.Write(payload, 0, payload.Length);
                        Check(headers.Contains("GET /sub/fixture ") && headers.Contains("text/plain") && !headers.Contains("text/html"), "wrong subscription request");
                    }
                });
                var result = fetch.Invoke(null, new object[] { new Uri(url), null });
                serving.Wait();
                merge.Invoke(result, new object[] { store.Profile, url });
            };
            string unsupported = first.Replace("type=ws", "type=xhttp").Replace("#A", "#XHTTP");
            refresh(Convert.ToBase64String(Encoding.UTF8.GetBytes(first + "\n" + second + "\n" + first + "\n" + unsupported + "\nunsupported://test")));
            Check(store.Profile.Tunnels.Count == 2, "subscription duplicate or missing node");
            var a = store.Profile.Tunnels[0];
            a.Enabled = false;
            a.Name = "Pinned";
            store.Profile.Rules.Add(new Rule { Target = a.Name, Values = "example.org" });
            store.Save();
            Check(!File.ReadAllText(AppPaths.ProfileFile).Contains("/sub/fixture"), "subscription URL saved in plain text");
            store = ProfileStore.Load();
            refresh(second.Replace("#B", "#New") + "\r\n" + first.Replace("11111111", "22222222"));
            var updated = store.Profile.Find("Pinned");
            Check(store.Profile.Tunnels.Count == 2 && !updated.Enabled && updated.Id == a.Id && updated.Link.Contains("22222222") &&
                store.Profile.Find("B").Link.EndsWith("#New") && store.Profile.Rules[0].Target == "Pinned", "refresh lost node identity");
            refresh(second.Replace("#B", "#New"));
            Check(store.Profile.Tunnels.Count == 2, "partial response deleted a route");
            try { refresh("<html>login required</html>"); throw new Exception("accepted HTML"); }
            catch (TargetInvocationException e) { Check(e.InnerException is InvalidDataException, "unexpected response error"); }
            Check(store.Profile.Tunnels.Count == 2, "failed response damaged profile");
            Console.WriteLine("PASS loopback subscription, base64, text, deduplication, refresh, preserved IDs, missing nodes, invalid page");
        }
        finally { server.Stop(); }
    }

    static void LogUi(bool benchmark)
    {
        Application.EnableVisualStyles();
        using (var form = new MainForm())
        {
            form.StartPosition = FormStartPosition.Manual;
            form.Location = new Point(-4000, 0);
            form.ShowInTaskbar = false;
            form.Show();
            form.ShowPageForTest("home");
            Application.DoEvents();
            var engine = (Engine)typeof(MainForm).GetField("engine", Private).GetValue(form);
            var write = (Action<string>)Delegate.CreateDelegate(typeof(Action<string>), engine, typeof(Engine).GetMethod("L", Private));
            var log = (TextBox)typeof(MainForm).GetField("txtLog", Private).GetValue(form);
            var clock = Stopwatch.StartNew();
            var producer = new Thread(() =>
            {
                for (int i = 0; i < 6000; i++)
                    write("INFO connection test " + i + " " + new string('x', 64));
            });
            producer.Start();
            while (producer.IsAlive) { Application.DoEvents(); Thread.Sleep(1); }
            Application.DoEvents();
            Console.WriteLine("6000 lines, home page: " + clock.ElapsedMilliseconds + " ms; hidden TextBox: " + log.TextLength + " characters");
            if (!benchmark) Check(log.TextLength == 0, "hidden log rendered");
            form.ShowPageForTest("log");
            Application.DoEvents();
            Check(log.Text.Contains("test 5999 "), "recent log missing");
            if (!benchmark)
            {
                Check(log.TextLength <= 400000, "unbounded log");
                var pause = FindText(form, "Пауза") ?? FindText(form, "Pause");
                Press(pause);
                write("while paused");
                Thread.Sleep(260);
                Application.DoEvents();
                Check(!log.Text.Contains("while paused"), "pause did not freeze the view");
                Press(pause);
                Check(log.Text.Contains("while paused"), "resume lost buffered lines");
                Press(FindText(form, "Очистить") ?? FindText(form, "Clear"));
                Check(log.TextLength == 0, "clear did not clear the view");
                form.Hide();
                write("after tray");
                form.Show();
                Application.DoEvents();
                Check(log.Text.Contains("after tray"), "log not refreshed after restoring from tray");
            }
            form.ForceClose();
        }
        FileLog.Close();
        string logfile = FileLog.PathFor(DateTime.Now);
        Check(File.ReadLines(logfile).Count(s => s.Contains("INFO connection test ")) == 6000, "disk log lost lines");
    }

    [STAThread]
    public static int Main(string[] args)
    {
        root = Environment.GetEnvironmentVariable("HYDRA_FIXTURE");
        if (args.Length != 0 && (args[0] == "check" || args[0] == "run")) return Core(args[0]);
        root = Directory.CreateDirectory(Path.Combine(Path.GetTempPath(), "hydra-regression-" + Guid.NewGuid().ToString("N"))).FullName;
        Environment.SetEnvironmentVariable("HYDRA_FIXTURE", root);
        Environment.SetEnvironmentVariable("HYDRA_DATA", root);
        var store = new ProfileStore { Profile = new Profile { SingBoxPath = Assembly.GetExecutingAssembly().Location,
            KillSwitch = false, CheckUpdates = false, LastRunVersion = Updater.CurrentVersion } };
        try
        {
            store.Save();
            bool bench = args.Contains("--benchmark");
            if (!bench && !args.Contains("--cancel-only")) ProfileWrites(store);
            if (!bench) Lifecycle(store.Profile);
            if (!args.Contains("--cancel-only")) LogUi(bench);
            if (!bench && !args.Contains("--cancel-only")) { RulesUi(store); Subscriptions(); }
            Console.WriteLine("PASS"); return 0;
        }
        catch (Exception ex) { Console.Error.WriteLine(ex); return 1; }
        finally { FileLog.Close(); }
    }
}
