package io.hermes.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Hermes-mobile 全 App 视觉令牌「书架」——自上而下：Palette → Semantic → Syntax/Brand。
 * 铁律：页面只准引用 Semantic / Syntax / Brand；页面里出现 Color(0x...) 即违规（grep 门禁）。
 * 本文件为唯一物理色来源；纯等价收敛，色值与令牌化前逐字节一致，不改任何视觉表现。
 */
internal object UiTokens {
    /** 第一层 · 唯一物理色。页面禁止直接引用。 */
    internal object Palette {
        // —— 蓝/紫/粉 ——
        val ACCENT_BLUE = Color(0xFF4468EF) // 主强调蓝
        val BLUE_60 = Color(0xFF60A5FA) // 分类-email蓝
        val BLUE_600 = Color(0xFF386BF6) // 主题主蓝light
        val BLUE_700 = Color(0xFF305BC9) // 主题onPrimaryContainer
        val BLUE_CONT_LIGHT = Color(0xFFEBF1FF) // 浅蓝容器
        val BLUE_CYAN = Color(0xFF0EA5E9) // 分类-开发青
        val BLUE_DARK_CONT = Color(0xFF24365B) // 深色primaryContainer
        val BLUE_DARK_ON = Color(0xFF0B2860) // 深色onPrimary
        val BLUE_DARK_ONCONT = Color(0xFFDCE6FF) // 深色onPrimaryContainer
        val BLUE_DARK_PRIMARY = Color(0xFF91B2FF) // 深色primary
        val BLUE_DISABLED = Color(0xFFB9C6F5) // 禁用按钮底
        val BLUE_PALE = Color(0xFFEEF0FF) // 极浅蓝
        val BLUE_SKY = Color(0xFF5B8DEF) // 分类-web蓝
        val BLUE_TRACK = Color(0xFFD9E3FB) // 进度轨道
        val BLUE_TRACK_LIGHT = Color(0xFFE6EBF5) // 浅蓝轨道
        val CATEGORY_PINK = Color(0xFFEC4899) // 分类-媒体粉
        val CATEGORY_PURPLE = Color(0xFFA78BFA) // 分类-创意紫
        val CATEGORY_VIOLET = Color(0xFF8B5CF6) // 分类-智能紫
        val CPOLAR_PURPLE = Color(0xFF9270D7) // CPolar品牌紫
        val FOCUS_BLUE = Color(0xFFA9BEF8) // 输入框聚焦边框
        val HERMES_BLUE = Color(0xFF2F86BD) // Hermes品牌蓝
        val ICON_BLUE_BG = Color(0xFFEEF3FF) // 蓝色图标底
        val PRIMARY_BLUE = Color(0xFF3B6DF6) // 主蓝
        val QQ_TILE_BLUE = Color(0xFFEAF3FF) // QQ/飞书图标底
        val SELECTED_BG_BLUE = Color(0xFFE8F0FF) // 选中项底
        val SYNTAX_KEYWORD_BLUE = Color(0xFF4068F0) // 语法关键字
        // —— 绿 ——
        val GREEN_500 = Color(0xFF34B37E) // 成功绿
        val GREEN_700 = Color(0xFF159B71) // 深成功绿
        val GREEN_BTN = Color(0xFF12835E) // 绿按钮
        val GREEN_BTN_LIGHT_1 = Color(0xFF73D6AE) // 浅绿按钮1
        val GREEN_BTN_LIGHT_2 = Color(0xFF75D8AF) // 浅绿按钮2
        val GREEN_ON = Color(0xFF063B2C) // 绿底文字
        val SYNTAX_GREEN = Color(0xFF2E8B57) // 语法数字绿
        val WECHAT_TILE_GREEN = Color(0xFFE8F6ED) // 微信图标底
        // —— 红 ——
        val RED_500 = Color(0xFFD64545) // 错误红
        val RED_LIGHT = Color(0xFFE5484D) // 浅错误红
        val RED_STRONG = Color(0xFFD93025) // 强错误红
        val STOP_RED = Color(0xFFC64242) // 停止按钮红
        val STOP_RED_LIGHT = Color(0xFFFFABA4) // 浅停止红
        // —— 橙/黄 ——
        val CATEGORY_ORANGE = Color(0xFFF5A623) // 分类-效率橙
        val FOLDER_ICON_BG = Color(0xFFFFF1DC) // 文件夹图标底
        val ORANGE_500 = Color(0xFFFF9F0A) // 警告橙
        val ORANGE_DIRTY = Color(0xFFFF9F2E) // 脏标记橙
        val RESTART_AMBER = Color(0xFFF2C16C) // 重启按钮黄
        val RESTART_AMBER_DARK = Color(0xFFA76A0E) // 深重启黄
        val RESTART_AMBER_FG = Color(0xFF98600D) // 重启黄前景
        val SYNTAX_ORANGE_1 = Color(0xFFE08A1E) // 语法字符串橙1
        val SYNTAX_ORANGE_2 = Color(0xFFB15A2B) // 语法字符串橙2
        val TRANSITION_AMBER = Color(0xFFC68B27) // 过渡黄
        // —— 中性灰/底 ——
        val BORDER_GREY = Color(0xFFE3E7F0) // 未聚焦边框
        val BORDER_GREY_ALT = Color(0xFFDDE2EC) // 未聚焦边框alt
        val CARD_BORDER_GREY = Color(0xFFEDF0F6) // 卡片边框
        val CATEGORY_GREY = Color(0xFF94A3B8) // 分类-默认灰
        val CURSOR_OFF_GREY = Color(0xFFC7CDD9) // 关闭光标
        val DISABLED_BG = Color(0xFFE9EBF1) // 禁用底
        val DIVIDER_GREY = Color(0xFFEEF0F6) // 分割线
        val DIVIDER_GREY_ALT = Color(0xFFF0F2F7) // 分割线alt
        val EDITOR_BG_GREY = Color(0xFFF5F6FB) // 编辑器背景
        val EDITOR_SURFACE_TINT = Color(0xFFF8F0F4) // 编辑器面
        val GREY_300 = Color(0xFFB0B6C4) // 占位文字
        val GREY_350 = Color(0xFFB0B7C5) // 三级文字
        val GREY_450 = Color(0xFF8E94A4) // 次文字-alt
        val GREY_500 = Color(0xFF8A94A6) // 次文字
        val ICON_BG_GREY = Color(0xFFF0F2F6) // 灰色图标底
        val NEUTRAL_100 = Color(0xFFF6F7F9) // 中性100
        val NEUTRAL_50 = Color(0xFFF7F9FE) // 中性50
        val PAGE_BG = Color(0xFFF5F7FB) // 页面背景
        val SURFACE_CONT = Color(0xFFF1F3F8) // surfaceContainer
        val SYNTAX_GREY = Color(0xFF9AA0AC) // 语法注释
        val TEXT_DISABLED_GREY = Color(0xFFAAB0BE) // 禁用文字
        val TIMELINE_DIVIDER = Color(0xFFECEFF5) // 时间线分割
        val TIMELINE_GREY = Color(0xFFC8D0DE) // 时间线待办
        val UNCHECKED_TRACK_GREY = Color(0xFFD9DEE9) // 未选轨道
        val WHITE = Color(0xFFFFFFFF) // 纯白
        // —— 深色主题 ——
        val DARK_BG_INK = Color(0xFF111319) // 深色背景
        val DARK_CONTAINER = Color(0xFF252A34) // 深色容器
        val DARK_NAVY = Color(0xFF1B2435) // 深蓝黑
        val DARK_ON_SURFACE = Color(0xFFA0A7B7) // 深色surface文字
        val DARK_OUTLINE = Color(0xFF303642) // 深色描边
        val DARK_SLATE = Color(0xFF242D3E) // 深色板岩
        val DARK_SURFACE_LOW = Color(0xFF1B1F28) // 深色低面
        val INK_900 = Color(0xFF1B2233) // 主文字
        val OUTLINE_DARK = Color(0xFFEDF0F5) // 深色outline
        val SLATE_500 = Color(0xFF8792A6) // 板岩灰
        val SURFACE_INK = Color(0xFF202536) // 浅surface文字
        val SURFACE_INK_ALT = Color(0xFF7B8294) // 浅surface变体
        // —— 透明·阴影·遮罩 ——
        val SCRIM_DIALOG = Color(0x4D0E1426) // 弹窗遮罩
        val SCRIM_DIALOG_ALT = Color(0x550A122A) // 弹窗遮罩alt
        val SHADOW_BLACK = Color(0x14000000) // 卡片阴影
        val TOAST_BG_INK = Color(0xCC1B2233) // 提示条底
        // —— 首页改版（浅灰雾面 + 蓝紫渐变 + 柔和三态）——
        val HOME_BG_TOP = Color(0xFFF7F8FC) // 背景顶：效果图取色 #F7F8FC
        val HOME_BG_BOTTOM = Color(0xFFE8ECF5) // 背景底：效果图底部取色 #E8ECF5
        val HOME_WAVE = Color(0xFFE2E7F0) // 底部水波纹理色：贴效果图浅灰雾
        val HOME_WAVE_LIGHT = Color(0xFFF4F6FB) // 水波中层浅雾色
        val HOME_CARD = Color(0xFFF6F7F9) // 卡片：效果图主色 #F6F7F9，不透明浅灰白（去半透明偏灰暗）
        val CARD_SOLID = Color(0xFFF6F7F9) // 零散小卡片：与主卡同色，全 App 一致
        val HOME_CARD_BORDER = Color(0x33DDE2EC) // 卡片柔边：淡化，贴效果图极淡边
        val HOME_CARD_SHADOW = Color(0x592A4673) // 卡片：蓝灰柔影，35% 透明度（加强可见度）
        val HOME_PRIMARY_FROM = Color(0xFF3269E7) // 主按钮渐变起：蓝
        val HOME_PRIMARY_TO = Color(0xFF7642E4) // 主按钮渐变止：紫
        val HOME_BTN_DISABLED = Color(0xFFEFF0F4) // 禁用按钮底：浅灰
        val HOME_BTN_DISABLED_FG = Color(0xFF9AA1AF) // 禁用按钮字：灰
        val HOME_BTN_START_BG = Color(0xFFE4F5EC) // 启动按钮亮态底：浅绿
        val HOME_BTN_START_FG = Color(0xFF159B71) // 启动按钮亮态字：绿
        val HOME_BTN_STOP_BG = Color(0xFFF7EFF2) // 停止按钮底：粉红
        val HOME_BTN_STOP_FG = Color(0xFFD64545) // 停止按钮字：红
        val HOME_BTN_RESTART_BG = Color(0xFFF8F3EA) // 重启按钮底：米黄
        val HOME_BTN_RESTART_FG = Color(0xFFA76A0E) // 重启按钮字：琥珀
        val HOME_BADGE_OK_BG = Color(0xFFE4F5EC) // 运行中徽标底：浅绿
        val HOME_BADGE_OK_FG = Color(0xFF159B71) // 运行中徽标字：绿
    }

