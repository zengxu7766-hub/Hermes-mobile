package io.hermes.android.runtime

import android.content.Context
import android.util.Base64
import java.util.concurrent.TimeUnit

/**
 * PRoot 下 Hermes gateway 的 control socket peer 身份检查修复。
 *
 * Linux 通过 SO_PEERCRED 读取连接进程的真实 uid（Android app uid，例如 10166），
 * 但 PRoot 把 os.getuid() 伪装成 0，导致 `uid != os.getuid()` 恒为真，客户端报
 * "Gateway inaccessible: unsafe_control_peer"，gateway 无法连接、命令全部失败。
 * 官方明确无配置开关可关闭该检查——只能在 guest 内 patch 这两个判定，让 peer
 * uid 与 os.getuid() 对齐。幂等执行；Hermes 更新覆盖后下次启动自动重打。
 */
object HermesPeerFix {
    private val PY = """
import os

MARK1 = "return os.getuid()  # hermes-mobile-proot-fix"
MARK2 = "or False or home_mode_unsafe"
OLD = "or info.st_uid != os.getuid() or"

def find_files(name):
    out, seen = [], set()
    for root in ("/root", "/opt", "/home", "/usr/local"):
        if not os.path.isdir(root):
            continue
        for dp, dns, fns in os.walk(root, followlinks=True):
            real = os.path.realpath(dp)
            if real in seen:
                dns[:] = []
                continue
            seen.add(real)
            if name in fns:
                out.append(os.path.join(dp, name))
    return out

changed = 0
for p in find_files("gateway_runtime_discovery.py"):
    try:
        src = open(p, encoding="utf-8").read()
        if MARK1 in src:
            continue
        lines = src.split("\n")
        for i, ln in enumerate(lines):
            if ln.startswith("def socket_peer_uid("):
                lines.insert(i + 1, "    " + MARK1)
                open(p, "w", encoding="utf-8").write("\n".join(lines))
                print("PEERFIX discovery:", p); changed += 1
                break
    except Exception as e:
        print("PEERFIX skip:", p, e)

for p in find_files("control_socket.py"):
    try:
        src = open(p, encoding="utf-8").read()
        if MARK2 in src or OLD not in src:
            continue
        open(p, "w", encoding="utf-8").write(src.replace(OLD, "or False or", 1))
        print("PEERFIX control_socket:", p); changed += 1
    except Exception as e:
        print("PEERFIX skip:", p, e)

print("PEERFIX done, changed:", changed)
""".trimIndent()

    fun patch(context: Context) {
        runCatching {
            val b64 = Base64.encodeToString(PY.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val script = """
                echo '$b64' | base64 -d > /tmp/_hermes_peerfix.py
                python3 /tmp/_hermes_peerfix.py
            """.trimIndent()
            val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc", script).start()
            val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }
                .getOrDefault("")
            if (!proc.waitFor(40, TimeUnit.SECONDS)) proc.destroyForcibly()
            RuntimeStore.log(context, LogCategory.RUNTIME).append("[peerfix] $out")
        }
    }
}
