using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Runtime.InteropServices;
using System.Windows.Forms;

namespace Hydra
{
    // One row per rule, in routing order. The editor owns unfinished changes.
    sealed class RuleGrid : DataGridView
    {
        const TextFormatFlags TextFlags = TextFormatFlags.Left | TextFormatFlags.VerticalCenter |
            TextFormatFlags.SingleLine | TextFormatFlags.NoPadding | TextFormatFlags.NoPrefix |
            TextFormatFlags.EndEllipsis | TextFormatFlags.PreserveGraphicsClipping;
        static int Measure(Graphics g, string value, Font font)
        {
            return TextRenderer.MeasureText(g, value, font, new Size(int.MaxValue, int.MaxValue),
                TextFormatFlags.NoPadding | TextFormatFlags.SingleLine | TextFormatFlags.NoPrefix).Width;
        }

        readonly Font icons = Theme.Icon(10f);
        readonly Font badge = Theme.UiSemi(9f);

        [DllImport("uxtheme.dll", CharSet = CharSet.Unicode)]
        static extern int SetWindowTheme(IntPtr hwnd, string app, string id);

        public RuleGrid()
        {
            Dock = DockStyle.Fill;
            DoubleBuffered = true;
            ReadOnly = true;
            AllowUserToAddRows = AllowUserToDeleteRows = AllowUserToResizeRows = false;
            AllowUserToResizeColumns = MultiSelect = false;
            SelectionMode = DataGridViewSelectionMode.FullRowSelect;
            Theme.StyleGrid(this);
            Columns.Add(new DataGridViewCheckBoxColumn { Width = 48 });
            Columns.Add(new DataGridViewTextBoxColumn { HeaderText = I18n.L("Тип правила"), Width = 214 });
            Columns.Add(new DataGridViewTextBoxColumn { HeaderText = I18n.L("Значения"), AutoSizeMode = DataGridViewAutoSizeColumnMode.Fill });
            Columns.Add(new DataGridViewTextBoxColumn { HeaderText = I18n.L("Маршрут"), Width = 174 });
            foreach (DataGridViewColumn column in Columns) column.SortMode = DataGridViewColumnSortMode.NotSortable;
            VerticalScrollBar.HandleCreated += (s, e) => SetWindowTheme(VerticalScrollBar.Handle, "DarkMode_Explorer", null);
            CellMouseEnter += (s, e) => Cursor = e.RowIndex >= 0 && (e.ColumnIndex == 0 || e.ColumnIndex == 3) ? Cursors.Hand : Cursors.Default;
            CellMouseLeave += (s, e) => Cursor = Cursors.Default;
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing) { icons.Dispose(); badge.Dispose(); }
            base.Dispose(disposing);
        }

        public void SetRule(int index, Rule rule, string target)
        {
            var row = Rows[index];
            row.SetValues(rule.Enabled, RuleKinds.Display(rule.Kind), rule.Values, target);
            row.Tag = rule;
            row.Cells[0].ToolTipText = rule.Enabled ? I18n.L("Выключить правило") : I18n.L("Включить правило");
            row.Cells[2].ToolTipText = rule.Values;
            row.Cells[3].ToolTipText = target;
            InvalidateRow(index);
        }

        static string Glyph(string kind)
        {
            switch (kind)
            {
                case "process_folder": return Theme.IcFolder;
                case "process_name": return Theme.IcApp;
                case "ip_cidr": case "port": return Theme.IcNetwork;
                case "geosite": return Theme.IcTemplate;
                default: return Theme.IcGlobe;
            }
        }

        protected override void OnCellPainting(DataGridViewCellPaintingEventArgs e)
        {
            if (e.RowIndex < 0 || e.ColumnIndex < 0) { base.OnCellPainting(e); return; }
            var rule = Rows[e.RowIndex].Tag as Rule;
            if (rule == null) { base.OnCellPainting(e); return; }
            var g = e.Graphics;
            var state = g.Save();
            var cell = e.CellBounds;
            bool selected = (e.State & DataGridViewElementStates.Selected) != 0;
            e.PaintBackground(e.ClipBounds, true);
            g.SetClip(Rectangle.Intersect(cell, e.ClipBounds), CombineMode.Intersect);
            Theme.Hq(g);
            var text = Rectangle.Inflate(cell, -8, 0);
            Color fg = rule.Enabled ? Theme.Text : Theme.Muted;
            switch (e.ColumnIndex)
            {
                case 0:
                    if (selected)
                        using (var br = new SolidBrush(Theme.Accent)) g.FillRectangle(br, cell.X, cell.Y + 6, 3, cell.Height - 12);
                    DrawCheck(g, cell, rule.Enabled);
                    break;
                case 1:
                    if (cell.Width >= 200)
                    {
                        TextRenderer.DrawText(g, Glyph(rule.Kind), icons, text, selected ? Theme.Accent : Theme.Muted, TextFlags);
                        text.X += 26; text.Width -= 26;
                    }
                    TextRenderer.DrawText(g, (string)e.Value, e.CellStyle.Font, text, fg, TextFlags);
                    break;
                case 2:
                    DrawValues(g, text, rule, e.CellStyle.Font, fg);
                    break;
                case 3:
                    DrawTarget(g, text, (string)e.Value, rule);
                    break;
            }
            g.Restore(state);
            e.Handled = true;
        }

