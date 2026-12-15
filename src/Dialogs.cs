using System;
using System.Drawing;
using System.Windows.Forms;

namespace Hydra
{
    static class Dialogs
    {
        static Form MakeForm(string title, int w, int h)
        {
            var f = new Form
            {
                Text = title,
                FormBorderStyle = FormBorderStyle.FixedDialog,
                StartPosition = FormStartPosition.CenterParent,
                MinimizeBox = false,
                MaximizeBox = false,
                ClientSize = new Size(w, h),
                Font = Theme.Ui(9.5f),
                AutoScaleMode = AutoScaleMode.Font,
                BackColor = Theme.Bg,
                ForeColor = Theme.Text,
                ShowIcon = false,
            };
            f.HandleCreated += (s, e) => Theme.DarkTitleBar(f);
            return f;
        }

        static void AddButtons(Form f, int y)
        {
            var ok = new FlatButton(I18n.L("Готово"), null, ButtonKind.Primary) { Width = 110 };
            var cancel = new FlatButton(I18n.L("Отмена"), null, ButtonKind.Secondary) { Width = 100 };
            ok.Location = new Point(f.ClientSize.Width - 230, y);
            cancel.Location = new Point(f.ClientSize.Width - 112, y);
            ok.Click += (s, e) => { f.DialogResult = DialogResult.OK; f.Close(); };
            cancel.Click += (s, e) => { f.DialogResult = DialogResult.Cancel; f.Close(); };
            f.Controls.Add(ok); f.Controls.Add(cancel);
            f.KeyPreview = true;
            f.KeyDown += (s, e) => { if (e.KeyCode == Keys.Escape) { f.DialogResult = DialogResult.Cancel; f.Close(); } };
        }

        static Label Caption(string text, int x, int y, int w, int h)
        {
            return new Label { Text = text, Location = new Point(x, y), Size = new Size(w, h), ForeColor = Theme.Muted, BackColor = Theme.Bg };
        }

        static string RuleExample(string kind)
        {
            switch (kind)
            {
                case "domain": return "mail.example.com";
                case "domain_keyword": return "example";
                case "ip_cidr": return "192.168.1.0/24, 10.0.0.1";
                case "geosite": return "category-ru, steam";
                case "geoip": return "ru, kz";
                case "process_name": return "chrome.exe, telegram.exe";
                case "process_folder": return @"C:\Program Files\Games, C:\Apps\Office_*";
                case "port": return "80, 443";
                default: return "example.com, example.org";
            }
        }

        public static Rule EditRule(IWin32Window owner, Rule rule, bool add, System.Collections.Generic.List<string> targets, string current)
        {
            using (var f = MakeForm(MainForm.AppName, 592, 386))
            {
                f.ShowInTaskbar = false;
                var title = Caption(I18n.L(add ? "Новое правило" : "Изменить правило"), 22, 16, 548, 40);
                title.Font = Theme.UiBold(15f);
                title.ForeColor = Theme.Text;
                var kind = new DarkCombo { Name = "ruleKind", Location = new Point(26, 92), Width = 260, ItemHeight = 30 };
                foreach (var k in RuleKinds.All) kind.Items.Add(k[1]);
                kind.SelectedItem = RuleKinds.Display(rule.Kind);
                var target = new DarkCombo { Name = "ruleTarget", Location = new Point(306, 92), Width = 260, ItemHeight = 30 };
                target.Items.AddRange(targets.ToArray());
                target.SelectedItem = current;
                var box = new Card { Location = new Point(26, 174), Size = new Size(540, 102), Padding = new Padding(12) };
                var values = new TextBox { Name = "ruleValues", Text = rule.Values ?? "", Multiline = true, AcceptsReturn = true,
                    BorderStyle = BorderStyle.None, Dock = DockStyle.Fill, BackColor = Theme.Surface, ForeColor = Theme.Text, MaxLength = 0 };
                box.Controls.Add(values);
                values.GotFocus += (s, e) => { box.Highlight = true; box.Invalidate(); };
                values.LostFocus += (s, e) => { box.Highlight = false; box.Invalidate(); };
                box.Click += (s, e) => values.Focus();
                var example = Caption("", 24, 283, 546, 28);
                Action showExample = () => example.Text = I18n.L("Например, ") + RuleExample(RuleKinds.FromDisplay(kind.Text));
                kind.SelectedIndexChanged += (s, e) => showExample();
                showExample();
                var ok = new FlatButton(I18n.L(add ? "Добавить правило" : "Сохранить"), add ? Theme.IcAdd : null, ButtonKind.Primary);
                ok.Left = 566 - ok.Width; ok.Top = 326;
                var cancel = new FlatButton(I18n.L("Отмена"), null, ButtonKind.Secondary) { Width = 108, Top = 326, Left = ok.Left - 118 };
                Action save = () =>
                {
                    if (ConfigBuilder.SplitValues(values.Text).Count == 0)
                    {
                        example.ForeColor = Theme.Bad;
                        example.Text = I18n.L("Укажите хотя бы одно значение");
                        values.Focus();
                        return;
                    }
                    f.DialogResult = DialogResult.OK;
                };
                values.TextChanged += (s, e) => { example.ForeColor = Theme.Muted; showExample(); };
                ok.Click += (s, e) => save();
                cancel.Click += (s, e) => f.DialogResult = DialogResult.Cancel;
                f.KeyPreview = true;
                f.KeyDown += (s, e) =>
                {
                    if (kind.DroppedDown || target.DroppedDown) return;
                    if (e.KeyCode == Keys.Escape) f.DialogResult = DialogResult.Cancel;
                    else if (e.Control && e.KeyCode == Keys.Enter) save();
                    else return;
                    e.SuppressKeyPress = true;
                };
                f.Controls.AddRange(new Control[] { title, Caption(I18n.L("Тип правила"), 23, 65, 260, 24), kind,
                    Caption(I18n.L("Маршрут"), 303, 65, 260, 24), target,
                    Caption(I18n.L("Значения через запятую или с новой строки"), 23, 146, 540, 24), box, example, cancel, ok });
                f.Shown += (s, e) => { values.Focus(); values.Select(values.TextLength, 0); };
                if (f.ShowDialog(owner) != DialogResult.OK) return null;
                return new Rule { Enabled = rule.Enabled, Kind = RuleKinds.FromDisplay(kind.Text),
                    Values = values.Text.Trim(), Target = target.Text };
            }
        }

