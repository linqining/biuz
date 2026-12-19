import Foundation
import UserNotifications

// MARK: - 任务状态/待审批本地通知（P1-7：设置页「通知」假开关真实化）
//
// 数据源：RemoteTaskStore.handleTaskEvent 的状态迁移（→done/failed/waiting 三类）。
// 口径对齐桌面 desktopNotifications：正文带上下文摘要（变更规模或待审批提示），
// (status,taskId) 3 秒去重；开关关闭撤销待投递并停止投递。
// 内容构造为纯函数（TaskNotificationContent.make），UnitTests 锁三类映射、
// 去重键与摘要截断。通知到达与点击路由为真机手动验收项（模拟器 UNUserNotification
// 行为不完整），iOS 快捷动作本轮仅「打开」单按钮（审批在应用内完成）。

/// 通知内容纯函数构造（无 UNUserNotificationCenter 依赖，可单测）
struct TaskNotificationContent: Equatable {
    var dedupKey: String      // "(status,taskId,requestId)" 去重键
    var identifier: String    // UNNotificationRequest.identifier（同 id 系统级替换去重）
    var title: String
    var body: String
    var taskID: String
    /// G-016：审批/提问（waiting = permission/elicitation 待交互）类时效性通知
    /// （桌面 desktopNotifications.ts:32-44 强提醒同口径）
    var timeSensitive: Bool
    /// G-016：挂起交互 requestId（同 id 不重复提醒；nil = 非交互类状态通知）
    var requestID: String?

    /// 三类状态映射；其余状态（running）不产生通知（返回 nil）。
    /// - done     → 「任务完成」+ 变更规模摘要
    /// - failed   → 「任务失败」+ 最后错误摘要
    /// - waiting  → 「等待你的批准」+ 待审批提示
    /// - summary 超过 80 字符截断（省略号收尾）
    static func make(taskID: String, taskTitle: String, status: TaskStatus,
                     changeSummary: String?, requestID: String? = nil) -> TaskNotificationContent? {
        let titleText: String
        let bodyPrefix: String
        switch status {
        case .done:
            titleText = String(localized: "任务完成")
            bodyPrefix = String(format: String(localized: "%@ 已完成"), taskTitle)
        case .failed:
            titleText = String(localized: "任务失败")
            bodyPrefix = String(format: String(localized: "%@ 执行失败"), taskTitle)
        case .waiting:
            titleText = String(localized: "等待你的批准")
            bodyPrefix = String(format: String(localized: "%@ 有操作待审批"), taskTitle)
        case .running:
            return nil
        }
        var detail = changeSummary?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if detail.count > 80 {
            detail = String(detail.prefix(80)) + "…"
        }
        let bodyText = detail.isEmpty ? bodyPrefix : "\(bodyPrefix)：\(detail)"
        let dedupKey = "(\(status.rawValue),\(taskID),\(requestID ?? "-"))"
        return TaskNotificationContent(
            dedupKey: dedupKey,
            identifier: "task-\(taskID)-\(status.rawValue)-\(requestID ?? "na")",
            title: titleText,
            body: bodyText,
            taskID: taskID,
            timeSensitive: status == .waiting,
            requestID: requestID)
    }
}

/// 会话索引行通知检测快照（无 actor / UIKit 依赖，纯值类型供单测直接驱动）
struct SessionNotificationRowSnapshot: Equatable {
    var sessionID: String
    var title: String
    var phase: String
    var pendingApprovalCount: Int
    var pendingInteractionID: String?
    var detailSummary: String?
}

/// 会话索引状态迁移产出的通知指令
struct SessionNotificationEvent: Equatable {
    var sessionID: String
    var title: String
    var status: TaskStatus
    var summary: String?
    var requestID: String?
}

/// 常驻会话索引（RemoteConversationStore）本地通知纯函数状态机：
/// - 冷启首帧快照（`isInitialSnapshot: true`）仅建立基线（记录当前待批数与是否运行中），绝不补发历史通知；
/// - 后续增量/重同步帧（`isInitialSnapshot: false`）：
///   1. `pendingApprovalCount` 由 `0` 增至 `> 0` → 触发 `.waiting`；
///   2. 已跟踪运行中会话（`wasRunning == true`）的 `phase` 变为完成或失败 → 触发 `.done` / `.failed`。
struct SessionNotificationTracker: Equatable {
    enum PhaseKind: Equatable {
        case running
        case completed
        case failed
        case other
    }

    struct TrackedState: Equatable {
        var phase: String
        var wasRunning: Bool
        var pendingApprovalCount: Int
    }

    private(set) var states: [String: TrackedState] = [:]

    static func classifyPhase(_ phase: String) -> PhaseKind {
        let normalized = phase.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if normalized == "running" || normalized == "prewarming" {
            return .running
        }
        if normalized.contains("error") || normalized.contains("failed") {
            return .failed
        }
        if normalized == "completedsuccess" || normalized == "completed" || normalized == "done" {
            return .completed
        }
        return .other
    }

