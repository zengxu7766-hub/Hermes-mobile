#!/usr/bin/env python3
"""Prepare PRoot native libraries for Hermes Mobile.

Downloads pinned Termux .deb packages (proot + its dependencies), extracts the
shared objects / PIE executables into an Android jniLibs arm64-v8a directory,
then cross-compiles the two manager-owned launchers with the Android NDK.

The output directory is passed to Gradle via -PnativeLibsDir. All downloads are
SHA256-verified against the pins in this file. This script is designed to run
inside GitHub Actions; NDK compilation is the only step that cannot run on the
host developer machine without the SDK.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import lzma
import os
import shutil
import subprocess
import tarfile
import urllib.request
from pathlib import Path

# Pinned from the Termux stable aarch64 repository. Update together with the
# SHA256 values; the proot loader is bundled as a separate PIE executable.
PACKAGES = {
    "proot": {
        "deb": "https://packages.termux.dev/apt/termux-main/pool/main/p/proot/proot_5.1.107.102_aarch64.deb",
        "sha256": "10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030",
        # deb member path -> output .so name
        "extract": {
            "usr/bin/proot": "libproot.so",
            "usr/libexec/proot/loader": "libproot-loader.so",
            "usr/libexec/proot/loader32": "libproot-loader32.so",
        },
    },
    "libtalloc": {
        "deb": "https://packages.termux.dev/apt/termux-main/pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb",
        "sha256": "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7",
        "extract": {"usr/lib/libtalloc.so.2.5.0": "libtalloc.so.2"},
    },
    "libandroid-shmem": {
        "deb": "https://packages.termux.dev/apt/termux-main/pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb",
        "sha256": "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6",
        "extract": {"usr/lib/libandroid-shmem.so": "libandroid-shmem.so"},
    },
}

TERMUX_PREFIX = "data/data/com.termux/files/"


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def fetch(url: str, expected: str, cache: Path) -> bytes:
    cache.parent.mkdir(parents=True, exist_ok=True)
    if cache.is_file():
        data = cache.read_bytes()
        if sha256(data) == expected:
            return data
    req = urllib.request.Request(url, headers={"User-Agent": "hermes-mobile-native-prep"})
    with urllib.request.urlopen(req, timeout=120) as r:
        data = r.read()
    actual = sha256(data)
    if actual != expected:
        raise ValueError(f"sha256 mismatch for {url}: expected {expected}, got {actual}")
    cache.write_bytes(data)
    return data


def ar_members(data: bytes):
    """Parse a Unix ar archive (.deb), yielding (name, payload)."""
    if data[:8] != b"!<arch>\n":
        raise ValueError("not an ar archive")
    pos = 8
    while pos + 60 <= len(data):
        header = data[pos:pos + 60]
        name = header[:16].decode("ascii", "replace").strip().rstrip("/")
        size = int(header[48:58].decode("ascii").strip())
        payload = data[pos + 60:pos + 60 + size]
        yield name, payload
        pos += 60 + size + (size % 2)


def deb_files(data: bytes):
    """Yield (member_path, bytes) for regular files in a .deb's data.tar.*."""
    for name, payload in ar_members(data):
        if not name.startswith("data.tar"):
            continue
        if name.endswith(".xz"):
            tar = tarfile.open(fileobj=io.BytesIO(lzma.decompress(payload)))
        elif name.endswith(".gz"):
            import gzip
            tar = tarfile.open(fileobj=io.BytesIO(gzip.decompress(payload)))
        else:
            tar = tarfile.open(fileobj=io.BytesIO(payload))
        with tar:
            for member in tar.getmembers():
                if member.isfile():
                    f = tar.extractfile(member)
                    if f:
                        yield member.name, f.read()


def extract_debs(cache: Path, output: Path) -> list[dict]:
    abi = output / "arm64-v8a"
    abi.mkdir(parents=True, exist_ok=True)
    record = []
    for pkg, meta in PACKAGES.items():
        data = fetch(meta["deb"], meta["sha256"], cache / f"{pkg}.deb")
        files = {}
        for member_name, content in deb_files(data):
            rel = member_name
            if rel.startswith("./"):
                rel = rel[2:]
            if rel.startswith(TERMUX_PREFIX):
                rel = rel[len(TERMUX_PREFIX):]
            files[rel] = content
        for src, dst in meta["extract"].items():
            if src not in files:
                raise ValueError(f"{pkg}: missing member {src} (have {list(files)[:8]})")
            target = abi / dst
            target.write_bytes(files[src])
            record.append({"package": pkg, "source": src, "file": f"lib/arm64-v8a/{dst}",
                           "sha256": sha256(files[src])})
    return record


def compile_launchers(sdk: Path, output: Path, ndk: Path | None) -> list[dict]:
    root = Path(__file__).resolve().parents[1]
    ndk = ndk or (sdk / "ndk" / "27.0.12077973")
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
        code = root / "native" / f"{name}_runner.c"
        target = abi / f"lib{name}-runner.so"
        staged = target.with_suffix(".so.new")
        try:
            subprocess.run([str(clang), *flags, str(code), "-o", str(staged)], check=True)
            subprocess.run([str(strip), "--strip-unneeded", str(staged)], check=True)
            staged.replace(target)
        finally:
            staged.unlink(missing_ok=True)
        record.append({"package": "manager", "source": f"native/{name}_runner.c",
                       "file": f"lib/arm64-v8a/{target.name}", "sha256": sha256(target.read_bytes())})
    return record


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--sdk", type=Path, required=True, help="Android SDK root")
    ap.add_argument("--cache-dir", type=Path, default=Path(".cache/native-debs"))
    ap.add_argument("--output-dir", type=Path, required=True, help="jniLibs output dir")
    ap.add_argument("--ndk", type=Path)
    ap.add_argument("--extract-only", action="store_true", help="skip NDK compilation (for local verification)")
    args = ap.parse_args()

    output = args.output_dir.resolve()
    record = extract_debs(args.cache_dir.resolve(), output)
    if not args.extract_only:
        record += compile_launchers(args.sdk.resolve(), output, args.ndk.resolve() if args.ndk else None)
    (output / "native-build.json").write_text(
        __import__("json").dumps({"abi": "arm64-v8a", "files": record}, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8")
    print(f"prepared {len(record)} native files in {output}")


if __name__ == "__main__":
    main()
