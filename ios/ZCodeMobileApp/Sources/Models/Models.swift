import Foundation

enum MessageRole: String, Codable { case user, agent }
enum MessageStatus: String, Codable { case done, streaming }
enum ToolCallStatus: String, Codable { case running, done, failed }
/// 工具族。`todo` 单独一类（2026-11-24 与 Android 同步）：`TodoList` 含 "list"、
/// `TodoWrite` 含 "write"，族判定若按 read/write 先匹配，待办清单会被显示成「读取/编辑」。
/// G1（2026-11-25 与上游 toolIdentity.ts 族判定对齐）：补 mcp/webfetch/search 三族
/// （此前 MCP/WebFetch/Search 无专属面，落泛化卡）
enum ToolKind: String, Codable { case bash, edit, read, ask, browser, todo, mcp, webfetch, search }

/// 工具调用卡（会话流内嵌）
struct ToolCall: Identifiable, Codable, Equatable {
    var id: String
    var kind: ToolKind
    var target: String
    var status: ToolCallStatus
    var duration: String?
    var addedLines: Int?
    var removedLines: Int?
    var output: String?
    var diff: [DiffLine]?
    /// G-015：retryTurn 精确游标（行元数据 entityId，宽容解析；nil = 无游标不渲染重试）
    var entityId: String?
    /// G-020：workflow 启动类工具调用关联的 runId（宽容解析；nil = 非启动轮）
    var workflowRunId: String?
    /// 工具结果携带的图片（2026-11-27，用户「这种读取图片的看 web 怎么实现，应该要允许我
    /// 点击查看图片」）。
    ///
    /// **权威位置 = 行 `output.display.media[]`**（`{mimeType, data(base64), artifactUri?}`，
    /// ≤4 条；【实证·上游仓 zcode-protocol-v4/toolDisplay.ts:110-120】）。`output.text` 里
    /// 只有 `[Attached image/jpeg: Read image]` 这种占位串——图片本体从不在文本里
    /// （上游 read.ts `formatReadImageOutput` 的注释：媒体 block 送 provider，正文只剩占位符）。
    /// 此前工具卡完全不解析 display，用户看到的永远是一行「[Attached image/...]」文字。
    /// 空数组 = 无图（不渲染占位死块）。
    var images: [ToolCallImage] = []
}

/// 工具结果图片（行 `output.display.media[]` 单项投影）。
struct ToolCallImage: Codable, Equatable, Identifiable {
    /// 稳定 id（mimeType + 正文指纹；同一条工具结果内不重复）
    var id: String
    var mimeType: String
    /// base64 正文（wire 单条上限 349528 字符；nil = 只有 artifactUri 引用的形态）
    var base64: String?
    /// 桌面 artifact 引用（`zcode-artifact://…` 或本地路径；无 base64 时留档展示）
    var artifactUri: String?

    /// 可解码的 Data（公差：忽略换行/空白；非法 base64 返回 nil 不崩）
    var data: Data? {
        guard let base64 else { return nil }
        let cleaned = base64.filter { !$0.isWhitespace }
        return Data(base64Encoded: cleaned, options: .ignoreUnknownCharacters)
    }

    var isRenderable: Bool { data != nil }
}

/// todo/plan 步骤状态：done/now/todo 为既有三态；failed 为 朱批 扩展
/// （映射 Qoder Error 态；桌面 v4 state.todos 的 status 仅 pending|in_progress|completed，
/// failed 供宽容解析 error|failed 等扩展值使用）
enum TodoState: String, Codable { case done, now, todo, failed }

struct TodoItem: Identifiable, Codable, Equatable {
    var id: String
    var title: String
    var state: TodoState
}

// MARK: - 思考/推理内容（折叠块；项 4）

/// reasoning 行 → 折叠块数据。state：流式中/完成/中断（中断为移动端呈现的显式态）。
/// startedAt 仅在该行被观察到流式时记录（历史快照一次性到达的 done 行无时长，
/// duration 为 streaming→done 的实测用时，nil = 未知，UI 退化为仅字数摘要）。
enum ThinkingState: String, Codable { case streaming, done, interrupted }

struct ThinkingContent: Equatable {
    var text: String
    var state: ThinkingState
    var startedAt: Date?
    var duration: TimeInterval?
}

struct AgentQuestion: Codable, Equatable {
    var text: String
    var quickReplies: [String]
}

// MARK: - 桌面 workflow 运行进度（要求 5 / G-007 / G-008 · 只读展示）
// 权威 schema（桌面开源 v3.14.3 只读克隆）：
// - 通路 A：sessions-index.ts:44 workflowActivity（sessionWorkflowActivitySchema，
//   sessions-index-workflow-activity.ts:68）——{runs[≤4]}，run 摘要 {runId, name?, status 五态,
//   phases[{name, status 四态, alongside?}], currentPhase?, agentsWorking}；
// - 通路 B：workflow-runs.ts:508 workflowRunsStateSchema——{revision, runs[workflowRunSchema]}，
//   冷快照必带（snapshot.ts:497-499）、state.updated 键级替换（delta.ts:50）、专属增量 op 仅
//   workflowRun.updated / workflowRun.removed 两个（delta.ts:122/140，header/条目整替换）；
// - run 五态 pending|running|completed|errored|stopped（workflow-runs.ts:365）；
//   站点灯四态 pending|running|done|failed（STATUS_DOT 词汇，sessions-index-workflow-activity.ts:30）；
//   节点七相位 queued|dispatched|executing|waiting|repairing|nudged|settled（workflow-runs.ts:226）；
//   子代理实例 actors[] {siteId, ordinal, name?, status: waiting|running|completed, phaseName?}。

/// 站点灯四态（桌面 STATUS_DOT 同词汇；节点/阶段通用）
enum WorkflowStepStatus: String, Codable {
    case pending, running, done, failed

    /// 宽容映射桌面端 status/state/phase 词表（未知值归 pending）
    static func map(_ raw: String?) -> WorkflowStepStatus {
        switch (raw ?? "").lowercased() {
        case "running", "in_progress", "active", "executing", "dispatched",
             "waiting", "repairing", "nudged":
            // 七相位中 dispatched/executing/waiting/repairing/nudged 均视为进行中烧站点
            return .running
        case "done", "completed", "success", "succeeded", "finished": return .done
        case "failed", "error", "errored", "cancelled", "aborted": return .failed
        default: return .pending
        }
    }

    /// run 五态原词 → 站点灯四态（stopped 桌面语义为「当前站回退 pending」）
    static func mapRunStatus(_ raw: String?) -> WorkflowStepStatus {
        switch (raw ?? "").lowercased() {
        case "running": return .running
        case "completed": return .done
        case "errored": return .failed
        case "stopped": return .pending
        default: return .pending
        }
    }
}

/// 通路 A：sessions-index workflowActivity 的 run 摘要（侧栏迷你轨道数据；有界 ≤4 run）
struct SessionWorkflowPhase: Identifiable, Equatable {
    var id: String { name }
    var name: String
    var status: WorkflowStepStatus
    /// 进入本站时仍在跑的其他站下标（并行双线段依据；声明表才有）
    var alongside: [Int] = []
}

struct SessionWorkflowRunSummary: Identifiable, Equatable {
    var id: String   // runId
    var name: String?
    /// 五态原词（pending|running|completed|errored|stopped）
    var rawStatus: String
    var phases: [SessionWorkflowPhase]
    var currentPhase: String?
    var agentsWorking: Int

