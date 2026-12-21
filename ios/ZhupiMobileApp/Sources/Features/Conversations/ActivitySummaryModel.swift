import Foundation

/// 后台活动状态摘要模型（对齐 Android `ActivitySummaryModel.kt` + v4.2 `activityAvatarDismissed`）。
enum ActivityResult: Equatable {
    case completed
    case failed
    case stopped
}

enum ActivityKind: Equatable {
    case bash
    case workflow
    case subagent
}

struct RunningActivityItem: Identifiable, Equatable {
    let id: String
    let kind: ActivityKind
    let title: String
    let startedAtMs: Double?
}

struct EndedActivityItem: Identifiable, Equatable {
    let id: String
    let kind: ActivityKind
    let title: String
    let summary: String?
    let result: ActivityResult
}

struct ActivitySummaryModel: Equatable {
    let running: [RunningActivityItem]
    let ended: [EndedActivityItem]
    let result: ActivityResult
    let count: Int?
    let failedCount: Int
    let countKnown: Bool
    let avatarSubagents: [SubagentAvatarItem]

    var isRunningAny: Bool { !running.isEmpty }
    var visible: Bool { !running.isEmpty || !ended.isEmpty }

    static func build(
        backgroundWorks: [BackgroundWorkSummary],
        workflowRuns: [WorkflowRunSummary],
        subagentProjection: SubagentProjectionState?,
        dismissed: ActivitySummaryDismissed?,
        avatarDismissed: ActivitySummaryDismissed?,
        completedActivityCount: Int?
    ) -> ActivitySummaryModel {
        let workflowChildren = Set(workflowRuns.flatMap { $0.actors.compactMap(\.sessionId) })
        let dismissedSubagentIds = Set(dismissed?.subagentIds ?? [])
        let dismissedRunIds = Set(dismissed?.workflowRunIds ?? [])
        let dismissedAt = dismissed?.at ?? 0

        let runningSubagents = (subagentProjection?.running ?? [])
            .filter { !workflowChildren.contains($0.childSessionId) }
        let endedAgents = (subagentProjection?.ended ?? []).filter { agent in
            !workflowChildren.contains(agent.childSessionId) && (
                !dismissedSubagentIds.contains(agent.childSessionId) ||
                (agent.endedAt ?? 0) > dismissedAt
            )
        }
        let endedRuns = workflowRuns.filter { !$0.isLive && !dismissedRunIds.contains($0.id) }

        let worksBoundary = avatarDismissed ?? dismissed
        let worksDismissedIds = Set(worksBoundary?.workIds ?? [])
        let endedWorks = backgroundWorks.filter {
            $0.kind == "bash" && !$0.isRunning && !worksDismissedIds.contains($0.workId)
        }
        let runningBash = backgroundWorks.filter { $0.isRunning && $0.kind == "bash" }
        let runningRuns = workflowRuns.filter(\.isLive)

        var runningItems: [RunningActivityItem] = []
        for work in runningBash {
            runningItems.append(RunningActivityItem(
                id: "bash:\(work.workId)",
                kind: .bash,
                title: (work.title?.isEmpty == false ? work.title : nil) ?? work.kind ?? "bash",
                startedAtMs: work.startedAt.map { $0.timeIntervalSince1970 * 1000 }
            ))
        }
        for run in runningRuns {
            runningItems.append(RunningActivityItem(
                id: "workflow:\(run.id)",
                kind: .workflow,
                title: run.name,
                startedAtMs: run.startedAt.map { $0.timeIntervalSince1970 * 1000 }
            ))
        }
        for sub in runningSubagents {
            runningItems.append(RunningActivityItem(
                id: "agent:\(sub.childSessionId)",
                kind: .subagent,
                title: sub.title.isEmpty ? sub.subagentType : sub.title,
                startedAtMs: sub.startedAt.map { Double($0) }
            ))
        }
        runningItems.sort { lhs, rhs in
            let lTime = lhs.startedAtMs ?? Double.greatestFiniteMagnitude
            let rTime = rhs.startedAtMs ?? Double.greatestFiniteMagnitude
            if lTime != rTime { return lTime < rTime }
            return lhs.id < rhs.id
        }

        var endedItems: [EndedActivityItem] = []
        for work in endedWorks {
            let res: ActivityResult = switch work.rawStatus {
            case "failed": .failed
            case "cancelled": .stopped
            default: .completed
            }
            endedItems.append(EndedActivityItem(
                id: "bash:\(work.workId)",
                kind: .bash,
                title: (work.title?.isEmpty == false ? work.title : nil) ?? work.kind ?? "bash",
                summary: work.statusText,
                result: res
            ))
        }
        for run in endedRuns {
            let work = backgroundWorks.first { $0.workId == run.id }
            let res: ActivityResult = switch run.rawStatus {
            case "errored": .failed
            case "stopped": .stopped
            default: .completed
            }
            let title = (work?.title?.isEmpty == false && work?.title != run.id) ? (work?.title ?? run.name) : run.name
            endedItems.append(EndedActivityItem(
                id: "workflow:\(run.id)",
                kind: .workflow,
                title: title,
                summary: run.stopReason ?? run.error ?? run.resultPreview,
                result: res
            ))
        }
        for sub in endedAgents {
            let res: ActivityResult = switch sub.status {
            case "failed": .failed
            case "cancelled": .stopped
            default: .completed
            }
            endedItems.append(EndedActivityItem(
                id: "agent:\(sub.childSessionId)",
                kind: .subagent,
                title: sub.title.isEmpty ? sub.subagentType : sub.title,
                summary: sub.summary,
                result: res
            ))
        }

        let avatarDismissedSubIds = Set(avatarDismissed?.subagentIds ?? [])
        let avatarDismissedRunIds = Set(avatarDismissed?.workflowRunIds ?? [])
        let avatarDismissedWorkIds = Set(avatarDismissed?.workIds ?? [])
        let avatarDismissedAt = avatarDismissed?.at ?? 0

        let countedAgents = (subagentProjection?.ended ?? []).filter { agent in
            !workflowChildren.contains(agent.childSessionId) && (
                !avatarDismissedSubIds.contains(agent.childSessionId) ||
                (agent.endedAt ?? 0) > avatarDismissedAt
            )
        }
        let countedRuns = workflowRuns.filter { !avatarDismissedRunIds.contains($0.id) }
        let countedWorks = backgroundWorks.filter {
            $0.kind == "bash" && !avatarDismissedWorkIds.contains($0.workId)
        }

        let failedCount =
            countedAgents.filter { $0.status == "failed" }.count +
            countedRuns.filter { $0.rawStatus == "errored" }.count +
            countedWorks.filter { $0.rawStatus == "failed" }.count
        let stoppedCount = endedItems.filter { $0.result == .stopped }.count
        let completedBashCount = (avatarDismissed != nil ? countedWorks : endedWorks)
            .filter { $0.rawStatus == "resultPending" }
            .count
        let previewCompletedCount =
            countedRuns.filter { $0.rawStatus == "completed" }.count +
            countedAgents.filter { $0.status == "success" }.count
        let completedCount = completedBashCount + (completedActivityCount ?? previewCompletedCount)
        let countKnown = completedActivityCount != nil
        let hasCompletedResult = completedCount > 0

        let summaryResult: ActivityResult = if failedCount > 0 {
            .failed
        } else if !hasCompletedResult && stoppedCount > 0 {
            .stopped
        } else {
            .completed
        }

        let summaryCount: Int? = if !runningItems.isEmpty {
            runningItems.count
        } else if failedCount > 0 {
            failedCount
        } else {
            completedCount
        }

        var avatarAgents: [SubagentAvatarItem] = []
        for sub in runningSubagents {
            avatarAgents.append(SubagentAvatarItem(
                childSessionId: sub.childSessionId,
                name: sub.subagentType,
                status: .running,
                result: nil,
                parked: sub.parked
            ))
        }
        if !runningItems.isEmpty || summaryResult == .completed {
            for sub in (subagentProjection?.ended ?? [])
                where sub.status == "success"
                    && !workflowChildren.contains(sub.childSessionId)
                    && !avatarDismissedSubIds.contains(sub.childSessionId) {
                avatarAgents.append(SubagentAvatarItem(
                    childSessionId: sub.childSessionId,
                    name: sub.subagentType,
                    status: .done,
                    result: .completed
                ))
            }
        } else {
            for sub in endedAgents where (summaryResult == .failed ? sub.status == "failed" : sub.status == "cancelled") {
                avatarAgents.append(SubagentAvatarItem(
                    childSessionId: sub.childSessionId,
                    name: sub.subagentType,
                    status: summaryResult == .failed ? .failed : .done,
                    result: summaryResult == .failed ? .failed : .stopped
                ))
            }
        }

        return ActivitySummaryModel(
            running: runningItems,
            ended: endedItems,
            result: summaryResult,
            count: summaryCount,
            failedCount: failedCount,
            countKnown: countKnown,
            avatarSubagents: avatarAgents
        )
    }
}
