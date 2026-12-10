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

/** 简洁的 Hermes Web 管理后台（dashboard，端口取自 [HermesGateway.DASHBOARD_PORT]）WebView 容器。 */
class HermesWebActivity : LocalizedActivity() {
    private lateinit var webView: WebView
    // 网页端固定深色背景，状态栏用浅色图标；覆盖基类默认的深色图标。
    override val lightStatusIcons: Boolean get() = false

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
        webView.loadUrl(url)
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