    /// 是否存活（桌面 isSessionWorkflowRunLive：pending|running）
    var isLive: Bool { rawStatus == "pending" || rawStatus == "running" }
}

/// 通路 A 投影（无 run 时 nil，行不渲染占位）
struct WorkflowActivitySummary: Equatable {
    var runs: [SessionWorkflowRunSummary]

    /// 运行中 run（pending|running）。行迷你轨道只画活 run——桌面侧栏同位过滤
    /// 【实证·上游仓 workflowRunLine.ts:128-133】：visible = live || 未确认(ack)，
    /// 移动端无「确认收起」UI、未确认已完成 run 无清除手段 → 取 live-only 口径
    /// （用户裁决 2026-10-08「工作流只展示运行中的」）；溢出计数同源（ts:133）
    var liveRuns: [SessionWorkflowRunSummary] { runs.filter(\.isLive) }
}

/// 阶段节点（详情面板节点链；含子代理节点：isSubagent=true 时渲染为子代理卡片）
struct WorkflowNodeSummary: Identifiable, Equatable {
    var id: String
    var label: String
    var status: WorkflowStepStatus
    var isSubagent: Bool = false
    var summary: String?
}

/// 子代理实例（通路 B actors[] 权威投影：waiting|running|completed）
struct WorkflowActorSummary: Identifiable, Equatable {
    var id: String   // siteId#ordinal
    var name: String?
    /// 原词 waiting|running|completed
    var rawStatus: String
    var phaseName: String?
    /// G-021：子代理会话 id（桌面 workflowRunActorSchema.sessionId；nil = 无下钻入口）
    var sessionId: String?
    /// 任务计数（桌面 actor 行「N 个任务」；字段宽容解析，nil = 不展示计数）
    var tasksTotal: Int?
    var tasksSettled: Int?

    var status: WorkflowStepStatus {
        switch rawStatus {
        case "running", "active", "executing", "dispatched": return .running
        case "completed", "done", "settled", "finished", "succeeded": return .done
        case "errored", "failed", "cancelled", "aborted": return .failed
        default: return .pending
        }
    }
}

/// 会话 workflow run 只读投影（UI 不新增发送命令）。
/// resumable/truncated 为 CLI 算好透传的字段（桌面基准：UI 绝不自推导），只读展示。
/// run 产物 brief（仅完成卡 join 所需三键；workflowRunArtifactSummarySchema strict
/// 的子集宽容读，缺席键 nil）
struct WorkflowArtifactBrief: Equatable {
    var id: String
    var bytes: Int?
    var itemCount: Int?
}

/// 工作流留白（上游 workflow-runs.ts workflowRunHoleSchema：脚本 `hole<T>("名字")`
/// 停驻等主代理补代码；state waiting/filled）。
struct WorkflowHoleInfo: Identifiable, Equatable {
    var id: String
    var name: String
    var state: String
    var prompt: String?

    var isWaiting: Bool { state == "waiting" }
}

struct WorkflowRunSummary: Identifiable, Equatable {
    var id: String
    var name: String
    /// 桌面五态原词（pending|running|completed|errored|stopped）
    var rawStatus: String
    var stopReason: String?
    var resumable: Bool
    var truncated: Bool
    var nodes: [WorkflowNodeSummary]
    var actors: [WorkflowActorSummary]
    var artifactsCount: Int = 0
    /// run 级用量（usage.spentTokens【实证·上游仓 workflow-runs.ts:147-153 引擎
    /// usage-updated 已花总量】；完成卡 tokens 格数据源，nil = 格写「—」）
    var spentTokens: Int? = nil
    /// 进过的阶段数（phases 表 → phaseNames → nodes 去重 phaseName 三级取一；
    /// 完成卡阶段格数据源，nil = 格写「—」——无 phase 标记的脚本拿不到）
    var phaseCount: Int? = nil
    /// 产物字节/条目 brief（workflowRunArtifactSummarySchema 的 id+bytes+itemCount
    /// 三键；完成卡按 id join 补「文档 · 11.8 KB」「6 条」展示，缺席 = 只显种类词）
    var artifactBriefs: [WorkflowArtifactBrief] = []
    var pendingQuestionsCount: Int = 0
    var concurrency: Int?
    var concurrencyCeiling: Int?
    /// 本 run 自己的并发界（上游 `concurrency.limit`，只在 ≠ 默认时在场；
    /// nil = 跟随默认。UI 当前值应优先它，而不是 concurrencyCeiling）
    var concurrencyLimit: Int? = nil
    /// 留白（3.15.1 holes；零条即空）
    var holes: [WorkflowHoleInfo] = []
    /// 子代理模型（桌面 amendWorkflowRunSettings 的 subagentModel 同名透传；nil = 跟随主模型）
    var subagentModel: String?
    /// 运行取消（桌面 workflow 卡 cancellable → cancelBackgroundWork）
    var cancellable: Bool = false
    /// 控制/设置命令的定位键（run 对象自带 workId；缺席时以 runId 充当，web 同构）
    var workId: String?
    /// 阶段词汇在场（任一节点/实例带 phaseName 出生戳；上游 runHasPhaseVocabulary
    /// 同口径）——决定无戳实例的归属：有词汇只归「未分组」站，无词汇归全部站
    var hasPhaseVocabulary: Bool = false
    /// 起止时间（宽容解析：毫秒数/ISO 双形态，缺席 = nil——多 run 排序回退表序；
    /// 字段未在桌面 §10 词表取证，仅移动端显示排序用）
    var startedAt: Date?
    var updatedAt: Date?

    // MARK: G25 run 详情深化（2026-11-25；字段权威 = 上游 workflowRunSchema
    // workflow-runs.ts:419-583【实证·上游仓】）
    /// 错误正文（:435；errored 终态区正文）
    var error: String? = nil
    /// 完成结果预览（:441；completed 终态区预览块）
    var resultPreview: String? = nil
    /// 血缘「改自」（:429-431，来自 run-started 载荷；恢复型 run 的父 runId）
    var resumedFrom: String? = nil
    /// 血缘「已被替代」（:432-434，只随 stopReason=superseded 的 run-settled；后继 runId）
    var supersededBy: String? = nil
    /// 用量节点数（usage.nodesUsed，:174-189；与 spentTokens 同源完成卡）
    var usageNodesUsed: Int? = nil
    /// 并发上限（concurrency.cap，:322-329 对象形态；v4.0.0 对象 {key?,cap,ceiling,limit?,cooldownMs?}）
    var concurrencyCap: Int? = nil
    /// 并发冷却时长 ms（concurrency.cooldownMs；>0 = 该 key 曾限流）
    var concurrencyCooldownMs: Int? = nil
    /// 冷却截止（解析时刻 + cooldownMs 的近似 receivedAt 口径——state 投影到达即解析，
    /// 无独立节流事件时间源；过期即 nil 由 UI 不渲染承载）
    var concurrencyCooldownUntil: Date? = nil
    /// 枚举面失败归因（conversationWorkflowRunsV4 summary failureCode，transport.ts:731-759）
    var failureCode: String? = nil

    /// 站点灯四态映射（stopped→pending，UI 另以文案区分「已停止」）
    var status: WorkflowStepStatus { WorkflowStepStatus.mapRunStatus(rawStatus) }
    var isLive: Bool { rawStatus == "pending" || rawStatus == "running" }

