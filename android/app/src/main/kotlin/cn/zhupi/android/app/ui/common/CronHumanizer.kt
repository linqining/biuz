package cn.zhupi.android.app.ui.common

import cn.zhupi.android.app.R

/**
 * P-14：标准 5 段（及 6 段秒前缀/常见别名）Cron 表达式自然语言翻译器。
 * 无法识别的复杂表达式原样返回，绝不误译。
 *
 * 文案单一真相源 = `strings_walk_nonui.xml` / `values-en`（UI 走查修复轮 2026-12-20
 * 收口：原 Kotlin 内嵌 zh 字面量在英文 locale 直出中文；英文用词沿用 iOS 同句词条）。
 * [strings] 缺省取 [AppStringsHolder.current]——生产由 MainActivity.attachBaseContext
 * 装机（已包 locale 的 base context），JVM 单测用测试解析器注入。
 */
object CronHumanizer {

    fun describe(expr: String?, strings: AppStrings = AppStringsHolder.current): String {
        val trimmed = expr?.trim().orEmpty()
        if (trimmed.isEmpty()) return "--"

        when (trimmed.lowercase()) {
            "@hourly" -> return strings.get(R.string.cron_hourly)
            "@daily", "@midnight" -> return strings.get(R.string.cron_daily_at, "00:00")
            "@weekly" -> return strings.get(
                R.string.cron_weekday_at,
                strings.get(R.string.cron_weekday_sun),
                "00:00",
            )
            "@monthly" -> return strings.get(R.string.cron_monthly_at, 1, "00:00")
        }

        val rawParts = trimmed.split(Regex("\\s+"))
        val parts = when {
            rawParts.size == 6 && (rawParts[0] == "0" || rawParts[0] == "00") -> rawParts.drop(1)
            rawParts.size == 5 -> rawParts
            else -> return trimmed
        }

        val minuteField = parts[0]
        val hourField = parts[1]
        val domField = parts[2]
        val monthField = parts[3]
        val dowField = parts[4]

        if (monthField != "*") return trimmed

        if (minuteField == "*" && hourField == "*" && domField == "*" && dowField == "*") {
            return strings.get(R.string.cron_every_minute)
        }

        parseStep(minuteField)?.let { step ->
            if (hourField == "*" && domField == "*" && dowField == "*") {
                return strings.get(R.string.cron_every_n_minutes, step)
            }
        }

        val minVal = minuteField.toIntOrNull()?.takeIf { it in 0..59 }
        if (minVal != null) {
            parseStep(hourField)?.let { hourStep ->
                if (domField == "*" && dowField == "*") {
                    return if (minVal == 0) {
                        strings.get(R.string.cron_every_n_hours, hourStep)
                    } else {
                        strings.get(R.string.cron_every_n_hours_at_min, hourStep, minVal)
                    }
                }
            }
            if (hourField == "*" && domField == "*" && dowField == "*") {
                return if (minVal == 0) {
                    strings.get(R.string.cron_hourly)
                } else {
                    strings.get(R.string.cron_hourly_at_min, minVal)
                }
            }
        }

        val hourVal = hourField.toIntOrNull()?.takeIf { it in 0..23 }
        if (minVal == null || hourVal == null) return trimmed
        val timeText = "%02d:%02d".format(hourVal, minVal)

        if (domField == "*" && dowField == "*") {
            return strings.get(R.string.cron_daily_at, timeText)
        }

        if (domField == "*" && dowField != "*") {
            val normalizedDow = dowField.uppercase()
            if (normalizedDow == "1-5" || normalizedDow == "MON-FRI") {
                return strings.get(R.string.cron_workday_at, timeText)
            }
            if (normalizedDow in setOf("0,6", "6,0", "6-7", "SAT,SUN", "SUN,SAT")) {
                return strings.get(R.string.cron_weekend_at, timeText)
            }
            weekdayText(normalizedDow, strings)?.let { dayLabel ->
                return strings.get(R.string.cron_weekday_at, dayLabel, timeText)
            }
            val multi = normalizedDow.split(",")
            if (multi.size > 1) {
                val labels = multi.mapNotNull { weekdayText(it, strings) }
                if (labels.size == multi.size) {
                    val joined = labels.joinToString(strings.get(R.string.cron_list_separator))
                    return strings.get(R.string.cron_multi_weekday_at, joined, timeText)
                }
            }
        }

        val dayVal = domField.toIntOrNull()?.takeIf { it in 1..31 }
        if (dowField == "*" && dayVal != null) {
            return strings.get(R.string.cron_monthly_at, dayVal, timeText)
        }

        return trimmed
    }

    private fun parseStep(raw: String): Int? =
        if (raw.startsWith("*/")) raw.removePrefix("*/").toIntOrNull()?.takeIf { it > 0 } else null

    private fun weekdayText(token: String, strings: AppStrings): String? = when (token) {
        "0", "7", "SUN" -> strings.get(R.string.cron_weekday_sun)
        "1", "MON" -> strings.get(R.string.cron_weekday_mon)
        "2", "TUE" -> strings.get(R.string.cron_weekday_tue)
        "3", "WED" -> strings.get(R.string.cron_weekday_wed)
        "4", "THU" -> strings.get(R.string.cron_weekday_thu)
        "5", "FRI" -> strings.get(R.string.cron_weekday_fri)
        "6", "SAT" -> strings.get(R.string.cron_weekday_sat)
        else -> null
    }
}
