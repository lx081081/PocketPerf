// SPDX-License-Identifier: GPL-3.0-only
using System.Globalization;
using System.Windows;
using System.Windows.Input;
using System.Windows.Media;
using PocketPerf.Desktop.Protocol;

namespace PocketPerf.Desktop.Controls;

/// <summary>
/// Minimalist white interactive temperature -> fan PWM (%) curve editor with live SoC/skin indicator.
/// </summary>
public sealed class FanCurveEditor : FrameworkElement
{
    private const double MinTemp = 25;
    private const double MaxTemp = 95;
    private const double PadL = 42;
    private const double PadR = 18;
    private const double PadT = 20;
    private const double PadB = 26;

    private static readonly SolidColorBrush BgBrush = Freeze(new SolidColorBrush(Color.FromRgb(248, 250, 252)));
    private static readonly Pen GridPen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(226, 232, 240))), 1) { DashStyle = DashStyles.Dot });
    private static readonly Pen BorderPen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(229, 233, 240))), 1));
    private static readonly Pen CurvePen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(37, 99, 235))), 2.5));
    private static readonly Pen RawCurvePen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromArgb(110, 37, 99, 235))), 1.6) { DashStyle = DashStyles.Dash });
    private static readonly Pen CapLinePen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(217, 119, 6))), 1.7) { DashStyle = DashStyles.Dash });
    private static readonly SolidColorBrush CapTextBrush = Freeze(new SolidColorBrush(Color.FromRgb(180, 83, 9)));
    private static readonly Pen LiveTempPen = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(220, 38, 38))), 1.5) { DashStyle = DashStyles.Dash });
    private static readonly SolidColorBrush HandleFill = Freeze(new SolidColorBrush(Colors.White));
    private static readonly Pen HandleStroke = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(37, 99, 235))), 2.4));
    private static readonly Pen HandleActiveStroke = Freeze(new Pen(Freeze(new SolidColorBrush(Color.FromRgb(234, 88, 12))), 2.8));
    private static readonly SolidColorBrush LabelBrush = Freeze(new SolidColorBrush(Color.FromRgb(100, 116, 139)));
    private static readonly SolidColorBrush BadgeBrush = Freeze(new SolidColorBrush(Color.FromRgb(15, 23, 42)));
    private static readonly Typeface MonoFont = new(new FontFamily("Consolas"), FontStyles.Normal, FontWeights.SemiBold, FontStretches.Normal);

    private List<FanPoint> _points = new()
    {
        new FanPoint { TempC = 44, Pct = 0 },
        new FanPoint { TempC = 55, Pct = 22 },
        new FanPoint { TempC = 66, Pct = 38 },
        new FanPoint { TempC = 76, Pct = 55 },
        new FanPoint { TempC = 86, Pct = 74 }
    };

    private double _liveTempC;
    private int _maxPct = 100;
    private int _dragIdx = -1;

    public event Action<List<FanPoint>>? CurveCommitted;

    public FanCurveEditor()
    {
        ClipToBounds = true;
        Cursor = Cursors.Hand;
        MouseLeftButtonDown += OnMouseDown;
        MouseMove += OnMouseMove;
        MouseLeftButtonUp += OnMouseUp;
    }

    public List<FanPoint> GetCurve() => _points.Select(p => new FanPoint { TempC = p.TempC, Pct = p.Pct }).ToList();

    public void SetCurve(List<FanPoint>? pts)
    {
        if (pts == null || pts.Count == 0) return;
        _points = pts.OrderBy(p => p.TempC)
            .Select(p => new FanPoint { TempC = Math.Clamp(p.TempC, (int)MinTemp, (int)MaxTemp), Pct = Math.Clamp(p.Pct, 0, 100) })
            .ToList();
        InvalidateVisual();
    }

    public void SetLiveTemp(double tempC)
    {
        _liveTempC = tempC;
        InvalidateVisual();
    }

    public void SetMaxPct(int maxPct)
    {
        int clamped = Math.Clamp(maxPct, 20, 100);
        if (_maxPct != clamped)
        {
            _maxPct = clamped;
            InvalidateVisual();
        }
    }

    private double EvaluateCurve(double tempC)
    {
        if (_points.Count == 0) return 0;
        if (tempC <= _points[0].TempC) return Math.Clamp(_points[0].Pct, 0, 100);
        if (tempC >= _points[^1].TempC) return Math.Clamp(_points[^1].Pct, 0, 100);
        for (int i = 0; i < _points.Count - 1; i++)
        {
            var a = _points[i];
            var b = _points[i + 1];
            if (tempC >= a.TempC && tempC <= b.TempC)
            {
                if (b.TempC == a.TempC) return b.Pct;
                double t = (tempC - a.TempC) / (double)(b.TempC - a.TempC);
                return a.Pct + t * (b.Pct - a.Pct);
            }
        }
        return _points[^1].Pct;
    }

    private Rect GetPlotRect() => new(PadL, PadT, Math.Max(20, ActualWidth - PadL - PadR), Math.Max(20, ActualHeight - PadT - PadB));

    private Point ToScreen(Rect plot, double tempC, double pct)
    {
        double x = plot.Left + Math.Clamp((tempC - MinTemp) / (MaxTemp - MinTemp), 0, 1) * plot.Width;
        double y = plot.Bottom - Math.Clamp(pct / 100.0, 0, 1) * plot.Height;
        return new Point(x, y);
    }

    private void OnMouseDown(object sender, MouseButtonEventArgs e)
    {
        var pos = e.GetPosition(this);
        var plot = GetPlotRect();
        double bestDist = 18;
        int best = -1;
        for (int i = 0; i < _points.Count; i++)
        {
            double d = (ToScreen(plot, _points[i].TempC, _points[i].Pct) - pos).Length;
            if (d < bestDist) { bestDist = d; best = i; }
        }
        if (best >= 0) { _dragIdx = best; CaptureMouse(); InvalidateVisual(); }
    }

    private void OnMouseMove(object sender, MouseEventArgs e)
    {
        if (_dragIdx < 0 || _dragIdx >= _points.Count) return;
        var pos = e.GetPosition(this);
        var plot = GetPlotRect();
        int temp = (int)Math.Round(MinTemp + Math.Clamp((pos.X - plot.Left) / plot.Width, 0, 1) * (MaxTemp - MinTemp));
        int pct = (int)Math.Round(Math.Clamp((plot.Bottom - pos.Y) / plot.Height, 0, 1) * 100.0);
        int minT = _dragIdx > 0 ? _points[_dragIdx - 1].TempC + 2 : (int)MinTemp;
        int maxT = _dragIdx < _points.Count - 1 ? _points[_dragIdx + 1].TempC - 2 : (int)MaxTemp;
        _points[_dragIdx].TempC = Math.Clamp(temp, minT, maxT);
        _points[_dragIdx].Pct = Math.Clamp(pct, 0, 100);
        InvalidateVisual();
    }

    private void OnMouseUp(object sender, MouseButtonEventArgs e)
    {
        if (_dragIdx >= 0)
        {
            _dragIdx = -1;
            ReleaseMouseCapture();
            InvalidateVisual();
            CurveCommitted?.Invoke(GetCurve());
        }
    }

    protected override void OnRender(DrawingContext dc)
    {
        double w = ActualWidth, h = ActualHeight;
        if (w < 80 || h < 60) return;

        double dpi = VisualTreeHelper.GetDpi(this).PixelsPerDip;
        dc.DrawRoundedRectangle(BgBrush, BorderPen, new Rect(0.5, 0.5, w - 1, h - 1), 12, 12);
        var plot = GetPlotRect();

        for (int p = 0; p <= 100; p += 25)
        {
            double y = plot.Bottom - (p / 100.0) * plot.Height;
            dc.DrawLine(GridPen, new Point(plot.Left, y), new Point(plot.Right, y));
            var txt = MakeText($"{p}%", 10, LabelBrush, dpi);
            dc.DrawText(txt, new Point(Math.Max(4, plot.Left - txt.Width - 6), y - txt.Height / 2));
        }

        for (int t = 30; t <= 90; t += 15)
        {
            double x = plot.Left + ((t - MinTemp) / (MaxTemp - MinTemp)) * plot.Width;
            dc.DrawLine(GridPen, new Point(x, plot.Top), new Point(x, plot.Bottom));
            var txt = MakeText($"{t}°C", 10, LabelBrush, dpi);
            dc.DrawText(txt, new Point(x - txt.Width / 2, plot.Bottom + 5));
        }

        if (_points.Count >= 2)
        {
            if (_maxPct < 100)
            {
                var rawGeo = new StreamGeometry();
                using (var rc = rawGeo.Open())
                {
                    var pFirst = ToScreen(plot, _points[0].TempC, _points[0].Pct);
                    rc.BeginFigure(new Point(plot.Left, pFirst.Y), false, false);
                    foreach (var pt in _points) rc.LineTo(ToScreen(plot, pt.TempC, pt.Pct), true, true);
                    var pLast = ToScreen(plot, _points[^1].TempC, _points[^1].Pct);
                    rc.LineTo(new Point(plot.Right, pLast.Y), true, true);
                }
                rawGeo.Freeze();
                dc.DrawGeometry(null, RawCurvePen, rawGeo);
            }

            var lineGeo = new StreamGeometry();
            var fillGeo = new StreamGeometry();
            using (var lc = lineGeo.Open())
            using (var fc = fillGeo.Open())
            {
                const int steps = 70;
                for (int s = 0; s <= steps; s++)
                {
                    double t = MinTemp + (MaxTemp - MinTemp) * s / steps;
                    double pEff = Math.Min(EvaluateCurve(t), _maxPct);
                    var sp = ToScreen(plot, t, pEff);
                    if (s == 0)
                    {
                        lc.BeginFigure(sp, false, false);
                        fc.BeginFigure(new Point(plot.Left, plot.Bottom), true, true);
                        fc.LineTo(sp, false, false);
                    }
                    else
                    {
                        lc.LineTo(sp, true, true);
                        fc.LineTo(sp, false, false);
                    }
                }
                fc.LineTo(new Point(plot.Right, plot.Bottom), false, false);
            }
            lineGeo.Freeze();
            fillGeo.Freeze();

            var fillBrush = new LinearGradientBrush(
                Color.FromArgb(46, 37, 99, 235),
                Color.FromArgb(4, 37, 99, 235), 90);
            fillBrush.Freeze();
            dc.DrawGeometry(fillBrush, null, fillGeo);
            dc.DrawGeometry(null, CurvePen, lineGeo);
        }

        if (_maxPct < 100)
        {
            double cy = plot.Bottom - (_maxPct / 100.0) * plot.Height;
            dc.DrawLine(CapLinePen, new Point(plot.Left, cy), new Point(plot.Right, cy));
            var capTxt = MakeText($"上限 {_maxPct}%", 10, CapTextBrush, dpi);
            dc.DrawText(capTxt, new Point(plot.Right - capTxt.Width - 4, Math.Max(plot.Top + 2, cy - capTxt.Height - 2)));
        }

        if (_liveTempC >= MinTemp && _liveTempC <= MaxTemp)
        {
            double lx = plot.Left + ((_liveTempC - MinTemp) / (MaxTemp - MinTemp)) * plot.Width;
            dc.DrawLine(LiveTempPen, new Point(lx, plot.Top), new Point(lx, plot.Bottom));
            var tTxt = MakeText($"等效 {_liveTempC:F1}°C", 10, Freeze(new SolidColorBrush(Color.FromRgb(220, 38, 38))), dpi);
            dc.DrawText(tTxt, new Point(Math.Clamp(lx + 4, plot.Left, plot.Right - tTxt.Width), plot.Top + 2));
        }

        for (int i = 0; i < _points.Count; i++)
        {
            var pt = _points[i];
            var sp = ToScreen(plot, pt.TempC, pt.Pct);
            bool active = (i == _dragIdx);
            dc.DrawEllipse(HandleFill, active ? HandleActiveStroke : HandleStroke, sp, active ? 7 : 5.5, active ? 7 : 5.5);

            var lbl = MakeText($"{pt.TempC}°/{pt.Pct}%", 9.5, BadgeBrush, dpi);
            double tx = Math.Clamp(sp.X - lbl.Width / 2, plot.Left, plot.Right - lbl.Width);
            double ty = sp.Y - lbl.Height - 8;
            if (ty < plot.Top) ty = sp.Y + 9;
            dc.DrawText(lbl, new Point(tx, ty));
        }
    }

    private static FormattedText MakeText(string text, double size, Brush brush, double dpi) =>
        new(text, CultureInfo.InvariantCulture, FlowDirection.LeftToRight, MonoFont, size, brush, dpi);

    private static T Freeze<T>(T f) where T : Freezable { f.Freeze(); return f; }
}
