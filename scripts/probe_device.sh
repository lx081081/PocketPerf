#!/system/bin/sh
# PocketPerf Read-Only Hardware Probe Script (Fit 8E / Odin 3 / Generic Android Handhelds)

echo "=== 1. DEVICE & PRIVILEGE ==="
echo "MODEL=$(getprop ro.product.model)"
echo "DEVICE=$(getprop ro.product.device)"
echo "PRODUCT=$(getprop ro.product.name)"
echo "BRAND=$(getprop ro.product.brand)"
echo "MANUFACTURER=$(getprop ro.product.manufacturer)"
echo "PLATFORM=$(getprop ro.board.platform)"
echo "SOC=$(getprop ro.soc.model)"
echo "ANDROID=$(getprop ro.build.version.release) SDK=$(getprop ro.build.version.sdk)"
echo "UNAME=$(uname -a)"
echo "SELINUX=$(getenforce 2>/dev/null)"
echo "SHELL_ID=$(id)"
[ -x /product/bin/xsu ] && echo "HAS_XSU=1" || echo "HAS_XSU=0"
command -v su >/dev/null 2>&1 && echo "HAS_SU=1" || echo "HAS_SU=0"
service check PServerBinder 2>&1 | sed 's/^/PSERVER_CHECK=/'

PRIV=""
if [ -x /product/bin/xsu ]; then
    XID=$(/product/bin/xsu -c "id; id -Z" 2>&1)
    echo "XSU_ID=$XID"
    echo "$XID" | grep -q "uid=0" && PRIV="/product/bin/xsu"
fi

run_priv() {
    if [ -n "$PRIV" ]; then
        "$PRIV" -c "$1" 2>&1
    else
        sh -c "$1" 2>&1
    fi
}

echo ""
echo "=== 2. CPU CLUSTERS & FREQUENCIES ==="
run_priv '
for p in /sys/devices/system/cpu/cpufreq/policy*; do
    [ -d "$p" ] || continue
    echo "--- $p ---"
    for f in affected_cpus related_cpus cpuinfo_min_freq cpuinfo_max_freq scaling_min_freq scaling_max_freq scaling_cur_freq scaling_governor scaling_available_governors scaling_available_frequencies; do
        [ -r "$p/$f" ] && echo "  $f=$(cat "$p/$f" 2>/dev/null)"
    done
    ls -l "$p/scaling_max_freq" "$p/scaling_min_freq" "$p/scaling_governor" 2>/dev/null | sed "s/^/  PERM: /"
done
echo "--- CPU ONLINE ---"
for c in /sys/devices/system/cpu/cpu[0-9]*; do
    [ -r "$c/online" ] && echo "  $(basename $c)/online=$(cat "$c/online" 2>/dev/null)"
done
'

echo ""
echo "=== 3. GPU (KGSL / DEVFREQ) ==="
run_priv '
if [ -d /sys/class/kgsl/kgsl-3d0 ]; then
    for f in gpu_model gpu_busy_percentage clock_mhz min_clock_mhz max_clock_mhz cur_pwrlevel min_pwrlevel max_pwrlevel default_pwrlevel thermal_pwrlevel num_pwrlevels throttling force_clk_on force_bus_on force_rail_on bus_split gpu_available_frequencies; do
        [ -r "/sys/class/kgsl/kgsl-3d0/$f" ] && echo "  kgsl/$f=$(cat "/sys/class/kgsl/kgsl-3d0/$f" 2>/dev/null)"
    done
    if [ -d /sys/class/kgsl/kgsl-3d0/devfreq ]; then
        for f in available_frequencies available_governors governor min_freq max_freq cur_freq gpu_load polling_interval; do
            [ -r "/sys/class/kgsl/kgsl-3d0/devfreq/$f" ] && echo "  devfreq/$f=$(cat "/sys/class/kgsl/kgsl-3d0/devfreq/$f" 2>/dev/null)"
        done
        ls -l /sys/class/kgsl/kgsl-3d0/devfreq/max_freq /sys/class/kgsl/kgsl-3d0/max_pwrlevel 2>/dev/null | sed "s/^/  PERM: /"
    fi