    /** 第二层 · 语义角色。页面唯一可引用层（改这里一处，全 App 生效）。 */
    internal object Semantic {
        val ACCENT get() = Palette.ACCENT_BLUE
        val BG_PAGE get() = Palette.PAGE_BG
        val CARD_BORDER get() = Palette.CARD_BORDER_GREY
        val DARK_BG get() = Palette.DARK_BG_INK
        val DIALOG_SCRIM get() = Palette.SCRIM_DIALOG
        val DIALOG_SCRIM_ALT get() = Palette.SCRIM_DIALOG_ALT
        val DIVIDER get() = Palette.DIVIDER_GREY
        val DIVIDER_ALT get() = Palette.DIVIDER_GREY_ALT
        val EDITOR_BG get() = Palette.EDITOR_BG_GREY
        val EDITOR_SURFACE get() = Palette.EDITOR_SURFACE_TINT
        val ERROR get() = Palette.RED_500
        val ERROR_LIGHT get() = Palette.RED_LIGHT
        val FOCUS_BORDER get() = Palette.FOCUS_BLUE
        val ICON_BG_BLUE get() = Palette.ICON_BLUE_BG
        val ICON_BG_GRAY get() = Palette.ICON_BG_GREY
        val ICON_BG_ORANGE get() = Palette.FOLDER_ICON_BG
        val PRIMARY get() = Palette.PRIMARY_BLUE
        val PROCESS_TRANSITION get() = Palette.TRANSITION_AMBER
        val SELECTED_BG get() = Palette.SELECTED_BG_BLUE
        val SHADOW_CARD get() = Palette.SHADOW_BLACK
        val SUCCESS get() = Palette.GREEN_500
        val SUCCESS_DARK get() = Palette.GREEN_700
        val TEXT_DISABLED get() = Palette.TEXT_DISABLED_GREY
        val TEXT_MUTED get() = Palette.GREY_500
        val TEXT_MUTED_ALT get() = Palette.GREY_450
        val TEXT_PLACEHOLDER get() = Palette.GREY_300
        val TEXT_PRIMARY get() = Palette.INK_900
        val TEXT_TERTIARY get() = Palette.GREY_350
        val TILE_QQ get() = Palette.QQ_TILE_BLUE
        val TILE_WECHAT get() = Palette.WECHAT_TILE_GREEN
        val TIMELINE_PENDING get() = Palette.TIMELINE_GREY
        val TOAST_BG get() = Palette.TOAST_BG_INK
        val UNCHECKED_TRACK get() = Palette.UNCHECKED_TRACK_GREY
        val UNFOCUS_BORDER get() = Palette.BORDER_GREY
        val UNFOCUS_BORDER_ALT get() = Palette.BORDER_GREY_ALT
        val WARN get() = Palette.ORANGE_500
        val WHITE get() = Palette.WHITE
        // —— 首页改版（语义角色）——
        val HOME_BG_TOP get() = Palette.HOME_BG_TOP
        val HOME_BG_BOTTOM get() = Palette.HOME_BG_BOTTOM
        val HOME_WAVE get() = Palette.HOME_WAVE
        val HOME_WAVE_LIGHT get() = Palette.HOME_WAVE_LIGHT
        val HOME_CARD get() = Palette.HOME_CARD
        val CARD_SURFACE get() = Palette.CARD_SOLID // 零散小卡片通用填充（不透明冷灰雾），任何底色上都稳定
        val HOME_CARD_BORDER get() = Palette.HOME_CARD_BORDER
        val HOME_CARD_SHADOW get() = Palette.HOME_CARD_SHADOW
        val HOME_PRIMARY_FROM get() = Palette.HOME_PRIMARY_FROM
        val HOME_PRIMARY_TO get() = Palette.HOME_PRIMARY_TO
        val HOME_BTN_DISABLED get() = Palette.HOME_BTN_DISABLED
        val HOME_BTN_DISABLED_FG get() = Palette.HOME_BTN_DISABLED_FG
        val HOME_BTN_START_BG get() = Palette.HOME_BTN_START_BG
        val HOME_BTN_START_FG get() = Palette.HOME_BTN_START_FG
        val HOME_BTN_STOP_BG get() = Palette.HOME_BTN_STOP_BG
        val HOME_BTN_STOP_FG get() = Palette.HOME_BTN_STOP_FG
        val HOME_BTN_RESTART_BG get() = Palette.HOME_BTN_RESTART_BG
        val HOME_BTN_RESTART_FG get() = Palette.HOME_BTN_RESTART_FG
        val HOME_BADGE_OK_BG get() = Palette.HOME_BADGE_OK_BG
        val HOME_BADGE_OK_FG get() = Palette.HOME_BADGE_OK_FG
        val BLUE_60 get() = Palette.BLUE_60
        val BLUE_600 get() = Palette.BLUE_600
        val BLUE_700 get() = Palette.BLUE_700
        val BLUE_CONT_LIGHT get() = Palette.BLUE_CONT_LIGHT
        val BLUE_CYAN get() = Palette.BLUE_CYAN
        val BLUE_DARK_CONT get() = Palette.BLUE_DARK_CONT
        val BLUE_DARK_ON get() = Palette.BLUE_DARK_ON
        val BLUE_DARK_ONCONT get() = Palette.BLUE_DARK_ONCONT
        val BLUE_DARK_PRIMARY get() = Palette.BLUE_DARK_PRIMARY
        val BLUE_DISABLED get() = Palette.BLUE_DISABLED
        val BLUE_PALE get() = Palette.BLUE_PALE
        val BLUE_SKY get() = Palette.BLUE_SKY
        val BLUE_TRACK get() = Palette.BLUE_TRACK
        val BLUE_TRACK_LIGHT get() = Palette.BLUE_TRACK_LIGHT
        val CATEGORY_GREY get() = Palette.CATEGORY_GREY
        val CATEGORY_ORANGE get() = Palette.CATEGORY_ORANGE
        val CATEGORY_PINK get() = Palette.CATEGORY_PINK
        val CATEGORY_PURPLE get() = Palette.CATEGORY_PURPLE
        val CATEGORY_VIOLET get() = Palette.CATEGORY_VIOLET
        val CURSOR_OFF_GREY get() = Palette.CURSOR_OFF_GREY
        val DARK_CONTAINER get() = Palette.DARK_CONTAINER
        val DARK_NAVY get() = Palette.DARK_NAVY
        val DARK_ON_SURFACE get() = Palette.DARK_ON_SURFACE
        val DARK_OUTLINE get() = Palette.DARK_OUTLINE
        val DARK_SLATE get() = Palette.DARK_SLATE
        val DARK_SURFACE_LOW get() = Palette.DARK_SURFACE_LOW
        val DISABLED_BG get() = Palette.DISABLED_BG
        val GREEN_BTN get() = Palette.GREEN_BTN
        val GREEN_BTN_LIGHT_1 get() = Palette.GREEN_BTN_LIGHT_1
        val GREEN_BTN_LIGHT_2 get() = Palette.GREEN_BTN_LIGHT_2
        val GREEN_ON get() = Palette.GREEN_ON
        val NEUTRAL_100 get() = Palette.NEUTRAL_100
        val NEUTRAL_50 get() = Palette.NEUTRAL_50
        val ORANGE_DIRTY get() = Palette.ORANGE_DIRTY
        val OUTLINE_DARK get() = Palette.OUTLINE_DARK
        val RED_STRONG get() = Palette.RED_STRONG
        val RESTART_AMBER get() = Palette.RESTART_AMBER
        val RESTART_AMBER_DARK get() = Palette.RESTART_AMBER_DARK
        val RESTART_AMBER_FG get() = Palette.RESTART_AMBER_FG
        val SLATE_500 get() = Palette.SLATE_500
        val STOP_RED get() = Palette.STOP_RED
        val STOP_RED_LIGHT get() = Palette.STOP_RED_LIGHT
        val SURFACE_CONT get() = Palette.SURFACE_CONT
        val SURFACE_INK get() = Palette.SURFACE_INK
        val SURFACE_INK_ALT get() = Palette.SURFACE_INK_ALT
        val SYNTAX_ORANGE_1 get() = Palette.SYNTAX_ORANGE_1
        val TIMELINE_DIVIDER get() = Palette.TIMELINE_DIVIDER
    }

