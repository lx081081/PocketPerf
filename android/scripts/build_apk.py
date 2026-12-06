#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""
Fast, zero-Gradle reproducible Android APK builder for PocketPerf.
Uses OpenJDK 17 + Android SDK build-tools (aapt2, d8, zipalign, apksigner).
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

from version import APP_VERSION, VERSION_CODE  # noqa: E402

APP_DIR = ROOT / "app"
TESTS_DIR = ROOT / "tests"
BUILD_DIR = ROOT / "build"
RELEASE_DIR = ROOT / "release"
APK_NAME = f"PocketPerf-v{APP_VERSION}.apk"


def _toolchain_dirs() -> list[Path]:
    dirs: list[Path] = []
    for base in (ROOT, ROOT.parent, ROOT.parent.parent):
        if (base / ".toolchain").is_dir():
            dirs.append(base / ".toolchain")
        if base.is_dir():
            for p in sorted(base.glob("*/.toolchain")):
                if p not in dirs and p.is_dir():
                    dirs.append(p)
    return dirs


def find_jdk_bin() -> Path:
    exe = "javac.exe" if os.name == "nt" else "javac"
    for tc in _toolchain_dirs():
        for cand in sorted(tc.glob("jdk*/bin")):
            if (cand / exe).is_file():
                return cand
    env_home = os.environ.get("JAVA_HOME")
    if env_home and (Path(env_home) / "bin" / exe).is_file():
        return Path(env_home) / "bin"
    which = shutil.which("javac")
    if which:
        return Path(which).resolve().parent
    raise FileNotFoundError("JDK 17+ not found in .toolchain/jdk*, JAVA_HOME, or PATH")


def _version_key(name: str) -> tuple[int, ...]:
    nums = [int(x) for x in re.findall(r"\d+", name)]
    return tuple(nums) if nums else (0,)


def find_sdk() -> tuple[Path, Path]:
    candidates: list[Path] = []
    for tc in _toolchain_dirs():
        if (tc / "sdk").is_dir():
            candidates.append(tc / "sdk")
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        v = os.environ.get(env_key)
        if v:
            candidates.append(Path(v))
    for sdk in candidates:
        platforms_dir = sdk / "platforms"
        bt_dir = sdk / "build-tools"
        if not platforms_dir.is_dir() or not bt_dir.is_dir():
            continue
        pref = platforms_dir / "android-35" / "android.jar"
        if pref.is_file():
            jar = pref
        else:
            plats = [p for p in platforms_dir.glob("android-*") if (p / "android.jar").is_file()]
            if not plats:
                continue
            plats.sort(key=lambda p: _version_key(p.name))
            jar = plats[-1] / "android.jar"
        bts = [p for p in bt_dir.iterdir() if p.is_dir()]
        if not bts:
            continue
        bts.sort(key=lambda p: _version_key(p.name))
        return jar, bts[-1]
    raise FileNotFoundError("Android SDK not found in .toolchain/sdk or ANDROID_HOME")


def rel(p: Path) -> str:
    try:
        return os.path.relpath(p, ROOT)
    except ValueError:
        return str(p)


def run(cmd: list[str], env: dict[str, str]) -> None:
    print(">>", " ".join(str(x) for x in cmd))
    res = subprocess.run(cmd, env=env, cwd=str(ROOT))
    if res.returncode != 0:
        sys.exit(res.returncode)


def run_unit_tests(jdk_bin: Path, env: dict[str, str]) -> None:
    exe = ".exe" if os.name == "nt" else ""
    javac = jdk_bin / f"javac{exe}"
    java = jdk_bin / f"java{exe}"
    test_obj = BUILD_DIR / "test_obj"
    if test_obj.exists():
        shutil.rmtree(test_obj)
    test_obj.mkdir(parents=True, exist_ok=True)
    try:
        sources = [
            *(rel(p) for p in sorted((APP_DIR / "src" / "com" / "pocketperf" / "protocol").glob("*.java"))),
            *(rel(p) for p in sorted((APP_DIR / "src" / "com" / "pocketperf" / "daemon").glob("*.java"))),
            rel(TESTS_DIR / "PocketPerfCoreTest.java"),
        ]
        run([str(javac), "--release", "11", "-encoding", "UTF-8", "-d", rel(test_obj), *sources], env)
        run([str(java), "-cp", rel(test_obj), "PocketPerfCoreTest"], env)
    finally:
        shutil.rmtree(test_obj, ignore_errors=True)