    mutating func ingest(
        _ rows: [SessionNotificationRowSnapshot],
        isInitialSnapshot: Bool
    ) -> [SessionNotificationEvent] {
        if isInitialSnapshot {
            for row in rows {
                let kind = Self.classifyPhase(row.phase)
                states[row.sessionID] = TrackedState(
                    phase: row.phase,
                    wasRunning: kind == .running,
                    pendingApprovalCount: max(0, row.pendingApprovalCount)
                )
            }
            return []
        }

        var events: [SessionNotificationEvent] = []
        for row in rows {
            let prev = states[row.sessionID]
            let kind = Self.classifyPhase(row.phase)
            let currentPending = max(0, row.pendingApprovalCount)
            let prevPending = prev?.pendingApprovalCount ?? 0
            let cleanTitle = row.title.trimmingCharacters(in: .whitespacesAndNewlines)
            let effectiveTitle = cleanTitle.isEmpty ? String(localized: "会话") : cleanTitle

            if prevPending == 0 && currentPending > 0 {
                events.append(SessionNotificationEvent(
                    sessionID: row.sessionID,
                    title: effectiveTitle,
                    status: .waiting,
                    summary: row.detailSummary,
                    requestID: row.pendingInteractionID
                ))
            }

            if prev?.wasRunning == true {
                switch kind {
                case .completed:
                    events.append(SessionNotificationEvent(
                        sessionID: row.sessionID,
                        title: effectiveTitle,
                        status: .done,
                        summary: row.detailSummary,
                        requestID: nil
                    ))
                case .failed:
                    events.append(SessionNotificationEvent(
                        sessionID: row.sessionID,
                        title: effectiveTitle,
                        status: .failed,
                        summary: row.detailSummary,
                        requestID: nil
                    ))
                case .running, .other:
                    break
                }
            }

            states[row.sessionID] = TrackedState(
                phase: row.phase,
                wasRunning: kind == .running,
                pendingApprovalCount: currentPending
            )
        }
        return events
    }

    mutating func removeSession(_ sessionID: String) {
        states.removeValue(forKey: sessionID)
    }

    /// P-01（客户端离席执行摘要 / 灵动岛 Live Activity 投影）：聚合当前运行中会话数、主会话标题与待朱批总数。
    static func makeExecutionActivitySnapshot(
        _ rows: [SessionNotificationRowSnapshot]
    ) -> SealExecutionActivitySnapshot {
        var runningTitles: [String] = []
        var totalPending = 0
        for row in rows {
            totalPending += max(0, row.pendingApprovalCount)
            if classifyPhase(row.phase) == .running {
                let clean = row.title.trimmingCharacters(in: .whitespacesAndNewlines)
                runningTitles.append(clean.isEmpty ? String(localized: "会话") : clean)
            }
        }
        return SealExecutionActivitySnapshot(
            runningCount: runningTitles.count,
            primarySessionTitle: runningTitles.first,
            pendingApprovalCount: totalPending
        )
    }
}

/// P-01：客户端离席执行与待朱批状态投影（供 Live Activity / 锁屏状态与 APNs 令牌就绪层消费，零未取证 RPC）
struct SealExecutionActivitySnapshot: Equatable, Sendable {
    var runningCount: Int
    var primarySessionTitle: String?
    var pendingApprovalCount: Int

    var isActive: Bool {
        runningCount > 0 || pendingApprovalCount > 0
    }
}

@MainActor
final class NotificationService: NSObject {

    static let shared = NotificationService()

