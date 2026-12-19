package cn.biuz.android.app.ui.common

/**
 * P-14：标准 5 段（及 6 段秒前缀/常见别名）Cron 表达式自然语言翻译器。
 * 无法识别的复杂表达式原样返回，绝不误译。
 */
object CronHumanizer {

    fun describe(expr: String?): String {
        val trimmed = expr?.trim().orEmpty()
        if (trimmed.isEmpty()) return "--"

        when (trimmed.lowercase()) {
            "@hourly" -> return "每小时整点"
            "@daily", "@midnight" -> return "每天 00:00"
            "@weekly" -> return "每周日 00:00"
            "@monthly" -> return "每月 1 日 00:00"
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
            return "每分钟"
        }

        parseStep(minuteField)?.let { step ->
            if (hourField == "*" && domField == "*" && dowField == "*") {
                return "每 $step 分钟"
            }
        }

        val minVal = minuteField.toIntOrNull()?.takeIf { it in 0..59 }
        if (minVal != null) {
            parseStep(hourField)?.let { hourStep ->
                if (domField == "*" && dowField == "*") {
                    return if (minVal == 0) "每 $hourStep 小时" else "每 $hourStep 小时 $minVal 分"
                }
            }
            if (hourField == "*" && domField == "*" && dowField == "*") {
                return if (minVal == 0) "每小时整点" else "每小时 $minVal 分"
            }
        }

        val hourVal = hourField.toIntOrNull()?.takeIf { it in 0..23 }
        if (minVal == null || hourVal == null) return trimmed
        val timeText = "%02d:%02d".format(hourVal, minVal)

        if (domField == "*" && dowField == "*") {
            return "每天 $timeText"
        }

        if (domField == "*" && dowField != "*") {
            val normalizedDow = dowField.uppercase()
            if (normalizedDow == "1-5" || normalizedDow == "MON-FRI") {
                return "工作日 $timeText"
            }
            if (normalizedDow in setOf("0,6", "6,0", "6-7", "SAT,SUN", "SUN,SAT")) {
                return "周末 $timeText"
            }
            weekdayText(normalizedDow)?.let { dayLabel ->
                return "每$dayLabel $timeText"
            }
            val multi = normalizedDow.split(",")
            if (multi.size > 1) {
                val labels = multi.mapNotNull(::weekdayText)
                if (labels.size == multi.size) {
                    return "${labels.joinToString("、")} $timeText"
                }
            }
        }

        val dayVal = domField.toIntOrNull()?.takeIf { it in 1..31 }
        if (dowField == "*" && dayVal != null) {
            return "每月 $dayVal 日 $timeText"
        }

        return trimmed
    }

    private fun parseStep(raw: String): Int? =
        if (raw.startsWith("*/")) raw.removePrefix("*/").toIntOrNull()?.takeIf { it > 0 } else null

    private fun weekdayText(token: String): String? = when (token) {
        "0", "7", "SUN" -> "周日"
        "1", "MON" -> "周一"
        "2", "TUE" -> "周二"
        "3", "WED" -> "周三"
        "4", "THU" -> "周四"
        "5", "FRI" -> "周五"
        "6", "SAT" -> "周六"
        else -> null
    }
}
