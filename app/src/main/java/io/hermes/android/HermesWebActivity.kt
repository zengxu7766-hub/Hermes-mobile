package io.hermes.android

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ProgressBar
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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

    // 悬浮菜单状态与按钮引用（成员级，避免局部函数前向引用）。
    private var fabExpanded = false
    private var fabMain: ImageButton? = null
    private var fabRefresh: ImageButton? = null
    private var fabHome: ImageButton? = null

    /** 展开/收起功能按钮。 */
    private fun toggleFab() {
        fabExpanded = !fabExpanded
        val show = if (fabExpanded) View.VISIBLE else View.GONE
        fabRefresh?.visibility = show
        fabHome?.visibility = show
    }

    /** 把两个功能按钮摆在主按钮左侧，并跟着主按钮移动。 */
    private fun positionFabActions(fabSize: Int, actionSize: Int) {
        val main = fabMain ?: return
        val lp = main.layoutParams as FrameLayout.LayoutParams
        val x = lp.leftMargin
        val y = lp.topMargin
        // 两个功能按钮上下排开，间隔 actionSize+12，避免互相重叠。
        // 横向智能避让：主按钮左边放得下就朝左展开，否则朝右，防止拖到左边时按钮跑出屏幕。
        val centerY = y + fabSize / 2
        val leftX = x - actionSize - 24
        val rightX = x + fabSize + 24
        val actionsX = if (leftX >= 0) leftX else rightX
        // 纵向同样避让：主按钮靠上时两个功能按钮整体下移，靠下时整体上移。
        val rootH = (fabMain?.parent as? View)?.height ?: 0
        var refreshY = centerY - actionSize - 12
        var homeY = centerY + 12
        if (refreshY < 0) { refreshY = 0; homeY = actionSize + 12 }
        if (homeY + actionSize > rootH && rootH > 0) {
            homeY = rootH - actionSize
            refreshY = (homeY - actionSize - 12).coerceAtLeast(0)
        }
        fabRefresh?.let {
            (it.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = actionsX.coerceAtLeast(0)
                topMargin = refreshY.coerceAtLeast(0)
            }
            it.layoutParams = it.layoutParams
        }
        fabHome?.let {
            (it.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = actionsX.coerceAtLeast(0)
                topMargin = homeY.coerceAtLeast(0)
            }
            it.layoutParams = it.layoutParams
        }
    }

    /**
     * 可拖动、可展开的悬浮菜单：主按钮常驻，点击展开"刷新/返回首页"两个功能按钮，
     * 拖动可把整个菜单移到屏幕任意位置。
     */
    private fun buildFab(root: FrameLayout) {
        val fabSize = 132
        val actionSize = 112
        val initialTop = 320

        val fabColor = androidx.core.content.ContextCompat.getColor(this, R.color.webview_fab_background)
        fun circularButton(icon: Int, desc: String): ImageButton = ImageButton(this).apply {
            setImageResource(icon)
            contentDescription = desc
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(fabColor)
            }
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setColorFilter(android.graphics.Color.WHITE)
        }

        val fab = circularButton(R.drawable.ic_more, AppText.get(R.string.ui_webview_menu)).apply {
            layoutParams = FrameLayout.LayoutParams(fabSize, fabSize).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
                leftMargin = 0
                topMargin = initialTop
            }
        }
        val btnRefresh = circularButton(R.drawable.ic_restart, AppText.get(R.string.ui_webview_refresh)).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(actionSize, actionSize).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
            }
            setOnClickListener { webView.reload(); toggleFab() }
        }
        val btnHome = circularButton(R.drawable.ic_home, AppText.get(R.string.ui_webview_back_to_app)).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(actionSize, actionSize).apply {
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
            }
            setOnClickListener { backToApp(); toggleFab() }
        }
        fabMain = fab
        fabRefresh = btnRefresh
        fabHome = btnHome

        // 拖动：按下记起点与原 margin，移动改 margin，松开若没移动则视为点击展开/收起。
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var moved = false
        fab.setOnTouchListener { v, event ->
            val lp = v.layoutParams as FrameLayout.LayoutParams
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    originX = lp.leftMargin
                    originY = lp.topMargin
                    moved = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) moved = true
                    lp.leftMargin = (originX + dx).coerceAtLeast(0)
                        .coerceAtMost((root.width - v.width).coerceAtLeast(0))
                    lp.topMargin = (originY + dy).coerceAtLeast(0)
                        .coerceAtMost((root.height - v.height).coerceAtLeast(0))
                    v.layoutParams = lp
                    positionFabActions(fabSize, actionSize)
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (!moved) toggleFab()
                    true
                }
                else -> false
            }
        }

        root.addView(btnHome)
        root.addView(btnRefresh)
        root.addView(fab)

        // root 测量完成后把主按钮定位到右上角（初始 leftMargin=0 会在左上角闪一下）。
        root.post {
            (fab.layoutParams as FrameLayout.LayoutParams).leftMargin =
                (root.width - fabSize - 40).coerceAtLeast(0)
            fab.layoutParams = fab.layoutParams
            positionFabActions(fabSize, actionSize)
        }
    }

    /** 回到 App 首页，并结束当前 WebView 页面。 */
    private fun backToApp() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        })
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: HermesGateway.DASHBOARD_URL
        // 不再显示顶部标题栏：网页端自己就是完整界面，多一条"Hermes 网页端"只是占地方。
        // 刷新改为下拉手势不可靠，所以保留返回键导航；需要刷新时重进即可。

        // 沉浸式状态栏：内容延伸到状态栏底下，状态栏透明，由网页自身的浅色背景填充。
        // enableEdgeToEdge 默认按系统深色模式选图标颜色，基类 onPostCreate 会再按
        // lightStatusIcons=true 纠正为深色图标（网页是浅色背景）。
        enableEdgeToEdge()

        // FrameLayout：WebView 铺满底层，悬浮按钮和进度条叠在上面。
        // 完全沉浸式：不加任何状态栏 padding，WebView 占满整个屏幕（含状态栏区域）。
        // 之前用 status_bar_height 加 padding 会挤压 WebView 高度，导致网页内部的
        // 输入框被顶出可视区域。网页顶部本身有一段空白，透明状态栏悬浮其上不遮挡内容。
        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.WHITE)
        }
        // 隐藏青绿色进度分隔线：进度条移到顶部且不显示（透明度0）
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 4)
            alpha = 0f
            visibility = View.GONE
        }
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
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
        // 顶底都按系统 insets 让开，但方式与早期硬编码 status_bar_height 不同：
        // - 顶部：内容不能钻到状态栏底下（截图里顶栏被状态栏盖住），补 statusBars().top。
        // - 底部：网页 composer 贴 WebView 底边，edge-to-edge 下会被系统导航条切掉，
        //   网页 safe-area 因缺 viewport-fit=cover 不生效，补 navigationBars().bottom。
        // 之前顶部 padding 把输入框顶出去，是"硬编码 padding + 底部没让开"叠加造成的；
        // 现在底部已单独让开，顶部补 inset 不会再把输入框挤出屏幕。
        ViewCompat.setOnApplyWindowInsetsListener(webView) { v, insets ->
            val status = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // 键盘弹起时以 ime.bottom 作为底部让位（它已含导航栏高度），让 WebView 内容
            // 随键盘上移，输入框不被盖住；键盘收起时退回 navigationBars.bottom。
            val bottom = if (ime.bottom > nav.bottom) ime.bottom else nav.bottom
            v.setPadding(0, status.top, 0, bottom)
            insets
        }
        root.addView(progress)
        root.addView(webView)
        setContentView(root)
        buildFab(root)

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
