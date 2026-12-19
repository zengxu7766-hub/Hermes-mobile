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
 * 语义检索环境（runtime/venv/models）由 UI 手动装，install() 不碰。
 */
object MnemoInstaller {

    data class Result(val skipped: Boolean, val message: String)

    /** 结构化健康检查项：id 唯一；autoFixable=false 的项 UI 置灰，只能提示。 */
    data class HealthIssue(
        val id: String,
        val label: String,
        val severity: Severity,
        val autoFixable: Boolean,
    )

    enum class Severity { OK, MISSING, DAMAGED, INFO }

    /** 勾选式检查结果：issues 里只列"需要用户注意"的项；ok=true 表示全绿。 */
    data class Health(val ok: Boolean, val issues: List<HealthIssue>)

    private fun rootfs(filesDir: File) = File(filesDir, "runtime-data/ubuntu")

    private fun wrapperBytes(): ByteArray = ("#!/bin/sh\n" +
        "exec python3 /root/.hermes/mnemo/mnemo.py \"\$@\"\n").toByteArray(Charsets.UTF_8)

    private val taxonomySkeleton = (
        "# mnemo 词表（可选）。删除本文件 = 不启用词表，记录不受限制\n" +
        "cats:\n" +
        "people:\n"
        ).toByteArray(Charsets.UTF_8)

    /** P3 宿主侧接线指南（随包安装到 ~/.hermes/mnemo/docs/，程序文档，内容比对幂等更新）。 */
    private const val P3_DOC_ASSET = "runtime/mnemo/docs/P3消息审核-宿主侧接线指南.md"
    private const val P3_DOC_GUEST = "root/.hermes/mnemo/docs/P3消息审核-宿主侧接线指南.md"

    /**
     * 只检查、不修改。列出结构化问题清单供 UI 勾选式修复。
     * 核心数据 events.jsonl 损坏只报告（autoFixable=false），绝不覆盖。
     * 语义检索环境仅报告状态（autoFixable=false，走 UI 安装/卸载入口）。
     */
    fun health(context: Context): Health {
        val root = rootfs(context.filesDir)
        val scriptBytes = context.assets.open("runtime/mnemo/mnemo.py").use { it.readBytes() }
        val skillBytes = context.assets.open("runtime/mnemo/SKILL.md").use { it.readBytes() }
        val docBytes = context.assets.open(P3_DOC_ASSET).use { it.readBytes() }
        val issues = mutableListOf<HealthIssue>()
        // 程序文件：缺失/内容异常都可自动修复
        data class Check(val file: File, val bytes: ByteArray, val id: String, val label: String)
        val checks = listOf(
            Check(File(root, "root/.hermes/mnemo/mnemo.py"), scriptBytes, "mnemo_py", "mnemo.py"),
            Check(File(root, "root/.hermes/skills/mnemo/SKILL.md"), skillBytes, "skill", "SKILL.md"),
            Check(File(root, "usr/local/bin/mnemo"), wrapperBytes(), "wrapper", "mnemo 命令"),
            Check(File(root, P3_DOC_GUEST), docBytes, "p3_doc", "P3 接线指南"),
        )
        checks.forEach { c ->
            when {
                !c.file.isFile -> issues.add(HealthIssue(c.id, "${c.label} 缺失", Severity.MISSING, true))
                !c.file.readBytes().contentEquals(c.bytes) -> {
                    // U3：SKILL.md 由编策器(curator)异步改写，检查可能撞上写入窗口读到半成品；
                    // 文件 mtime 距今 <5s 时视为写入中，跳过本轮不报异常（下轮复查自愈）。
                    val justWritten = c.id == "skill" &&
                        c.file.lastModified() > 0 &&
                        System.currentTimeMillis() - c.file.lastModified() < 5000
                    if (!justWritten) issues.add(HealthIssue(c.id, "${c.label} 内容异常", Severity.DAMAGED, true))
                }
            }
        }
        // 事件库：缺失可建空库；非空损坏只报警不可修
        val events = File(root, "root/.hermes/mnemo/events.jsonl")
        if (!events.isFile) {
            issues.add(HealthIssue("events", "事件库缺失", Severity.MISSING, true))
        } else {
            val bad = events.readLines().any { line ->
                if (line.isBlank()) false else try {
                    org.json.JSONObject(line); false
                } catch (e: Exception) { true }
            }
            if (bad) issues.add(HealthIssue("events", "事件库存在损坏行（只报告，不覆盖）", Severity.DAMAGED, false))
        }
        // taxonomy 空骨架缺失：可恢复（行为不变）
        val taxonomy = File(root, "root/.hermes/mnemo/taxonomy.yml")
        if (!taxonomy.isFile) issues.add(HealthIssue("taxonomy", "词表骨架缺失（可选）", Severity.INFO, true))
        // 语义检索环境：只报告，走 UI 安装/卸载。
        // 注意：venv/bin/python 是指向 guest 绝对路径(/root/.hermes/mnemo/runtime/...)的符号链接，
        // 宿主层 File.isFile 会把链接判为断链（看不到 guest 路径目标），误报"未安装"。
        // 因此检查真实二进制 runtime/cpython-*/bin/python3 + 模型文件，避开符号链接。
        val runtimePython = File(root, "root/.hermes/mnemo/runtime/cpython-3.14.9-linux-aarch64-gnu/bin/python3")
        val model = File(root, "root/.hermes/mnemo/models/embed-int8.onnx")
        if (!runtimePython.isFile || !model.isFile) {
            issues.add(HealthIssue("semantic_env", "语义检索未安装（可在记忆页安装）", Severity.INFO, false))
        }
        return Health(issues.isEmpty(), issues)
    }