def ensure_keystore(keytool: Path, keystore: Path, alias: str, store_pass: str, key_pass: str, env: dict[str, str]) -> None:
    if keystore.is_file():
        return
    keystore.parent.mkdir(parents=True, exist_ok=True)
    run([
        str(keytool), "-genkeypair", "-v",
        "-keystore", rel(keystore),
        "-alias", alias,
        "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
        "-storepass", store_pass, "-keypass", key_pass,
        "-dname", "CN=PocketPerf, OU=Community, O=PocketPerf, L=Handheld, ST=CN, C=CN",
    ], env)


def build_apk(jdk_bin: Path, env: dict[str, str]) -> Path:
    android_jar, bt = find_sdk()
    exe = ".exe" if os.name == "nt" else ""
    bat = ".bat" if os.name == "nt" else ""

    javac = jdk_bin / f"javac{exe}"
    keytool = jdk_bin / f"keytool{exe}"
    aapt2 = bt / f"aapt2{exe}"
    d8 = bt / f"d8{bat}"
    zipalign = bt / f"zipalign{exe}"
    apksigner = bt / f"apksigner{bat}"

    work = BUILD_DIR / "work"
    if work.exists():
        shutil.rmtree(work)
    gen_dir = work / "gen"
    obj_dir = work / "obj"
    dex_dir = work / "dex"
    for d in (gen_dir, obj_dir, dex_dir, RELEASE_DIR):
        d.mkdir(parents=True, exist_ok=True)

    # 1. Compile Android resources (use relative paths so Windows aapt2 avoids non-ASCII absolute paths)
    res_zip = work / "res.zip"
    run([str(aapt2), "compile", "--dir", rel(APP_DIR / "res"), "-o", rel(res_zip)], env)

    # 2. Link resources and generate R.java
    unaligned_apk = work / "unaligned.apk"
    run([
        str(aapt2), "link",
        "-I", rel(android_jar),
        "--manifest", rel(APP_DIR / "AndroidManifest.xml"),
        "--java", rel(gen_dir),
        "--min-sdk-version", "31",
        "--target-sdk-version", "35",
        "--version-code", str(VERSION_CODE),
        "--version-name", APP_VERSION,
        "-o", rel(unaligned_apk),
        rel(res_zip),
    ], env)

    # 3. Compile Java sources
    java_files = [rel(p) for p in sorted(APP_DIR.rglob("*.java"))]
    java_files += [rel(p) for p in sorted(gen_dir.rglob("*.java"))]
    run([
        str(javac),
        "-source", "11", "-target", "11",
        "-encoding", "UTF-8",
        "-classpath", rel(android_jar),
        "-d", rel(obj_dir),
        *java_files,
    ], env)

    # 4. Dex with d8
    class_files = [rel(p) for p in sorted(obj_dir.rglob("*.class"))]
    run([
        str(d8),
        "--min-api", "31",
        "--lib", rel(android_jar),
        "--output", rel(dex_dir),
        *class_files,
    ], env)

    # 5. Pack classes.dex into unaligned APK
    with zipfile.ZipFile(unaligned_apk, "a", compression=zipfile.ZIP_DEFLATED) as zf:
        for dex in sorted(dex_dir.glob("*.dex")):
            zf.write(dex, arcname=dex.name)

    # 6. Zipalign
    aligned_apk = work / "aligned.apk"
    run([str(zipalign), "-f", "-p", "4", rel(unaligned_apk), rel(aligned_apk)], env)

    # 7. Sign
    ks_path = Path(os.environ.get("KEYSTORE_PATH", str(BUILD_DIR / "pocketperf.jks")))
    alias = os.environ.get("KEY_ALIAS", "pocketperf")
    store_pass = os.environ.get("KEYSTORE_PASS", "pocketperf_dev_pass")
    key_pass = os.environ.get("KEY_PASS", store_pass)
    ensure_keystore(keytool, ks_path, alias, store_pass, key_pass, env)

    out_apk = RELEASE_DIR / APK_NAME
    run([
        str(apksigner), "sign",
        "--v4-signing-enabled", "false",
        "--ks", rel(ks_path),
        "--ks-key-alias", alias,
        "--ks-pass", f"pass:{store_pass}",
        "--key-pass", f"pass:{key_pass}",
        "--out", rel(out_apk),
        rel(aligned_apk),
    ], env)

    run([str(apksigner), "verify", "--verbose", rel(out_apk)], env)
    shutil.rmtree(work, ignore_errors=True)
    return out_apk


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--test-only", action="store_true")
    args = parser.parse_args()

    jdk_bin = find_jdk_bin()
    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_bin.parent)
    env["PATH"] = str(jdk_bin) + os.pathsep + env.get("PATH", "")

    run_unit_tests(jdk_bin, env)
    if args.test_only:
        return
    apk = build_apk(jdk_bin, env)
    print(f"\nSUCCESS: Built {apk} ({apk.stat().st_size:,} bytes)")


if __name__ == "__main__":
    main()
