package io.hermes.android

import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 全 App 主题状态源。当前固定浅色（默认 [ThemeMode.LIGHT]），为后续在 UI 面板加入日/夜切换预留骨架。
 *
 * 铁律：任何需要判断明暗的地方都读 [isDark]，禁止直接调用 isSystemInDarkTheme()。
 * 本文件是全 App 唯一的明暗判定入口（[isDark] 内处理 SYSTEM 分支）。
 * 以后接入切换时，只需让 [mode] 读写持久化偏好并通知重组，全 App 立即跟随。
 *
 * 本轮只做骨架：三态枚举、StateFlow、读取持久化偏好、默认 LIGHT；不暴露切换 UI、不写回偏好。
 */
internal enum class ThemeMode { SYSTEM, LIGHT, DARK }

internal object ThemeState {
    private val modeState = MutableStateFlow(ThemeMode.LIGHT)
    private lateinit var application: Context

    /**
     * 从 `appearance` 偏好读取初始主题模式（与语言共用同一偏好文件）。
     * 由 ManagerApplication.onCreate 调用；无值或未知值回退 LIGHT（固定浅色）。
     */
    fun initialize(context: Context) {
        application = context.applicationContext
        val tag = application.getSharedPreferences("appearance", Context.MODE_PRIVATE)
            .getString("theme_mode", ThemeMode.LIGHT.name).orEmpty()
        modeState.value = runCatching { ThemeMode.valueOf(tag) }.getOrDefault(ThemeMode.LIGHT)
    }

    /** 主题模式状态流；切换 UI 将来只需写这个值。 */
    val mode: MutableStateFlow<ThemeMode> get() = modeState

    /**
     * 当前是否深色——全 App 唯一的明暗判定入口，所有消费点都读这里。
     * SYSTEM 分支读系统 uiMode（非 Compose 场景也能用）。
     */
    val isDark: Boolean
        get() = when (modeState.value) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> systemDark()
        }

    private fun systemDark(): Boolean =
        if (::application.isInitialized)
            (application.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        else false
}
