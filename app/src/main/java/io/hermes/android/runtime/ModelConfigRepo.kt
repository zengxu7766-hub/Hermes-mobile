package io.hermes.android.runtime

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * 模型配置：统一约定密钥环境变量名 [KEY_ENV]。
 * config.yaml 的 model 段只写引用 api_key: ${KEY_ENV}，密钥明文只写 .env。
 * 首次安装(仅 model 段)与已有配置(providers 段)都能读取；保存统一写 model 段。
 */
object ModelConfigRepo {
    /** 密钥变量固定名：弹窗展示它，config.yaml 用它引用，.env 用它存值。 */
    const val KEY_ENV = "HERMES_MODEL_API_KEY"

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
        // 优先读 model 段(default/base_url/api_key 引用)；回退 providers 段(api/key_env)兼容已有配置。
        // 密钥从 .env 按变量名取出：model.api_key 是 ${VAR} 引用，或 providers.key_env 指向的变量。
        val py = """
import os,json,re
home=os.environ['HERMES_HOME']
cfg=open(home+'/config.yaml',encoding='utf-8').read()
lines=cfg.splitlines()
start=None;end=len(lines)
for i,l in enumerate(lines):
    if l.startswith('model:'): start=i;continue
    if start is not None and i>start and l and not l[0].isspace() and not l.lstrip().startswith('#'):
        end=i;break
seg=lines[start+1:end] if start is not None else []
def get(seg,key):
    for l in seg:
        m=re.match(r'^\s*'+re.escape(key)+r':\s*["\']?([^"\'\n#]+)',l)
        if m: return m.group(1).strip().strip('"\'')
    return ''
model=get(seg,'default') or get(seg,'model') or get(seg,'name')
base=get(seg,'base_url')
ref=get(seg,'api_key')
env={}
try:
    for l in open(home+'/.env',encoding='utf-8'):
        if '=' in l and not l.lstrip().startswith('#'):
            k,v=l.rstrip('\n').split('=',1);env[k]=v
except Exception: pass
key=''
m=re.match(r'\$\{([A-Z0-9_]+)\}',ref)
if m: key=env.get(m.group(1),'')
# 回退：model 段无 base_url/key（已有配置用 providers 段）
if not base:
    for i,l in enumerate(lines):
        mm=re.match(r'^    api:\s*(https?://[^\s"\']+)',l)
        if mm:
            base=mm.group(1)
            for j in range(i+1,min(i+8,len(lines))):
                kk=re.search(r'key_env:\s*["\']?([A-Z0-9_]+)',lines[j])
                if kk:
                    if not key: key=env.get(kk.group(1),'')
                    break
            break
names=[];ctx={}
try:
    d=json.load(open(home+'/provider_models_cache.json',encoding='utf-8'))
    for k,v in d.items():
        if base and base in k:
            names=v.get('models',[]);break
except Exception: pass
try:
    d=json.load(open(home+'/cache/endpoint_model_metadata.json',encoding='utf-8'))
    for k,v in d.items():
        if base and base in k:
            for n,meta in v.get('models',{}).items(): ctx[n]=meta.get('context_length',0)
            break
except Exception: pass
print(json.dumps({'base':base,'key':key,'model':model,'names':names,'ctx':ctx},ensure_ascii=False))
""".trimIndent()
        val line = runPy(context, py).lines().lastOrNull { it.trim().startsWith("{") } ?: "{}"
        val obj = try { org.json.JSONObject(line) } catch (e: Exception) { org.json.JSONObject() }
        val base = obj.optString("base", "")
        val model = obj.optString("model", "")
        val key = obj.optString("key", "")
        val names = obj.optJSONArray("names")?.let { arr -> (0 until arr.length()).map { arr.optString(it) } } ?: emptyList()
        val ctxObj = obj.optJSONObject("ctx")
        val entries = names.map { n -> ModelEntry(n, ctxObj?.optLong(n) ?: 0L) }
        Config(base, key, model, entries)
    }

    /**
     * 保存并应用：model 段写 base_url 与 api_key(${KEY_ENV}) 引用、密钥写 .env、
     * 用官方 config set 设 model.default。config.yaml 不含明文密钥。写完读回校验。
     */
    suspend fun saveAndApply(context: Context, endpoint: String, apiKey: String, model: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (model.isBlank() || !model.matches(Regex("[A-Za-z0-9._:/-]+")))
            return@withContext false to "invalid model name"
        if (!endpoint.matches(Regex("https?://[^\\s]+")))
            return@withContext false to "invalid endpoint"
        val argsB64 = b64(org.json.JSONObject().put("endpoint", endpoint).put("key", apiKey).put("keyEnv", KEY_ENV).toString())
        val py = """
import os,json,base64,re
home=os.environ['HERMES_HOME']
a=json.loads(base64.b64decode('__ARGS__'))
p=home+'/config.yaml'
cfg=open(p,encoding='utf-8').read()
lines=cfg.splitlines()
start=None;end=len(lines)
for i,l in enumerate(lines):
    if l.startswith('model:'): start=i;continue
    if start is not None and i>start and l and not l[0].isspace() and not l.lstrip().startswith('#'):
        end=i;break
if start is None: raise RuntimeError('NO_MODEL_SECTION')
seg=lines[start+1:end]
def set_key(seg,key,val):
    pat=re.compile(r'^(\s*)'+re.escape(key)+r':')
    for i,l in enumerate(seg):
        m=pat.match(l)
        if m: seg[i]=m.group(1)+key+': "'+val+'"';return seg
    seg.insert(0,'  '+key+': "'+val+'"');return seg
seg=set_key(seg,'base_url',a['endpoint'])
seg=set_key(seg,'api_key',chr(36)+'{'+a['keyEnv']+'}')
out=lines[:start+1]+seg+lines[end:]
open(p,'w',encoding='utf-8').write('\n'.join(out)+'\n')
ep=home+'/.env'
env=[]
try: env=open(ep,encoding='utf-8').read().splitlines()
except Exception: pass
done=False
for i,l in enumerate(env):
    if '=' in l and l.split('=',1)[0]==a['keyEnv']:
        env[i]=a['keyEnv']+'='+a['key'];done=True;break
if not done: env.append(a['keyEnv']+'='+a['key'])
open(ep,'w',encoding='utf-8').write('\n'.join(env)+'\n')
os.chmod(ep,0o600)
print('OK')
""".trimIndent().replace("__ARGS__", argsB64)
        val out = runPy(context, py)
        if (!out.contains("OK")) return@withContext false to out.trim().take(200)
        val verify = exec(context, "export HOME=/root HERMES_HOME=/root/.hermes; export PATH=/root/.local/bin:\$PATH; " +
            "hermes config set model.default '$model' >/dev/null 2>&1; " +
            "echo __M=\$(hermes config get model.default 2>/dev/null); " +
            "echo __E=\$(hermes config get model.base_url 2>/dev/null)")
        val mOk = Regex("__M=(.*)").find(verify)?.groupValues?.get(1)?.trim() == model
        val eOk = Regex("__E=(.*)").find(verify)?.groupValues?.get(1)?.trim() == endpoint
        (mOk && eOk) to if (mOk && eOk) "OK" else "verify failed: model=$mOk endpoint=$eOk"
    }

    /** 拉取模型：用传入的 endpoint/key 发 GET /models，刷新本地缓存，返回模型列表。 */
    suspend fun fetchModels(context: Context, endpoint: String, apiKey: String): Result<List<ModelEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            if (!endpoint.matches(Regex("https?://[^\\s]+"))) throw IllegalArgumentException("invalid endpoint")
            val argsB64 = b64(org.json.JSONObject().put("endpoint", endpoint).put("key", apiKey).toString())
            val py = """
import os,json,base64,urllib.request,time
home=os.environ['HERMES_HOME']
a=json.loads(base64.b64decode('__ARGS__'))
req=urllib.request.Request(a['endpoint'].rstrip('/')+'/models',headers={'Authorization':'Bearer '+a['key'],'Content-Type':'application/json'})
data=json.load(urllib.request.urlopen(req,timeout=20))
ids=[m.get('id') for m in data.get('data',[]) if m.get('id')]
if not ids: raise RuntimeError('EMPTY_MODELS')
pc=home+'/provider_models_cache.json'
try: d=json.load(open(pc,encoding='utf-8'))
except Exception: d={}
d[a['endpoint']]={'at':time.time(),'models':ids}
open(pc,'w',encoding='utf-8').write(json.dumps(d,ensure_ascii=False,indent=1))
ec=home+'/cache/endpoint_model_metadata.json'
try: e=json.load(open(ec,encoding='utf-8'))
except Exception: e={}
e[a['endpoint']]={'at':time.time(),'models':{x:{'name':x,'context_length':0} for x in ids}}
os.makedirs(os.path.dirname(ec),exist_ok=True)
open(ec,'w',encoding='utf-8').write(json.dumps(e,ensure_ascii=False,indent=1))
print(json.dumps(ids,ensure_ascii=False))
""".trimIndent().replace("__ARGS__", argsB64)
            val line = runPy(context, py).lines().lastOrNull { it.trim().startsWith("[") }
                ?: throw IllegalStateException("fetch failed")
            val arr = org.json.JSONArray(line)
            (0 until arr.length()).map { ModelEntry(arr.optString(it)) }
        }
    }

    /** 测试连接：GET /models 计时，返回毫秒。 */
    suspend fun testConnection(context: Context, endpoint: String, apiKey: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (!endpoint.matches(Regex("https?://[^\\s]+"))) throw IllegalArgumentException("invalid endpoint")
            val argsB64 = b64(org.json.JSONObject().put("endpoint", endpoint).put("key", apiKey).toString())
            val py = """
import os,json,base64,urllib.request,time
a=json.loads(base64.b64decode('__ARGS__'))
req=urllib.request.Request(a['endpoint'].rstrip('/')+'/models',headers={'Authorization':'Bearer '+a['key'],'Content-Type':'application/json'})
t=time.time()
urllib.request.urlopen(req,timeout=20).read(1)
print(int((time.time()-t)*1000))
""".trimIndent().replace("__ARGS__", argsB64)
            runPy(context, py).lines().lastOrNull { it.trim().toIntOrNull() != null }?.trim()?.toInt()
                ?: throw IllegalStateException("test failed")
        }
    }
}