    /// 判定是否处于 XCTest / E2E 自动化测试环境（跳过系统通知授权弹窗，防阻塞自动化用例）
    nonisolated static func isAutomatedTestEnvironment(
        arguments: [String] = ProcessInfo.processInfo.arguments,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> Bool {
        if environment["XCTestConfigurationFilePath"] != nil || environment["XCTestBundlePath"] != nil {
            return true
        }
        return arguments.contains { arg in
            arg == "-ZCodeDemoData" || arg.hasPrefix("-ZCodeE2E") || arg == "-acceptance-route"
        }
    }

    /// 设置页「通知」开关镜像（关闭时不投递、撤销待投递）
    private var enabled = false
    /// (status,taskId,requestId) → 最近投递时间（3 秒去重窗口）
    private var recentFires: [String: Date] = [:]
    /// G-016：已提醒过的挂起交互 requestId（同 id 不重复提醒；关开关时清空）。
    /// internal 读写供单元验收（去重断言 + 用例间清空隔离；业务代码只经
    /// handleTaskStatusChange/syncEnabled 增删，不直接写）
    var notifiedRequestIDs: Set<String> = []
    /// 点击路由（由 App 装配：跳对应任务详情）
    var routeHandler: ((String) -> Void)?
    /// P-01：最近一次离席执行/待批状态快照与 APNs 令牌（客户端就绪存储，待上游 mobile-event-push 通道开放即透传）
    private(set) var latestExecutionActivitySnapshot = SealExecutionActivitySnapshot(
        runningCount: 0, primarySessionTitle: nil, pendingApprovalCount: 0)
    private(set) var apnsDeviceTokenHex: String?

    func updateExecutionActivitySnapshot(from rows: [SessionNotificationRowSnapshot]) {
        latestExecutionActivitySnapshot = SessionNotificationTracker.makeExecutionActivitySnapshot(rows)
    }

    func recordAPNsDeviceToken(_ tokenData: Data) {
        apnsDeviceTokenHex = tokenData.map { String(format: "%02x", $0) }.joined()
    }

    override private init() {
        super.init()
        UNUserNotificationCenter.current().delegate = self
    }

    /// 开关联动（App 启动/持久化恢复时调用）：仅镜像开关态；关闭 → 撤销待投递。
    /// 授权请求只在用户显式打开开关时发起（requestEnable），避免冷启动弹系统
    /// 授权框干扰自动化验收。
    func syncEnabled(_ enabled: Bool) async {
        self.enabled = enabled
        if !enabled {
            UNUserNotificationCenter.current().removeAllPendingNotificationRequests()
            recentFires.removeAll()
            notifiedRequestIDs.removeAll()
        }
    }

    /// 用户把开关拨到开：请求通知授权（拒绝授权时开关语义仍记录，投递静默失败）
    func requestEnable() async {
        enabled = true
        guard !Self.isAutomatedTestEnvironment() else { return }
        _ = try? await UNUserNotificationCenter.current()
            .requestAuthorization(options: [.alert, .sound, .badge])
    }

    /// 读取系统通知授权实态（供设置页展示 `.denied` 拒权提示与系统设置跳转）
    func authorizationStatus() async -> UNAuthorizationStatus {
        await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    }

    /// 连接成功进入 `.connected` 时按需申请通知权限（消除「默认开启却永不申权」死锁）：
    /// 仅在 `enabled == true`、非自动化测试环境且系统授权态为 `.notDetermined` 时发起。
    func requestAuthorizationIfNeeded() async {
        guard enabled else { return }
        guard !Self.isAutomatedTestEnvironment() else { return }
        let status = await authorizationStatus()
        guard status == .notDetermined else { return }
        _ = try? await UNUserNotificationCenter.current()
            .requestAuthorization(options: [.alert, .sound, .badge])
    }

    /// 任务状态迁移入口（RemoteTaskStore.handleTaskEvent 调用，主线程）。
    /// 关闭态/3 秒去重窗口内静默；内容构造失败（running 等）不投递。
    func handleTaskStatusChange(taskID: String, taskTitle: String,
                                status: TaskStatus, changeSummary: String?,
                                requestID: String? = nil) {
        guard enabled else { return }
        // G-016：同 requestId 重复请求不重复提醒（验收②）
        if let requestID {
            guard !notifiedRequestIDs.contains(requestID) else { return }
        }
        guard let content = TaskNotificationContent.make(
            taskID: taskID, taskTitle: taskTitle, status: status,
            changeSummary: changeSummary, requestID: requestID) else { return }
        let now = Date()
        if let last = recentFires[content.dedupKey], now.timeIntervalSince(last) < 3 {
            return
        }
        recentFires[content.dedupKey] = now
        if let requestID = content.requestID {
            notifiedRequestIDs.insert(requestID)
        }
        // 去重表防膨胀：只保留 60 秒内的键
        recentFires = recentFires.filter { now.timeIntervalSince($0.value) < 60 }

        let notificationContent = UNMutableNotificationContent()
        notificationContent.title = content.title
        notificationContent.body = content.body
        notificationContent.sound = .default
        // G-016：审批/提问请求为时效性通知（interruptionLevel=timeSensitive，验收①）
        notificationContent.interruptionLevel = content.timeSensitive ? .timeSensitive : .active
        notificationContent.userInfo = [
            "taskID": content.taskID,
            "requestID": content.requestID ?? "",
        ]
        let request = UNNotificationRequest(
            identifier: content.identifier, content: notificationContent, trigger: nil)
        UNUserNotificationCenter.current().add(request)
    }
}

extension NotificationService: UNUserNotificationCenterDelegate {

    /// 前台也横幅呈现（远控场景手机常在前台）
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            willPresent notification: UNNotification) async
        -> UNNotificationPresentationOptions {
        return [.banner, .sound]
    }

    /// 点击路由：userInfo.taskID → routeHandler（App 装配为任务详情跳转）
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            didReceive response: UNNotificationResponse) async {
        guard let taskID = response.notification.request.content.userInfo["taskID"] as? String else {
            return
        }
        await MainActor.run {
            NotificationService.shared.routeHandler?(taskID)
        }
    }
}
