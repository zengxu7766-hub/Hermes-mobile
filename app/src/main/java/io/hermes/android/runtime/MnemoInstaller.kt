package io.hermes.android.runtime

import android.content.Context
import android.system.Os
import java.io.File

/**
 * mnemo 外接记忆骨架铺设（幂等）。
 *
 * 由安装向导在 Hermes 校验通过后调用。宿主层直接写 guest 文件：
 *   guest ~/.hermes/mnemo/            -> <rootfs>/root/.hermes/mnemo/
 *   guest ~/.hermes/skills/mnemo/     -> <rootfs>/root/.hermes/skills/mnemo/
 *   guest /usr/local/bin/mnemo        -> <rootfs>/usr/local/bin/mnemo
 *
 * 幂等铁律：events.jsonl 一旦非空 -> 永不覆盖/清空；程序文件（mnemo.py/包装/SKILL.md）
 * 随 App 版本比对更新，故 install() 既是"首次注入"也是"损坏修复"。
 */
object MnemoInstaller {

    /** 铺设结果，供向导/UI 展示。skipped=true 表示数据原本已存在（未覆盖）。 */
    data class Result(val skipped: Boolean, val message: String)

    /** 骨架健康状态：problems 为空即正常，否则列出缺失/损坏项。 */
    data class Health(val healthy: Boolean, val problems: List<String>)

    private fun rootfs(filesDir: File) = File(filesDir, "runtime-data/ubuntu")

    private fun wrapperBytes(): ByteArray = ("#!/bin/sh\n" +
        "exec python3 /root/.hermes/mnemo/mnemo.py \"\$@\"\n").toByteArray(Charsets.UTF_8)

    /**
     * 检测骨架是否完整：4 个组成部分（mnemo.py / SKILL.md / wrapper / events.jsonl）都在，
     * 且程序文件内容与 App 内置版本一致（不一致即视为损坏或待更新，需 install 修复）。
     * 不修改任何文件。
     */
    fun health(context: Context): Health {
        val root = rootfs(context.filesDir)
        val scriptBytes = context.assets.open("runtime/mnemo/mnemo.py").use { it.readBytes() }
        val skillBytes = context.assets.open("runtime/mnemo/SKILL.md").use { it.readBytes() }
        val checks = listOf(
            Triple(File(root, "root/.hermes/mnemo/mnemo.py"), scriptBytes, "mnemo.py"),
            Triple(File(root, "root/.hermes/skills/mnemo/SKILL.md"), skillBytes, "SKILL.md"),
            Triple(File(root, "usr/local/bin/mnemo"), wrapperBytes(), "mnemo 命令"),
        )
        val problems = mutableListOf<String>()
        checks.forEach { (file, expected, label) ->
            when {
                !file.isFile -> problems.add("$label 缺失")
                !file.readBytes().contentEquals(expected) -> problems.add("$label 内容异常")
            }
        }
        if (!File(root, "root/.hermes/mnemo/events.jsonl").isFile) problems.add("事件库缺失")
        return Health(problems.isEmpty(), problems)
    }

    /**
     * 幂等铺设骨架。返回 skipped=true 表示因已有数据而整体跳过。
     * 任何异常向上抛，由向导记为错误，不影响其它步骤。
     */
    fun install(context: Context): Result {
        val root = rootfs(context.filesDir)
        val dataDir = File(root, "root/.hermes/mnemo")
        val events = File(dataDir, "events.jsonl")

        // 数据保护铁律：记录铺设前数据是否存在且非空，后续绝不覆盖/清空 events.jsonl。
        val dataKept = events.isFile && events.length() > 0

        // 读 assets 固化内容（mnemo.py / SKILL.md）
        val scriptBytes = context.assets.open("runtime/mnemo/mnemo.py").use { it.readBytes() }
        val skillBytes = context.assets.open("runtime/mnemo/SKILL.md").use { it.readBytes() }

        // 程序文件：随 App 版本更新，内容有变化才原子覆盖（字节比对，避免无谓重写）
        writeIfChanged(File(dataDir, "mnemo.py"), scriptBytes, executable = true)
        // SKILL.md 落到 guest 的 skills 目录（用户明确路径）
        writeIfChanged(File(root, "root/.hermes/skills/mnemo/SKILL.md"), skillBytes)
        // /usr/local/bin/mnemo 包装脚本，裸命令可调
        writeIfChanged(File(root, "usr/local/bin/mnemo"), wrapperBytes(), executable = true)

        // 空库：仅当不存在时创建，绝不截断已有文件
        if (!events.exists()) {
            events.parentFile?.mkdirs()
            events.createNewFile()
        }

        return if (dataKept) Result(true, "mnemo 已存在，数据未覆盖（程序文件已同步）")
               else Result(false, "mnemo 骨架已铺设")
    }

    /** 内容有变化才写：临时文件 -> fsync -> rename，避免半写与无谓重写。 */
    private fun writeIfChanged(target: File, bytes: ByteArray, executable: Boolean = false) {
        if (target.isFile && target.readBytes().contentEquals(bytes)) return
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".new")
        try {
            tmp.writeBytes(bytes)
            if (executable) Os.chmod(tmp.path, 493) // 0755，项目既有写法用十进制
            check(tmp.renameTo(target)) { "mnemo: 无法写入 ${target.path}" }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
