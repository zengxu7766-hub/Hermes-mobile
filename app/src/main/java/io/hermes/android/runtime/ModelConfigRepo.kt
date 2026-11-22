package io.hermes.android.runtime

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.concurrent.TimeUnit

/**
 * 模型配置读取：从 guest 的 config.yaml / .env / 模型缓存读取当前值用于展示。
 * 本阶段只读展示，不写回（拉取模型/测试连接/保存均为 UI 占位）。
 */
object ModelConfigRepo {

    data class Config(
        val baseUrl: String = "",
        val apiKey: String = "",
        val model: String = "",
        val models: List<ModelEntry> = emptyList(),
    )

    data class ModelEntry(val name: String, val contextLength: Long = 0)

    private fun b64(s: String): String = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun exec(context: Context, script: String): String {
        val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc", script).start()
        val out = runCatching { proc.inputStream.bufferedReader().use { it.readText() } }.getOrDefault("")
        if (!proc.waitFor(20, TimeUnit.SECONDS)) proc.destroyForcibly()
        return out
    }

    /** python 脚本经 base64 传入，避免 shell 转义与 Kotlin 三引号 $ 插值问题。 */
    private fun runPy(context: Context, py: String): String {
        val home = "/root/.hermes"
        return exec(context, "echo ${b64(py)} | base64 -d > /tmp/_hermes_model_cfg.py && HERMES_HOME=$home python3 /tmp/_hermes_model_cfg.py")
    }

    suspend fun read(context: Context): Config = withContext(Dispatchers.IO) {
        // python：解析 config.yaml 拿到 model.default、providers.<name>.api 与 key_env，
        // 再从 .env 取密钥，从 provider_models_cache.json + endpoint_model_metadata.json 取模型列表与上下文长度。
        val py = """
import os,json,re
home=os.environ['HERMES_HOME']
cfg=open(home+'/config.yaml',encoding='utf-8').read()
model=''
m=re.search(r'^model:\s*\n(?:(?:[ \t]+.*)?\n)*?[ \t]+default:\s*["\']?([^"\'\n#]+)',cfg,re.M)
if m: model=m.group(1).strip().strip('"\'')
provider=''
m=re.search(r'^[ \t]+provider:\s*["\']?([^"\'\n#]+)',cfg,re.M)
if m: provider=m.group(1).strip().strip('"\'')
short=provider.split(':')[-1]
# providers 段：定位 api 行，紧邻其后找 key_env（config 里别处也有 key_env，不能用全局首个）
base=''; key_env=''
lines=cfg.splitlines()
for i,l in enumerate(lines):
    m=re.match(r'^    api:\s*(https?://[^\s"\']+)',l)
    if m:
        base=m.group(1)
        for j in range(i+1,min(i+8,len(lines))):
            k=re.search(r'key_env:\s*["\']?([A-Z0-9_]+)',lines[j])
            if k: key_env=k.group(1); break
        break
key=''
env={}
try:
    for l in open(home+'/.env',encoding='utf-8'):
        if '=' in l and not l.lstrip().startswith('#'):
            k,v=l.rstrip('\n').split('=',1); env[k]=v
except Exception: pass
if key_env: key=env.get(key_env,'')
names=[]
ctx={}
try:
    d=json.load(open(home+'/provider_models_cache.json',encoding='utf-8'))
    for k,v in d.items():
        if short.replace('.','') and short in k:
            names=v.get('models',[]); break
except Exception: pass
try:
    d=json.load(open(home+'/cache/endpoint_model_metadata.json',encoding='utf-8'))
    for k,v in d.items():
        if base and base in k:
            for n,meta in v.get('models',{}).items(): ctx[n]=meta.get('context_length',0)
            break
except Exception: pass
out={'base':base,'key':key,'model':model,'names':names,'ctx':ctx}
print(json.dumps(out,ensure_ascii=False))
""".trimIndent()
        val line = runPy(context, py).lines().lastOrNull { it.trim().startsWith("{") } ?: "{}"
        val obj = try { org.json.JSONObject(line) } catch (e: Exception) { org.json.JSONObject() }
        val base = obj.optString("base", "")
        val model = obj.optString("model", "")
        val key = obj.optString("key", "")
        val names = obj.optJSONArray("names")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
        val ctxObj = obj.optJSONObject("ctx")
        val entries = names.map { n ->
            val len = ctxObj?.optLong(n) ?: 0L
            ModelEntry(n, len)
        }
        Config(base, key, model, entries)
    }
}
