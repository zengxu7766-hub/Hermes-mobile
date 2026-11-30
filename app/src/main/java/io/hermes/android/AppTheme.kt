package io.hermes.android

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * 明暗无关的中性语义色契约（资源统一 S0-R2）。
 *
 * 页面只引用 [AppTheme.colors] 里的中性 key，不直接引用 UiTokens.Palette，
 * 也不引用浅色绑定的 Semantic key。两张 scheme 的 key 集合完全一致，
 * dark 侧复用现有 DARK_* 令牌（不新增物理色），默认 light 与 code94 视觉逐像素一致。
 *
 * 这里的 key 与值来自 ManagerPresentation.ManagerTheme 原 colorScheme 两分支，
 * 抽出来后 ManagerTheme 只做 `AppTheme.colorScheme()` 一次调用，消除手写 if(dark) 分支。
 */
internal object AppTheme {

    /** 明暗无关的中性语义色（页面/MaterialTheme 唯一引用层）。 */
    internal data class SemanticColors(
        val primary: Color,
        val onPrimary: Color,
        val primaryContainer: Color,
        val onPrimaryContainer: Color,
        val background: Color,
        val surface: Color,
        val onSurface: Color,
        val onSurfaceVariant: Color,
        val surfaceContainer: Color,
        val surfaceContainerLow: Color,
        val outlineVariant: Color,
    )

    /** 当前明暗对应的中性语义色——所有组件通过它取色。 */
    internal val colors: SemanticColors
        get() = if (ThemeState.isDark) darkColors else lightColors

    /** 浅色语义表：取值与 code94 ManagerTheme 的 lightColorScheme 分支完全一致。 */
    internal val lightColors = SemanticColors(
        primary = UiTokens.Semantic.BLUE_600,
        onPrimary = Color.White,
        primaryContainer = UiTokens.Semantic.BLUE_CONT_LIGHT,
        onPrimaryContainer = UiTokens.Semantic.BLUE_700,
        background = UiTokens.Semantic.HOME_BG_TOP,
        surface = UiTokens.Semantic.HOME_BG_TOP,
        onSurface = UiTokens.Semantic.SURFACE_INK,
        onSurfaceVariant = UiTokens.Semantic.SURFACE_INK_ALT,
        surfaceContainer = UiTokens.Semantic.SURFACE_CONT,
        surfaceContainerLow = UiTokens.Semantic.CARD_SURFACE,
        outlineVariant = UiTokens.Semantic.OUTLINE_DARK,
    )

    /** 深色语义表：取值与 code94 ManagerTheme 的 darkColorScheme 分支完全一致（复用 DARK_*）。 */
    internal val darkColors = SemanticColors(
        primary = UiTokens.Semantic.BLUE_DARK_PRIMARY,
        onPrimary = UiTokens.Semantic.BLUE_DARK_ON,
        primaryContainer = UiTokens.Semantic.BLUE_DARK_CONT,
        onPrimaryContainer = UiTokens.Semantic.BLUE_DARK_ONCONT,
        background = UiTokens.Semantic.DARK_BG,
        surface = UiTokens.Semantic.DARK_BG,
        onSurface = UiTokens.Semantic.DISABLED_BG,
        onSurfaceVariant = UiTokens.Semantic.DARK_ON_SURFACE,
        surfaceContainer = UiTokens.Semantic.DARK_CONTAINER,
        surfaceContainerLow = UiTokens.Semantic.DARK_SURFACE_LOW,
        outlineVariant = UiTokens.Semantic.DARK_OUTLINE,
    )

    /** Material3 ColorScheme：从语义表生成，key 与 code94 两分支一致。 */
    internal fun colorScheme(): ColorScheme {
        val c = colors
        return if (ThemeState.isDark) darkColorScheme(
            primary = c.primary, onPrimary = c.onPrimary,
            primaryContainer = c.primaryContainer, onPrimaryContainer = c.onPrimaryContainer,
            background = c.background, surface = c.surface,
            onSurface = c.onSurface, onSurfaceVariant = c.onSurfaceVariant,
            surfaceContainer = c.surfaceContainer, surfaceContainerLow = c.surfaceContainerLow,
            outlineVariant = c.outlineVariant,
        ) else lightColorScheme(
            primary = c.primary, onPrimary = c.onPrimary,
            primaryContainer = c.primaryContainer, onPrimaryContainer = c.onPrimaryContainer,
            background = c.background, surface = c.surface,
            onSurface = c.onSurface, onSurfaceVariant = c.onSurfaceVariant,
            surfaceContainer = c.surfaceContainer, surfaceContainerLow = c.surfaceContainerLow,
            outlineVariant = c.outlineVariant,
        )
    }
}
