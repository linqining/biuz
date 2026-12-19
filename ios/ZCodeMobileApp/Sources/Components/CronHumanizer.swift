import Foundation

/// P-14：标准 5 段（及 6 段秒前缀/别名）Cron 表达式自然语言翻译器
enum CronHumanizer {
    static func describe(_ expr: String?) -> String {
        guard let expr else { return "--" }
        let out = describe(expr)
        return out.isEmpty ? "--" : out
    }

    static func describe(_ expr: String) -> String {
        let trimmed = expr.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "--" }

        switch trimmed.lowercased() {
        case "@hourly":
            return String(localized: "每小时整点")
        case "@daily", "@midnight":
            return formatDailyTime(hour: 0, minute: 0)
        case "@weekly":
            return formatWeekdayTime(weekdayLabel: weekdayText("0") ?? String(localized: "周日"), hour: 0, minute: 0)
        case "@monthly":
            return formatMonthlyTime(day: 1, hour: 0, minute: 0)
        default:
            break
        }

        let rawParts = trimmed.split(whereSeparator: \.isWhitespace).map(String.init)
        let parts: [String]
        if rawParts.count == 6, rawParts[0] == "0" || rawParts[0] == "00" {
            parts = Array(rawParts.dropFirst())
        } else if rawParts.count == 5 {
            parts = rawParts
        } else {
            return trimmed
        }

        let minuteField = parts[0]
        let hourField = parts[1]
        let domField = parts[2]
        let monthField = parts[3]
        let dowField = parts[4]

        guard monthField == "*" else { return trimmed }

        // 每分钟：* * * * *
        if minuteField == "*", hourField == "*", domField == "*", dowField == "*" {
            return String(localized: "每分钟")
        }

        // 每 N 分钟：*/15 * * * *
        if let step = parseStep(minuteField), hourField == "*", domField == "*", dowField == "*" {
            return String(localized: "每 \(step) 分钟")
        }

        // 每 N 小时：0 */2 * * *
        if let minVal = parseInt(minuteField, range: 0...59),
           let hourStep = parseStep(hourField),
           domField == "*", dowField == "*" {
            if minVal == 0 {
                return String(localized: "每 \(hourStep) 小时")
            }
            return String(localized: "每 \(hourStep) 小时 \(minVal) 分")
        }

        // 每小时：0 * * * * / 30 * * * *
        if let minVal = parseInt(minuteField, range: 0...59),
           hourField == "*", domField == "*", dowField == "*" {
            if minVal == 0 {
                return String(localized: "每小时整点")
            }
            return String(localized: "每小时 \(minVal) 分")
        }

        // 固定时刻
        guard let minVal = parseInt(minuteField, range: 0...59),
              let hourVal = parseInt(hourField, range: 0...23) else {
            return trimmed
        }

        let timeText = hhmm(hour: hourVal, minute: minVal)

        // 每天 HH:mm：0 8 * * *
        if domField == "*", dowField == "*" {
            return formatDailyTime(hour: hourVal, minute: minVal)
        }

        // 按星期：0 9 * * 1-5 / 0 9 * * 0,6 / 0 9 * * 1
        if domField == "*", dowField != "*" {
            let normalizedDow = dowField.uppercased()
            if normalizedDow == "1-5" || normalizedDow == "MON-FRI" {
                return String(localized: "工作日 \(timeText)")
            }
            if normalizedDow == "0,6" || normalizedDow == "6,0" || normalizedDow == "6-7" || normalizedDow == "SAT,SUN" || normalizedDow == "SUN,SAT" {
                return String(localized: "周末 \(timeText)")
            }
            if let singleDay = weekdayText(normalizedDow) {
                return formatWeekdayTime(weekdayLabel: singleDay, hour: hourVal, minute: minVal)
            }
            let multiDays = normalizedDow.split(separator: ",").map(String.init)
            if multiDays.count > 1 {
                let labels = multiDays.compactMap(weekdayText)
                if labels.count == multiDays.count {
                    let joined = labels.joined(separator: "、")
                    return "\(joined) \(timeText)"
                }
            }
        }

        // 每月 D 日 HH:mm：0 9 1 * *
        if dowField == "*", let day = parseInt(domField, range: 1...31) {
            return formatMonthlyTime(day: day, hour: hourVal, minute: minVal)
        }

        return trimmed
    }

    private static func hhmm(hour: Int, minute: Int) -> String {
        String(format: "%02d:%02d", hour, minute)
    }

    private static func formatDailyTime(hour: Int, minute: Int) -> String {
        let timeText = hhmm(hour: hour, minute: minute)
        return String(localized: "每天 \(timeText)")
    }

    private static func formatWeekdayTime(weekdayLabel: String, hour: Int, minute: Int) -> String {
        let timeText = hhmm(hour: hour, minute: minute)
        return String(localized: "每\(weekdayLabel) \(timeText)")
    }

    private static func formatMonthlyTime(day: Int, hour: Int, minute: Int) -> String {
        let timeText = hhmm(hour: hour, minute: minute)
        return String(localized: "每月 \(day) 日 \(timeText)")
    }

    private static func parseInt(_ raw: String, range: ClosedRange<Int>) -> Int? {
        guard let val = Int(raw), range.contains(val) else { return nil }
        return val
    }

    private static func parseStep(_ raw: String) -> Int? {
        guard raw.hasPrefix("*/"), let step = Int(raw.dropFirst(2)), step > 0 else { return nil }
        return step
    }

    private static func weekdayText(_ token: String) -> String? {
        switch token {
        case "0", "7", "SUN": return String(localized: "周日")
        case "1", "MON": return String(localized: "周一")
        case "2", "TUE": return String(localized: "周二")
        case "3", "WED": return String(localized: "周三")
        case "4", "THU": return String(localized: "周四")
        case "5", "FRI": return String(localized: "周五")
        case "6", "SAT": return String(localized: "周六")
        default: return nil
        }
    }
}