    /// stopReason 文案表（web WorkflowRunSidePaneSections.tsx:432-440 同位；词表外返回 nil 用原词）
    static func stopReasonText(_ raw: String?) -> String? {
        switch raw {
        case "user": return String(localized: "手动停止")
        case "model": return String(localized: "模型停止")
        case "provider": return String(localized: "供应商中断")
        case "interrupted": return String(localized: "已中断")
        case "superseded": return String(localized: "已被新运行替代")
        default: return raw?.isEmpty == true ? nil : raw
        }
    }

    /// 进度点计数（done 节点 / 总节点）
    var doneCount: Int { nodes.filter { $0.status == .done }.count }

    /// display 阶段名截断上界（上游 DISPLAY_PHASE_NAME_BOUND，phase-name.ts:39）
    static let phaseNameDisplayBound = 128
    /// 无戳实例承接站的保留 id（store 侧合成「未分组」站时使用）
    static let unphasedStationID = "station-unphased"

    /// display 阶段名 ↔ 运行时出生戳的唯一关联规则【实证·上游仓 phase-name.ts
    /// phaseNameMatches:44-49 逐字移植】：精确匹配优先；display 名顶到截断上界才按
    /// 前缀兜底——前缀只在截断真的发生过时才开，否则「计划」会误认「计划修复」。
    static func phaseNameMatches(_ displayName: String, _ runtimeName: String) -> Bool {
        if displayName == runtimeName { return true }
        return displayName.count >= phaseNameDisplayBound && runtimeName.hasPrefix(displayName)
    }

    /// 子代理实例 → 阶段行归属【实证·上游仓 instance-phases.ts phasesOf 三分支移植】：
    /// ① 有戳按名字匹配；② 无戳：有词汇只归「未分组」站、无词汇归全部站（无戳 ↔ 无名
    /// 是同一事实的两面）；③ 匹配为空的实例归全部站——「宁可重复显示，也不把一个
    /// 在跑的子代理藏起来」。此前精确相等匹配下，截断名/无戳实例永远无站可归，
    /// 阶段行 actors 恒空、永远不可展开（用户报障「点击工作流某项不展开」根因之一）。
    func actors(boundTo node: WorkflowNodeSummary) -> [WorkflowActorSummary] {
        var bound: [WorkflowActorSummary] = []
        var orphans: [WorkflowActorSummary] = []
        for actor in actors {
            guard let stamp = actor.phaseName else {
                if node.id == Self.unphasedStationID || !hasPhaseVocabulary {
                    bound.append(actor)
                }
                continue
            }
            if Self.phaseNameMatches(node.label, stamp) {
                bound.append(actor)
            } else if !nodes.contains(where: { Self.phaseNameMatches($0.label, stamp) }) {
                orphans.append(actor)
            }
        }
        return bound.isEmpty ? orphans : bound
    }
}

// MARK: - G25 工作流 run 保存（2026-11-25）
//
// web 完成卡「保存/再次运行」判定链【实证·上游仓 useWorkflowRunSave.ts:79-92】：
// 已保存判定 = findSavedWorkflowForRun（回执 entry 缺席 = 未保存），保存 = saveSavedWorkflowFromRun。

/// run ↔ 已保存工作流判定（workflows/forRun 回执 entry 子集；仅 name+scope 供「再次运行」）
struct WorkflowRunSavedRef: Equatable {
    var name: String
    /// "project" | "global"
    var scope: String
}

/// 保存结果（workflows/save 回执 union ok:true/false 的 UI 承载）
enum WorkflowRunSaveOutcome: Equatable {
    case saved(name: String, scope: String, overwritten: Bool)
    /// target_exists：目标档已有同名（仅在用户已见过覆盖警告后带 overwrite:true 重发）
    case targetExists
    /// 其他拒因/异常原文（invalid_name/run_not_found/script_missing/compile_failed/write_error）
    case failed(String)
}

/// G24 工作区 MCP 准入待审核快照（state.workspaceMcpAdmission；schema =
/// workspaceMcpAdmissionStateSchema snapshot.ts:531-536【实证·上游仓】
/// {pendingCount int≥0, bundleDigest 64hex, workspaceIdentity?}——无状态枚举字段，
/// 非 null 且 pendingCount>0 即待审核）
struct WorkspaceMcpAdmissionState: Equatable {
    var pendingCount: Int
    var bundleDigest: String?
    var workspaceIdentity: String?
}

/// G27 后台 bash 输出快照（v4/conversation/backgroundBashOutput 回执；
/// schema = background-bash-output.ts【实证·上游仓】：成功 kind="output"
/// {workId, status: running|completed|failed|timed_out|cancelled|spawn_error,
/// output string≤8192, truncated bool, outputPath}；失败 kind=
/// "unavailable"|"unsupported"|"read_failed" {code?}——全量有界快照式，无 offset）
struct BackgroundBashOutputInfo: Equatable {
    /// "output" | "unavailable" | "unsupported" | "read_failed"
    var kind: String
    var status: String?
    var output: String?
    var truncated: Bool
    var outputPath: String?
    /// 失败分支的 code（read_failed 等；诊断透出用）
    var code: String?
}

// MARK: - 会话面板投影（goal / plan / btw 后台工作 / side 子代理；桌面 state.* 同名宽容解析）
// 数据边界：桌面 state schema 字段未完整取证（压缩混淆），按多形态宽容解析；缺数据不渲染。

/// state.goal 投影：目标文本 + 暂停态（pauseGoal/resumeGoal 命令面的只读回显）
struct RemoteGoalSummary: Equatable {
    var text: String
    var rawStatus: String?
    var isPaused: Bool
}

/// state.plan 投影：计划正文只读卡（计划审批仍走 pendingInteractions 审批卡，不在此重复）
/// 计划条目（v4 `planStateSchema.items[]` 单条：id/content/status 三态）。
/// 为什么要有结构：此前 store 把 items 拼成「✓/▸/· + 标题」的整段字符串，UI 只能整段
/// 渲染——换行行首顶到圆点左边，且丢掉「哪一条完成了」的结构（与 Android 同步修）。
struct PlanItem: Equatable, Identifiable {
    var title: String
    var statusWord: String?
    var id: String { title + (statusWord ?? "") }

    var isDone: Bool { statusWord == "completed" || statusWord == "done" }
    var isRunning: Bool {
        statusWord == "inProgress" || statusWord == "in_progress" || statusWord == "running"
    }
    /// 三态字形（与 store 旧拼串同字表）
    var glyph: String { isDone ? "✓" : (isRunning ? "▸" : "·") }
}

struct PlanPanelSummary: Equatable {
    var title: String?
    var content: String
    var rawStatus: String?
    /// 结构化条目（空 = 只有正文形态，UI 回退整段渲染）
    var items: [PlanItem] = []
    var completedCount: Int = 0
    var totalCount: Int = 0
}

/// state.backgroundWorks 投影（btw 面板）：后台工作条目，cancel/resume 命令面
struct BackgroundWorkSummary: Identifiable, Equatable {
    var id: String { workId }
    var workId: String
    var title: String?
    var kind: String?
    var rawStatus: String?
    var cancellable: Bool
    var resumable: Bool
    /// 关联 run / 子会话（下钻入口；nil = 无）
    var runId: String?
    var sessionId: String?
    /// 起止时间（上游 backgroundWorkSummarySchema.startedAt/endedAt【实证·上游仓
    /// snapshot.ts:352-367】；宽容毫秒/ISO 双形态解析，缺席 nil 不显示时长）
    var startedAt: Date?
    var endedAt: Date?
    /// 桌面忙等标记（上游 blocked；缺席 = false）
    var blocked: Bool = false
    /// 后台子代理 parked（v4.2.0 snapshot.ts:420）：这一轮已结束，在等它自己的后台工作；仍在运行、可停止。
    var parked: Bool = false

