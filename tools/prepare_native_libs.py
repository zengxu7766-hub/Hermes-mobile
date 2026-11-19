#!/usr/bin/env python3
"""Compile the two manager-owned native launchers with the Android NDK.

The PRoot shared objects (libproot.so, loaders, libtalloc.so, libandroid-shmem.so)
are vendored in app/src/main/jniLibs/arm64-v8a/ and shipped directly. They come
from the Complete Linux Installer project, built from the Termux proot / libandroid-shmem
/ talloc sources (GPL-2.0 / BSD / LGPL-3.0; see NATIVE-LICENSES.md).

This script only cross-compiles process_runner.c and terminal_runner.c into the
output jniLibs directory, alongside copies of the vendored libraries. Output is
passed to Gradle via -PnativeLibsDir.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NDK_VERSION = "27.0.12077973"
VENDORED = ROOT / "app" / "src" / "main" / "jniLibs"


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def compile_launchers(sdk: Path, output: Path, ndk: Path | None) -> list[dict]:
    ndk = ndk or (sdk / "ndk" / NDK_VERSION)
    host = "linux-x86_64" if os.name != "nt" else "windows-x86_64"
    toolchain = ndk / "toolchains" / "llvm" / "prebuilt" / host
    clang = toolchain / "bin" / ("clang.exe" if os.name == "nt" else "clang")
    strip = toolchain / "bin" / ("llvm-strip.exe" if os.name == "nt" else "llvm-strip")
    if not clang.is_file() or not strip.is_file():
        raise ValueError(f"Android NDK not found at {ndk} (need {clang})")
    flags = ["--target=aarch64-linux-android26", f"--sysroot={toolchain / 'sysroot'}",
             "-fPIE", "-pie", "-O2", "-Wall", "-Wextra", "-Wl,-z,max-page-size=16384"]
    abi = output / "arm64-v8a"
    abi.mkdir(parents=True, exist_ok=True)
    record = []
    for name in ("process", "terminal"):
        code = ROOT / "native" / f"{name}_runner.c"
        target = abi / f"lib{name}-runner.so"
        staged = target.with_suffix(".so.new")
        try:
            subprocess.run([str(clang), *flags, str(code), "-o", str(staged)], check=True)
            subprocess.run([str(strip), "--strip-unneeded", str(staged)], check=True)
            staged.replace(target)
        finally:
            staged.unlink(missing_ok=True)
        record.append({"source": f"native/{name}_runner.c",
                       "file": f"lib/arm64-v8a/{target.name}", "sha256": sha256(target.read_bytes())})
    return record


def copy_vendored(output: Path) -> list[dict]:
    """Copy the vendored PRoot libraries into the output jniLibs dir."""
    src = VENDORED / "arm64-v8a"
    abi = output / "arm64-v8a"
    abi.mkdir(parents=True, exist_ok=True)
    record = []
    for lib in src.glob("*.so*"):
        target = abi / lib.name
        target.write_bytes(lib.read_bytes())
        record.append({"source": f"app/src/main/jniLibs/arm64-v8a/{lib.name}",
                       "file": f"lib/arm64-v8a/{lib.name}", "sha256": sha256(lib.read_bytes())})
    return record


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--sdk", type=Path, required=True)
    ap.add_argument("--output-dir", type=Path, required=True, help="jniLibs output dir")
    ap.add_argument("--ndk", type=Path)
    ap.add_argument("--extract-only", action="store_true", help="only copy libs, skip NDK compile")
    args = ap.parse_args()

    output = args.output_dir.resolve()
    record = copy_vendored(output)
    if not args.extract_only:
        record += compile_launchers(args.sdk.resolve(), output, args.ndk.resolve() if args.ndk else None)
    import json
    (output / "native-build.json").write_text(
        json.dumps({"abi": "arm64-v8a", "files": record}, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8")
    print(f"prepared {len(record)} native files in {output}")


if __name__ == "__main__":
    main()
