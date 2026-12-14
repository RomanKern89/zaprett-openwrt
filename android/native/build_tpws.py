"""Build the zapret `tpws` engine for Android with the NDK.

tpws runs as a separate process in SOCKS mode (no root needed). Android only allows executing
files from the app's native library directory, so the executable is packaged as
`lib/<abi>/libtpws.so` (it is a PIE executable, not a library; the name is what makes the
package manager extract it next to the real libraries).

Usage:
    python build_tpws.py <out_dir> [--ndk <ndk_dir>] [--api 24] [--abi arm64-v8a ...]

Writes <out_dir>/<abi>/libtpws.so for every ABI and prints its sha256.
"""
from __future__ import annotations

import argparse
import glob
import hashlib
import os
import platform
import subprocess
import sys
from pathlib import Path

ABIS = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7a-linux-androideabi",
    "x86_64": "x86_64-linux-android",
    "x86": "i686-linux-android",
}

HERE = Path(__file__).resolve().parent
TPWS_SRC = HERE.parent / "third_party" / "zapret" / "tpws"


def find_ndk(explicit: str | None) -> Path:
    candidates = [explicit, os.environ.get("ANDROID_NDK_HOME"), os.environ.get("ANDROID_NDK_ROOT")]
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if sdk:
        ndks = sorted(glob.glob(os.path.join(sdk, "ndk", "*")))
        candidates += ndks[::-1]
    for c in candidates:
        if c and (Path(c) / "toolchains" / "llvm").is_dir():
            return Path(c)
    raise SystemExit("NDK not found: pass --ndk or set ANDROID_NDK_HOME / ANDROID_HOME")


def host_tag() -> str:
    system = platform.system()
    if system == "Windows":
        return "windows-x86_64"
    if system == "Darwin":
        return "darwin-x86_64"
    return "linux-x86_64"


def build(ndk: Path, abi: str, api: int, out_dir: Path) -> Path:
    toolchain = ndk / "toolchains" / "llvm" / "prebuilt" / host_tag()
    clang = toolchain / "bin" / ("clang.exe" if platform.system() == "Windows" else "clang")
    triple = ABIS[abi]
    sources = sorted(str(p) for p in TPWS_SRC.glob("*.c")) + sorted(str(p) for p in (TPWS_SRC / "andr").glob("*.c"))
    out = out_dir / abi / "libtpws.so"
    out.parent.mkdir(parents=True, exist_ok=True)
    cmd = [
        str(clang),
        f"--target={triple}{api}",
        f"--sysroot={toolchain / 'sysroot'}",
        "-std=gnu99", "-Os", "-flto", "-ffunction-sections", "-fdata-sections",
        "-fPIE", "-pie", "-s",
        "-Wno-unused-command-line-argument", "-Wno-deprecated-declarations",
        "-Wl,--gc-sections", "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384",
        "-I", str(TPWS_SRC),
        "-o", str(out),
        *sources,
        "-lz", "-llog",
    ]
    if abi == "armeabi-v7a":
        cmd.insert(3, "-mthumb")
    r = subprocess.run(cmd, capture_output=True, text=True)
    if r.returncode != 0:
        sys.stderr.write(r.stdout + r.stderr)
        raise SystemExit(f"tpws build failed for {abi} (rc={r.returncode})")
    warnings = [line for line in r.stderr.splitlines() if "warning:" in line]
    if warnings:
        print(f"[{abi}] {len(warnings)} compiler warnings (first: {warnings[0][:160]})")
    return out


def check_elf(path: Path, abi: str) -> None:
    data = path.read_bytes()
    if data[:4] != b"\x7fELF":
        raise SystemExit(f"{path}: not an ELF file")
    machine = int.from_bytes(data[18:20], "little")
    want = {"arm64-v8a": 183, "armeabi-v7a": 40, "x86_64": 62, "x86": 3}[abi]
    if machine != want:
        raise SystemExit(f"{path}: e_machine {machine}, expected {want}")
    e_type = int.from_bytes(data[16:18], "little")
    if e_type != 3:  # ET_DYN = PIE executable
        raise SystemExit(f"{path}: e_type {e_type}, expected 3 (PIE)")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("out_dir")
    ap.add_argument("--ndk")
    ap.add_argument("--api", type=int, default=24)
    ap.add_argument("--abi", action="append", choices=sorted(ABIS))
    a = ap.parse_args()
    ndk = find_ndk(a.ndk)
    out_dir = Path(a.out_dir)
    for abi in a.abi or list(ABIS):
        out = build(ndk, abi, a.api, out_dir)
        check_elf(out, abi)
        digest = hashlib.sha256(out.read_bytes()).hexdigest()
        print(f"{abi}: {out} {out.stat().st_size} bytes sha256 {digest}")


if __name__ == "__main__":
    main()
