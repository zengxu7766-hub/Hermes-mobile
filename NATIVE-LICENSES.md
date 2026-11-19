# Native libraries

This project ships prebuilt PRoot native libraries in
`app/src/main/jniLibs/arm64-v8a/`. They are distributed as separate binaries
and are not part of the MIT-licensed Kotlin/Compose application code.

| Library | Purpose | Upstream | License |
| --- | --- | --- | --- |
| `libproot.so`, `libproot-loader.so`, `libproot-loader32.so` | Rootless ptrace-based `chroot`/bind-mount emulation | [termux/proot](https://github.com/termux/proot) (via [Complete Linux Installer](https://github.com/devwithzachary/LinuxOnAndroid)) | GPL-2.0-or-later |
| `libtalloc.so`, `libtalloc.so.2` | Hierarchical memory allocator required by PRoot | [Samba talloc](https://gitlab.com/samba-team/samba) | LGPL-3.0-or-later |
| `libandroid-shmem.so` | System V shared memory → Android ashmem/memfd translation | [termux/libandroid-shmem](https://github.com/termux/libandroid-shmem) | BSD-2-Clause |

The two launchers `libprocess-runner.so` and `libterminal-runner.so` are compiled
from this project's own `native/*.c` (MIT, see root LICENSE) by
`tools/prepare_native_libs.py`.

Source code for the GPL/LGPL components is available from their respective
upstream repositories listed above. The binary build recipes and provenance are
documented by the upstream Complete Linux Installer project in its
`external/PROVENANCE.md`.
