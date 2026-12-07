# PocketPerf Protocol v1 (TCP / JSON-Lines)

> 对应版本：`v0.0.3`（早期测试版 / Early Preview）

All messages between the handheld `DaemonMain` server and clients (on-device Android App/OSD, Windows Desktop Client over USB `adb forward` or LAN Wi-Fi) are **UTF-8 single-line JSON objects terminated by `\n`**.

## 1. Transport & Security

- **Default Port**: `27183` (configurable via `--port`)
- **Local / USB Mode**: Daemon binds `127.0.0.1:27183`.
  - On-device Android App/OSD connects to `127.0.0.1:27183`.
  - Windows PC via USB runs `adb forward tcp:27183 tcp:27183` and connects to `127.0.0.1:27183` (loopback channel).
- **LAN Wi-Fi Mode**: When explicitly enabled by the user on-device (`set_remote_access`, loopback-only), Daemon binds `0.0.0.0:27183` and broadcasts a UDP discovery beacon every 2 seconds on UDP port `27184` (**never includes `lanPin`**):
  ```json
  {"type":"pocketperf_beacon","v":1,"model":"Pocket FIT Elite","soc":"SM8750P","port":27183,"backend":"xsu","uid":0}
  ```
  - Non-loopback clients **MUST** authenticate with `{"type":"hello","pin":"123456"}` or `{"type":"auth","pin":"123456"}` before receiving telemetry or sending control commands.
  - PIN verification uses constant-time comparison (`MessageDigest.isEqual`) with brute-force protection (**5 consecutive failed non-loopback attempts trigger a 15-second lockout and disconnect**).
- **Backpressure & Freezer Resilience**: Each connected client uses an independent non-blocking bounded `OutboundQueue` + dedicated writer thread (`64 KB` send buffer, auto-evicting stalled/frozen clients after ~10 s) so Android Cached Apps Freezer or a stalled Wi-Fi peer can never block the 500 ms telemetry/thermal control loop.
- **Sensitive Command Isolation**: Sensitive commands (`set_remote_access`, `shutdown`) are restricted to loopback connections only.

## 2. Handshake & Capabilities

Client sends:
```json
{"id":1,"type":"hello","client":"win-desktop","version":"0.0.3","pin":"123456"}
```

Server replies with `hello_ack` containing dynamically-discovered hardware capabilities + current state:
```json
{
  "id": 1,
  "type": "hello_ack",
  "ok": true,
  "protocolVersion": 1,
  "daemonVersion": "0.0.3",
  "device": {
    "model": "Pocket FIT Elite",
    "device": "PocketFITElite",
    "brand": "AYANEO",
    "soc": "SM8750P",
    "androidRelease": "16",
    "sdkInt": 36,
    "backend": "xsu",
    "uid": 0,
    "canControl": true,
    "lanEnabled": false,
    "lanIp": "192.168.1.50",
    "lanPin": "482910",
    "refreshRates": [60, 90, 120, 144],
    "cpuClusters": [
      {
        "id": 0,
        "name": "Performance (0-5)",
        "policyPath": "/sys/devices/system/cpu/cpufreq/policy0",
        "cpus": [0,1,2,3,4,5],
        "availableFreqsKhz": [384000, 556800, 748800, 960000, 1152000, 1363200, 1555200, 1785600, 1996800, 2227200, 2400000, 2745600, 2918400, 3072000, 3321600, 3532800],
        "availableGovernors": ["walt", "conservative", "powersave", "performance", "schedutil"]
      },
      {
        "id": 1,
        "name": "Prime (6-7)",
        "policyPath": "/sys/devices/system/cpu/cpufreq/policy6",
        "cpus": [6,7],
        "availableFreqsKhz": [1017600, 1209600, 1401600, 1689600, 1958400, 2246400, 2438400, 2649600, 2841600, 3072000, 3283200, 3513600, 3801600, 4089600, 4204800, 4320000],
        "availableGovernors": ["walt", "conservative", "powersave", "performance", "schedutil"]
      }
    ],
    "gpu": {
      "available": true,
      "model": "Adreno830v2",
      "availableFreqsHz": [160000000, 222000000, 342000000, 389000000, 443000000, 525000000, 607000000, 660000000, 734000000, 832000000, 900000000, 967000000, 1050000000, 1100000000],
      "availableGovernors": ["msm-adreno-tz"],
      "numPwrlevels": 14
    },
    "fan": {
      "available": true,
      "driver": "hwmon:pwmfan",
      "maxPwm": 255,
      "hasRpm": true
    }
  },
  "state": { "...": "current TuningState + ThermalControl + AutoTdpConfig + FanConfig + Profiles + RecordingState" }
}
```

## 3. Server Push Events