        static void DrawCheck(Graphics g, Rectangle cell, bool on)
        {
            var box = new RectangleF(cell.X + (cell.Width - 17) / 2f, cell.Y + (cell.Height - 17) / 2f, 17, 17);
            using (var path = Theme.Round(box, 5))
            {
                if (!on)
                {
                    using (var pen = new Pen(Theme.Muted, 1.4f)) g.DrawPath(pen, path);
                    return;
                }
                using (var br = new SolidBrush(Theme.Accent)) g.FillPath(br, path);
                using (var pen = new Pen(Theme.Bg, 2f) { StartCap = LineCap.Round, EndCap = LineCap.Round })
                    g.DrawLines(pen, new[] { new PointF(box.X + 4, box.Y + 9), new PointF(box.X + 7, box.Y + 12), new PointF(box.X + 13, box.Y + 5.5f) });
            }
        }

        void DrawValues(Graphics g, Rectangle area, Rule rule, Font font, Color color)
        {
            string value = rule.Values ?? "";
            if (string.IsNullOrWhiteSpace(value)) { value = I18n.L("Нет значений"); color = Theme.Muted; }
            else if (value.IndexOfAny(new[] { '\r', '\n' }) >= 0 ||
                     Measure(g, value, font) > area.Width)
            {
                var parts = rule.Kind == "process_name" || rule.Kind == "process_folder" ?
                    ConfigBuilder.SplitList(value) : ConfigBuilder.SplitValues(value);
                if (parts.Count > 1)
                {
                    value = parts[0];
                    int used = 1;
                    while (used < parts.Count - 1)
                    {
                        var next = value + ", " + parts[used];
                        if (Measure(g, next, font) + 58 > area.Width) break;
                        value = next;
                        used++;
                    }
                    string more = "+" + (parts.Count - used);
                    int width = Measure(g, more, badge) + 14;
                    area.Width -= width + 10;
                    int x = area.X + Math.Min(area.Width, Measure(g, value, font)) + 10;
                    var chip = new Rectangle(x, area.Y + (area.Height - 22) / 2, width, 22);
                    using (var path = Theme.Round(chip, 6))
                    using (var br = new SolidBrush(Theme.Alpha(Theme.Muted, 36))) g.FillPath(br, path);
                    TextRenderer.DrawText(g, more, badge, chip, Theme.Mix(Theme.Muted, Theme.Text, 0.6f), TextFlags | TextFormatFlags.HorizontalCenter);
                }
            }
            TextRenderer.DrawText(g, value, font, area, color, TextFlags);
        }

        void DrawTarget(Graphics g, Rectangle area, string value, Rule rule)
        {
            Color c = !rule.Enabled ? Theme.Muted : rule.Target == "direct" ? Theme.Good : rule.Target == "block" ? Theme.Bad : Theme.Accent;
            int width = Math.Min(area.Width, Measure(g, value, badge) + 40);
            var chip = new Rectangle(area.X, area.Y + (area.Height - 26) / 2, width, 26);
            using (var path = Theme.Round(chip, 8))
            using (var br = new SolidBrush(Theme.Alpha(c, 32))) g.FillPath(br, path);
            var label = Rectangle.Inflate(chip, -10, 0);
            label.Width -= 16;
            TextRenderer.DrawText(g, value, badge, label, Theme.Mix(c, Color.White, 0.22f), TextFlags);
            int x = chip.Right - 18, y = chip.Y + chip.Height / 2 - 1;
            using (var pen = new Pen(c, 1.5f))
                g.DrawLines(pen, new[] { new Point(x, y), new Point(x + 4, y + 4), new Point(x + 8, y) });
        }
    }
}