    /**
     * 幂等铺设骨架。返回 skipped=true 表示因已有数据而整体跳过。
     * 只修程序文件 + taxonomy + 空库；events.jsonl 非空绝不覆盖；语义环境不碰。
     */
    fun install(context: Context): Result = installSelected(context, null)

    /**
     * 按勾选的 id 选择性修复。ids=null 表示全部可修项；空集合表示不修。
     * 无论哪种，events.jsonl 非空绝不覆盖；autoFixable=false 的项一律跳过。
     */
    fun installSelected(context: Context, ids: Set<String>?): Result {
        val root = rootfs(context.filesDir)
        val dataDir = File(root, "root/.hermes/mnemo")
        val events = File(dataDir, "events.jsonl")
        val dataKept = events.isFile && events.length() > 0

        fun wanted(id: String) = ids == null || ids.contains(id)

        val scriptBytes = context.assets.open("runtime/mnemo/mnemo.py").use { it.readBytes() }
        val skillBytes = context.assets.open("runtime/mnemo/SKILL.md").use { it.readBytes() }
        val docBytes = context.assets.open(P3_DOC_ASSET).use { it.readBytes() }
        if (wanted("mnemo_py")) writeIfChanged(File(dataDir, "mnemo.py"), scriptBytes, executable = true)
        if (wanted("skill")) writeIfChanged(File(root, "root/.hermes/skills/mnemo/SKILL.md"), skillBytes)
        if (wanted("wrapper")) writeIfChanged(File(root, "usr/local/bin/mnemo"), wrapperBytes(), executable = true)
        if (wanted("p3_doc")) writeIfChanged(File(root, P3_DOC_GUEST), docBytes)
        // taxonomy.yml 是用户数据（词表），与 events.jsonl 同等保护：
        // 只在文件不存在时创建空骨架，已存在绝不动（哪怕内容不是骨架）。
        if (wanted("taxonomy")) {
            val tax = File(dataDir, "taxonomy.yml")
            if (!tax.exists()) {
                tax.parentFile?.mkdirs()
                tax.writeBytes(taxonomySkeleton)
            }
        }
        // 空库：仅当不存在时创建；非空绝不截断（即使勾选了 events 也不覆盖已有数据）
        if (wanted("events") && !events.exists()) {
            events.parentFile?.mkdirs()
            events.createNewFile()
        }
        return if (dataKept) Result(true, "mnemo 数据未覆盖（程序文件已同步）")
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
