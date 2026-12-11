package io.hermes.android

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.activity.enableEdgeToEdge
import io.hermes.android.runtime.HermesGateway

/** 简洁的 Hermes Web 管理后台（Webapp，端口取自 [HermesGateway.DASHBOARD_PORT]）WebView 容器。 */
class HermesWebActivity : LocalizedActivity() {
    private lateinit var webView: WebView
    /** 待注入的 Webapp 凭据；为空表示读不到，走官方流程。 */
    private var pendingToken: String? = null
    // 网页端是浅色背景（--theme-background-seed: #f8faff），状态栏用深色图标才看得清。
    // 基类 onPostCreate 会按此值设置 APPEARANCE_LIGHT_STATUS_BARS（深色图标）。
    override val lightStatusIcons: Boolean get() = true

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
        // 不再显示顶部标题栏：网页端自己就是完整界面，多一条"Hermes 网页端"只是占地方。
        // 刷新改为下拉手势不可靠，所以保留返回键导航；需要刷新时重进即可。

        // 沉浸式状态栏：内容延伸到状态栏底下，状态栏透明，由网页自身的浅色背景填充。
        // enableEdgeToEdge 默认按系统深色模式选图标颜色，基类 onPostCreate 会再按
        // lightStatusIcons=true 纠正为深色图标（网页是浅色背景）。
        enableEdgeToEdge()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.WHITE)
            // 完全沉浸式：不加任何状态栏 padding，WebView 占满整个屏幕（含状态栏区域）。
            // 之前用 status_bar_height 加 padding 会挤压 WebView 高度，导致网页内部的
            // 输入框被顶出可视区域。网页顶部本身有一段空白，透明状态栏悬浮其上不遮挡内容。
        }
        // 隐藏青绿色进度分隔线：进度条移到工具栏上方且不显示（透明度0）
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 4)
            alpha = 0f
            visibility = View.GONE
        }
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
