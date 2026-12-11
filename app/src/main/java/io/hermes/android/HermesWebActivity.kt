package io.hermes.android

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import io.hermes.android.runtime.HermesGateway

/** 简洁的 Hermes Web 管理后台（Webapp，端口取自 [HermesGateway.DASHBOARD_PORT]）WebView 容器。 */
class HermesWebActivity : LocalizedActivity() {
    private lateinit var webView: WebView
    /** 待注入的 Webapp 凭据；为空表示读不到，走官方流程。 */
    private var pendingToken: String? = null
    // 网页端固定深色背景，状态栏用浅色图标；覆盖基类默认的深色图标。
    override val lightStatusIcons: Boolean get() = false

    /**
     * Webapp 在本标签页的凭据键，与官方前端 `apps/desktop/src/lib/browser-launch-session.ts`
     * 的 `webappSessionKey()` 保持逐字一致：`hermes.webapp.session.v1:<JSON.stringify([origin, basePath])>`。
     * basePath 为空串（未挂子路径），所以实际键是
     * `hermes.webapp.session.v1:["http://127.0.0.1:9120",""]`。
     */
    private fun sessionStorageKey(origin: String) = "hermes.webapp.session.v1:${"[\"$origin\",\"\"]"}"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: HermesGateway.DASHBOARD_URL
        title = AppText.get(R.string.ui_hermes_web)

        // 状态栏深色底 + 浅色字，与网页端深色主题一致，字体清晰可辨
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.statusBarColor = Color.parseColor("#1C1B1F")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 下移到状态栏以下：用兼容写法读取状态栏高度作为顶部内边距（minSdk26）
            val barId = resources.getIdentifier("status_bar_height", "dimen", "android")
            val statusBarHeight = if (barId > 0) resources.getDimensionPixelSize(barId) else 0
            setPadding(paddingLeft, paddingTop + statusBarHeight, paddingRight, paddingBottom)
            setBackgroundColor(Color.parseColor("#1C1B1F"))
        }
        // 隐藏青绿色进度分隔线：进度条移到工具栏上方且不显示（透明度0）
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 4)
            alpha = 0f
            visibility = View.GONE
        }
        // 顶部条：左侧固定显示"Hermes网页端"，右侧刷新按钮
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(16, 10, 8, 10)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val status = TextView(this).apply {
            text = AppText.get(R.string.ui_hermes_web)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val refresh = android.widget.ImageButton(this).apply {
            setImageResource(R.drawable.ic_restart)
            contentDescription = AppText.get(R.string.ui_refresh)
            layoutParams = LinearLayout.LayoutParams(96, 96)
            setOnClickListener { webView.reload() }
        }
        toolbar.addView(status)
        toolbar.addView(refresh)
        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.setSupportMultipleWindows(false)
            settings.userAgentString = "${settings.userAgentString} Hermes-Mobile"
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = TokenBootstrapClient()
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progress.progress = newProgress
                }
            }
        }
        root.addView(progress)
        root.addView(toolbar)
        root.addView(webView)
        setContentView(root)

        // Webapp 的凭据必须在该标签页的 sessionStorage 里，前端启动时才读得到
        // （`browser-transport.ts` 的 `browserBootstrap()` → `readWebappSession()`）。
        // 官方只通过一次性启动链接写入；手机上那条路走不通（见 readWebappSessionToken 注释），
        // 所以这里在导航前直接注入。
        pendingToken = runCatching { HermesGateway.readWebappSessionToken(this) }.getOrNull()
        webView.loadUrl(url)
    }

    /**
     * 把 Webapp 凭据写进本标签页的 sessionStorage。
     *
     * 时序要求严格：必须在 SPA 脚本执行前写好，否则前端先读到空值、判定未登录并停在登录门。
     * `loadUrl` + `evaluateJavascript` 不保证这个顺序，所以改成拦截首次导航：第一次请求
     * 目标地址时，先回一个只做写入和跳转的引导页；跳转后的正式页面再放行。引导页与 Webapp
     * 同源，因此 sessionStorage 归属正确。
     */
    private inner class TokenBootstrapClient : android.webkit.WebViewClient() {
        /** 已经放过引导页的地址；同一次加载里只拦一次，避免循环。 */
        private var bootstrapped = false

        override fun shouldInterceptRequest(
            view: WebView,
            request: android.webkit.WebResourceRequest,
        ): android.webkit.WebResourceResponse? {
            val token = pendingToken ?: return null
            if (bootstrapped) return null
            // 只拦主文档，资源请求照常放行。
            if (!request.isForMainFrame) return null
            bootstrapped = true
            return bootstrapResponse(request.url.toString(), token)
        }

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            bootstrapped = false
        }
    }

    /** 引导页：写入 sessionStorage 后立即跳转到真正的地址，不显示任何内容。 */
    private fun bootstrapResponse(url: String, token: String): android.webkit.WebResourceResponse {
        val origin = runCatching { java.net.URI(url).let { "${it.scheme}://${it.authority}" } }
            .getOrNull() ?: return android.webkit.WebResourceResponse("text/plain", "utf-8", null)
        val key = sessionStorageKey(origin)
        val html = """
            <!doctype html><meta charset="utf-8">
            <script>
            try{sessionStorage.setItem(${jsString(key)},${jsString(token)});}catch(e){}
            location.replace(${jsString(url)});
            </script>
        """.trimIndent()
        return android.webkit.WebResourceResponse(
            "text/html",
            "utf-8",
            html.byteInputStream(),
        ).apply {
            responseHeaders = mapOf(
                "Cache-Control" to "no-store",
                "Content-Security-Policy" to "default-src 'none'; script-src 'unsafe-inline'",
            )
        }
    }

    /** JSON 字符串字面量，避免 token 或键里的特殊字符破坏脚本。 */
    private fun jsString(value: String) = org.json.JSONObject.quote(value)

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