    /// 运行中判定（上游官方派生口径：backgroundWorks.some(w => w.status === "running")，
    /// snapshot.ts:136 注释逐字——「运行中的参考价值更大」的协议层依据）
    var isRunning: Bool { rawStatus == "running" }

    /// 后台状态原词 → 本地化文案：权威四态闭集 running|resultPending|failed|cancelled
    /// 【实证·上游仓 backgroundWorkSummarySchema】+ 旧桌面宽容词；未知原词回退原文
    var statusText: String {
        switch rawStatus {
        case "running": return String(localized: "运行中")
        case "resultPending": return String(localized: "待投递")
        case "failed": return String(localized: "失败")
        case "cancelled": return String(localized: "已取消")
        case "completed", "done": return String(localized: "已完成")
        case "stopped": return String(localized: "已停止")
        case "pending", "queued": return String(localized: "待执行")
        default: return rawStatus ?? ""
        }
    }
}

/// state.subagents 投影（side 面板）：子代理会话实例，只读转录下钻
/// 单次 Hook 执行（`hookInvocation` 行的 `executions[]` 单条）。
/// 形状取自桌面 rowSchema（Android 同款解析：store/…/parseHookInvocation）。
struct HookExecutionInfo: Identifiable, Equatable {
    var id: String { hookRunId }
    var hookRunId: String
    var hookIndex: Int = 0
    /// 同一 runId 已观察到 HookRunStarted 才为 true；admission-only blocked 为 false
    var didExecute: Bool = false
    /// running | completed | failed
    var state: String = ""
    /// success | blocked | failed | cancelled | timed_out
    var outcome: String?
    var blockReason: String?
    var startedAt: Int?
    var endedAt: Int?
    /// 后台子代理 parked（v4.2.0 snapshot.ts:438）：在等自身后台工作，仍在运行、可停止。
    var parked: Bool = false
    var durationMs: Int?
    var displayName: String = ""
    /// user | plugin | project
    var sourceKind: String = ""
    var pluginName: String?
    var toolName: String?

    /// 展示态（state/outcome 归一；Android `displayStatus` 同义）
    var displayStatus: String {
        if state == "running" { return "running" }
        if state == "failed" || outcome == "failed" || outcome == "timed_out" { return "failed" }
        if outcome == "blocked" { return "blocked" }
        if outcome == "cancelled" { return "cancelled" }
        if state == "completed" { return "success" }
        return state.isEmpty ? "success" : state
    }
}

/// `hookInvocation` 行投影（本轮 Hook 汇总；行本身不进消息流——与 Android 同口径）。
struct HookInvocationInfo: Identifiable, Equatable {
    var id: String { hookInvocationId }
    var hookInvocationId: String
    var hookEventName: String = ""
    var hookCount: Int = 1
    var state: String = ""
    var lane: String?
    var anchorToolCallId: String?
    var executions: [HookExecutionInfo] = []
}

/// `state.subagents` 完整投影（v4.0.0 `subagentProjectionStateSchema`，2026-11-24 与 Android 同步）：
/// running / ended / endedTotal 三面——活动摘要行据 running+ended 算头像、据 endedTotal 算
/// 「已完成 N 项」。旧桌面（< 4.0.0）不发该键 → 返回 nil（不伪造）。
struct SubagentProjectionState: Equatable {
    var revision: Int = 0
    var childSessionIds: [String] = []
    var running: [SubagentRuntimeSummary] = []
    var endedTotal: Int = 0
    var ended: [SubagentRuntimeSummary] = []
}

struct SubagentRuntimeSummary: Equatable {
    var childSessionId: String
    var subagentType: String = ""
    var title: String = ""
    var summary: String?
    var status: String = ""
    var agentId: String?
    var toolCallId: String?
    var startedAt: Int?
    var endedAt: Int?
    /// 后台子代理 parked（v4.2.0 snapshot.ts:438）：在等自身后台工作，仍在运行、可停止。
    var parked: Bool = false

    var isDone: Bool { status == "completed" || status == "stopped" || status == "errored" || status == "failed" }
}

/// G28 头像叠组条目（web ConversationStatusPanel activityAvatars 结构化投影——
/// Android ActivityAvatarItem 同构移植，2026-11-25）。status = 生命周期，result =
/// 结束果（nil = 运行中）；徽标点由 result 驱动，头像底/字保持中性（朱批纪律：
/// 头像不用状态色铺底）
struct SubagentAvatarItem: Equatable {
    enum Status: Equatable { case running, done, failed }
    enum Result: Equatable { case completed, failed, stopped }

    var childSessionId: String
    /// 首字母大写取字（渲染层取 name.first）
    var name: String?
    var status: Status
    var result: Result?
    var parked: Bool = false

    /// 徽标点判定（停止/失败不能回退 Running——web :1218-1224 注释同规）
    var badge: Status {
        if result == .completed { return .done }
        return status
    }
}

/// `state.activitySummaryDismissed`：用户「忽略活动摘要」时被打掉的条目 id 集（v4.0.0）。
struct ActivitySummaryDismissed: Equatable {
    var at: Int?
    var workIds: [String] = []
    var subagentIds: [String] = []
    var workflowRunIds: [String] = []
}

struct SubagentSessionSummary: Identifiable, Equatable {
    var id: String { childSessionId }
    var childSessionId: String
    var agentId: String?
    var agentType: String?
    var name: String?
    var rawStatus: String?
    /// 后台子代理 parked（v4.2.0 snapshot.ts:438）：显示「等待后台任务」且不画转圈。
    var parked: Bool = false
    /// stopControl（v4.2.0 snapshot.ts:439-442）：停止单个子代理的凭据
    var stopTaskId: String? = nil
    var stopExecutionId: String? = nil

    var status: WorkflowStepStatus {
        switch rawStatus {
        case "running", "active": return .running
        case "completed", "stopped": return .done
        case "errored", "failed": return .failed
        default: return .running
        }
    }
}

/// 待处理交互的服务端选项（A-3：应答=回传 optionId，label 仅作展示）。
/// 元素形状宽容（对象 id/optionId + label/title；裸字符串 id=label=该串）。
struct RemoteInteractionOption: Identifiable, Equatable {
    var id: String
    var label: String
    var description: String? = nil
    var kind: String? = nil
}

/// userInput / AskUserQuestion / MCP elicitation 的单题投影
/// （上游 snapshot.ts userInputQuestionPayloadSchema：question/header/options[{value,label}]/multiSelect）。
struct RemoteInteractionQuestion: Identifiable, Equatable {
    var id: String
    var question: String
    var header: String?
    var options: [RemoteInteractionOption]
    var multiSelect: Bool
}

/// 会话运行时初始化态（上游 3.16.2 snapshot.runtimeInitialization；
/// initializing/ready/failed 三态，failed 带 reasonCode/message/attemptId）。
struct RuntimeInitializationInfo: Equatable {
    var status: String
    var attemptId: String?
    var reasonCode: String?
    var message: String?

    var isBlocking: Bool { status == "initializing" || status == "failed" }
}

/// 3.17.2 输入预测 ghost hint（mobile-input-prediction.md 线格式）。
/// candidates[].text 接在草稿后面（不做 trim）；仅 decision=="show" 展示首候选。
struct InputPredictionResult: Equatable {
    struct Candidate: Equatable {
        var text: String
        var confidence: Double
    }
    var decision: String
    var candidates: [Candidate]
    var requestId: String?
    var revision: Int

