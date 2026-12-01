using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Reflection;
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
        Check(control != null, "log button missing");
        typeof(Control).GetMethod("OnClick", Private).Invoke(control, new object[] { EventArgs.Empty });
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
            Console.WriteLine("PASS"); return 0;
        }
        catch (Exception ex) { Console.Error.WriteLine(ex); return 1; }
        finally { FileLog.Close(); }
    }
}
