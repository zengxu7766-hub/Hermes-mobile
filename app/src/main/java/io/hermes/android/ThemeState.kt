package io.hermes.android

import androidx.compose.runtime.mutableStateOf

/**
 * 全 App 主题状态源。当前固定浅色，为后续在 UI 面板加入日/夜切换预留。
 *
 * 铁律：任何需要判断明暗的地方都读 [isDark]，禁止直接调用 isSystemInDarkTheme()。
 * 以后接入切换时，只需把 [dark] 改为读写持久化偏好并通知重组，全 App 立即跟随。
 */
internal object ThemeState {
    private val dark = mutableStateOf(false)
    val isDark: Boolean get() = dark.value
}