    var topText: String? {
        guard decision == "show", let first = candidates.first,
              !first.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return first.text
    }
}

/// workspaceHookReview 审核项（web 对齐 2026-10-06）。应答键 `reviewItemId` 为
/// web 实证（bundle respondWorkspaceHookReview 调用点 `reviewItemIds:[t.reviewItemId]`）；
/// 其余展示字段（title/detail/trustState）宽容解析【未取证——元素 schema 在共享 chunk，
/// webshell2.js 未含】。trustState 已实证值域：pending_trust / revoked / stale_digest /
/// trusted_persistent（bundle w8e 集合与 trusted_persistent 判定逐字取证）。
struct WorkspaceHookReviewItem: Identifiable, Equatable {
    /// reviewItemId（应答时逐字回传）
    let id: String
    /// 展示名（title|name|hookName 宽容链）
    var title: String?
    /// 说明（summary|description|command 宽容链）
    var detail: String?
    /// 信任态（见结构注释；nil = 服务端未携）
    var trustState: String?

    /// 是否已信任（trusted* 前缀；撤销信任入口仅对已信任项呈现）
    var isTrusted: Bool {
        guard let trustState else { return false }
        return trustState.hasPrefix("trusted")
    }
}

/// 连接态待处理交互投影（conversation state.pendingInteractions 的移动端映射）：
/// permission = 权限审批卡（命令/路径/影响结构化排版）；userInput / elicitation =
/// Agent 提问（快捷回复/输入框应答）。字段宽容解析（id/kind 必有，其余可缺）。
struct RemotePendingInteraction: Identifiable, Equatable {
    var id: String
    var kind: String
    var title: String?
    var command: String?
    var path: String?
    var impact: String?
    /// 服务端选项（A-3：(id,label) 对——应答回传 optionId，label 展示）
    var options: [RemoteInteractionOption] = []
    /// userInput / AskUserQuestion / MCP elicitation 的题目（上游 questions[]；
    /// 旧形态无 questions 时回落到 prompt + options）
    var questions: [RemoteInteractionQuestion] = []
    /// 自由文本输入（payload.freeText；MCP elicitation 自由字段为 true）
    var freeTextEnabled: Bool = false
    /// 敏感输入（密码型，不落草稿；上游 payload.sensitive）
    var sensitive: Bool = false
    /// 计划审批（G-017）：renderContext.kind == "plan_approval" 时的计划文本
    var planText: String?
    /// workspaceHookReview 审核项（payload 宽容解析；非该 kind 恒空）
    var hookReviewItems: [WorkspaceHookReviewItem] = []
    /// 权限卡拒绝反馈文本框开关（G21：payload.freeText=true 且存在拒绝类选项时显示
    /// 可选输入行；schema=snapshot.ts:277 permissionRequestPayloadSchema.freeText
    /// 【实证·上游仓】，缺席 = 不显示）
    var permissionFreeText: Bool = false
    /// 插件安装卡字段族（G23：kind=="pluginInstall"；schema=pluginInstall.ts
    /// pluginInstallRequestPayloadSchema【实证·上游仓】）
    var pluginName: String?
    var pluginDescription: String?
    /// 请求原因（agent 为何要装/启用；缺席 = 只显示名称与描述）
    var pluginReason: String?
    /// "user" | "workspace"（安装落点档位）
    var pluginScope: String?
    /// "install" | "enable"（确认按钮文案分叉）
    var pluginAction: String?
    /// 行内自动决议倒计时（G33：sessions-index pendingInteraction 轻量投影同源字段；
    /// schema=interactionAutoResolutionSchema snapshot.ts:329-341 两态——
    /// hiddenGrace{startedAt,visibleAt,deadlineAt} / snoozed{startedAt,snoozedAt}）
    var autoResolutionState: String?
    var autoResolutionDeadline: Date?
    var autoResolutionVisibleAt: Date?
    var autoResolutionSnoozedAt: Date?

    /// 是否权限审批类（批准/拒绝下发 resolveInteraction）
    var isPermission: Bool { kind == "permission" }
    /// 是否计划审批类（G-017：桌面 ElicitationDialog renderContext.kind="plan_approval"）
    var isPlanApproval: Bool { kind == "plan_approval" || kind == "plan" || kind == "plan-approval" }
    /// 是否 workspace hook 信任审核类（web payload.kind='workspaceHookReview'；
    /// 应答走 respondWorkspaceHookReview，与 resolveInteraction 是姊妹 kind）
    var isWorkspaceHookReview: Bool { kind == "workspaceHookReview" }
    /// 是否插件安装卡（G23；上游 pendingInteractionSchema.kind 第四枚举值 snapshot.ts:347）
    var isPluginInstall: Bool { kind == "pluginInstall" }
    /// 是否提问类（AskUserQuestion / MCP elicitation / 旧 userInput）
    var isUserInput: Bool {
        kind == "userInput" || kind == "elicitation" || kind == "question" || kind == "mcp_elicitation"
    }
    /// G33：倒计时是否在场且可暂停（web TaskInteractionBadge.tsx:21-31——只有
    /// userInput+autoResolution 才给进度与 snooze；permission 恒 false）
    var canSnoozeCountdown: Bool {
        kind == "userInput" && autoResolutionState != nil
    }
    /// G33：进度 0…1（deadlineAt 与 visibleAt 都在场才可算；snoozed/静默期 = nil 不画环）
    var countdownProgress: Double? {
        guard canSnoozeCountdown,
              autoResolutionState != "snoozed",
              let deadline = autoResolutionDeadline,
              let visible = autoResolutionVisibleAt else { return nil }
        let span = deadline.timeIntervalSince(visible)
        guard span > 0 else { return nil }
        let remaining = deadline.timeIntervalSinceNow
        return min(1, max(0, remaining / span))
    }

    /// U-06：提问卡头部精确读秒（剩余秒数 > 0 且未暂停时返回；支持单测）
    func remainingCountdownSeconds(at now: Date) -> Int? {
        guard isUserInput,
              autoResolutionState != "snoozed",
              let deadline = autoResolutionDeadline else { return nil }
        let remaining = Int(ceil(deadline.timeIntervalSince(now)))
        return remaining > 0 ? remaining : nil
    }

    static func formatCountdownMMSS(_ totalSeconds: Int) -> String {
        let clamped = max(0, totalSeconds)
        return String(format: "%02d:%02d", clamped / 60, clamped % 60)
    }
}

/// 会话消息：用户气泡 / Agent 正文 / 内嵌思考折叠块、工具卡、todo 卡、提问卡
/// 工作流完成卡·产物行（turnHeader 行 workflowNotification.artifacts 元素 +
/// 活投影 run.artifacts 按 id join 补 bytes/itemCount【实证·上游仓 workflow-row-meta.ts:57-71
/// + workflow-artifacts.ts:125-137 workflowRunArtifactSummarySchema】）
struct WorkflowCompletionArtifact: Equatable {
    var id: String
    /// 桌面六态闭集：file|markdown|chart|table|metrics|board
    var kind: String
    var title: String?
    /// 版本（workflowRunArtifactReadV4 取字节必带；通知载荷恒带，缺省 1）
    var version: Int = 1
    /// 交付物旗（至多一件；完成卡交付物行/产物索引行的排位依据）
    var primary: Bool
    var description: String?
    /// 通知载荷不带 bytes/itemCount——join 活投影 run.artifacts 补（缺席 = 不显示大小/条目）
    var bytes: Int?
    var itemCount: Int?
}

