// SPDX-License-Identifier: GPL-3.0-only
using System.Globalization;
using System.Windows;
using System.Windows.Media;

namespace PocketPerf.Desktop.Controls;

public sealed class ChartSeries
{
    public string Name { get; set; } = "";
    public string Unit { get; set; } = "";
    public Color Color { get; set; } = Color.FromRgb(37, 99, 235);
    public bool UseRightAxis { get; set; }
    public bool Dashed { get; set; }
    public bool FillArea { get; set; }
    public bool Visible { get; set; } = true;
    public List<double> Values { get; set; } = new();
}

/// <summary>
/// Minimalist white hardware-accelerated multi-series WPF telemetry chart.
/// Supports dual Y-axes, A/B dashed overlay, soft gradient fill, and hover crosshair.
/// </summary>
public sealed class TelemetryChart : FrameworkElement
{
    private static readonly SolidColorBrush BgBrush = Freeze(new SolidColorBrush(Colors.White));
    private static readonly Pen GridPen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(226, 232, 240))), 1) { DashStyle = DashStyles.Dot });
    private static readonly Pen BorderPen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(229, 233, 240))), 1));
    private static readonly Pen CrosshairPen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(148, 163, 184))), 1) { DashStyle = DashStyles.Dash });
    private static readonly SolidColorBrush AxisTextBrush = Freeze(new SolidColorBrush(Color.FromRgb(100, 116, 139)));
    private static readonly SolidColorBrush TitleBrush = Freeze(new SolidColorBrush(Color.FromRgb(15, 23, 42)));
    private static readonly SolidColorBrush TooltipBg = Freeze(new SolidColorBrush(Color.FromArgb(245, 255, 255, 255)));
    private static readonly Pen TooltipBorder = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(203, 213, 225))), 1));
    private static readonly Typeface UiFont = new(new FontFamily("Segoe UI"), FontStyles.Normal, FontWeights.SemiBold, FontStretches.Normal);
    private static readonly Typeface MonoFont = new(new FontFamily("Consolas"), FontStyles.Normal, FontWeights.SemiBold, FontStretches.Normal);

    public string Title { get; set; } = "";
    public string LeftUnit { get; set; } = "";
    public string RightUnit { get; set; } = "";
    public double LeftMin { get; set; } = 0;
    public double LeftMax { get; set; } = 120;
    public double RightMin { get; set; } = 0;
    public double RightMax { get; set; } = 50;
    public bool AutoScaleLeft { get; set; }
    public bool AutoScaleRight { get; set; }
    public List<ChartSeries> Series { get; } = new();
    public List<string> XLabels { get; } = new();

    private Point? _hoverPos;

    public TelemetryChart()
    {
        ClipToBounds = true;
        SnapsToDevicePixels = true;
        MouseMove += (_, e) => { _hoverPos = e.GetPosition(this); InvalidateVisual(); };
        MouseLeave += (_, _) => { _hoverPos = null; InvalidateVisual(); };
    }

    public void Refresh() => InvalidateVisual();

    protected override void OnRender(DrawingContext dc)
    {
        double w = ActualWidth;
        double h = ActualHeight;
        if (w < 60 || h < 50) return;

        double dpi = VisualTreeHelper.GetDpi(this).PixelsPerDip;
        dc.DrawRoundedRectangle(BgBrush, BorderPen, new Rect(0.5, 0.5, w - 1, h - 1), 14, 14);

        double padL = 50;
        double padR = HasVisibleRightAxis() ? 50 : 18;
        double padT = 34;
        double padB = 24;
        var plot = new Rect(padL, padT, Math.Max(10, w - padL - padR), Math.Max(10, h - padT - padB));

        if (!string.IsNullOrEmpty(Title))
        {
            var ft = MakeText(Title, 12.5, TitleBrush, UiFont, dpi);
            dc.DrawText(ft, new Point(14, 9));
        }

        double legX = w - 14;
        for (int i = Series.Count - 1; i >= 0; i--)
        {
            var s = Series[i];
            if (!s.Visible) continue;
            string latest = s.Values.Count > 0 ? $"{s.Name} {s.Values[^1]:F1}{s.Unit}" : s.Name;
            var ft = MakeText(latest, 11, Freeze(new SolidColorBrush(s.Color)), MonoFont, dpi);
            legX -= ft.Width;
            dc.DrawText(ft, new Point(legX, 10));
            legX -= 14;
            dc.DrawRoundedRectangle(Freeze(new SolidColorBrush(s.Color)), null, new Rect(legX + 3, 14, 8, s.Dashed ? 2 : 3.5), 1.5, 1.5);
            legX -= 8;
        }

        double lMin = LeftMin, lMax = LeftMax;
        double rMin = RightMin, rMax = RightMax;
        int maxCount = 0;

        foreach (var s in Series)
        {
            if (!s.Visible || s.Values.Count == 0) continue;
            if (s.Values.Count > maxCount) maxCount = s.Values.Count;
            if (!s.UseRightAxis && AutoScaleLeft) foreach (var v in s.Values) if (v > lMax) lMax = v * 1.15;
            if (s.UseRightAxis && AutoScaleRight) foreach (var v in s.Values) if (v > rMax) rMax = v * 1.15;
        }
        if (lMax <= lMin) lMax = lMin + 10;
        if (rMax <= rMin) rMax = rMin + 10;

        int steps = 4;
        for (int i = 0; i <= steps; i++)
        {
            double frac = i / (double)steps;
            double y = plot.Bottom - frac * plot.Height;
            dc.DrawLine(GridPen, new Point(plot.Left, y), new Point(plot.Right, y));

            double lv = lMin + frac * (lMax - lMin);
            var lTxt = MakeText(FormatAxis(lv) + LeftUnit, 10, AxisTextBrush, MonoFont, dpi);
            dc.DrawText(lTxt, new Point(Math.Max(6, plot.Left - lTxt.Width - 6), y - lTxt.Height / 2));

            if (HasVisibleRightAxis())
            {
                double rv = rMin + frac * (rMax - rMin);
                var rTxt = MakeText(FormatAxis(rv) + RightUnit, 10, AxisTextBrush, MonoFont, dpi);
                dc.DrawText(rTxt, new Point(plot.Right + 6, y - rTxt.Height / 2));
            }
        }

        if (maxCount < 2)
        {
            var empty = MakeText("等待数据流...", 12, AxisTextBrush, UiFont, dpi);
            dc.DrawText(empty, new Point(plot.Left + (plot.Width - empty.Width) / 2, plot.Top + (plot.Height - empty.Height) / 2));
            return;
        }

        dc.PushClip(new RectangleGeometry(new Rect(plot.Left, plot.Top - 2, plot.Width, plot.Height + 4)));
        foreach (var s in Series)
        {
            if (!s.Visible || s.Values.Count < 2) continue;
            double yMin = s.UseRightAxis ? rMin : lMin;
            double yMax = s.UseRightAxis ? rMax : lMax;

            var lineGeo = new StreamGeometry();
            StreamGeometry? fillGeo = s.FillArea ? new StreamGeometry() : null;

            using (var ctx = lineGeo.Open())
            {
                StreamGeometryContext? fCtx = fillGeo?.Open();
                try
                {
                    int n = s.Values.Count;
                    for (int i = 0; i < n; i++)
                    {
                        double x = plot.Left + (i / (double)Math.Max(1, maxCount - 1)) * plot.Width;
                        double norm = Math.Clamp((s.Values[i] - yMin) / (yMax - yMin), 0.0, 1.0);
                        double y = plot.Bottom - norm * plot.Height;
                        var pt = new Point(x, y);
                        if (i == 0)
                        {
                            ctx.BeginFigure(pt, false, false);
                            fCtx?.BeginFigure(new Point(x, plot.Bottom), true, true);
                            fCtx?.LineTo(pt, false, false);
                        }
                        else
                        {
                            ctx.LineTo(pt, true, true);
                            fCtx?.LineTo(pt, false, false);
                        }
                        if (i == n - 1 && fCtx != null)
                        {
                            fCtx.LineTo(new Point(x, plot.Bottom), false, false);
                        }
                    }
                }
                finally { fCtx?.Close(); }
            }
            lineGeo.Freeze();
            if (fillGeo != null)
            {
                fillGeo.Freeze();
                var grad = new LinearGradientBrush(
                    Color.FromArgb(42, s.Color.R, s.Color.G, s.Color.B),
                    Color.FromArgb(3, s.Color.R, s.Color.G, s.Color.B), 90);
                grad.Freeze();
                dc.DrawGeometry(grad, null, fillGeo);
            }

            var pen = new Pen(Freeze(new SolidColorBrush(s.Color)), s.Dashed ? 1.8 : 2.1);
            if (s.Dashed) pen.DashStyle = new DashStyle(new[] { 4.5, 3.0 }, 0);
            pen.Freeze();
            dc.DrawGeometry(null, pen, lineGeo);
        }
        dc.Pop();

        if (XLabels.Count >= 2)
        {
            int[] idxs = { 0, XLabels.Count / 2, XLabels.Count - 1 };
            foreach (int idx in idxs)
            {
                double x = plot.Left + (idx / (double)Math.Max(1, maxCount - 1)) * plot.Width;
                var ft = MakeText(XLabels[Math.Min(idx, XLabels.Count - 1)], 10, AxisTextBrush, MonoFont, dpi);
                double tx = Math.Clamp(x - ft.Width / 2, plot.Left, plot.Right - ft.Width);
                dc.DrawText(ft, new Point(tx, plot.Bottom + 5));
            }
        }

        if (_hoverPos.HasValue && plot.Contains(_hoverPos.Value))
        {
            double hx = _hoverPos.Value.X;
            int idx = Math.Clamp((int)Math.Round(((hx - plot.Left) / plot.Width) * (maxCount - 1)), 0, maxCount - 1);
            double snapX = plot.Left + (idx / (double)Math.Max(1, maxCount - 1)) * plot.Width;
            dc.DrawLine(CrosshairPen, new Point(snapX, plot.Top), new Point(snapX, plot.Bottom));

            var lines = new List<(string Text, Color Color)>();
            if (idx < XLabels.Count) lines.Add(($"时间 {XLabels[idx]}", Color.FromRgb(71, 85, 105)));
            foreach (var s in Series)
            {
                if (!s.Visible || idx >= s.Values.Count) continue;
                lines.Add(($"{s.Name}: {s.Values[idx]:F1}{s.Unit}", s.Color));
                double yMin = s.UseRightAxis ? rMin : lMin;
                double yMax = s.UseRightAxis ? rMax : lMax;
                double norm = Math.Clamp((s.Values[idx] - yMin) / (yMax - yMin), 0.0, 1.0);
                double y = plot.Bottom - norm * plot.Height;
                dc.DrawEllipse(Brushes.White, Freeze(new Pen(Freeze(new SolidColorBrush(s.Color)), 2)), new Point(snapX, y), 4, 4);
            }

            if (lines.Count > 0)
            {
                double maxW = 0, totalH = 12;
                var fts = new List<FormattedText>();
                foreach (var (txt, col) in lines)
                {
                    var ft = MakeText(txt, 11, Freeze(new SolidColorBrush(col)), MonoFont, dpi);
                    fts.Add(ft);
                    if (ft.Width > maxW) maxW = ft.Width;
                    totalH += ft.Height + 2;
                }
                double boxW = maxW + 18;
                double boxX = (snapX + 12 + boxW > plot.Right) ? (snapX - 12 - boxW) : (snapX + 12);
                double boxY = plot.Top + 6;
                dc.DrawRoundedRectangle(TooltipBg, TooltipBorder, new Rect(boxX, boxY, boxW, totalH), 8, 8);
                double cy = boxY + 6;
                foreach (var ft in fts)
                {
                    dc.DrawText(ft, new Point(boxX + 9, cy));
                    cy += ft.Height + 2;
                }
            }
        }
    }

    private bool HasVisibleRightAxis() => Series.Any(s => s.Visible && s.UseRightAxis);

    private static string FormatAxis(double v) => v >= 100 || Math.Abs(v - Math.Round(v)) < 0.05
        ? ((int)Math.Round(v)).ToString(CultureInfo.InvariantCulture)
        : v.ToString("F1", CultureInfo.InvariantCulture);

    private static FormattedText MakeText(string text, double size, Brush brush, Typeface tf, double dpi) =>
        new(text, CultureInfo.InvariantCulture, FlowDirection.LeftToRight, tf, size, brush, dpi);

    private static T Freeze<T>(T f) where T : Freezable { f.Freeze(); return f; }
}