fi
'

echo ""
echo "=== 4. FAN & HANDHELD CONTROL NODES ==="
run_priv '
echo "--- hwmon ---"
for h in /sys/class/hwmon/hwmon*; do
    [ -e "$h" ] || continue
    echo "  $h name=$(cat "$h/name" 2>/dev/null)"
    ls "$h" 2>/dev/null | tr "\n" " "; echo ""
done
echo "--- fan paths ---"
find /sys/devices /sys/class /sys/kernel /proc -maxdepth 4 \( -iname "*fan*" -o -iname "*pwm*" -o -iname "*rpm*" \) 2>/dev/null | head -n 80
echo "--- cooling_device ---"
for cd in /sys/class/thermal/cooling_device*; do
    [ -d "$cd" ] || continue
    t=$(cat "$cd/type" 2>/dev/null)
    case "$t" in
        *fan*|*FAN*|*pwm*|*PWM*|*gpu*|*cpu*|*chg*)
            echo "  $(basename $cd): type=$t cur=$(cat "$cd/cur_state" 2>/dev/null) max=$(cat "$cd/max_state" 2>/dev/null)"
            ;;
    esac
done
echo "--- vendor props ---"
getprop | grep -iE "fan|aya|konkr|tdp|perf|game|mode|thermal|cool|boost" | head -n 60
echo "--- vendor services ---"
service list 2>/dev/null | grep -iE "fan|aya|konkr|perf|pserver|game|thermal|power|xsu|mcu|ec" | head -n 40
echo "--- vendor processes ---"
ps -A 2>/dev/null | grep -iE "fan|aya|konkr|perf|thermal|horae|game|power|mcu|xsu" | head -n 40
'

echo ""
echo "=== 5. BATTERY & POWER SUPPLY ==="
run_priv '
for ps in /sys/class/power_supply/*; do
    [ -d "$ps" ] || continue
    echo "--- $(basename $ps) ---"
    for f in type status capacity voltage_now current_now current_avg power_now temp charge_full charge_full_design input_suspend charging_enabled charge_control_limit constant_charge_current input_current_limit online; do
        [ -r "$ps/$f" ] && echo "  $f=$(cat "$ps/$f" 2>/dev/null)"
    done
    ls "$ps" 2>/dev/null | grep -iE "suspend|bypass|charge|limit|curr|volt|power|watt" | tr "\n" " "; echo ""
done
'

echo ""
echo "=== 6. THERMAL ZONES (SUMMARY) ==="
run_priv '
for tz in /sys/class/thermal/thermal_zone*; do
    [ -d "$tz" ] || continue
    ty=$(cat "$tz/type" 2>/dev/null)
    tp=$(cat "$tz/temp" 2>/dev/null)
    case "$ty" in
        *cpu*|*gpu*|*soc*|*skin*|*quiet*|*batt*|*chg*|*ddr*|*nsp*|*xo*|*shell*|*board*|*sys*)
            echo "  $(basename $tz): $ty = $tp"
            ;;
    esac
done | head -n 60
'

echo ""
echo "=== 7. DISPLAY, FOREGROUND & SURFACEFLINGER FPS ==="
run_priv '
dumpsys activity activities 2>/dev/null | grep -iE "topResumedActivity|mResumedActivity" | head -n 5
dumpsys SurfaceFlinger --list 2>/dev/null | head -n 30
echo "--- frametimestamps test ---"
dumpsys SurfaceFlinger --frametimestamps 2>/dev/null | head -n 15
echo "--- display refresh ---"
dumpsys display 2>/dev/null | grep -iE "mActiveSfDisplayMode|renderFrameRate|activeModeId|supportedModes" | head -n 10
'

echo ""
echo "=== 8. XSU BACKGROUND PROCESS & APP_PROCESS CHECK ==="
run_priv '
ls -l /system/bin/app_process /system/bin/app_process64 2>/dev/null
toybox --help 2>/dev/null | head -n 3
(sleep 1 >/dev/null 2>&1 &)
echo "BG_TEST_OK=1"
'