/// 工作流完成卡数据（桌面 WorkflowCompletionCard 同款，2026-10-09 用户看桌面截图点单
/// 「手机端也做个类似的卡片」）。数据源=turnHeader 行（origin=="backgroundResult" 且
/// originMeta.backgroundSource=="workflow" 且 workflowNotification{kind:"terminal",
/// status:"completed"}）【实证·上游仓 workflowTurnCompletion.ts:35-49 + rows.ts:58-97】；
/// 四格数字 join 活投影 workflowRuns 按 runId：usage.spentTokens / actors.count / 阶段数；
/// 拿不到的格写「—」不写 0（上游 WorkflowCompletionCard.tsx 数字的诚实口径）
struct WorkflowCompletionCard: Equatable {
    /// originMeta.workId ≡ runId
    var runId: String
    /// originMeta.title（CLI workflowTaskSubject 权威给出，不本地化）
    var name: String
    /// 通知里的墙钟时间；缺席 = 时间格「—」
    var durationMs: Int?
    var artifacts: [WorkflowCompletionArtifact]
    /// 发射侧砍过（超 8 或被过滤）
    var truncated: Bool
}

/// 回合工时（turnHeader 行 `startedAt`/`endedAt`/`activeMs`/`state` 投影）。
///
/// 【实证·上游仓 conversationTurnWorkSegments.ts:11-22 + protocol-spec 4.4.2】
/// - `state`：`running` / `completed` / `interrupted`（web 三态；
///   上游 turnHeader.state 是 `running|completedSuccess|completedInterrupted|failed`，
///   这里按 web `ConversationTurnWorkStatus` 归并成三态）
/// - `durationMs`：**权威工时**——优先 `activeMs`（排除权限等待/用户输入等待/
///   verifier 等待），其次 `endedAt - startedAt`（`resolveConversationTurnWorkDurationMs`
///   同口径）；运行中且两者皆缺时由 UI 用 `startedAt` 对当前时钟求差。
///
/// 客户端禁止自己累积计时：web 注释明确「完成态缺少 activeMs/endedAt 时不能继续吃
/// 当前时钟，否则历史『已工作』会随时间增长」。
struct TurnWorkStatus: Equatable {
    enum State: String {
        case running, completed, interrupted
    }
    var state: State
    /// 服务端权威时长（ms）；nil = 该轮无工时（旧桌面/controlOnly 轮）
    var durationMs: Int?
    /// turnHeader.startedAt（ms 时间戳）——运行中无 durationMs 时据此求差
    var startedAt: Double?
}

/// 会话投影错误（`state.control.lastError`，web `SessionErrorInfo` 同构）。
///
/// 【实证·上游仓 `packages/ui/src/v4/SessionPane.tsx:506-523` `toComposerUiError`
/// + `packages/ui/src/ChatErrorBanner.tsx:191-215`】——用户报障「执行错误在 app 端
/// 无显示」（截图：web 有「ⓘ Cannot connect to API: write EPIPE | 展开详情 | 复制 |
/// 反馈问题 | ✕」整条横幅，App 什么都没有）。
///
/// **此前双端从未读 `control.lastError`**：这一键在快照白名单里被整体保存，但没有任何
/// 消费点，于是 provider/runtime/tool/network 四类错误在移动端全部静默。
struct SessionErrorInfo: Equatable {
    /// 故障目录命名空间（`provider.rateLimited` 等；用于图标/回溯，不上屏）
    var code: String
    /// 展示文案（**已本地化**由桌面给出；客户端按 code 兜底的场景极少）
    var message: String
    /// 详细堆栈/原文（web「展开详情」弹层内容；nil = 无详情不渲染该钮）
    var detail: String?
    /// 追踪 ID（web 复制内容的一部分；nil = 无）
    var traceId: String?
    /// 是否可恢复（true 时 UI 可给重试入口）
    var recoverable: Bool
    /// 归属来源：provider / runtime / tool / network
    var source: String?
    /// 发生时间（epoch 毫秒；去重指纹用）
    var at: Double

    /// 去重指纹（web `createSessionErrorKey` :483-495 逐字段同口径）：
    /// code + at + message + traceId + detail 五件全等视为同一条错误。
    /// web 用它做「关掉后不被同一投影立刻顶回来」，移动端同语义。
    func fingerprint(sessionID: String) -> String {
        [sessionID, code, String(at), message, traceId ?? "", detail ?? ""]
            .joined(separator: ":")
    }
}

/// provider 请求重试状态（`state.control.apiRetry`，web `ApiRetryState` 同构）。
/// 【实证·上游仓 `docs/v4-refactor/10-protocol-spec.md:520-525`】
/// 用于「工作中 N 秒」旁的「第 N/M 次重试」提示；nil = 未在重试。
struct TurnFileChanges: Equatable {
    var files: Int
    var additions: Int
    var deletions: Int
    var reverted: Bool = false
    /// v4.2.0 rows.ts:109：多段不连续修改（「独立修改片段」）
    var discontinuous: Bool = false
    /// turnHeader 行游标（rowId + entityId）——`conversationFileChangesV4` 必成对提交
    var targetRowId: Int? = nil
    var targetEntityId: String? = nil
}

struct TurnFileChangeItem: Identifiable, Equatable {
    var id: String { path }
    var path: String
    var additions: Int
    var deletions: Int
    var patches: [DiffLine] = []
}

struct ApiRetryState: Equatable {
    var attempt: Int
    var maxAttempts: Int
    /// 下次重试时间（epoch 毫秒）
    var nextRetryAt: Double?
    var reasonCode: String?
}

struct ChatMessage: Identifiable, Equatable {
    var id: String
    var role: MessageRole
    var text: String
    var status: MessageStatus = .done
    var toolCall: ToolCall?
    var todos: [TodoItem]?
    var question: AgentQuestion?
    var thinking: ThinkingContent?
    /// 附件引用（G-014：会话流图片/文件缩略图数据源；桌面行 attachments/ref 宽容解析，
    /// 空数组 = 无附件 → 不渲染任何占位块）
    var attachments: [String] = []
    /// P1-3 行元数据游标（服务端行 entityId 提取——C-1 修正后无 turnId 回退，
    /// 仅行合成消息携带；setAssistantFeedback / editUserQuery 与 retryTurn 同款
    /// 精确游标之一，nil = 无游标不渲染入口、store 拒发）
    var entityId: String?
    /// P1-3 行来源标记（rebuildMessages 合成时打标："userInput"/"assistantText"）。
    /// 助手反馈行仅对 assistantText 渲染——reasoning/subagent/artifact/state-todos
    /// 等合成消息（rowKind 为 nil）天然排除，不做字符串前缀判断的脆弱门槛
    var rowKind: String?
    /// 工作流完成卡（turnHeader 行合成；nil = 非完成通知行。桌面轮尾落卡同款，
    /// 四格数字由 ChatView 以 workflowRuns 活投影 join 后经 MessageView 注入）
    var workflowCompletion: WorkflowCompletionCard?
    /// P1-3 反馈态服务端回读（用户实测 2026-10-06「点赞后重载丢失」：此前仅本地
    /// write-through 字典，重进会话即空白。web 实证 bundle bX(row) 读行上
    /// `feedback: "like"|"dislike"` 渲染——本字段即该回读落点；nil = 无反馈态）
    var feedback: Bool?
    /// 所属回合序号（store 按 turnHeader 边界递增；-1 = 散行/未分组）。
    /// 与 Android `ChatMessage.turnIndex` 同义；用于轮尾工作指示行定位。
    var turnIndex: Int = -1
    /// 所属回合的工时投影（turnHeader 行；nil = 该轮无工时信息）
    var turnWork: TurnWorkStatus?
    /// 所属回合的文件变更摘要（turnHeader.fileChanges；nil = 该轮无文件变更）
    var turnChanges: TurnFileChanges? = nil
    /// 时间轴分隔标记（v4 timelineMarker 行）
    var timelineMarker: TimelineMarkerInfo? = nil
    var timestamp: Date

