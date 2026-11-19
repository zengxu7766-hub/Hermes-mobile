package io.hermes.android.runtime

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 消息通道配置仓库：读写 guest 内 Hermes 的 .env（QQ/微信/飞书凭证）与 config.yaml（enabled）。
 * 所有 python 脚本先 Base64 编码再在 guest 内解码执行——彻底避免 shell/Kotlin 的 $ 与引号转义坑。
 */
object MessagingConfigRepo {

    fun hermesHome(context: Context): String {
        val root = File(context.filesDir, "runtime-data/ubuntu")
        return listOf(
            "root/.hermes" to "/root/.hermes",
            "root/root/.local/share/hermes" to "/root/.local/share/hermes",
            "root/root/.hermes" to "/root/root/.hermes",
            "root/root/.hermes/hermes-agent/.hermes" to "/root/root/.hermes/hermes-agent/.hermes",
        ).firstOrNull { File(root, it.first + "/config.yaml").isFile }?.second ?: "/root/.hermes"
    }

    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun env(home: String) =
        "export HOME=/root\nexport HERMES_HOME=$home\nexport PATH=/root/.local/bin:/usr/local/bin:/usr/bin:/bin\n"

    private fun run(context: Context, home: String, script: String): String = runCatching {
        val proc = BootstrapRuntime(context).processBuilder("/bin/bash", "-lc", env(home) + script).start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }
        if (!proc.waitFor(25, TimeUnit.SECONDS)) proc.destroyForcibly()
        out
    }.getOrDefault("")

    /** 在 guest 内执行一段 python 脚本（脚本 Base64 传入，避免任何转义问题）。 */
    private fun runPy(context: Context, py: String): String {
        val home = hermesHome(context)
        return run(context, home, "echo ${b64(py)} | base64 -d > /tmp/_hermes_cfg.py && python3 /tmp/_hermes_cfg.py")
    }

    suspend fun readEnv(context: Context, keys: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        val keysB64 = b64(JSONArray(keys).toString())
        val py = "import os,json,base64\n" +
            "d={}\n" +
            "try:\n d=dict(l.rstrip('\\n').split('=',1) for l in open(os.environ['HERMES_HOME']+'/.env') if '=' in l and not l.lstrip().startswith('#'))\n" +
            "except Exception: pass\n" +
            "for k in json.loads(base64.b64decode('$keysB64')):\n" +
            " print(k+'\\t'+d.get(k,''))\n"
        runPy(context, py).lines().mapNotNull { line ->
            val parts = line.split("\t", limit = 2)
            if (parts.size == 2) parts[0] to parts[1] else null
        }.toMap()
    }

    /** 按键更新 .env（存在则改，不存在则追加），保留其它行，chmod 600。 */
    suspend fun writeEnv(context: Context, values: Map<String, String>): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val valsB64 = b64(JSONObject(values).toString())
            val py = "import os,json,base64\n" +
                "h=os.environ['HERMES_HOME']\n" +
                "p=h+'/.env'\n" +
                "vals=json.loads(base64.b64decode('$valsB64'))\n" +
                "lines=[]\n" +
                "try: lines=open(p).read().splitlines()\n" +
                "except Exception: pass\n" +
                "seen=set()\n" +
                "out=[]\n" +
                "for l in lines:\n" +
                "  if '=' in l and not l.lstrip().startswith('#'):\n" +
                "    k=l.split('=',1)[0].strip()\n" +
                "    if k in vals:\n" +
                "      out.append(k+'='+str(vals[k])); seen.add(k); continue\n" +
                "  out.append(l)\n" +
                "for k,v in vals.items():\n" +
                "  if k not in seen: out.append(k+'='+str(v))\n" +
                "os.makedirs(h,exist_ok=True)\n" +
                "open(p,'w').write('\\n'.join(out)+'\\n')\n" +
                "os.chmod(p,0o600)\n" +
                "print('OK')\n"
            val out = runPy(context, py)
            ("OK" in out) to out.trim()
        }

    suspend fun getEnabled(context: Context, key: String): Boolean = withContext(Dispatchers.IO) {
        run(context, hermesHome(context), "hermes config get $key 2>/dev/null").trim().equals("true", true)
    }

    suspend fun setEnabled(context: Context, key: String, enabled: Boolean): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val out = run(context, hermesHome(context),
                "hermes config set $key $enabled 2>&1; echo __RC=$?")
            val ok = Regex("__RC=(\\d+)").find(out)?.groupValues?.get(1) == "0"
            ok to out.replace(Regex("__RC=\\d+"), "").trim()
        }
}