    /** 第三层 · 登记例外：编辑器语法高亮色。 */
    internal object Syntax {
        val COMMENT get() = Palette.SYNTAX_GREY
        val KEYWORD get() = Palette.SYNTAX_KEYWORD_BLUE
        val STRING get() = Palette.SYNTAX_ORANGE_2
        val NUMBER get() = Palette.SYNTAX_GREEN
    }

    /** 第四层 · 登记例外：服务/平台品牌身份色。 */
    internal object Brand {
        val HERMES get() = Palette.HERMES_BLUE
        val CPOLAR get() = Palette.CPOLAR_PURPLE
    }

    /** 第六层 · Terminal：终端页专属色与尺寸（原 TerminalPage 私有 TerminalTokens 归并，值逐字不变）。 */
    internal object Terminal {
        // 物理色（值严格取自原 TerminalTokens，视觉零变化）
        val BgTop = Color(0xFFEBF2F7)
        val BgMid = Color(0xFFE4EDF7)
        val BgBottom = Color(0xFFDBE5ED)
        val Card = Color(0xD1FFFFFF)
        val CardEdge = Color(0xF2FFFFFF)
        val Chip = Color(0xFFE3E2F5)
        val ChipDot = Color(0xFF4B63BA)
        val Terminal = Color(0xFFE8EAEE)
        val TerminalEdge = Color(0xB3FFFFFF)
        val SoftShadow = Color(0x601A1A1A)
        val KeyTray = Color(0xFFE4EAF3)
        val Key = Color(0xFFF7F9FC)
        val KeyPressed = Color(0xFFE2E7F0)
        val KeyModifierActive = Color(0xFFDDE4F4)
        val Accent = Color(0xFF2E5CA6)
        val Text = Color(0xFF12161C)
        val TextSecondary = Color(0xFF6F7377)
        val KeyText = Color(0xFF2A2D33)
        // 阴影 dp
        val HeaderShadow = 16.dp
        val TerminalShadow = 12.dp
        // 圆角 / 间距 dp
        val CardRadius = 12.dp
        val KeyRadius = 10.dp
        val PagePad = 8.dp
        val CardPadH = 16.dp
        val CardPadTop = 12.dp
        val CardPadBottom = 8.dp
        val CardGap = 27.dp
        val TerminalToKeypad = 26.dp
        val KeyGapX = 6.dp
        val KeyGapY = 9.dp
        val KeyHeight = 39.dp
        val IconHit = 44.dp
        val IconSize = 22.dp
        val ChipHeight = 33.dp
        val KeypadBottomGap = 16.dp
        val TerminalEdgeWidth = 1.dp
    }

    /** 第五层 · Shared：全 App 背景刷与容器色入口，委托 AppTheme 语义双表（原 if(dark) 分支已删）。 */
    @Composable fun backgroundBrush(): Brush = AppTheme.backgroundBrush()

    @Composable fun containerColor(): Color = AppTheme.containerColor()
}
