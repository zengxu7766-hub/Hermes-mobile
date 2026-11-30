package io.hermes.android

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor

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
        // 以下为页面原"固定白/浅色绑定"的等值中性替身：light 值严格等于原值（视觉零变化），
        // dark 值给出深色占位，将来加夜间开关即生效。
        val surfaceElevated: Color,   // 原 Color.White 作卡片/圆形图标白底/描边
        val onSurfaceElevated: Color, // 原 Color.White 作白底上的文字/图标/onPrimary
        val outlineOnSurface: Color,  // 原 Color.White 作描边
        val surfaceCard: Color,       // 原 CARD_SURFACE/HOME_CARD 卡片冷灰白底
        val shadowCard: Color,        // 原 HOME_CARD_SHADOW 蓝灰柔影
        val actionStart: Color,       // 启动/强调按钮色
        val actionStop: Color,        // 停止按钮色
        val actionRestart: Color,     // 重启按钮色
        val onAction: Color,          // 按钮上的文字色
        val actionDimAlpha: Float,    // 按钮淡化底透明度
        val badgePending: Color,      // 后台状态徽标·未完成
        val badgeOk: Color,           // 后台状态徽标·正常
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
        // 等值中性替身：light 严格取原固定白/浅色值，保证浅色逐像素不变。
        surfaceElevated = Color(0xFFFFFFFF),
        onSurfaceElevated = Color(0xFFFFFFFF),
        outlineOnSurface = Color(0xFFFFFFFF),
        surfaceCard = Color(0xFFF6F7F9),
        shadowCard = Color(0x592A4673),
        actionStart = UiTokens.Semantic.GREEN_BTN,
        actionStop = UiTokens.Semantic.STOP_RED,
        actionRestart = UiTokens.Semantic.RESTART_AMBER_DARK,
        onAction = Color(0xFFFFFFFF),
        actionDimAlpha = 0.10f,
        badgePending = UiTokens.Semantic.RESTART_AMBER_FG,
        badgeOk = UiTokens.Semantic.GREEN_BTN,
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
        // 深色占位：将来夜间开关打开时，白底/白字/白描边改为深色，保证可读。
        surfaceElevated = UiTokens.Semantic.DARK_CONTAINER,
        onSurfaceElevated = UiTokens.Semantic.DARK_ON_SURFACE,
        outlineOnSurface = UiTokens.Semantic.DARK_OUTLINE,
        surfaceCard = UiTokens.Semantic.DARK_CONTAINER,
        shadowCard = UiTokens.Semantic.DARK_OUTLINE,
        actionStart = UiTokens.Semantic.GREEN_BTN_LIGHT_2,
        actionStop = UiTokens.Semantic.STOP_RED_LIGHT,
        actionRestart = UiTokens.Semantic.RESTART_AMBER,
        onAction = UiTokens.Semantic.GREEN_ON,
        actionDimAlpha = 0.18f,
        badgePending = UiTokens.Semantic.RESTART_AMBER,
        badgeOk = UiTokens.Semantic.GREEN_BTN_LIGHT_2,
    )

    /**
     * 全 App 页面背景刷：light 沿用原 HOME_BG_TOP→HOME_BG_BOTTOM 渐变（视觉零变化），
     * dark 用深色纯色占位。UiTokens.backgroundBrush() 改为查此表，消除手写 if(dark) 分支。
     */
    internal fun backgroundBrush(): Brush =
        if (ThemeState.isDark) SolidColor(darkColors.background)
        else Brush.verticalGradient(listOf(lightColors.background, UiTokens.Semantic.HOME_BG_BOTTOM))

    /** 容器底色：查语义表，light 等值 HOME_BG_TOP。 */
    internal fun containerColor(): Color = colors.background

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