### 3.1 `telemetry` (pushed at configured interval, default 500ms / 2 Hz)
```json
{
  "type": "telemetry",
  "tsMs": 1796146850123,
  "fgPkg": "com.example.game",
  "fgLayer": "SurfaceView[com.example.game/...](BLAST)#1407",
  "fps": 119.8,
  "fps1Low": 108.4,
  "frameTimeMs": 8.35,
  "frameTimesMs": [8.33, 8.34, 8.32, 8.35],
  "jankCount": 0,
  "bigJankCount": 0,
  "staticScreen": false,
  "refreshHz": 120.0,
  "cpuTotalPct": 42.5,
  "cpuClusters": [
    {"id": 0, "curKhz": 2400000, "minKhz": 384000, "maxKhz": 2400000, "gov": "walt", "loadPct": 48.2, "onlineMask": 63},
    {"id": 1, "curKhz": 1958400, "minKhz": 1017600, "maxKhz": 3801600, "gov": "walt", "loadPct": 25.1, "onlineMask": 3}
  ],
  "gpuCurMhz": 832,
  "gpuMinMhz": 160,
  "gpuMaxMhz": 1100,
  "gpuLoadPct": 64.0,
  "power": {
    "systemW": 8.42,
    "batteryW": 8.42,
    "usbW": 0.0,
    "batteryMv": 4120,
    "batteryMa": -2044,
    "capacityPct": 86,
    "status": "Discharging",
    "estMinutes": 192,
    "source": "battery"
  },
  "tempsC": {
    "soc": 56.2,
    "cpu": 56.2,
    "gpu": 53.8,
    "battery": 33.4,
    "skin": 41.5
  },
  "fan": {
    "rpm": 4013,
    "pwm": 117,
    "pct": 46,
    "mode": "curve"
  },
  "ramUsedMb": 5090,
  "ramTotalMb": 15155,
  "autoTdpStatus": "stable_trim",
  "activeProfile": "com.example.game",
  "recording": true,
  "recordElapsedSec": 45
}
```

### 3.2 `state_update` (broadcast to all authenticated clients whenever control/config changes)
```json
{
  "type": "state_update",
  "state": { "...": "full TuningState + ThermalControl + AutoTdpConfig + FanConfig + Profiles + RecordingState + LanConfig" }
}
```

## 4. Client RPC Commands (`id` echoed in `ack`)

| `type` | Payload Fields | Description |
| :--- | :--- | :--- |
| `hello` / `auth` | `client?`, `version?`, `pin?` | Authenticate session and receive `DeviceCaps` + full `state` |
| `get_state` | *(none)* | Fetch current full `state` snapshot |
| `set_cpu_cluster` | `clusterId`, `minKhz?`, `maxKhz?`, `governor?`, `onlineMask?`, `lock?` | Set CPU cluster frequency bounds, governor, core online mask, and anti-override lock |
| `set_gpu` | `minHz?`, `maxHz?`, `governor?`, `lock?` | Set GPU frequency bounds (syncing `devfreq` and KGSL `min/max_pwrlevel`) |
| `set_fan` | `mode` (`auto`/`manual`/`curve`), `manualPct?`, `maxPct?` (`20`–`100`), `curve?` (`[{tempC, pct}]`) | Control handheld PWM fan, custom temperature-speed curve, and maximum speed ceiling |
| `set_auto_tdp` | `enabled`, `targetFps`, `aggressiveness` (`efficient`/`balanced`/`smooth`), `maxTempC` (`55`–`94`), `maxPowerW` (`0`–`35`) | Configure asymmetric closed-loop Auto-TDP FPS governor; `maxTempC`/`maxPowerW` sync bidirectionally with the global Thermal Cruise wall |
| `set_thermal_control` | `relaxEnabled`, `cruiseEnabled`, `cruiseSocTempC` (`55`–`94`), `cruiseMaxPowerW` (`0`–`35`), `safetySocTempC`, `safetyBatTempC`, `autoRecover` | Configure thermal-wall relaxation & quadratic marginal-cost thermal cruise with hardware safety cutoffs; `cruiseSocTempC`/`cruiseMaxPowerW` sync bidirectionally with Auto-TDP |
| `apply_preset` | `preset` (`powersave`/`balanced`/`sweetspot`/`emulator`/`performance`/`max`/`stock`) | Apply one-click preset across CPU/GPU/Fan/Thermal/Sched/Auto-TDP |
| `set_sched_profile` | `profile` (`stock`/`prime_balanced`/`prime_aggressive`) | Tune Qualcomm WALT & `top-app` uclamp scheduler boost profile |
| `set_guard` | `enabled` | Toggle anti-override frequency guard loop (auto-detects kernel `PM_QOS` min floors) |
| `reset_override_count` | *(none)* | Reset system frequency-override counter |
| `set_sample_rate` | `intervalMs` (`200`–`2000`) | Adjust telemetry sampling interval |
| `save_profile` | `pkg`, `label`, `preset?`, `schedProfile?`, `thermalControl?`, `cpuTargets?`, `gpuTarget?`, `fan?` (`mode`: `inherit`/`curve`/`manual`/`auto`), `autoTdp?` | Save per-app/per-game profile (auto-applied on foreground change; restores full global snapshot on exit) |
| `apply_profile` | `pkg` | Immediately apply a saved per-game profile for live testing |
| `delete_profile` | `pkg` | Delete a per-app profile |
| `list_packages` | *(none)* | Return installed packages on handheld |
| `start_record` | `label?` | Start performance recording session (persisted on handheld) |
| `stop_record` | *(none)* | Stop recording and return session summary (`avgFps`, `fps1Low`, `avgPowerW`, `fpsPerWatt`, `maxTempC`, `jankRate`) |
| `list_sessions` | *(none)* | List recorded sessions stored on handheld |
| `get_session` | `sessionId` | Fetch full recorded session samples for replay / A-B comparison |
| `delete_session` | `sessionId` | Delete a recorded session |
| `set_remote_access` | `lanEnabled`, `regeneratePin?` | *(Loopback only)* Enable/disable LAN Wi-Fi control & rotate 6-digit PIN |
| `shutdown` | *(none)* | *(Loopback only)* Cleanly stop daemon and restore thermal/fan/scheduler defaults |
| `ping` | *(none)* | Keepalive / RTT latency measurement |