        public static string MultiLine(IWin32Window owner, string title, string hint)
        {
            using (var f = MakeForm(title, 600, 330))
            {
                f.Controls.Add(Caption(hint, 16, 14, 568, 40));
                var tb = new TextBox { Multiline = true, ScrollBars = ScrollBars.Vertical, Location = new Point(16, 60), Size = new Size(568, 206), WordWrap = false, Font = Theme.Mono(9f) };
                try { if (Clipboard.ContainsText() && Clipboard.GetText().Contains("://")) tb.Text = Clipboard.GetText(); } catch { }
                f.Controls.Add(tb);
                AddButtons(f, 280);
                Theme.Apply(f);
                return f.ShowDialog(owner) == DialogResult.OK ? tb.Text : null;
            }
        }

        public static string Input(IWin32Window owner, string title, string label, string value)
        {
            using (var f = MakeForm(title, 460, 150))
            {
                f.Controls.Add(Caption(label, 16, 14, 428, 40));
                var tb = new TextBox { Text = value ?? "", Location = new Point(16, 58), Width = 428 };
                f.Controls.Add(tb);
                AddButtons(f, 100);
                f.KeyDown += (s, e) => { if (e.KeyCode == Keys.Enter) { f.DialogResult = DialogResult.OK; f.Close(); } };
                Theme.Apply(f);
                return f.ShowDialog(owner) == DialogResult.OK ? tb.Text.Trim() : null;
            }
        }

        public static bool Credentials(IWin32Window owner, string title, ref string user, out string pass)
        {
            pass = null;
            using (var f = MakeForm(title, 420, 200))
            {
                f.Controls.Add(Caption(I18n.L("Логин"), 16, 18, 80, 20));
                var tu = new TextBox { Text = user ?? "", Location = new Point(100, 14), Width = 304 };
                f.Controls.Add(Caption(I18n.L("Пароль"), 16, 56, 80, 20));
                var tp = new TextBox { UseSystemPasswordChar = true, Location = new Point(100, 52), Width = 304 };
                f.Controls.Add(tu); f.Controls.Add(tp);
                f.Controls.Add(Caption(I18n.L("Пароль хранится зашифрованным (Windows DPAPI)."), 16, 96, 388, 20));
                AddButtons(f, 148);
                Theme.Apply(f);
                if (f.ShowDialog(owner) != DialogResult.OK) return false;
                user = tu.Text.Trim(); pass = tp.Text;
                return true;
            }
        }
    }

    // Тёмные выпадающие меню
    class DarkColors : ProfessionalColorTable
    {
        public override Color ToolStripDropDownBackground { get { return Theme.Surface2; } }
        public override Color ImageMarginGradientBegin { get { return Theme.Surface2; } }
        public override Color ImageMarginGradientMiddle { get { return Theme.Surface2; } }
        public override Color ImageMarginGradientEnd { get { return Theme.Surface2; } }
        public override Color MenuBorder { get { return Theme.Border; } }
        public override Color MenuItemBorder { get { return Theme.Alpha(Theme.Accent, 120); } }
        public override Color MenuItemSelected { get { return Theme.Mix(Theme.Surface2, Theme.Accent, 0.18f); } }
        public override Color MenuItemSelectedGradientBegin { get { return MenuItemSelected; } }
        public override Color MenuItemSelectedGradientEnd { get { return MenuItemSelected; } }
        public override Color SeparatorDark { get { return Theme.Border; } }
        public override Color SeparatorLight { get { return Theme.Border; } }
    }

    static class DarkMenu
    {
        public static ContextMenuStrip Create()
        {
            var m = new ContextMenuStrip { Renderer = new ToolStripProfessionalRenderer(new DarkColors()), ForeColor = Theme.Text, Font = Theme.Ui(9.5f), ShowImageMargin = false };
            m.ItemAdded += (s, e) => { e.Item.ForeColor = Theme.Text; e.Item.Padding = new Padding(6, 4, 6, 4); };
            return m;
        }
    }
}
