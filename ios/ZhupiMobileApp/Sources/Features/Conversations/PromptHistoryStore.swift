import Foundation

/// G18 prompt 历史（Android `PromptHistoryStore.kt` 移植 2026-11-26；web
/// ConversationComposer prompt 历史同构）：全局 UserDefaults
/// `zcode.prompt.history.v1`（JSON 数组，最新在尾，cap 50；连续重复不入账——
/// web 去重口径；空白不入账）。进程重启后历史仍在（Android SharedPreferences
/// 同语义），ChatViewModel 装配时 load 一次、发送成功后 record。
/// 单向循环消费（cycle 语义在 ChatViewModel.cyclePromptHistory：pointer 走到头
/// 回空草稿重新循环）。
/// 存储格式 JSON 数组（Android 为 "\n" join——多行 prompt 会被 split 截断，
/// iOS 用 JSON 免该坑；键同词面仅作跨端考古对齐，两端存储互不相通）。
enum PromptHistoryStore {
    static let storageKey = "zcode.prompt.history.v1"
    static let cap = 50

    static func load(defaults: UserDefaults = .standard) -> [String] {
        guard let data = defaults.data(forKey: storageKey) else { return [] }
        return (try? JSONDecoder().decode([String].self, from: data)) ?? []
    }

    /// 记录一次发送（连续重复不入账；空白不入账）。
    static func record(_ text: String, defaults: UserDefaults = .standard) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        var history = load(defaults: defaults)
        // 连续重复不入账（web 去重口径）
        if history.last == trimmed { return }
        history.append(trimmed)
        if history.count > cap {
            history.removeFirst(history.count - cap)
        }
        if let data = try? JSONEncoder().encode(history) {
            defaults.set(data, forKey: storageKey)
        }
    }
}
