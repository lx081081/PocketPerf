// SPDX-License-Identifier: GPL-3.0-only
using System.Globalization;
using System.IO;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Microsoft.Win32;
using PocketPerf.Desktop.Controls;
using PocketPerf.Desktop.Protocol;
using PocketPerf.Desktop.Services;

namespace PocketPerf.Desktop;

public partial class MainWindow : Window
{
    private const int MaxLivePoints = 300;

    private readonly AdbBridge _adb = new();
    private readonly LanDiscovery _lan = new();
    private readonly DaemonConnection _conn = new();
    private readonly SessionStore _store = new();

    private readonly List<TelemetrySample> _liveBuffer = new();
    private readonly Dictionary<string, SessionSummary> _sessionIndex = new();
    private readonly List<ClusterUiRow> _clusterRows = new();

    private RecordedSession? _compareA;
    private RecordedSession? _compareB;
    private TelemetrySample? _lastSample;
    private bool _chartPaused;
    private bool _suppressUiEvents;
    private volatile bool _closing;

    private sealed class ClusterUiRow
    {
        public required CpuClusterInfo Info;
        public required Slider MaxSlider;
        public required Slider MinSlider;
        public required TextBlock MaxText;
        public required TextBlock MinText;
        public required TextBlock LiveText;
        public required ComboBox GovCombo;
        public required CheckBox LockCheck;
        public List<CheckBox> CoreChecks = new();
    }

    public MainWindow()
    {
        InitializeComponent();
        InitCharts();
        WireEvents();
        Loaded += async (_, _) =>
        {
            LanIpBox.Text = LanDiscovery.GetSuggestedLanPrefix();
            _lan.Start();
            await RefreshUsbDevicesAsync();
            RefreshLocalSessionsList();
        };
        Closed += (_, _) =>
        {
            _closing = true;
            _lan.Dispose();
            _conn.Dispose();
        };
    }

    private void InitCharts()
    {
        FpsChart.Title = "帧率 & 帧时间实时曲线";
        FpsChart.LeftUnit = "";
        FpsChart.RightUnit = "ms";
        FpsChart.LeftMin = 0;
        FpsChart.LeftMax = 125;
        FpsChart.RightMin = 0;
        FpsChart.RightMax = 40;
        FpsChart.AutoScaleLeft = true;
        FpsChart.AutoScaleRight = true;
        FpsChart.Series.Add(new ChartSeries { Name = "FPS", Unit = "", Color = Color.FromRgb(37, 99, 235), FillArea = true });
        FpsChart.Series.Add(new ChartSeries { Name = "1% Low", Unit = "", Color = Color.FromRgb(217, 119, 6) });
        FpsChart.Series.Add(new ChartSeries { Name = "FrameTime", Unit = "ms", Color = Color.FromRgb(124, 58, 237), UseRightAxis = true });

        SysChart.Title = "整机功耗 / SoC 温度 / 负载实时曲线";
        SysChart.LeftUnit = "W";
        SysChart.RightUnit = "%";
        SysChart.LeftMin = 0;
        SysChart.LeftMax = 20;
        SysChart.RightMin = 0;
        SysChart.RightMax = 100;
        SysChart.AutoScaleLeft = true;
        SysChart.Series.Add(new ChartSeries { Name = "功耗", Unit = "W", Color = Color.FromRgb(225, 29, 72), FillArea = true });
        SysChart.Series.Add(new ChartSeries { Name = "SoC温", Unit = "°C", Color = Color.FromRgb(234, 88, 12), UseRightAxis = true });
        SysChart.Series.Add(new ChartSeries { Name = "CPU%", Unit = "%", Color = Color.FromRgb(37, 99, 235), UseRightAxis = true });
        SysChart.Series.Add(new ChartSeries { Name = "GPU%", Unit = "%", Color = Color.FromRgb(22, 163, 74), UseRightAxis = true });

        CompareFpsChart.Title = "A/B 帧率曲线对比 (FPS)";
        CompareFpsChart.LeftMin = 0;
        CompareFpsChart.LeftMax = 125;
        CompareFpsChart.AutoScaleLeft = true;

        ComparePowerChart.Title = "A/B 整机功耗曲线对比 (W)";
        ComparePowerChart.LeftUnit = "W";
        ComparePowerChart.LeftMin = 0;
        ComparePowerChart.LeftMax = 20;
        ComparePowerChart.AutoScaleLeft = true;
    }

    private void WireEvents()
    {
        _lan.DevicesChanged += list => PostUi(() =>
        {
            LanFoundList.ItemsSource = list;
        });
        _lan.StatusChanged += text => PostUi(() =>
        {
            LanScanHintText.Text = text;
        });

        _conn.TelemetryReceived += sample => PostUi(() => OnTelemetry(sample));
        _conn.StateUpdated += state => PostUi(() => ApplyDaemonStateToUi(state));
        _conn.Disconnected += reason => PostUi(() => OnDisconnected(reason));

        FanCurve.CurveCommitted += async pts =>
        {
            if (!_conn.IsConnected) return;
            _suppressUiEvents = true;
            RadFanCurve.IsChecked = true;
            _suppressUiEvents = false;
            await PushFanConfigAsync("curve", (int)FanManualSlider.Value, pts);
        };
    }

    private void PostUi(Action action)
    {
        if (_closing || Dispatcher.HasShutdownStarted || Dispatcher.HasShutdownFinished) return;
        Dispatcher.BeginInvoke(() =>
        {
            if (!_closing) action();
        });
    }

    private void SetLog(string msg) => BottomLogText.Text = $"[{DateTime.Now:HH:mm:ss}] {msg}";

    // ==================== CONNECTION ====================

    private async Task RefreshUsbDevicesAsync()
    {
        var devs = await _adb.ListDevicesAsync();
        UsbDeviceCombo.ItemsSource = devs;
        if (devs.Count > 0)
        {
            UsbDeviceCombo.SelectedIndex = 0;
            SetLog($"检测到 {devs.Count} 台 USB 掌机：{devs[0]}");
        }
        else
        {
            SetLog("未检测到 USB ADB 掌机（也可使用局域网 Wi-Fi 无线连接）");
        }
    }

    private async void BtnRefreshUsb_Click(object sender, RoutedEventArgs e) => await RefreshUsbDevicesAsync();

    private async void BtnInstallApk_Click(object sender, RoutedEventArgs e)
    {
        if (UsbDeviceCombo.SelectedItem is not AdbDeviceInfo dev)
        {
            MessageBox.Show("请先通过 USB 连接掌机并点击「刷新」。", "PocketPerf");
            return;
        }
        string? apk = AdbBridge.FindNearbyApk();
        if (string.IsNullOrEmpty(apk))
        {
            var dlg = new OpenFileDialog { Filter = "Android APK (*.apk)|*.apk", Title = "选择 PocketPerf 掌机端 APK" };
            if (dlg.ShowDialog() != true) return;
            apk = dlg.FileName;
        }
        SetLog($"正在安装 {Path.GetFileName(apk)} 到 {dev.Model}...");
        var (ok, msg) = await _adb.InstallApkAsync(dev.Serial, apk);
        SetLog(ok ? "APK 安装成功！现在可点击「USB 直连」。" : "安装失败：" + msg);
        if (!ok) MessageBox.Show(msg, "APK 安装失败", MessageBoxButton.OK, MessageBoxImage.Warning);
    }

