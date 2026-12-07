# PocketPerf · 掌机性能台

[![Version](https://img.shields.io/badge/version-v0.0.3--alpha-orange.svg)](#)
[![Status](https://img.shields.io/badge/status-%E6%97%A9%E6%9C%9F%E6%B5%8B%E8%AF%95%E7%89%88-yellow.svg)](#)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-12--16%20(API%2031--35)-3DDC84.svg)](#)
[![Windows](https://img.shields.io/badge/Windows-.NET%209%20WPF-512BD4.svg)](#)

> [!WARNING]
> **早期测试版提示（`v0.0.3` Early Preview / Alpha）**
> 本项目目前处于 **v0.0.3 早期测试阶段**，仅在 **KONKR Pocket FIT Elite（Fit 8E / SM8750P）** 上完成了较完整的实机联调与验证，其余机型与极端场景仍在持续适配与完善中。界面交互、配置文件格式与调频策略在后续版本中可能会发生不兼容变更。**请务必先阅读下方[免责声明](#免责声明disclaimer)后再下载、编译或使用！**

**PocketPerf（掌机性能台）** 是一款专为安卓性能掌机打造的**开源、轻量、双端协同**性能调频与实时监控套件（灵感参考 Scene 的帧率/功耗监测评测与 PULSE 的免 Root 调频理念），支持**掌机端独立控制**与 **Windows 原生电脑控制台远程协同**。

---

## 免责声明（Disclaimer）

> [!CAUTION]
> **使用本软件前请仔细阅读以下条款。下载、编译、安装或运行本软件即视为您已充分理解并自愿承担全部风险：**

1. **早期测试版本风险**：当前发布版本为 `v0.0.3` 早期测试版（Alpha），可能存在尚未发现的程序缺陷、异常闪退、设备卡顿重启或特定机型参数恢复不完全等问题，不建议用于生产环境或对稳定性有严格要求的场景。
2. **硬件、温控与电池安全风险**：本软件涉及修改 CPU/GPU 频率上下限、内核调度器、散热风扇 PWM 转速及温控策略（包括“防发热突然掉帧 / Thermal Relax”等选项）。不当的参数配置、过高的功耗/温度上限，或在散热口被遮挡、高温环境、边充边玩重负载场景下长期运行，可能导致**设备显著过热、烫伤风险、电池老化加速、系统不稳定甚至硬件永久损坏**。
3. **高权限操作风险**：本软件需通过设备厂商内置特权通道（如 `/product/bin/xsu`、`PServerBinder`）或 Root（`su`）直接读写 Linux 内核 `sysfs` / `/proc` 节点。请仅使用您自行从源码构建或经核验的安装包；开启局域网 Wi-Fi 远程控制时，请仅在可信家庭/个人局域网中使用，并妥善保管 6 位配对码。
4. **游戏反作弊与账号风控风险**：部分在线网络游戏及反作弊系统可能会检测设备的 Root 状态、特权后台服务、ADB 调试或悬浮窗权限。**本软件不包含任何游戏修改、内存注入或绕过反作弊功能**，但因设备权限环境或使用本软件监控/调频而引发的任何账号警告、限制登录或封禁等后果，均由用户自行承担。
5. **保修与无担保声明（GPL-3.0）**：本软件依据 [GNU General Public License v3.0](LICENSE) 开源协议按**“现状（AS IS）”**提供，不提供任何明示或暗示的担保（包括但不限于适销性、特定用途适用性及无故障运行）。在适用法律允许的最大范围内，项目作者与贡献者不对因使用或无法使用本软件造成的任何直接、间接、附带或衍生损失（包括但不限于硬件损毁、数据丢失、账号异常或厂商保修失效）承担任何责任。

---

## 快速开始

### 1. 掌机端（独立使用，推荐先从这里上手）
1. 从 GitHub Releases 下载或自行编译 `PocketPerf-v0.0.3.apk` 并安装到掌机。
2. 打开 **PocketPerf 掌机性能台**，等待顶部状态胶囊变为绿灯（例如 `Pocket FIT Elite · 免Root已就绪`），首页即可查看实时帧率、功耗、温度、显卡频率与风扇转速。
3. 切到 **「性能模式」**，直接点选一键场景预设（新手推荐 **长玩推荐 ★** 或 **高帧性能**），散热风扇与防掉帧保护会自动配好；需要细调风扇曲线、全局温控墙或单簇频点时，切到顶部 **`散热风扇 / 温控调度 / 芯片微调`** 子标签即可，普通玩家可直接跳过。
4. 如需边玩边看数据或随时切模式，点右上角 **「开启悬浮窗」** 授予悬浮窗权限；游戏中轻点悬浮窗即可展开快捷调频抽屉。
5. 需要按游戏自动切换方案时，在 **「游戏配置」** 左侧点选游戏图标，在右侧直接选定性能档位、稳帧目标、风扇策略与温控墙，点击 **「保存专属方案」**（或 **「保存并立即试运行」**）即可；切出游戏时会自动恢复全局配置。

| 实时状态监控 | 一键性能模式（新手友好） |
| :---: | :---: |
| ![掌机端实时状态监控](docs/screenshots/handheld_monitor.png) | ![掌机端一键性能模式](docs/screenshots/handheld_modes.png) |
| **智能稳帧省电（Auto-TDP）** | **游戏内悬浮窗 OSD 与快捷调频抽屉** |
| ![掌机端智能稳帧](docs/screenshots/handheld_smart_fps.png) | ![掌机端悬浮窗快捷抽屉](docs/screenshots/handheld_osd.png) |

### 2. 电脑端（Windows 原生控制台，可选）
1. 需 Windows 10/11（64 位）并安装 [.NET 9 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/9.0)，运行 `PocketPerf.exe`。
2. **USB 有线直连**：掌机开启 USB 调试并连接电脑 → 点击顶部 **「USB 直连」**（若掌机尚未安装 APK，可直接点 **「装 APK」** 自动推送安装）。
3. **局域网 Wi-Fi 无线连接**：在掌机端进入 **「电脑控制」** → 打开 **「允许 Wi-Fi 无线连接」** → 电脑端左下角自动发现掌机后，填入 6 位配对码点击 **「无线连接」**。

![Windows 桌面控制台 v0.0.3](docs/screenshots/desktop_console.png)

---

## 核心特性

### 1. 掌机端独立控制（Android APK，零第三方依赖）
- **零上下滑动的多层级掌机界面**：全部页面针对横屏掌机一屏展示设计，彻底取消垂直滚动；「性能模式」按 **`一键模式 / 散热风扇 / 温控调度 / 芯片微调`** 分层切换（芯片微调再按各 CPU 簇与 GPU 独立分标签），「游戏配置」与「游戏选择器」采用分页翻页，触控与手柄操作都清爽顺手。
- **小白友好的一键性能模式与静音风扇系统**：以直观场景命名（`省电静音` / `均衡续航` / `长玩推荐 ★` / `模拟器专调` / `高帧性能` / `极速满血` / `恢复原厂`），选中即显示中文场景建议；内置三档安静标定风扇曲线（`安静优先` / `均衡散热` / `强力降温`）、左右同屏可触摸拖拽的**自定义风扇曲线编辑器**，以及全局**风扇最高转速上限（20–100%）**。
- **游戏内悬浮窗 OSD & 快捷抽屉**：支持 **极简横条 / 详细监控 / 实时折线** 三种样式自由切换与拖拽（详细模式按 **超大核 → 性能核 → GPU** 直观排列），点击悬浮窗即可在游戏内随时切模式、调风扇、微调 GPU 上限或开/关稳帧，无需切出游戏。
- **真实帧率与能效监控**：兼容 Android 12–16 `SurfaceFlinger (BLAST)` 与 Android 16 Vulkan `NativeActivity` 渲染图层（如 3DMark），实时采集真实 FPS、**1% Low 帧率**、FrameTime、PerfDog 标准卡顿/严重卡顿计数、电池/整机功耗（W）、剩余续航估算与多传感器温度。
- **智能稳帧（Auto-TDP）与全局统一温控/功耗墙**：
  - **全局唯一温度墙与功耗上限（55–94 °C / 0–35 W）**：将「温控调度（恒温巡航）」与「智能稳帧（Auto-TDP）」合并为同一套全局上限，在任意页面调整或切换性能预设均实时双向同步，杜绝双温控墙冲突。
  - **Auto-TDP 非对称帧率闭环**：以当前所选性能模式的 CPU/GPU 频点作为频率天花板，掉帧时定向拉升瓶颈核心，帧率充裕时缓慢降频降耗，内置静止画面防误调保护。
  - **边际能效巡航（Marginal Cruise）**：基于实测 CMOS 二次功耗曲线与 EMA 负载平滑，优先裁剪高电压悬崖低负载簇，配合 2 秒 GPU 降频热稳定冷静期与 `gpuLoad` 瓶颈门控，避免“满载 GPU 被误砍”或锯齿拉锯。
- **分游戏自动配置（左右分栏可视化配置台）**：内置带真实应用图标的 2×3 分页游戏库（支持「全部游戏 / 已配置」筛选与手动输入包名），右侧同屏直选性能预设、稳帧目标、风扇策略与温控/功耗墙，支持「保存并立即试运行」，退出游戏后自动还原完整全局快照（脱离电脑亦可独立运行）。

### 2. 电脑端原生控制台（Windows C# WPF `.NET 9`，零外部 NuGet 依赖）
- **零滚动多层级桌面控制台**：调频页按 **`预设与温控 / 风扇与 Auto-TDP / CPU & GPU 调频`** 三标签一屏直达，同步支持**风扇转速上限（20–100%）**与**全局统一温控/功耗墙**双向联动。
- **USB 有线一键直连**：自动检测已连接的 ADB 设备、拉起守护进程并建立 `adb forward` 端口转发（支持直接从电脑端推送安装掌机 APK）。
- **局域网 Wi-Fi 无线控制**：支持 UDP 局域网自动发现掌机 + **6 位动态配对 PIN**（常量时间校验 + 连续 5 次输错锁定 15 秒防暴力破解），无数据线也能在电脑大屏实时调参和看曲线。
- **大屏波形与评测报告导出**：硬件加速多通道实时曲线、可拖拽风扇温控曲线编辑器，支持导出 **CSV 原始数据**、**高清 PNG 单次评测图** 以及 **A/B 双次测试对比报告**。

### 3. 单一常驻内核引擎与多重安全保护
- **极低开销与防冻结高可用架构**：仅在启动时通过特权通道拉起一次 `app_process` 守护进程（`DaemonMain`），后续所有监控与调频在进程内直连 `sysfs` / `/proc`；内置每客户端非阻塞有界发送队列与独立写线程，可彻底隔绝 Android 16 后台进程冻结（Cached Apps Freezer）导致的阻塞卡死，同时自动识别内核 `PM_QOS` 最低频避免防篡改误报风暴。
- **`boot_id` 冷启动原厂基准快照**：每次开机首次运行自动备份原厂频率与温控参数，确保「恢复原厂」准确可靠。
- **守护进程退出自动复位**：服务停止时自动恢复系统温控、风扇控制权与默认调度策略。
- **硬件温度安全兜底**：电池、机身或 SoC 温度触发安全阈值时强制接管降载保护。

---

## 设备兼容性（v0.0.3 测试状态）

| 设备 / 环境 | 权限通道 | 测试状态 | 支持能力 |
| :--- | :--- | :--- | :--- |
| **KONKR Pocket FIT Elite（Fit 8E / SM8750P）** | `/product/bin/xsu` | **实机已验证** | 完整调频、GPU 锁频、PWM 风扇转速/曲线、温控巡航、全量监控与 OSD |
| **AYN Odin 3** | `PServerBinder` | **实验性适配** | 已内置 `PServer` 桥接，需真机验证；USB 连接建议先在掌机端打开 App |
| **其他已 Root 安卓掌机 / 手机** | `su`（Magisk / KernelSU / APatch） | **通用动态适配** | 动态探测 CPU 簇与 Adreno GPU 节点；风扇控制取决于机型 `hwmon` 驱动 |
| **未 Root 通用安卓设备** | `ADB shell` | **只读监控模式** | 支持实时帧率、功耗、温度监控与录屏测帧（无内核频点写入权限） |

> 如果你手头有其他安卓掌机希望适配，可运行 [`scripts/probe_device.sh`](scripts/probe_device.sh) 采集设备硬件节点（不含个人隐私数据）并提交 Issue。

---

## 从源码编译与运行测试

本工程采用**零 Gradle、零外部 NuGet 依赖**的轻量构建体系，克隆仓库后即可离线快速编译。

### Android 端（Python 3 + JDK 17 + Android SDK 35）
设置好环境变量 `JAVA_HOME` 与 `ANDROID_HOME`（或置于工作区 `.toolchain/` 目录）后运行：

```bash
# 运行全部纯 JVM 核心单元测试 + 编译、对齐并签名 APK
python android/scripts/build_apk.py

# 仅运行核心算法与协议单元测试（无需连接设备）
python android/scripts/build_apk.py --test-only
```

构建产物默认输出至 `android/release/PocketPerf-v0.0.3.apk`（首次构建会自动在 `android/build/` 下生成本地开发签名密钥 `pocketperf.jks`，该目录已被 `.gitignore` 忽略，**切勿将正式签名密钥提交至 Git**）。

### Windows 桌面端（.NET 9 SDK）
```bash
dotnet build windows/PocketPerf.Desktop/PocketPerf.Desktop.csproj -c Release
```
构建产物位于 `windows/PocketPerf.Desktop/bin/Release/net9.0-windows/PocketPerf.exe`。

### 新机型硬件节点探针
```bash
adb push scripts/probe_device.sh /data/local/tmp/pocketperf_probe.sh
adb shell sh /data/local/tmp/pocketperf_probe.sh
```

---

## 项目结构

```text
PocketPerf/
├── android/                        # 安卓掌机端（APK + 特权常驻守护进程）
│   ├── app/
│   │   ├── AndroidManifest.xml
│   │   ├── res/                    # 图标与主题资源
│   │   └── src/com/pocketperf/
│   │       ├── app/                # 掌机 UI、UiLabels、风扇曲线控件、悬浮窗 OSD、权限引导
│   │       ├── daemon/             # 常驻引擎（sysfs、帧率、调频、Auto-TDP、录制）
│   │       └── protocol/           # 轻量 JSON 工具与协议模型
│   ├── scripts/                    # 零 Gradle 构建脚本与版本号配置
│   └── tests/                      # 纯 JVM 核心单测（PocketPerfCoreTest，264 项断言）
├── windows/
│   └── PocketPerf.Desktop/         # Windows 原生 C# WPF (.NET 9) 控制台
│       ├── Controls/               # 实时波形图 & 可拖拽风扇曲线控件
│       ├── Protocol/               # ADB 桥接、TCP 客户端、UDP 发现、模型
│       └── Services/               # CSV / PNG 报告导出与 A-B 对比
├── protocol/
│   └── protocol.md                 # TCP JSON-Lines 双端通信协议规范
├── docs/
│   ├── screenshots/                # 掌机端与 Windows 控制台界面截图
│   └── benchmarks/                 # Fit 8E (SM8750P) 实测能效曲线与二次功耗模型
├── scripts/
│   └── probe_device.sh             # 新设备硬件节点探测脚本
├── LICENSE                         # GNU GPL v3.0 开源协议
└── README.md
```

### 附：Fit 8E（SM8750P）能效曲线与建模数据
仓库在 [`docs/benchmarks/`](docs/benchmarks/) 中附带了用于设计「长玩推荐（甜点能效）/ 边际巡航」算法的实机采样数据与拟合图表：
- [SM8750P 频点能效曲线图](docs/benchmarks/Fit8E_SM8750P_Efficiency_Curves.png) & [原始采样 JSON](docs/benchmarks/Fit8E_SM8750P_Efficiency_RawData.json)
- [二次 CMOS 功耗拟合与最优 DVFS 图](docs/benchmarks/Fit8E_SM8750P_Quadratic_Optimal_DVFS.png) & [拟合模型 JSON](docs/benchmarks/Fit8E_SM8750P_Quadratic_Model.json)

---

## 更新日志（Changelog）

### `v0.0.3`（2026-12-08）
- **根治长时间运行/切后台偶发卡死**：
  - 定位并根除 Android 16 后台进程冻结（Cached Apps Freezer）塞满回环 TCP 缓冲区导致守护进程 `PocketPerf-Loop` 阻塞的死锁：为每个客户端引入非阻塞有界发送队列（`OutboundQueue`）与独立写线程，10 秒无响应自动踢出；掌机端 `MainActivity` 退至后台自动断连、回前台自动重连。
  - 修复 `SysfsReader.execQuick()` 超时未真正生效、UDP 局域网广播同步阻塞、Windows 端同步 `Dispatcher.Invoke` 潜在死锁与重连竞态、安全熔断后风扇被上限提前截断等全链路并发隐患，并将单次录制样本数上限封顶至 `14400` 条（约 2 小时）。
- **「游戏配置」左右分栏重做与直绑预设**：
  - 掌机端「游戏配置」重做为零滚动左右双栏：左侧 2×3 真实图标分页游戏库（支持「全部 / 已配置」筛选与手填包名），右侧同屏直选性能档位、稳帧帧率、风扇模式与温控/功耗墙，支持「保存并立即试运行」及单条测帧记录删除；Windows 端同步支持直绑预设、稳帧选择与一键试运行。
  - 协议与守护进程支持直绑预设（`preset`、`schedProfile`、`thermalControl`、`fan.mode="inherit"`），退出游戏自动完整还原全局快照。
- **高帧性能（`performance`）重调与巡航防拉锯精修**：
  - 结合 Fit 8E 3DMark Wild Life Stress Test 实测黑匣子数据：放开 `performance` 的 GPU 上限至 `1100 MHz`、C1 下限至 `2246 MHz`、WALT 切为 `prime_balanced` 消除 Prime 核争抢，巡航温墙/功耗墙拉开至 `92°C / 19.5 W`（SoC 安全线 `97°C` / 电池严守 `45°C`），并修复跨档切换时安全线残留。
  - 修复 `gpuHotspot` 满载短路误砍 GPU 的缺陷；加入 2 秒 GPU 降频热稳定冷静期、EMA 簇负载平滑与 `gpuLoad < 92%` 的 C1 拐点保护门控（显卡瓶颈让热给 GPU、CPU 瓶颈死保 C1 `2649 MHz`）。
  - 修复原厂 PerfHAL 内核 `PM_QOS` 最低频导致的 `enforceGuard` 误报风暴，并修复 Android 16 Vulkan `NativeActivity`（如 3DMark）帧率读数为 0 的图层识别问题。
- **质量验证**：纯 JVM 核心算法、并发队列与协议单元测试扩展至 **264 项断言**全部通过。

### `v0.0.2`（2026-12-07）
- **全局统一温控与功耗墙**：合并「温控调度（恒温巡航）」与「智能稳帧（Auto-TDP）」的温度墙（`55–94 °C`）和功耗上限（`0–35 W`）为单一全局标准，掌机端、电脑端与各性能预设间双向实时同步，彻底消除双温控墙冲突；同时智能稳帧的频率天花板明确跟随当前性能模式。
- **散热风扇重做与转速上限**：重新标定更安静的三档风扇曲线（`安静优先` / `均衡散热` / `强力降温`），新增掌机端可触摸拖拽的**自定义风扇曲线编辑器**与双端通用的**风扇最高转速上限（20–100%）**，并修复 88–90°C 恒温巡航期间误触发满转的问题。
- **全界面零上下滑动重构**：掌机端与 Windows 桌面端全面取消垂直滚动条，升级为多层级标签页与分页列表，横屏一屏直达全部常用控制。
- **悬浮窗优化**：详细监控模式中将「超大核」移至「性能核」上方，显卡标签统一为「GPU」。
- **质量验证**：纯 JVM 核心算法与协议单元测试扩展至 **187 项断言**全部通过。

### `v0.0.1`（2026-12-06）
- 首个公开早期测试版：支持 Fit 8E（SM8750P）免 Root `xsu` 常驻调频/风扇/恒温巡航/Auto-TDP/悬浮窗 OSD、分游戏配置、Windows WPF 控制台（USB 直连 + Wi-Fi 6 位 PIN 无线控制）及测帧报告导出。

---

## 已知限制与后续计划（v0.0.3）

- **单机型深度验证**：目前主要在 Fit 8E（骁龙 8 Elite / SM8750P / Android 16）上实测，Odin 3、天玑/联发科及其他厂商掌机的温控与风扇节点仍在收集样本。
- **无第三方硬件插帧**：本软件聚焦硬件频点、调度、风扇与监控，不包含修改游戏内部渲染管线的插帧功能。
- **后续计划**：
  - 完善 Odin 3 及更多主流安卓掌机的真机实测与预设校准；
  - 掌机端支持历史测帧记录的波形回放与 A/B 对比；
  - 增加更多本地化语言与自定义快捷键支持。

---

## 开源协议

本项目基于 **[GNU General Public License v3.0 (GPL-3.0-only)](LICENSE)** 开源。
欢迎提交 Issue 反馈实机适配情况，或通过 Pull Request 共同完善项目。
