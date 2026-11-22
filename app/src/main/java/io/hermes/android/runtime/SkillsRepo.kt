package io.hermes.android.runtime

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Hermes 技能读写：
 *  - 列表：hermes skills list 解析 Name/Category/Status
 *  - 开关：读写 config.yaml 的 skills.disabled（即时生效）
 */
object SkillsRepo {
    data class Skill(val name: String, val category: String, val enabled: Boolean)
    data class Category(val name: String, val skills: List<Skill>)

    private fun b64(s: String): String = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun hermesEnv() = """
        export HOME=/root
        export HERMES_HOME=/root/.hermes
        export PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin
    """.trimIndent()

    private suspend fun run(context: Context, script: String, timeout: Long): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc", "${hermesEnv()}\n$script").start()
            val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
            if (!proc.waitFor(timeout, TimeUnit.SECONDS)) proc.destroyForcibly()
            proc.exitValue() to out
        }

    /** python 脚本经 base64 传入，避免 shell 转义与三引号 $ 插值问题。 */
    private suspend fun runPy(context: Context, py: String): Pair<Int, String> =
        run(context, "echo ${b64(py)} | base64 -d > /tmp/_hermes_skills.py && python3 /tmp/_hermes_skills.py", 30)

    /** 读取所有技能并按分类分组；失败返回空。 */
    suspend fun list(context: Context): List<Category> = withContext(Dispatchers.IO) {
        val (code, out) = run(context, "hermes skills list 2>&1", 60)
        if (code != 0) return@withContext emptyList()
        val skills = out.lineSequence().mapNotNull { line ->
            if (!line.contains("│")) return@mapNotNull null
            val cols = line.split("│").map { it.trim() }
            if (cols.size < 6) return@mapNotNull null
            val name = cols[1]
            val category = cols[2].ifEmpty { "other" }
            val status = cols[5]
            if (name.isEmpty() || name == "Name" || name.startsWith("━")) return@mapNotNull null
            Skill(name, category, status == "enabled")
        }.toList()
        skills.groupBy { it.category }
            .map { (cat, list) -> Category(cat, list.sortedBy { it.name }) }
            .sortedBy { it.name }
    }

    /** 设置某技能启用/禁用：即时写 config.yaml 的 skills.disabled。返回是否成功。 */
    suspend fun setEnabled(context: Context, name: String, enabled: Boolean): Boolean {
        // 防注入：技能名只允许字母数字、下划线、连字符
        if (!name.matches(Regex("[A-Za-z0-9_-]+"))) return false
        val py = """
p='/root/.hermes/config.yaml'
lines=open(p,encoding='utf-8').read().splitlines()
name='${name}'; enabled=${if (enabled) "True" else "False"}
s=next((i for i,l in enumerate(lines) if l=='skills:'),None)
if s is None: sys.exit(1)
e=len(lines)
for i in range(s+1,len(lines)):
    l=lines[i]
    if l and not l[0].isspace() and not l.lstrip().startswith('#'): e=i;break
# 读出现有 disabled
dis=[]; dline=-1
for i in range(s+1,e):
    if lines[i].strip().startswith('disabled:'):
        dline=i; j=i+1
        while j<e and lines[j].strip().startswith('- '): dis.append(lines[j].strip()[2:]);j+=1
        break
if enabled: dis=[d for d in dis if d!=name]
else:
    if name not in dis: dis.append(name)
# 删除旧 disabled 块
out=[];i=s+1
while i<e:
    if lines[i].strip().startswith('disabled:'):
        i+=1
        while i<e and lines[i].strip().startswith('- '): i+=1
        continue
    out.append(lines[i]);i+=1
insert=['  disabled:']+['    - '+d for d in sorted(dis)] if dis else []
new=lines[:s+1]+insert+out+lines[e:]
open(p,'w',encoding='utf-8').write('\n'.join(new)+'\n')
print('ok')
""".trimIndent()
        val (code, out) = runPy(context, py)
        return code == 0 && out.contains("ok")
    }
}