    init(id: String, role: MessageRole, text: String,
         status: MessageStatus = .done, timestamp: Date,
         toolCall: ToolCall? = nil, todos: [TodoItem]? = nil, question: AgentQuestion? = nil,
         thinking: ThinkingContent? = nil, attachments: [String] = [],
         entityId: String? = nil, rowKind: String? = nil, feedback: Bool? = nil,
         workflowCompletion: WorkflowCompletionCard? = nil,
         turnIndex: Int = -1, turnWork: TurnWorkStatus? = nil,
         turnChanges: TurnFileChanges? = nil,
         timelineMarker: TimelineMarkerInfo? = nil) {
        self.id = id
        self.role = role
        self.text = text
        self.status = status
        self.timestamp = timestamp
        self.toolCall = toolCall
        self.todos = todos
        self.question = question
        self.thinking = thinking
        self.attachments = attachments
        self.entityId = entityId
        self.rowKind = rowKind
        self.feedback = feedback
        self.workflowCompletion = workflowCompletion
        self.turnIndex = turnIndex
        self.turnWork = turnWork
        self.turnChanges = turnChanges
        self.timelineMarker = timelineMarker
    }
}

/// 时间轴分隔标记（v4 timelineMarker 行；ZCode rows.ts:355-449）
struct TimelineMarkerInfo: Equatable {
    var type: String
    var origin: String? = nil
    var status: String? = nil
    var fromProvider: String? = nil
    var fromModel: String? = nil
    var toProvider: String? = nil
    var toModel: String? = nil
    var iteration: Int? = nil
    var parentSessionId: String? = nil
    var parentRowId: Int? = nil

    var isVisible: Bool {
        switch type {
        case "compact", "modelChange", "goalVerify", "forkNotice": return true
        default: return false
        }
    }
}

struct Conversation: Identifiable, Equatable {
    var id: String
    var title: String
    var summary: String
    var directory: String
    var updatedAt: Date
    var unreadCount: Int = 0
    /// 服务端挂起审批数（pendingInteractionSummary permission+userInput 合计；
    /// 桌面侧栏「等待确认」同源口径，2026-10-08 用户报障「待审批的有显示移动端也需要」）
    var pendingApprovalCount: Int = 0
    var isPinned: Bool = false
    var isRunning: Bool = false
    var isArchived: Bool = false
    /// 失败任务（phase=completedError 族；桌面侧栏失败任务带「清理」动作）
    var isFailed: Bool = false
    /// sessions-index 3.16.2 新字段：后台工作布尔（侧栏小圆点）、目标状态、标题来源、
    /// 最近终态（completed/error/interrupted）
    var hasBackgroundWork: Bool = false
    var goalStatus: String?
    var titleSource: String?
    var lastOutcome: String?
    var taskProgress: Double?
    var todoSummary: String?
    /// 会话来源（项 5 来源过滤 chips 数据口径）："mac" = 已配对桌面端（局域网/云中继均属
    /// 我的 Mac），"cloud" = 云端沙盒（朱批 尚无云端会话数据源，预留），nil = 未知/演示态。
    var source: String?
    /// 通路 A：sessions-index 行自带 workflowActivity（G-007；随既有订阅到达零新增订阅）。
    /// 无 run 时 nil → 行不渲染占位。
    var workflowActivity: WorkflowActivitySummary?
    // MARK: G33 行内待批徽标（2026-11-25；sessions-index 行 pendingInteraction 轻量投影
    // ZCodeTaskPendingInteraction【实证·上游仓 zcode-task-types-core.ts:262-268】：
    // {interactionId, kind: "permission"|"userInput", toolName?, autoResolution?}）
    /// 挂起交互 id（snooze 定位键；缺席 = 行无轻量投影不渲染倒计时徽标）
    var pendingInteractionId: String?
    /// "permission" | "userInput"（徽标 kind 区分；词表外不渲染徽标）
    var pendingInteractionKind: String?
    /// 轻量工具身份（userInput+AskUserQuestion/autoResolution 才给倒计时——web
    /// TaskInteractionBadge.tsx:21-31 判定）
    var pendingInteractionToolName: String?
    /// 自动决议倒计时截止（hiddenGrace/visibleCountdown 态的 deadlineAt；毫秒/ISO 宽容）
    var pendingInteractionDeadline: Date?
    /// 倒计时可见起点（进度分母 = deadlineAt - visibleAt，web :44-58 同式）
    var pendingInteractionVisibleAt: Date?
    /// snoozed 态时间戳（非 nil = 已暂停不画进度）
    var pendingInteractionSnoozedAt: Date?
    // MARK: G40 行元数据身份（task-index cronAutomationId/offPeakTaskId 透传；
    // web TaskListItem.tsx:759-779 Clock/Moon 图标同源）
    var isCronTask = false
    var isOffPeakTask = false
    /// G40 残面：worktree 根（受管布局 <根>/<bucket>/<仓库名>）+ 远端设备显示名
    var worktreeRoot: String?
    var serverDisplayName: String?

    /// worktree 显示名 `<仓库名> · <bucket>`（web worktreeLabel.ts 同构——切两种
    /// 分隔符取末段/次末段；段数不足两段 = null 不显示）
    var worktreeLabel: String? {
        guard let root = worktreeRoot, !root.isEmpty else { return nil }
        let segments = root.split(whereSeparator: { $0 == "/" || $0 == "\\" }).filter { !$0.isEmpty }
        guard let name = segments.last, segments.count >= 2 else { return nil }
        let bucket = segments[segments.count - 2]
        return "\(name) · \(bucket)"
    }

    /// G33：徽标倒计时进度 0…1（仅 userInput；snoozed/静默期 = nil）
    var pendingCountdownProgress: Double? {
        guard pendingInteractionKind == "userInput",
              pendingInteractionSnoozedAt == nil,
              let deadline = pendingInteractionDeadline,
              let visible = pendingInteractionVisibleAt else { return nil }
        // 静默期（hiddenGrace：now < visibleAt）不画环——web TaskInteractionBadge.tsx:44-58
        // 「now < visibleAt → 静默期可 snooze」同口径
        guard Date() >= visible else { return nil }
        let span = deadline.timeIntervalSince(visible)
        guard span > 0 else { return nil }
        let remaining = deadline.timeIntervalSinceNow
        return min(1, max(0, remaining / span))
    }

    /// 项目名（列表分组键）：directory 末段；directory 为空视为未绑定项目（走日期分组）
    var projectName: String? {
        let trimmed = directory.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return trimmed.split(separator: "/").last.map(String.init) ?? trimmed
    }
}

/// 设备列表项（项 2 机器层 / 项 6 执行目标选择器共用数据源）：
/// 云端沙盒固定一项 + 已配对 Mac（ServerRegistry 中继服务器）逐台。
/// Codable：执行目标选择器 per-conversation 持久化（UserDefaults JSON）。
struct DeviceOption: Identifiable, Equatable, Codable {
    var id: String
    var name: String
    var kind: ExecutorKind

