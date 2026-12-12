import Foundation

/// 回合工作项分类（对齐 Android TurnGrouping.kt & web work-items 摘要四类 + 其它）。
enum WorkItemKind {
    case explore
    case command
    case change
    case reasoning
    case other
}

/// 回合工作项统计。
struct WorkSummary: Equatable {
    var exploreCount: Int = 0
    var commandCount: Int = 0
    var changeCount: Int = 0
    var reasoningCount: Int = 0
    var otherCount: Int = 0

    var total: Int {
        exploreCount + commandCount + changeCount + reasoningCount + otherCount
    }

    static func + (lhs: WorkSummary, rhs: WorkSummary) -> WorkSummary {
        WorkSummary(
            exploreCount: lhs.exploreCount + rhs.exploreCount,
            commandCount: lhs.commandCount + rhs.commandCount,
            changeCount: lhs.changeCount + rhs.changeCount,
            reasoningCount: lhs.reasoningCount + rhs.reasoningCount,
            otherCount: lhs.otherCount + rhs.otherCount
        )
    }

    static let empty = WorkSummary()
}

/// 回合单元：用户消息 + 助手工作项（保持原始行序；散行保持全序）。
struct TurnUnit: Identifiable, Equatable {
    /// 渲染键：`turn-<index>`；散行（回显/会话级卡/无 turnHeader 旧夹具）为 `turn-loose`。
    let key: String
    var id: String { key }
    let index: Int
    let userMessages: [ChatMessage]
    let workItems: [ChatMessage]
    /// 原始消息序全集（`isLoose` 时直出此序列，避免多轮无 turnHeader 对话重排消息顺序）。
    let allItems: [ChatMessage]
    let isRunning: Bool

    var isLoose: Bool { index < 0 }

    var summary: WorkSummary {
        workItems.reduce(into: WorkSummary.empty) { acc, item in
            switch TurnGrouping.kind(of: item) {
            case .explore: acc.exploreCount += 1
            case .command: acc.commandCount += 1
            case .change: acc.changeCount += 1
            case .reasoning: acc.reasoningCount += 1
            case .other: acc.otherCount += 1
            }
        }
    }

    /// 权威工时或中断态标签（nil = 无工时元数据，退回摘要计数）。
    var authoritativeWork: TurnWorkStatus? {
        workItems.last(where: { $0.turnWork != nil })?.turnWork
            ?? userMessages.last(where: { $0.turnWork != nil })?.turnWork
    }

    /// 轮尾最后的 assistantText 消息（折叠态仍保留可见，并承载 deferred 动作行）。
    var tailAssistantText: ChatMessage? {
        workItems.last(where: { $0.rowKind == "assistantText" })
    }

    /// 本轮文件变更摘要（优先最后一个有变更摘要的工作项，否则取用户行）。
    var tailTurnChanges: TurnFileChanges? {
        workItems.last(where: { ($0.turnChanges?.files ?? 0) > 0 })?.turnChanges
            ?? userMessages.last(where: { ($0.turnChanges?.files ?? 0) > 0 })?.turnChanges
    }

    /// 折叠开关是否可收起中间步骤：非散行、已结束、且存在超过最后文本段的工作项（或工时/中断态）。
    var hasFoldableWork: Bool {
        guard !isLoose, !isRunning, !workItems.isEmpty else { return false }
        if workItems.count > 1 { return true }
        return tailAssistantText == nil && (workItems.first?.question == nil && workItems.first?.workflowCompletion == nil)
    }

    /// 摘要行文案（优先 turnHeader 权威工时 / 中断，其次工项分类计数）。
    func summaryLabel() -> String {
        if let work = authoritativeWork {
            switch work.state {
            case .interrupted:
                return String(localized: "已停止")
            case .completed:
                if let duration = work.durationMs {
                    return String(localized: "已工作 \(ComposerBar.formatWorkedDuration(duration))")
                }
            case .running:
                break
            }
        }
        let s = summary
        var parts: [String] = []
        if s.exploreCount > 0 {
            parts.append(String(localized: "探索 \(s.exploreCount) 项"))
        }
        if s.commandCount > 0 {
            parts.append(String(localized: "运行 \(s.commandCount) 条命令"))
        }
        if s.changeCount > 0 {
            parts.append(String(localized: "更改 \(s.changeCount) 个文件"))
        }
        if s.reasoningCount > 0 {
            parts.append(String(localized: "思考 \(s.reasoningCount) 段"))
        }
        if parts.isEmpty {
            return String(localized: "已处理")
        }
        return ([String(localized: "已处理")] + parts).joined(separator: " · ")
    }
}

/// 回合分组与工作项分类纯函数（与 Android `TurnGrouping.kt` 同构）。
enum TurnGrouping {
    static let looseKey = "turn-loose"

    static func group(_ messages: [ChatMessage]) -> [TurnUnit] {
        var order: [Int] = []
        var grouped: [Int: [ChatMessage]] = [:]
        var loose: [ChatMessage] = []

        for message in messages {
            if message.turnIndex < 0 {
                loose.append(message)
            } else {
                if grouped[message.turnIndex] == nil {
                    order.append(message.turnIndex)
                    grouped[message.turnIndex] = []
                }
                grouped[message.turnIndex]?.append(message)
            }
        }

        var out: [TurnUnit] = []
        out.reserveCapacity(order.count + (loose.isEmpty ? 0 : 1))
        for index in order {
            let items = grouped[index] ?? []
            let users = items.filter { $0.role == .user }
            let works = items.filter { $0.role != .user }
            let hasStreaming = items.contains { $0.status == .streaming }
            let hasRunningTurnWork = items.contains { $0.turnWork?.state == .running }
            out.append(TurnUnit(
                key: "turn-\(index)",
                index: index,
                userMessages: users,
                workItems: works,
                allItems: items,
                isRunning: hasStreaming || hasRunningTurnWork
            ))
        }
        if !loose.isEmpty {
            out.append(TurnUnit(
                key: looseKey,
                index: -1,
                userMessages: loose.filter { $0.role == .user },
                workItems: loose.filter { $0.role != .user },
                allItems: loose,
                isRunning: loose.contains { $0.status == .streaming }
            ))
        }
        return out
    }

    static func kind(of message: ChatMessage) -> WorkItemKind {
        if message.thinking != nil { return .reasoning }
        guard let tool = message.toolCall else { return .other }
        switch tool.kind {
        case .bash:
            return .command
        case .edit:
            return .change
        case .read, .search, .webfetch, .mcp:
            return .explore
        case .ask, .browser, .todo:
            return .other
        }
    }
}