    private async void BtnConnectUsb_Click(object sender, RoutedEventArgs e)
    {
        AdbDeviceInfo? dev = UsbDeviceCombo.SelectedItem as AdbDeviceInfo;
        if (dev == null)
        {
            await RefreshUsbDevicesAsync();
            dev = UsbDeviceCombo.SelectedItem as AdbDeviceInfo;
            if (dev == null)
            {
                MessageBox.Show("未检测到 USB 掌机，请确认已开启 USB 调试。", "PocketPerf");
                return;
            }
        }

        BtnConnectUsb.IsEnabled = false;
        SetLog($"正在通过 USB 准备守护进程并建立端口转发 ({dev.Model})...");
        try
        {
            var prep = await _adb.PrepareUsbDaemonAsync(dev.Serial, AdbBridge.DeviceDaemonPort);
            if (!prep.Ok)
            {
                SetLog(prep.Status);
                MessageBox.Show(prep.Status, "USB 启动失败", MessageBoxButton.OK, MessageBoxImage.Warning);
                return;
            }

            var (ok, err) = await _conn.ConnectAsync("127.0.0.1", AdbBridge.DeviceDaemonPort, "", "USB");
            if (!ok)
            {
                SetLog("连接失败：" + err);
                MessageBox.Show("无法连接掌机守护进程：" + err, "PocketPerf");
                return;
            }
            await OnConnectedAsync();
        }
        finally
        {
            BtnConnectUsb.IsEnabled = true;
        }
    }

    private async void BtnConnectLan_Click(object sender, RoutedEventArgs e)
    {
        var ip = LanIpBox.Text.Trim();
        var pin = LanPinBox.Text.Trim();
        if (string.IsNullOrWhiteSpace(ip))
        {
            MessageBox.Show("请输入掌机局域网 IP 地址。", "PocketPerf");
            return;
        }
        BtnConnectLan.IsEnabled = false;
        SetLog($"正在通过局域网连接 {ip}:{AdbBridge.DeviceDaemonPort}...");
        try
        {
            var (ok, err) = await _conn.ConnectAsync(ip, AdbBridge.DeviceDaemonPort, pin, "Wi-Fi");
            if (!ok)
            {
                SetLog("无线连接失败：" + err);
                MessageBox.Show("连接失败：" + err + "\n请确认掌机端已开启「局域网远程控制」且 PIN 码正确。", "PocketPerf");
                return;
            }
            await OnConnectedAsync();
        }
        finally
        {
            BtnConnectLan.IsEnabled = true;
        }
    }