    static let cloudSandbox = DeviceOption(id: "cloud", name: String(localized: "云端沙盒"), kind: .cloudSandbox)
}

enum TaskStatus: String, Codable { case waiting, running, done, failed }

struct TaskRecord: Identifiable, Hashable {
    var id: String
    var title: String
    var summary: String
    var directory: String
    var status: TaskStatus
    var todoDone: Int
    var todoTotal: Int
    var progress: Double
    var tools: [String]
    var updatedAt: Date
    var lastLog: String?
    var pendingCommand: String?
    var pendingImpact: String?
}

struct FileNode: Identifiable, Hashable {
    var id: String
    var name: String
    var path: String
    var isDirectory: Bool
    var size: Int?
    var children: [FileNode]?
}

enum DiffLineKind: String, Codable { case hunk, add, del, ctx }

struct DiffLine: Identifiable, Codable, Equatable {
    var id: String
    var kind: DiffLineKind
    var oldNumber: Int?
    var newNumber: Int?
    var text: String
}

struct DiffFile: Identifiable, Equatable {
    var id: String
    var path: String
    var language: String
    var added: Int
    var removed: Int
    var lines: [DiffLine]
    var isApproved: Bool = false
    var isRejected: Bool = false
    /// git 写面（stagePaths/unstagePaths）携带的原始路径：web 同参——变更条目
    /// `stagePath: n.path`（bundle 取证 TW=wW(e,t).map(e=>e.stagePath)），而非展示用
    /// repoRelativePath/短名。nil = 演示/会话源未提供（回退 path）。
    var stagePath: String? = nil
}

struct TerminalLine: Identifiable, Equatable {
    var id: Int
    var label: String?
    var text: String
    var isCommand: Bool = false
    var isSuccess: Bool = false
}

enum ExecutorKind: String, CaseIterable, Identifiable, Codable {
    case cloudSandbox
    case pairedMac
    var id: String { rawValue }
    var label: String {
        switch self {
        case .cloudSandbox: return String(localized: "云端沙盒")
        case .pairedMac: return String(localized: "我的 Mac")
        }
    }
    var subtitle: String {
        switch self {
        case .cloudSandbox: return String(localized: "隔离环境 · 自动配置")
        case .pairedMac: return String(localized: "通过本机 Host 执行")
        }
    }
}

enum ThoughtLevel: String, CaseIterable, Identifiable, Codable {
    case off, low, medium, high
    var id: String { rawValue }
    var label: String {
        switch self {
        case .off: return String(localized: "关闭")
        case .low: return String(localized: "低")
        case .medium: return String(localized: "中")
        case .high: return String(localized: "高")
        }
    }
}

struct AppSettings: Equatable, Codable {
    // 默认浅色（2026-11-24 用户裁决：朱批默认浅色主题；跟随系统仍是可选项）
    var appearance: AppearanceMode = .light
    var notificationsEnabled: Bool = true
    var model: String = "GLM-5.3"
    var thoughtLevel: ThoughtLevel = .medium
    var language: String = "跟随系统"
    /// 开发者模式（默认关）：连接页默认只留扫码主路径；开启后显示手动输入地址 /
    /// 桌面端开启指引 / 访问令牌说明等开发向入口。设置页品牌行连点 7 次切换；
    /// `-ZCodeDevMode` 启动参数可强制开启（E2E 手动链路用例依赖）
    var developerMode: Bool = false
    /// 显示思考过程（默认开；web isConversationReasoningRowVisible 同口径）：关闭时
    /// 会话页只保留每轮首条 reasoning，其余折叠隐藏
    var showThinkingProcess: Bool = true
    /// G7 消息流内显示待办工具卡（默认关；web messageStreamShowTodos
    /// validationAppSettings.ts:571 default(false)【实证·上游仓】同值同义——false 时
    /// todo 族 toolCall 行不渲染（conversationAssistantWorkItems.ts:109-117 同过滤位），
    /// 状态胶囊/待办面板不受影响）
    var showTodosInStream: Bool = false

    init() {}

    // 旧存档无 developerMode 键：合成解码遇缺键整档失败 → load() 回退默认值
    // （外观/语言/模型偏好全部丢失），故逐键 decodeIfPresent 兼容升级
    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        appearance = try container.decodeIfPresent(AppearanceMode.self, forKey: .appearance) ?? .light
        notificationsEnabled = try container.decodeIfPresent(Bool.self, forKey: .notificationsEnabled) ?? true
        model = try container.decodeIfPresent(String.self, forKey: .model) ?? "GLM-5.3"
        thoughtLevel = try container.decodeIfPresent(ThoughtLevel.self, forKey: .thoughtLevel) ?? .medium
        language = try container.decodeIfPresent(String.self, forKey: .language) ?? "跟随系统"
        developerMode = try container.decodeIfPresent(Bool.self, forKey: .developerMode) ?? false
        showThinkingProcess = try container.decodeIfPresent(Bool.self, forKey: .showThinkingProcess) ?? true
        showTodosInStream = try container.decodeIfPresent(Bool.self, forKey: .showTodosInStream) ?? false
    }
}

extension Conversation {
    /// 列表/头行展示用标题：将 `[@name](plugin://id)` 等内部链接语法还原为 `@name`，
    /// 保留底层 `title` 原文（编辑/重命名/搜索不改原始数据）。
    var displayTitle: String { Self.cleanDisplayTitle(title) }

    static func cleanDisplayTitle(_ raw: String) -> String {
        guard raw.contains("](") else { return raw }
        let unescape: (String) -> String = { s in
            s.replacingOccurrences(of: "\\[", with: "[")
             .replacingOccurrences(of: "\\]", with: "]")
             .replacingOccurrences(of: "\\\\", with: "\\")
        }
        var result = raw
        let completePattern = #"\[((?:\\.|[^\]])*)\]\((?:plugin|zcode|https?)://[^)]+\)"#
        if let regex = try? NSRegularExpression(pattern: completePattern) {
            let ns = result as NSString
            let matches = regex.matches(in: result, range: NSRange(location: 0, length: ns.length))
            for match in matches.reversed() {
                guard let fullRange = Range(match.range, in: result),
                      let labelRange = Range(match.range(at: 1), in: result) else { continue }
                result.replaceSubrange(fullRange, with: unescape(String(result[labelRange])))
            }
        }
        // 处理服务端按长度截断的标题（末尾缺失 `)` 时仍将 `[@name](plugin://...` 还原为 `@name`）
        let truncatedPattern = #"\[((?:\\.|[^\]])*)\]\((?:plugin|zcode|https?)://[^\s)]*$"#
        if let regex = try? NSRegularExpression(pattern: truncatedPattern),
           let match = regex.firstMatch(in: result, range: NSRange(location: 0, length: (result as NSString).length)),
           let fullRange = Range(match.range, in: result),
           let labelRange = Range(match.range(at: 1), in: result) {
            result.replaceSubrange(fullRange, with: unescape(String(result[labelRange])))
        }
        return result
    }
}

/// P-10：已保存工作流摘要（`zcode-agent.listSavedWorkflows` 投影；供新建会话与 `/` 快捷面板一键启动）
struct SavedWorkflowSummary: Identifiable, Equatable, Sendable {
    var name: String
    var description: String
    var scope: String?

    var id: String { "\(scope ?? "project"):\(name)" }
}
