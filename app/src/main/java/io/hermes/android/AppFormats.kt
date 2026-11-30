package io.hermes.android

import java.text.SimpleDateFormat
import java.util.Date
import java.util.regex.Pattern

/**
 * S3-R3：日期/百分比/分页/文件元信息/天数的统一格式入口。
 * 所有格式串放在 strings.xml（values/formats.xml），由 AppText.locale 决定语言，
 * 保证英文环境不输出「月/日/行/天」等中文字。
 */
object AppFormats {
    /** 修改时间标签：中文「M月d日 HH:mm」，英文「MMM d, HH:mm」。 */
    fun dateTime(timestampSec: Long): String =
        SimpleDateFormat(AppText.get(R.string.fmt_datetime), AppText.locale).format(Date(timestampSec * 1000))

    /**
     * 解析「月/日」，返回 [month, day]；解析失败返回 null。
     * Hermes guest 返回的串固定为中文「M月d日」（runtime/HermesCron 用 Locale.getDefault 格式化），
     * 本 App dateTime() 输出则可能为英文「MMM d」——两种都试，兼容两端。
     */
    fun parseMonthDay(text: String): Pair<Int, Int>? {
        PATTERN_ZH.matcher(text).takeIf { it.find() }?.let {
            val month = it.group(1)?.toIntOrNull() ?: return@let
            val day = it.group(2)?.toIntOrNull() ?: return@let
            return month to day
        }
        PATTERN_EN.matcher(text).takeIf { it.find() }?.let {
            val month = MONTHS.indexOfFirst { m -> m.equals(it.group(1), ignoreCase = true) }
            if (month >= 0) {
                val day = it.group(2)?.toIntOrNull() ?: return@let
                return (month + 1) to day
            }
        }
        return null
    }

    fun days(n: Int): String = AppText.get(R.string.cron_days_short, n)
    fun fileMeta(path: String, lineCount: Int): String = AppText.get(R.string.fmt_file_meta, path, lineCount)
    fun pageIndex(current: Int, total: Int): String = AppText.get(R.string.ui_page_index_short, current + 1, total)
    fun percent(value: Double): String = AppText.get(R.string.fmt_percent, value)

    private val PATTERN_ZH: Pattern = Pattern.compile("(\\d+)月(\\d+)日")
    private val PATTERN_EN: Pattern = Pattern.compile("([A-Za-z]+)\\s+(\\d+)")
    private val MONTHS = listOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    )
}