    private void LanFoundList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (LanFoundList.SelectedItem is LanHandheldInfo info)
        {
            LanIpBox.Text = info.Ip;
            SetLog($"已选中局域网掌机 {info.Model} ({info.Ip})，请输入掌机屏幕显示的 6 位 PIN 点击无线连接");
        }
    }

    private async void BtnScanLan_Click(object sender, RoutedEventArgs e)
    {
        BtnScanLan.IsEnabled = false;
        try
        {
            await _lan.ScanNowAsync(includeTcpSweep: true);
        }
        finally
        {
            BtnScanLan.IsEnabled = true;
        }
    }

    private async void BtnEnableLanRemote_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        bool next = !(_conn.CurrentState?.LanEnabled ?? false);
        var resp = await _conn.SendRpcAsync(new Dictionary<string, object?>
        {
            ["type"] = "set_remote_access",
            ["lanEnabled"] = next,
            ["regeneratePin"] = false
        });
        if (resp.HasValue && resp.Value.TryGetProperty("ok", out var okEl) && okEl.GetBoolean())
        {
            SetLog(next ? "已开启掌机局域网无线控制，可拔线通过 Wi-Fi 连接" : "已关闭掌机局域网无线控制");
            if (next) _ = _lan.ScanNowAsync(includeTcpSweep: true);
        }
        else
        {
            SetLog("切换无线控制失败（仅限 USB 本地通道或掌机本机修改）");
        }
    }

    private void BtnDisconnect_Click(object sender, RoutedEventArgs e) => _conn.Disconnect(notify: true);

    private async Task OnConnectedAsync()
    {
        int rtt = await _conn.PingAsync();
        var caps = _conn.DeviceCaps;
        var st = _conn.CurrentState;

        StatusDot.Fill = new SolidColorBrush(Color.FromRgb(52, 211, 153));
        StatusText.Text = $"{_conn.TransportLabel} · {caps?.Model} · {caps?.Backend} ({rtt}ms)";
        BtnDisconnect.IsEnabled = true;
        BtnRecordToggle.IsEnabled = true;

        if (caps != null)
        {
            DeviceSideTitle.Text = $"{caps.Model} ({caps.Soc})";
            DeviceSideMeta.Text = $"Android {caps.AndroidRelease} · {caps.Backend} (uid={caps.Uid})\n控制权限: {(caps.CanControl ? "完整可调频" : "只读监控 (ADB)")}";
            BuildHardwareTuningControls(caps);
        }
        if (st != null)
        {
            ApplyDaemonStateToUi(st);
        }
        SetLog($"已连接 {caps?.Model}（{caps?.Soc}，通道 {caps?.Backend}，延迟 {rtt} ms）");
        await SyncDeviceSessionsAsync();
    }

    private void OnDisconnected(string reason)
    {
        StatusDot.Fill = new SolidColorBrush(Color.FromRgb(100, 116, 139));
        StatusText.Text = "未连接";
        BtnDisconnect.IsEnabled = false;
        BtnRecordToggle.IsEnabled = false;
        BtnEnableLanRemote.Visibility = Visibility.Collapsed;
        SetLog("已断开：" + reason);
    }

    // ==================== TELEMETRY RENDERING ====================

    private void OnTelemetry(TelemetrySample s)
    {
        _lastSample = s;

        KpiFps.Text = s.StaticScreen ? "STATIC" : $"{s.Fps:F1}";
        KpiFpsSub.Text = $"1% Low {s.Fps1Low:F1} · {s.FrameTimeMs:F1}ms · 卡顿 {s.JankCount}";

        KpiPower.Text = $"{s.Power.SystemW:F2}";
        string pwrSrc = s.Power.Source == "usb_bypass"
            ? "USB直供"
            : (s.Power.Source == "usb_charging" ? $"充+{s.Power.BatteryW:F1}W" : "电池");
        string est = s.Power.EstMinutes > 0 ? $"约 {s.Power.EstMinutes / 60}h{s.Power.EstMinutes % 60:D2}m" : pwrSrc;
        KpiPowerSub.Text = $"电量 {s.Power.CapacityPct}% · {est}";

        KpiTemp.Text = $"{s.TempsC.Soc:F1}";
        KpiTempSub.Text = $"机身 {s.TempsC.Skin:F1}°C · 电池 {s.TempsC.Battery:F1}°C";

        if (s.ThermalThrottle.Throttled)
        {
            MonitorThermalBannerText.Text = $"⚠ 系统温控介入限频：{s.ThermalThrottle.Summary}";
            MonitorThermalBanner.Visibility = Visibility.Visible;
        }
        else
        {
            MonitorThermalBanner.Visibility = Visibility.Collapsed;
        }

        KpiGpuMhz.Text = $"{s.GpuCurMhz}";
        KpiCpuGpuSub.Text = $"CPU {s.CpuTotalPct:F0}% · GPU {s.GpuLoadPct:F0}%";

        KpiFanRpm.Text = s.Fan.Rpm > 0 ? $"{s.Fan.Rpm}" : $"{s.Fan.Pct}%";
        KpiFanSub.Text = $"PWM {s.Fan.Pct}% ({s.Fan.Mode}) · RAM {s.RamUsedMb / 1024.0:F1}/{s.RamTotalMb / 1024.0:F0}G";

        MonitorFgPkg.Text = string.IsNullOrEmpty(s.FgPkg) ? "-" : s.FgPkg;
        MonitorAutoTdpStatus.Text = TranslateAutoTdpStatus(s.AutoTdpStatus);
        AutoTdpLiveBadge.Text = "状态: " + TranslateAutoTdpStatus(s.AutoTdpStatus);

        if (s.CpuClusters.Count > 0)
        {
            MonitorClusterSummary.Text = string.Join("  |  ", s.CpuClusters.Select(c =>
                c.TempC > 5.0
                    ? $"C{c.Id}: {c.CurKhz / 1000}MHz ({c.LoadPct:F0}% · {c.TempC:F0}°C)"
                    : $"C{c.Id}: {c.CurKhz / 1000}MHz ({c.LoadPct:F0}%)"));
        }

        // Update live indicators inside Tuning tab
        for (int i = 0; i < _clusterRows.Count && i < s.CpuClusters.Count; i++)
        {
            var c = s.CpuClusters[i];
            string tStr = c.TempC > 5.0 ? $" · {c.TempC:F1}°C" : "";
            _clusterRows[i].LiveText.Text = $"当前 {c.CurKhz / 1000} MHz · 负载 {c.LoadPct:F0}%{tStr}";
        }
        GpuLiveText.Text = $"当前 {s.GpuCurMhz} MHz ({s.GpuLoadPct:F0}%)";
        FanLiveRpmText.Text = s.Fan.Rpm > 0 ? $"{s.Fan.Rpm} RPM ({s.Fan.Pct}%)" : $"{s.Fan.Pct}%";
        double effFanTemp = Math.Max(s.TempsC.Soc, s.TempsC.Skin > 38.0 ? 45.0 + (s.TempsC.Skin - 38.0) * 2.5 : s.TempsC.Soc);
        FanCurve.SetLiveTemp(effFanTemp);

        // Recording button state sync
        BtnRecordToggle.Content = s.Recording ? $"■ 停止录制 ({s.RecordElapsedSec}s)" : "● 开始录制";

        if (_chartPaused) return;

        _liveBuffer.Add(s);
        if (_liveBuffer.Count > MaxLivePoints) _liveBuffer.RemoveAt(0);

        string tLabel = DateTimeOffset.FromUnixTimeMilliseconds(s.TsMs).LocalDateTime.ToString("HH:mm:ss");
        PushSeries(FpsChart.Series[0], s.Fps);
        PushSeries(FpsChart.Series[1], s.Fps1Low);
        PushSeries(FpsChart.Series[2], s.FrameTimeMs);
        PushLabel(FpsChart.XLabels, tLabel);

        PushSeries(SysChart.Series[0], s.Power.SystemW);
        PushSeries(SysChart.Series[1], s.TempsC.Soc);
        PushSeries(SysChart.Series[2], s.CpuTotalPct);
        PushSeries(SysChart.Series[3], s.GpuLoadPct);
        PushLabel(SysChart.XLabels, tLabel);

        FpsChart.Refresh();
        SysChart.Refresh();
    }

    private static void PushSeries(ChartSeries s, double val)
    {
        s.Values.Add(val);
        if (s.Values.Count > MaxLivePoints) s.Values.RemoveAt(0);
    }

    private static void PushLabel(List<string> labels, string val)
    {
        labels.Add(val);
        if (labels.Count > MaxLivePoints) labels.RemoveAt(0);
    }

    private void ChartFilter_Changed(object sender, RoutedEventArgs e)
    {
        SysChart.Series[0].Visible = ChkPower.IsChecked == true;
        SysChart.Series[1].Visible = ChkTemp.IsChecked == true;
        SysChart.Series[2].Visible = ChkCpuLoad.IsChecked == true;
        SysChart.Series[3].Visible = ChkGpuLoad.IsChecked == true;
        SysChart.Refresh();
    }

    private void BtnPauseChart_Click(object sender, RoutedEventArgs e)
    {
        _chartPaused = !_chartPaused;
        BtnPauseChart.Content = _chartPaused ? "恢复波形" : "暂停波形";
    }

    private void BtnClearChart_Click(object sender, RoutedEventArgs e)
    {
        _liveBuffer.Clear();
        foreach (var s in FpsChart.Series) s.Values.Clear();
        foreach (var s in SysChart.Series) s.Values.Clear();
        FpsChart.XLabels.Clear();
        SysChart.XLabels.Clear();
        FpsChart.Refresh();
        SysChart.Refresh();
    }

    // ==================== DYNAMIC TUNING CONTROLS ====================

    private void BuildHardwareTuningControls(DeviceCaps caps)
    {
        _suppressUiEvents = true;
        try
        {
            CpuClustersPanel.Children.Clear();
            _clusterRows.Clear();

            foreach (var ci in caps.CpuClusters)
            {
                var card = new Border { Style = (Style)FindResource("CardBorder"), Margin = new Thickness(0, 0, 0, 12) };
                var sp = new StackPanel();

                var header = new DockPanel { Margin = new Thickness(0, 0, 0, 8) };
                var title = new TextBlock { Text = $"CPU {ci.Name}", FontWeight = FontWeights.Bold, FontSize = 14 };
                var lockChk = new CheckBox { Content = "锁定防覆写" };
                DockPanel.SetDock(lockChk, Dock.Right);
                header.Children.Add(lockChk);
                header.Children.Add(title);
                sp.Children.Add(header);

                int maxIdx = Math.Max(0, ci.AvailableFreqsKhz.Count - 1);
                var (maxGrid, maxSlider, maxTxt) = CreateFreqRow("最高频率", maxIdx);
                var (minGrid, minSlider, minTxt) = CreateFreqRow("最低频率", maxIdx);
                sp.Children.Add(maxGrid);
                sp.Children.Add(minGrid);

                var footer = new DockPanel { Margin = new Thickness(0, 6, 0, 0) };
                var govLbl = new TextBlock { Text = "调度器:", Foreground = (Brush)FindResource("TextMuted"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 8, 0) };
                var govCombo = new ComboBox { Width = 135, ItemsSource = ci.AvailableGovernors };
                var liveTxt = new TextBlock { Text = "当前 -- MHz", FontFamily = new FontFamily("Consolas"), Foreground = (Brush)FindResource("AccentCyan"), VerticalAlignment = VerticalAlignment.Center };
                DockPanel.SetDock(liveTxt, Dock.Right);
                footer.Children.Add(liveTxt);
                footer.Children.Add(govLbl);
                footer.Children.Add(govCombo);
                sp.Children.Add(footer);

                // Per-core online checkboxes
                var coreWrap = new WrapPanel { Margin = new Thickness(0, 8, 0, 0) };
                coreWrap.Children.Add(new TextBlock { Text = "核心开关:", Foreground = (Brush)FindResource("TextMuted"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 8, 0) });
                var coreChecks = new List<CheckBox>();
                for (int i = 0; i < ci.Cpus.Count; i++)
                {
                    int cpuNum = ci.Cpus[i];
                    var cb = new CheckBox { Content = $"CPU{cpuNum}", IsChecked = true, IsEnabled = cpuNum != 0 && caps.CanControl, Margin = new Thickness(0, 0, 10, 0) };
                    coreChecks.Add(cb);
                    coreWrap.Children.Add(cb);
                }
                sp.Children.Add(coreWrap);

                var row = new ClusterUiRow
                {
                    Info = ci,
                    MaxSlider = maxSlider,
                    MinSlider = minSlider,
                    MaxText = maxTxt,
                    MinText = minTxt,
                    LiveText = liveTxt,
                    GovCombo = govCombo,
                    LockCheck = lockChk,
                    CoreChecks = coreChecks
                };
                _clusterRows.Add(row);

                maxSlider.IsEnabled = caps.CanControl;
                minSlider.IsEnabled = caps.CanControl;
                govCombo.IsEnabled = caps.CanControl;
                lockChk.IsEnabled = caps.CanControl;

                maxSlider.ValueChanged += (_, _) => UpdateClusterSliderLabels(row);
                minSlider.ValueChanged += (_, _) => UpdateClusterSliderLabels(row);
                maxSlider.PreviewMouseUp += async (_, _) => await CommitClusterAsync(row);
                minSlider.PreviewMouseUp += async (_, _) => await CommitClusterAsync(row);
                govCombo.SelectionChanged += async (_, _) => { if (!_suppressUiEvents) await CommitClusterAsync(row); };
                lockChk.Click += async (_, _) => await CommitClusterAsync(row);
                foreach (var cb in coreChecks) cb.Click += async (_, _) => await CommitClusterAsync(row);

                card.Child = sp;
                CpuClustersPanel.Children.Add(card);
            }

            // GPU
            GpuTitleText.Text = caps.Gpu.Available ? $"GPU 调频 · {caps.Gpu.Model}" : "GPU 调频（未检测到 KGSL）";
            int gMax = Math.Max(0, caps.Gpu.AvailableFreqsHz.Count - 1);
            GpuMaxSlider.Maximum = gMax;
            GpuMinSlider.Maximum = gMax;
            GpuMaxSlider.IsEnabled = caps.CanControl && caps.Gpu.Available;
            GpuMinSlider.IsEnabled = caps.CanControl && caps.Gpu.Available;
            GpuGovCombo.ItemsSource = caps.Gpu.AvailableGovernors;
            GpuGovCombo.IsEnabled = caps.CanControl && caps.Gpu.Available;
            ChkGpuLock.IsEnabled = caps.CanControl && caps.Gpu.Available;

            // Fan
            FanTitleText.Text = caps.Fan.Available ? $"风扇与温控曲线 · {caps.Fan.Driver}" : "风扇控制（未检测到风扇节点）";
            RadFanAuto.IsEnabled = caps.CanControl && caps.Fan.Available;
            RadFanManual.IsEnabled = caps.CanControl && caps.Fan.Available;
            RadFanCurve.IsEnabled = caps.CanControl && caps.Fan.Available;
            FanMaxCapSlider.IsEnabled = caps.CanControl && caps.Fan.Available;
            FanManualSlider.IsEnabled = caps.CanControl && caps.Fan.Available;
        }
        finally
        {
            _suppressUiEvents = false;
        }
    }

    private (Grid Grid, Slider Slider, TextBlock ValText) CreateFreqRow(string label, int maxIdx)
    {
        var g = new Grid { Margin = new Thickness(0, 4, 0, 4) };
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(72) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        g.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(82) });
        var lbl = new TextBlock { Text = label, Foreground = (Brush)FindResource("TextMuted"), VerticalAlignment = VerticalAlignment.Center };
        var sl = new Slider { Minimum = 0, Maximum = maxIdx, IsSnapToTickEnabled = true, TickFrequency = 1 };
        var val = new TextBlock { Text = "-- MHz", FontFamily = new FontFamily("Consolas"), HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Center };
        Grid.SetColumn(sl, 1);
        Grid.SetColumn(val, 2);
        g.Children.Add(lbl);
        g.Children.Add(sl);
        g.Children.Add(val);
        return (g, sl, val);
    }

    private void UpdateClusterSliderLabels(ClusterUiRow row)
    {
        var f = row.Info.AvailableFreqsKhz;
        if (f.Count == 0) return;
        int maxI = Math.Clamp((int)Math.Round(row.MaxSlider.Value), 0, f.Count - 1);
        int minI = Math.Clamp((int)Math.Round(row.MinSlider.Value), 0, f.Count - 1);
        row.MaxText.Text = $"{f[maxI] / 1000} MHz";
        row.MinText.Text = $"{f[minI] / 1000} MHz";
    }

    private void ApplyDaemonStateToUi(DaemonState st)
    {
        _suppressUiEvents = true;
        try
        {
            ChkGuard.IsChecked = st.GuardEnabled;
            GuardStatsText.Text = $"拦截: {st.OverrideCount}";
            UpdatePresetButtonsHighlight(st.ActivePreset);
            SelectComboByTag(SampleRateCombo, st.SampleIntervalMs.ToString(CultureInfo.InvariantCulture));
            RadSchedStock.IsChecked = st.SchedProfile.Equals("stock", StringComparison.OrdinalIgnoreCase);
            RadSchedPrimeBal.IsChecked = st.SchedProfile.Equals("prime_balanced", StringComparison.OrdinalIgnoreCase);
            RadSchedPrimeAggr.IsChecked = st.SchedProfile.Equals("prime_aggressive", StringComparison.OrdinalIgnoreCase);

            // Thermal Control & Cruise
            var tc = st.ThermalControl;
            ChkThermalRelax.IsChecked = tc.RelaxEnabled;
            ChkThermalCruise.IsChecked = tc.CruiseEnabled;
            ChkThermalAutoRecover.IsChecked = tc.AutoRecover;
            ThermalCruiseSocBox.Text = tc.CruiseSocTempC.ToString(CultureInfo.InvariantCulture);
            ThermalCruisePowerBox.Text = tc.CruiseMaxPowerW.ToString("0.#", CultureInfo.InvariantCulture);
            ThermalSocLimitBox.Text = tc.SafetySocTempC.ToString(CultureInfo.InvariantCulture);
            ThermalBatLimitBox.Text = tc.SafetyBatTempC.ToString(CultureInfo.InvariantCulture);
            if (tc.SafetyTripped)
            {
                ThermalStatusBadge.Background = new SolidColorBrush(Color.FromRgb(254, 226, 226));
                ThermalStatusText.Foreground = new SolidColorBrush(Color.FromRgb(220, 38, 38));
                ThermalStatusText.Text = tc.CruiseStatus == "waiting_cool"
                    ? "⚠ 触发兜底 · 降温至<80°C后自动恢复"
                    : "⚠ " + tc.SafetyMessage;
            }
            else if (tc.RelaxEnabled)
            {
                ThermalStatusBadge.Background = new SolidColorBrush(Color.FromRgb(254, 243, 199));
                ThermalStatusText.Foreground = new SolidColorBrush(Color.FromRgb(180, 83, 9));
                string cruiseTag = tc.CruiseStatus switch
                {
                    "trim_c0" => "非对称巡航 · 降C0保C1/GPU",
                    "trim_c1" => "非对称巡航 · 降C1保C0/GPU",
                    "trimming_cpu" => "非对称巡航 · 微降CPU控温",
                    "trimming_gpu" => "非对称巡航 · 微调GPU控温",
                    "recovering" => "非对称巡航 · 冷却回升中",
                    _ => tc.CruiseEnabled ? $"恒温巡航 ({tc.CruiseSocTempC}°C / {(tc.CruiseMaxPowerW > 0 ? $"{tc.CruiseMaxPowerW:0.#}W" : "不限")})" : "已放宽 · 兜底守护"
                };
                ThermalStatusText.Text = cruiseTag;
            }
            else
            {
                ThermalStatusBadge.Background = new SolidColorBrush(Color.FromRgb(231, 247, 238));
                ThermalStatusText.Foreground = new SolidColorBrush(Color.FromRgb(21, 128, 61));
                ThermalStatusText.Text = "原厂温控运行中";
            }

            // Auto-TDP (shares unified global temperature/power wall with Thermal Cruise)
            ChkAutoTdp.IsChecked = st.AutoTdp.Enabled;
            AutoTdpMaxTempBox.Text = st.AutoTdp.MaxTempC.ToString(CultureInfo.InvariantCulture);
            AutoTdpMaxPowerBox.Text = st.AutoTdp.MaxPowerW.ToString("0.#", CultureInfo.InvariantCulture);
            SelectComboByTag(AutoTdpFpsCombo, st.AutoTdp.TargetFps.ToString(CultureInfo.InvariantCulture));
            SelectComboByTag(AutoTdpAggrCombo, st.AutoTdp.Aggressiveness);

            // CPU clusters
            for (int i = 0; i < _clusterRows.Count && i < st.CpuTargets.Count; i++)
            {
                var row = _clusterRows[i];
                var t = st.CpuTargets[i];
                if (!row.MaxSlider.IsMouseCaptureWithin)
                    row.MaxSlider.Value = ClosestIndex(row.Info.AvailableFreqsKhz, t.MaxKhz);
                if (!row.MinSlider.IsMouseCaptureWithin)
                    row.MinSlider.Value = ClosestIndex(row.Info.AvailableFreqsKhz, t.MinKhz);
                UpdateClusterSliderLabels(row);
                row.GovCombo.SelectedItem = t.Governor;
                row.LockCheck.IsChecked = t.Locked;
                if (t.OnlineMask >= 0)
                {
                    for (int c = 0; c < row.CoreChecks.Count; c++)
                    {
                        row.CoreChecks[c].IsChecked = (t.OnlineMask & (1 << c)) != 0;
                    }
                }
            }

            // GPU
            var gFreqs = _conn.DeviceCaps?.Gpu.AvailableFreqsHz;
            if (gFreqs != null && gFreqs.Count > 0)
            {
                if (!GpuMaxSlider.IsMouseCaptureWithin)
                    GpuMaxSlider.Value = ClosestIndex(gFreqs, st.GpuTarget.MaxHz);
                if (!GpuMinSlider.IsMouseCaptureWithin)
                    GpuMinSlider.Value = ClosestIndex(gFreqs, st.GpuTarget.MinHz);
                UpdateGpuLabels();
                GpuGovCombo.SelectedItem = st.GpuTarget.Governor;
                ChkGpuLock.IsChecked = st.GpuTarget.Locked;
            }

            // Fan
            RadFanAuto.IsChecked = st.Fan.Mode.Equals("auto", StringComparison.OrdinalIgnoreCase);
            RadFanManual.IsChecked = st.Fan.Mode.Equals("manual", StringComparison.OrdinalIgnoreCase);
            RadFanCurve.IsChecked = st.Fan.Mode.Equals("curve", StringComparison.OrdinalIgnoreCase);
            if (!FanManualSlider.IsMouseCaptureWithin)
            {
                FanManualSlider.Value = st.Fan.ManualPct;
                FanManualValText.Text = $"{st.Fan.ManualPct}%";
            }
            int capPct = Math.Clamp(st.Fan.MaxPct <= 0 ? 100 : st.Fan.MaxPct, 20, 100);
            if (!FanMaxCapSlider.IsMouseCaptureWithin)
            {
                FanMaxCapSlider.Value = capPct;
                FanMaxCapValText.Text = capPct >= 100 ? "不限" : $"{capPct}%";
            }
            FanCurve.SetMaxPct(capPct);
            FanCurve.SetCurve(st.Fan.Curve);

            // Profiles
            ProfilesListBox.ItemsSource = st.Profiles;

            // LAN Wi-Fi remote access helper (when connected via USB loopback)
            if (_conn.TransportLabel == "USB")
            {
                BtnEnableLanRemote.Visibility = Visibility.Visible;
                BtnEnableLanRemote.Content = st.LanEnabled
                    ? $"Wi-Fi 已开 (PIN {st.LanPin}) · 点此关"
                    : "开启掌机 Wi-Fi 无线";
                if (st.LanEnabled)
                {
                    if (!string.IsNullOrWhiteSpace(st.LanIp)) LanIpBox.Text = st.LanIp;
                    if (!string.IsNullOrWhiteSpace(st.LanPin)) LanPinBox.Text = st.LanPin;
                }
            }
            else
            {
                BtnEnableLanRemote.Visibility = Visibility.Collapsed;
            }
        }
        finally
        {
            _suppressUiEvents = false;
        }
    }

    private async Task CommitClusterAsync(ClusterUiRow row)
    {
        if (_suppressUiEvents || !_conn.IsConnected || row.Info.AvailableFreqsKhz.Count == 0) return;
        var f = row.Info.AvailableFreqsKhz;
        int minK = f[Math.Clamp((int)Math.Round(row.MinSlider.Value), 0, f.Count - 1)];
        int maxK = f[Math.Clamp((int)Math.Round(row.MaxSlider.Value), 0, f.Count - 1)];
        if (minK > maxK) minK = maxK;

        int mask = 0;
        for (int i = 0; i < row.CoreChecks.Count; i++)
        {
            if (row.CoreChecks[i].IsChecked == true) mask |= (1 << i);
        }

        await _conn.SendRpcAsync(new Dictionary<string, object?>
        {
            ["type"] = "set_cpu_cluster",
            ["clusterId"] = row.Info.Id,
            ["minKhz"] = minK,
            ["maxKhz"] = maxK,
            ["governor"] = row.GovCombo.SelectedItem?.ToString() ?? "",
            ["onlineMask"] = mask,
            ["lock"] = row.LockCheck.IsChecked == true
        });
        SetLog($"已下发 CPU {row.Info.Name}: {minK / 1000}..{maxK / 1000} MHz");
    }

    private void UpdateGpuLabels()
    {
        var g = _conn.DeviceCaps?.Gpu.AvailableFreqsHz;
        if (g == null || g.Count == 0) return;
        long maxH = g[Math.Clamp((int)Math.Round(GpuMaxSlider.Value), 0, g.Count - 1)];
        long minH = g[Math.Clamp((int)Math.Round(GpuMinSlider.Value), 0, g.Count - 1)];
        GpuMaxValText.Text = $"{maxH / 1_000_000} MHz";
        GpuMinValText.Text = $"{minH / 1_000_000} MHz";
    }

    private void GpuSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e) => UpdateGpuLabels();
    private async void GpuSlider_Commit(object sender, MouseButtonEventArgs e) => await CommitGpuAsync();
    private async void GpuControl_Changed(object sender, RoutedEventArgs e) => await CommitGpuAsync();
    private async void GpuGovCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (!_suppressUiEvents) await CommitGpuAsync();
    }

    private async Task CommitGpuAsync()
    {
        var g = _conn.DeviceCaps?.Gpu.AvailableFreqsHz;
        if (_suppressUiEvents || !_conn.IsConnected || g == null || g.Count == 0) return;
        long minH = g[Math.Clamp((int)Math.Round(GpuMinSlider.Value), 0, g.Count - 1)];
        long maxH = g[Math.Clamp((int)Math.Round(GpuMaxSlider.Value), 0, g.Count - 1)];
        if (minH > maxH) minH = maxH;
        await _conn.SendRpcAsync(new Dictionary<string, object?>
        {
            ["type"] = "set_gpu",
            ["minHz"] = minH,
            ["maxHz"] = maxH,
            ["governor"] = GpuGovCombo.SelectedItem?.ToString() ?? "",
            ["lock"] = ChkGpuLock.IsChecked == true
        });
        SetLog($"已下发 GPU: {minH / 1_000_000}..{maxH / 1_000_000} MHz");
    }

    private void UpdatePresetButtonsHighlight(string activePreset)
    {
        if (PresetButtonsPanel == null) return;
        var primaryStyle = (Style)FindResource("PrimaryButton");
        var dangerStyle = (Style)FindResource("DangerButton");
        var darkStyle = (Style)FindResource("DarkButton");
        foreach (var child in PresetButtonsPanel.Children)
        {
            if (child is Button b && b.Tag is string tag)
            {
                bool active = tag.Equals(activePreset, StringComparison.OrdinalIgnoreCase);
                b.Style = active ? (tag == "max" ? dangerStyle : primaryStyle) : darkStyle;
            }
        }
    }

    private async void PresetBtn_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected || sender is not Button btn || btn.Tag is not string preset) return;
        UpdatePresetButtonsHighlight(preset);
        await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "apply_preset", ["preset"] = preset });
        SetLog($"已切换预设：{btn.Content}");
    }

    private async void ChkGuard_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "set_guard", ["enabled"] = ChkGuard.IsChecked == true });
    }

    private async void SchedProfile_Click(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents || !_conn.IsConnected) return;
        string prof = RadSchedPrimeBal.IsChecked == true ? "prime_balanced"
            : (RadSchedPrimeAggr.IsChecked == true ? "prime_aggressive" : "stock");
        await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "set_sched_profile", ["profile"] = prof });
        SetLog($"已切换 WALT 核间调度策略：{prof}");
    }

    private async void BtnApplyThermal_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        int socLim = int.TryParse(ThermalSocLimitBox.Text, out var s) ? Math.Clamp(s, 75, 98) : 95;
        int batLim = int.TryParse(ThermalBatLimitBox.Text, out var b) ? Math.Clamp(b, 40, 48) : 45;
        int cruiseSoc = int.TryParse(ThermalCruiseSocBox.Text, out var cs) ? Math.Clamp(cs, 55, Math.Min(94, socLim - 1)) : 88;
        double cruisePwr = double.TryParse(ThermalCruisePowerBox.Text, CultureInfo.InvariantCulture, out var cp) ? Math.Clamp(cp, 0, 35) : 17.5;
        bool cruiseOn = ChkThermalCruise.IsChecked == true;
        bool autoRec = ChkThermalAutoRecover.IsChecked == true;
        await _conn.SendRpcAsync(new Dictionary<string, object?>
        {
            ["type"] = "set_thermal_control",
            ["relaxEnabled"] = ChkThermalRelax.IsChecked == true,
            ["safetySocTempC"] = socLim,
            ["safetyBatTempC"] = batLim,
            ["cruiseEnabled"] = cruiseOn,
            ["cruiseSocTempC"] = cruiseSoc,
            ["cruiseMaxPowerW"] = cruisePwr,
            ["autoRecover"] = autoRec
        });
        SetLog(ChkThermalRelax.IsChecked == true
            ? $"已放宽温控墙 · 恒温巡航 {(cruiseOn ? $"{cruiseSoc}°C/{cruisePwr:0.#}W" : "关")} · 兜底 {socLim}°C/{batLim}°C"
            : "已恢复原厂系统温控");
    }

    private async void BtnQuickThermalRelax_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        ChkThermalRelax.IsChecked = true;
        ChkThermalCruise.IsChecked = true;
        ChkThermalAutoRecover.IsChecked = true;
        await _conn.SendRpcAsync(new Dictionary<string, object?>
        {
            ["type"] = "set_thermal_control",
            ["relaxEnabled"] = true,
            ["safetySocTempC"] = 95,
            ["safetyBatTempC"] = 45,
            ["cruiseEnabled"] = true,
            ["cruiseSocTempC"] = 88,
            ["cruiseMaxPowerW"] = 17.5,
            ["autoRecover"] = true
        });
        SetLog("已一键放宽温控墙并开启恒温巡航（88°C / 17.5W，95°C 兜底自动恢复）");
    }

    private async void BtnQuickFanMax_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        await PushFanConfigAsync("manual", 100, FanCurve.GetCurve());
    }

    private async void BtnApplyAutoTdp_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        int targetFps = int.TryParse((AutoTdpFpsCombo.SelectedItem as ComboBoxItem)?.Tag?.ToString(), out var f) ? f : 60;
        string aggr = (AutoTdpAggrCombo.SelectedItem as ComboBoxItem)?.Tag?.ToString() ?? "balanced";
        int maxTemp = int.TryParse(AutoTdpMaxTempBox.Text, out var mt) ? Math.Clamp(mt, 55, 94) : 88;
        double maxPwr = double.TryParse(AutoTdpMaxPowerBox.Text, CultureInfo.InvariantCulture, out var mp) ? Math.Clamp(mp, 0, 35) : 0;

        await _conn.SendRpcAsync(new Dictionary<string, object?>
        {
            ["type"] = "set_auto_tdp",
            ["enabled"] = ChkAutoTdp.IsChecked == true,
            ["targetFps"] = targetFps,
            ["aggressiveness"] = aggr,
            ["maxTempC"] = maxTemp,
            ["maxPowerW"] = maxPwr
        });
        string pwrStr = maxPwr > 0 ? $"{maxPwr:0.#}W" : "不限";
        SetLog(ChkAutoTdp.IsChecked == true
            ? $"Auto-TDP 已开启：目标 {targetFps} FPS ({aggr}) · 全局上限 {maxTemp}°C/{pwrStr}"
            : $"Auto-TDP 已关闭 · 全局上限已同步为 {maxTemp}°C/{pwrStr}");
    }

    // ==================== FAN CONTROL ====================

    private async void FanMode_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressUiEvents || !_conn.IsConnected) return;
        string mode = RadFanManual.IsChecked == true ? "manual" : (RadFanCurve.IsChecked == true ? "curve" : "auto");
        await PushFanConfigAsync(mode, (int)Math.Round(FanManualSlider.Value), FanCurve.GetCurve());
    }

    private void FanMaxCapSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        int cap = Math.Clamp((int)Math.Round(e.NewValue), 20, 100);
        if (FanMaxCapValText != null) FanMaxCapValText.Text = cap >= 100 ? "不限" : $"{cap}%";
        FanCurve?.SetMaxPct(cap);
    }

    private async void FanMaxCapSlider_Commit(object sender, MouseButtonEventArgs e)
    {
        if (!_conn.IsConnected) return;
        string mode = RadFanManual.IsChecked == true ? "manual" : (RadFanCurve.IsChecked == true ? "curve" : "auto");
        await PushFanConfigAsync(mode, (int)Math.Round(FanManualSlider.Value), FanCurve.GetCurve());
    }

    private void FanManualSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (FanManualValText != null) FanManualValText.Text = $"{(int)Math.Round(e.NewValue)}%";
    }

    private async void FanManualSlider_Commit(object sender, MouseButtonEventArgs e)
    {
        if (!_conn.IsConnected) return;
        _suppressUiEvents = true;
        RadFanManual.IsChecked = true;
        _suppressUiEvents = false;
        await PushFanConfigAsync("manual", (int)Math.Round(FanManualSlider.Value), FanCurve.GetCurve());
    }

    private async void FanCurvePresetQuiet_Click(object sender, RoutedEventArgs e)
    {
        var pts = new List<FanPoint> { new() { TempC = 48, Pct = 0 }, new() { TempC = 58, Pct = 16 }, new() { TempC = 68, Pct = 28 }, new() { TempC = 78, Pct = 42 }, new() { TempC = 88, Pct = 58 } };
        FanCurve.SetCurve(pts);
        RadFanCurve.IsChecked = true;
        await PushFanConfigAsync("curve", (int)FanManualSlider.Value, pts);
    }

    private async void FanCurvePresetBalanced_Click(object sender, RoutedEventArgs e)
    {
        var pts = new List<FanPoint> { new() { TempC = 44, Pct = 0 }, new() { TempC = 55, Pct = 22 }, new() { TempC = 66, Pct = 38 }, new() { TempC = 76, Pct = 55 }, new() { TempC = 86, Pct = 74 } };
        FanCurve.SetCurve(pts);
        RadFanCurve.IsChecked = true;
        await PushFanConfigAsync("curve", (int)FanManualSlider.Value, pts);
    }

    private async void FanCurvePresetPerf_Click(object sender, RoutedEventArgs e)
    {
        var pts = new List<FanPoint> { new() { TempC = 42, Pct = 12 }, new() { TempC = 52, Pct = 32 }, new() { TempC = 64, Pct = 52 }, new() { TempC = 74, Pct = 72 }, new() { TempC = 84, Pct = 92 } };
        FanCurve.SetCurve(pts);
        RadFanCurve.IsChecked = true;
        await PushFanConfigAsync("curve", (int)FanManualSlider.Value, pts);
    }

    private async Task PushFanConfigAsync(string mode, int manualPct, List<FanPoint> curve)
    {
        if (!_conn.IsConnected) return;
        int maxPct = Math.Clamp((int)Math.Round(FanMaxCapSlider.Value), 20, 100);
        await _conn.SendRpcAsync(new Dictionary<string, object?>
        {
            ["type"] = "set_fan",
            ["mode"] = mode,
            ["manualPct"] = manualPct,
            ["maxPct"] = maxPct,
            ["curve"] = curve.Select(p => new Dictionary<string, object> { ["tempC"] = p.TempC, ["pct"] = p.Pct }).ToList()
        });
        string capNote = maxPct < 100 ? $" · 上限 {maxPct}%" : "";
        SetLog($"已下发风扇模式：{mode}" + (mode == "manual" ? $" ({manualPct}%)" : "") + capNote);
    }

    private async void SampleRateCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressUiEvents || !_conn.IsConnected || SampleRateCombo.SelectedItem is not ComboBoxItem item) return;
        if (int.TryParse(item.Tag?.ToString(), out int ms))
        {
            await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "set_sample_rate", ["intervalMs"] = ms });
        }
    }

    // ==================== PER-APP PROFILES ====================

    private void BtnFillFgPkg_Click(object sender, RoutedEventArgs e)
    {
        if (_lastSample != null && !string.IsNullOrEmpty(_lastSample.FgPkg))
        {
            ProfilePkgBox.Text = _lastSample.FgPkg;
            var dot = _lastSample.FgPkg.LastIndexOf('.');
            ProfileLabelBox.Text = dot >= 0 ? _lastSample.FgPkg[(dot + 1)..] : _lastSample.FgPkg;
        }
    }

    private async void BtnLoadPackages_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        SetLog("正在获取掌机已安装应用列表...");
        var resp = await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "list_packages" });
        if (resp != null && resp.Value.TryGetProperty("packages", out var pkEl))
        {
            var list = JsonSerializer.Deserialize<List<PackageItem>>(pkEl.GetRawText()) ?? new();
            InstalledPkgCombo.ItemsSource = list;
            if (list.Count > 0) InstalledPkgCombo.SelectedIndex = 0;
            SetLog($"已加载 {list.Count} 个第三方应用/游戏");
        }
    }

    private void InstalledPkgCombo_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (InstalledPkgCombo.SelectedItem is PackageItem p)
        {
            ProfilePkgBox.Text = p.Pkg;
            ProfileLabelBox.Text = p.Label.Split('(')[0].Trim();
        }
    }

    private async void BtnSaveProfile_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        var pkg = ProfilePkgBox.Text.Trim();
        if (string.IsNullOrEmpty(pkg))
        {
            MessageBox.Show("请先填写或选择应用包名。", "PocketPerf");
            return;
        }
        var label = string.IsNullOrWhiteSpace(ProfileLabelBox.Text) ? pkg : ProfileLabelBox.Text.Trim();
        var preset = (ProfilePresetCombo.SelectedItem as ComboBoxItem)?.Tag?.ToString() ?? "custom";
        int targetFps = int.TryParse((ProfileFpsCombo.SelectedItem as ComboBoxItem)?.Tag?.ToString(), out var tf) ? tf : 0;

        var payload = new Dictionary<string, object?>
        {
            ["type"] = "save_profile",
            ["pkg"] = pkg,
            ["label"] = label,
            ["preset"] = preset
        };
        if (preset != "custom")
        {
            payload["fan"] = new Dictionary<string, object?> { ["mode"] = "inherit" };
            payload["autoTdp"] = new Dictionary<string, object?>
            {
                ["enabled"] = targetFps > 0,
                ["targetFps"] = targetFps > 0 ? targetFps : 60,
                ["aggressiveness"] = "balanced"
            };
        }
        await _conn.SendRpcAsync(payload);
        SetLog($"已为 [{label}] 保存专属方案（档位：{preset}" + (targetFps > 0 ? $" · 稳帧 {targetFps}FPS" : "") + "）");
    }

    private void ProfilesListBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (ProfilesListBox.SelectedItem is AppProfile ap)
        {
            ProfilePkgBox.Text = ap.Pkg;
            ProfileLabelBox.Text = ap.Label;
            SelectComboByTag(ProfilePresetCombo, string.IsNullOrWhiteSpace(ap.Preset) ? "custom" : ap.Preset);
            SelectComboByTag(ProfileFpsCombo, ap.AutoTdp.Enabled ? ap.AutoTdp.TargetFps.ToString(CultureInfo.InvariantCulture) : "0");
        }
    }

    private async void BtnApplyProfile_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected || ProfilesListBox.SelectedItem is not AppProfile ap) return;
        await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "apply_profile", ["pkg"] = ap.Pkg });
        SetLog($"已立即试运行方案：{ap.Label}");
    }

    private async void BtnDeleteProfile_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected || ProfilesListBox.SelectedItem is not AppProfile ap) return;
        await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "delete_profile", ["pkg"] = ap.Pkg });
        SetLog($"已删除配置：{ap.Label}");
    }

    // ==================== RECORDING & SESSIONS A/B ====================

    private async void BtnRecordToggle_Click(object sender, RoutedEventArgs e)
    {
        if (!_conn.IsConnected) return;
        bool isRec = _lastSample?.Recording == true;
        if (!isRec)
        {
            await _conn.SendRpcAsync(new Dictionary<string, object?>
            {
                ["type"] = "start_record",
                ["label"] = RecordLabelBox.Text.Trim()
            });
            SetLog("已开始性能录制...");
        }
        else
        {
            var resp = await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "stop_record" });
            SetLog("录制已停止，正在同步记录...");
            await SyncDeviceSessionsAsync();
            if (resp != null && resp.Value.TryGetProperty("summary", out var sumEl))
            {
                var s = JsonSerializer.Deserialize<SessionSummary>(sumEl.GetRawText());
                if (s != null)
                {
                    var full = await FetchSessionFullAsync(s.Id);
                    if (full != null)
                    {
                        _compareA = full;
                        RenderComparison();
                    }
                }
            }
        }
    }

    private async void BtnSyncSessions_Click(object sender, RoutedEventArgs e) => await SyncDeviceSessionsAsync();

    private void RefreshLocalSessionsList()
    {
        _sessionIndex.Clear();
        foreach (var s in _store.ListLocalSummaries()) _sessionIndex[s.Id] = s;
        SessionsListBox.ItemsSource = _sessionIndex.Values.OrderByDescending(x => x.StartedAtMs).ToList();
    }

    private async Task SyncDeviceSessionsAsync()
    {
        RefreshLocalSessionsList();
        if (!_conn.IsConnected) return;
        var resp = await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "list_sessions" });
        if (resp != null && resp.Value.TryGetProperty("sessions", out var arr))
        {
            var remote = JsonSerializer.Deserialize<List<SessionSummary>>(arr.GetRawText()) ?? new();
            foreach (var s in remote) _sessionIndex[s.Id] = s;
            SessionsListBox.ItemsSource = _sessionIndex.Values.OrderByDescending(x => x.StartedAtMs).ToList();
            SetLog($"已同步 {remote.Count} 条掌机端录制记录");
        }
    }

    private async Task<RecordedSession?> FetchSessionFullAsync(string id)
    {
        var local = _store.LoadLocal(id);
        if (local != null && local.Samples.Count > 0) return local;
        if (!_conn.IsConnected) return null;

        var resp = await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "get_session", ["sessionId"] = id }, TimeSpan.FromSeconds(15));
        if (resp == null || !resp.Value.TryGetProperty("samples", out var sampEl)) return null;

        var rec = new RecordedSession
        {
            Summary = resp.Value.TryGetProperty("summary", out var sumEl)
                ? (JsonSerializer.Deserialize<SessionSummary>(sumEl.GetRawText()) ?? new SessionSummary { Id = id })
                : (_sessionIndex.TryGetValue(id, out var cached) ? cached : new SessionSummary { Id = id }),
            Samples = JsonSerializer.Deserialize<List<TelemetrySample>>(sampEl.GetRawText()) ?? new()
        };
        _store.SaveLocal(rec);
        return rec;
    }

    private async void BtnLoadSessionA_Click(object sender, RoutedEventArgs e)
    {
        if (SessionsListBox.SelectedItem is not SessionSummary sum) return;
        _compareA = await FetchSessionFullAsync(sum.Id);
        RenderComparison();
    }

    private async void BtnLoadSessionB_Click(object sender, RoutedEventArgs e)
    {
        if (SessionsListBox.SelectedItem is not SessionSummary sum) return;
        _compareB = await FetchSessionFullAsync(sum.Id);
        RenderComparison();
    }

    private void BtnClearB_Click(object sender, RoutedEventArgs e)
    {
        _compareB = null;
        RenderComparison();
    }

    private async void BtnDeleteSession_Click(object sender, RoutedEventArgs e)
    {
        if (SessionsListBox.SelectedItem is not SessionSummary sum) return;
        _store.DeleteLocal(sum.Id);
        if (_conn.IsConnected)
        {
            await _conn.SendRpcAsync(new Dictionary<string, object?> { ["type"] = "delete_session", ["sessionId"] = sum.Id });
        }
        await SyncDeviceSessionsAsync();
    }

    private void RenderComparison()
    {
        CompareFpsChart.Series.Clear();
        CompareFpsChart.XLabels.Clear();
        ComparePowerChart.Series.Clear();
        ComparePowerChart.XLabels.Clear();

        if (_compareA == null)
        {
            CompareTitleText.Text = "请选择一条记录设为 A（可选第二条设为 B 进行 A/B 对比）";
            CompareMetricsText.Text = "";
            CompareFpsChart.Refresh();
            ComparePowerChart.Refresh();
            return;
        }

        var a = _compareA.Summary;
        if (_compareB == null)
        {
            CompareTitleText.Text = $"[A] {a.Label}  ·  {a.DeviceModel}  ({a.DurationSec}s)";
            CompareMetricsText.Text = $"平均 {a.AvgFps:F1} FPS  |  1% Low {a.Fps1Low:F1}  |  功耗 {a.AvgPowerW:F2} W  |  能效 {a.FpsPerWatt:F2} FPS/W  |  峰值 {a.PeakSocTempC:F1}°C  |  卡顿 {a.JankRatePct:F2}%";
        }
        else
        {
            var b = _compareB.Summary;
            CompareTitleText.Text = $"[A] {a.Label}   vs   [B] {b.Label}";
            CompareMetricsText.Text =
                $"FPS: {a.AvgFps:F1} → {b.AvgFps:F1} ({b.AvgFps - a.AvgFps:+0.0;-0.0})   |   "
                + $"1%Low: {a.Fps1Low:F1} → {b.Fps1Low:F1}   |   "
                + $"功耗: {a.AvgPowerW:F2}W → {b.AvgPowerW:F2}W ({b.AvgPowerW - a.AvgPowerW:+0.00;-0.00}W)   |   "
                + $"能效: {a.FpsPerWatt:F2} → {b.FpsPerWatt:F2} FPS/W";
        }

        CompareFpsChart.Series.Add(new ChartSeries
        {
            Name = $"[A] {a.Label}",
            Color = Color.FromRgb(37, 99, 235),
            FillArea = _compareB == null,
            Values = _compareA.Samples.Select(x => x.Fps).ToList()
        });
        ComparePowerChart.Series.Add(new ChartSeries
        {
            Name = $"[A] 功耗",
            Unit = "W",
            Color = Color.FromRgb(225, 29, 72),
            FillArea = _compareB == null,
            Values = _compareA.Samples.Select(x => x.Power.SystemW).ToList()
        });

        int maxN = _compareA.Samples.Count;
        if (_compareB != null)
        {
            var b = _compareB.Summary;
            CompareFpsChart.Series.Add(new ChartSeries
            {
                Name = $"[B] {b.Label}",
                Color = Color.FromRgb(217, 119, 6),
                Dashed = true,
                Values = _compareB.Samples.Select(x => x.Fps).ToList()
            });
            ComparePowerChart.Series.Add(new ChartSeries
            {
                Name = $"[B] 功耗",
                Unit = "W",
                Color = Color.FromRgb(22, 163, 74),
                Dashed = true,
                Values = _compareB.Samples.Select(x => x.Power.SystemW).ToList()
            });
            maxN = Math.Max(maxN, _compareB.Samples.Count);
        }

        for (int i = 0; i < maxN; i++)
        {
            string lbl = $"{i * 0.5:F0}s";
            CompareFpsChart.XLabels.Add(lbl);
            ComparePowerChart.XLabels.Add(lbl);
        }
        CompareFpsChart.Refresh();
        ComparePowerChart.Refresh();
    }

    private void BtnExportCsv_Click(object sender, RoutedEventArgs e)
    {
        if (_compareA == null) { MessageBox.Show("请先选择并加载记录 A。", "PocketPerf"); return; }
        var dlg = new SaveFileDialog { Filter = "CSV 文件 (*.csv)|*.csv", FileName = $"PocketPerf_{_compareA.Summary.Id}.csv" };
        if (dlg.ShowDialog() == true)
        {
            SessionStore.ExportCsv(_compareA, dlg.FileName);
            SetLog("已导出 CSV：" + dlg.FileName);
        }
    }

    private void BtnExportPng_Click(object sender, RoutedEventArgs e)
    {
        if (_compareA == null) { MessageBox.Show("请先选择并加载记录 A。", "PocketPerf"); return; }
        var dlg = new SaveFileDialog { Filter = "PNG 评测报告 (*.png)|*.png", FileName = $"PocketPerf_Report_{_compareA.Summary.Id}.png" };
        if (dlg.ShowDialog() == true)
        {
            ReportRenderer.RenderPng(_compareA, _compareB, dlg.FileName);
            SetLog("已导出高清 PNG 报告：" + dlg.FileName);
        }
    }

    // ==================== NAVIGATION & HELPERS ====================

    private void Nav_Checked(object sender, RoutedEventArgs e)
    {
        if (PageMonitor == null) return;
        PageMonitor.Visibility = NavMonitor.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PageTuning.Visibility = NavTuning.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PageProfiles.Visibility = NavProfiles.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
        PageSessions.Visibility = NavSessions.IsChecked == true ? Visibility.Visible : Visibility.Collapsed;
    }

    private void TuningSubTab_Click(object sender, RoutedEventArgs e)
    {
        if (sender is not Button btn || btn.Tag is not string tagStr) return;
        int idx = int.TryParse(tagStr, out var i) ? i : 0;
        TuningSubPresetThermal.Visibility = idx == 0 ? Visibility.Visible : Visibility.Collapsed;
        TuningSubFanTdp.Visibility = idx == 1 ? Visibility.Visible : Visibility.Collapsed;
        TuningSubCpuGpu.Visibility = idx == 2 ? Visibility.Visible : Visibility.Collapsed;

        var primaryStyle = (Style)FindResource("PrimaryButton");
        var darkStyle = (Style)FindResource("DarkButton");
        BtnTuningSub0.Style = idx == 0 ? primaryStyle : darkStyle;
        BtnTuningSub1.Style = idx == 1 ? primaryStyle : darkStyle;
        BtnTuningSub2.Style = idx == 2 ? primaryStyle : darkStyle;
    }

    private static int ClosestIndex(List<int> list, int val)
    {
        if (list.Count == 0) return 0;
        int best = 0, diff = int.MaxValue;
        for (int i = 0; i < list.Count; i++)
        {
            int d = Math.Abs(list[i] - val);
            if (d < diff) { diff = d; best = i; }
        }
        return best;
    }

    private static int ClosestIndex(List<long> list, long val)
    {
        if (list.Count == 0) return 0;
        int best = 0; long diff = long.MaxValue;
        for (int i = 0; i < list.Count; i++)
        {
            long d = Math.Abs(list[i] - val);
            if (d < diff) { diff = d; best = i; }
        }
        return best;
    }

    private static void SelectComboByTag(ComboBox combo, string tag)
    {
        foreach (var item in combo.Items)
        {
            if (item is ComboBoxItem cbi && string.Equals(cbi.Tag?.ToString(), tag, StringComparison.OrdinalIgnoreCase))
            {
                combo.SelectedItem = cbi;
                return;
            }
        }
    }

    private static string TranslateAutoTdpStatus(string code) => code switch
    {
        "off" => "关闭",
        "idle_static" => "静止保护 (保持)",
        "boost_gpu" => "GPU 瓶颈 · 快速提频",
        "boost_cpu" => "CPU 瓶颈 · 快速提频",
        "boost_cpu_assist" => "GPU 满频 · 提 CPU 喂帧",
        "boost_gpu_assist" => "CPU 满频 · 提 GPU 辅助",
        "boost_both" => "双域提频防掉帧",
        "maxed_ceiling" => "已达硬件满血上限",
        "stable_hold" => "稳帧保持",
        "stable_trim" => "余量降频省电中",
        "stable_floor" => "已达低功耗下限",
        "thermal_cap" => "温控软限频保护",
        "power_cap" => "功耗软上限保护",
        "readonly" => "只读监控模式",
        _ => code
    };
}
