import SwiftUI

// MARK: - 会话面板容器（goal / plan / 工作流 / btw 后台 / side 子代理）
//
// 用户对齐桌面基准的三点诉求：
// 1. 可折叠——默认收起为一行 chips（数据在场的面板才出 chip），点选展开、再点收起，
//    不再固定占据消息流上方空间；
// 2. 逐项展开——工作流阶段行可展开为子代理实例行（「N 个任务」），带 sessionId 的
//    实例可下钻只读转录（桌面端「查看子 agent 任务对话」同构）；
// 3. 控制面——目标暂停/继续（pauseGoal/resumeGoal）、子代理模型（amendWorkflowRunSettings
//    .subagentModel）、并发 agent 数（amendWorkflowRunSettings.maxConcurrency）、
//    运行取消/恢复（cancelBackgroundWork/resumeWorkflowRun）。
// 边界不变：全部为「客户端发命令、桌面代执行」（ReadOnlyGate command 类放行）。

enum SessionPanelKind: String, CaseIterable, Identifiable {
    case goal, plan, workflow, works, subagents
    var id: String { rawValue }

    var label: String {
        switch self {
        case .goal: return String(localized: "目标")
        case .plan: return String(localized: "计划")
        case .workflow: return String(localized: "工作流")
        case .works: return String(localized: "后台")
        case .subagents: return String(localized: "子代理")
        }
    }

    var icon: String {
        switch self {
        case .goal: return "target"
        case .plan: return "list.clipboard"
        case .workflow: return "flowchart.fill"
        case .works: return "clock.arrow.circlepath"
        case .subagents: return "cpu"
        }
    }
}

struct SessionPanelsView: View {
    let viewModel: ChatViewModel
    /// 面板展开态变化回调（true=展开）——宿主借此对 composer 精确失焦收起键盘
    var onExpansionChange: (Bool) -> Void = { _ in }
    /// 面板展开态（宿主持有）：键盘弹出时宿主置 nil 自动收起——面板 350pt+键盘
    /// 336pt+composer 超过屏高，VStack 溢出后面板与 safeAreaInset 层重叠、点击
    /// 被上层吞（真机反馈 2026-10-07「键盘打开后 workflow 不能收起、键盘收不起」）
    @Binding var expanded: SessionPanelKind?
    /// 点击最近变更胶囊时打开会话变更详情
    var onOpenChanges: (() -> Void)? = nil
    /// U-01：待办摘要胶囊并入单行面板条（打开待办清单 Sheet）
    var onOpenTodos: (() -> Void)? = nil
    // 控制命令反馈（失败原因一行提示；3 秒自动清除）
    @State private var controlFeedback: String?
    @State private var feedbackClearTask: Task<Void, Never>?
    // 转录下钻（工作流 actor 行 / 子代理面板行共用）
    @State private var transcriptActor: WorkflowActorSummary?
    @State private var transcriptMessages: [ChatMessage] = []
    @State private var transcriptLoading = false
    /// U-01：Hook 执行明细改弹半屏 Sheet，彻底消灭顶部无上限内联展开挤压消息视口
    @State private var hookSheetOpen = false

    private var executedHooks: [(HookExecutionInfo, String)] {
        viewModel.hookInvocations.flatMap { hook in
            hook.executions
                .filter { $0.didExecute }
                .sorted { $0.hookIndex < $1.hookIndex }
                .map { ($0, hook.hookEventName) }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp1) {
            chipsRow
            if let message = controlFeedback {
                Text(message)
                    .font(T.font(11))
                    .foregroundColor(T.orange)
                    .transition(.opacity)
                    .accessibilityIdentifier("05-panel-feedback")
            }
        }
        // 展开面板即收起键盘（FocusState 精确失焦，onExpansionChange 回调下行）
        .onChange(of: expanded) { _, newValue in
            onExpansionChange(newValue != nil)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-session-panels")
        .background(
            Color.clear
                .sheet(isPresented: $hookSheetOpen) {
                    hookDetailsSheet
                }
        )
        // Batch 3：状态面板改半屏 Sheet 承载（chipsRow 保持轻巧单行，消息阅读区不再被面板挤压）
        .sheet(item: Binding(
            get: {
                guard let kind = expanded, availableKinds.contains(kind) else { return nil }
                return kind
            },
            set: { expanded = $0 })) { kind in
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: T.sp3) {
                        if let message = controlFeedback {
                            Text(message)
                                .font(T.font(11))
                                .foregroundColor(T.orange)
                                .accessibilityIdentifier("05-panel-feedback")
                        }
                        panelBody(kind)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(T.sp4)
                }
                .background(T.bgElevated)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    // 标题走 principal（2026-12-19 UI 走查实证）：此前挂在 topBarLeading，
                    // iOS 26+ 给前导工具项套玻璃圆钮并按图标宽度约束——15pt 标题「工作流」
                    // 被挤成竖排单字「工/作」且末字裁掉。principal 不套圆钮、按内容宽度排布。
                    ToolbarItem(placement: .principal) {
                        HStack(spacing: T.sp1) {
                            Image(systemName: kind.icon)
                                .font(.system(size: 12))
                                .foregroundColor(T.text2)
                            Text(kind.label)
                                .font(T.font(15, .semibold))
                                .foregroundColor(T.text)
                                .lineLimit(1)
                                .fixedSize()
                        }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(String(localized: "收起")) {
                            expanded = nil
                        }
                        .accessibilityIdentifier("05-panel-act-collapse-\(kind.rawValue)")
                    }
                }
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            // P2-5 编辑目标 sheet（挂在面板 sheet 树内，避免宿主双 .sheet 竞态）
            .sheet(isPresented: Binding(
                get: { viewModel.editingGoalActive },
                set: { viewModel.editingGoalActive = $0 })) {
                GoalEditSheet(
                    initialText: viewModel.goalSummary?.text ?? "",
                    onSend: { text in await viewModel.sendGoal(text) },
                    onSuccess: {
                        showControlFeedback(String(localized: "目标已下发 · 桌面端将按新目标继续"))
                    })
            }
            // SubagentsPanelView 转录 sheet（挂在面板 sheet 树内，避免双 .sheet 竞态死点）
            .sheet(item: $transcriptActor) { actor in
                ActorTranscriptSheet(
                    actor: actor,
                    messages: transcriptMessages,
                    isLoading: transcriptLoading)
            }
        }
        .onAppear {
            // 诊断钩子：-ZCodePanelExpand <kind> 冷启自动展开对应面板
            // （PTY 受限期间无 XCUITest 点按路径；模式同 -ZCodeOpenConversationId）
            guard expanded == nil else { return }
            let args = ProcessInfo.processInfo.arguments
            guard let i = args.firstIndex(of: "-ZCodePanelExpand"),
                  i + 1 < args.count else { return }
            expanded = SessionPanelKind(rawValue: args[i + 1])
        }
    }

    /// 控制命令反馈落点（成功静默；失败一行提示，3 秒自动清除）
    private func showControlFeedback(_ message: String?) {
        guard let message else { return }
        feedbackClearTask?.cancel()
        withAnimation { controlFeedback = message }
        feedbackClearTask = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { withAnimation { controlFeedback = nil } }
        }
    }

    // MARK: 本轮 Hook 详情（U-01：紧凑胶囊触发 + 半屏 Sheet 承载明细）

    private var hookDetailsChip: some View {
        let items = executedHooks
        return Button {
            onExpansionChange(true)
            hookSheetOpen = true
        } label: {
            HStack(spacing: 5) {
                Image(systemName: "link")
                    .font(.system(size: 10, weight: .semibold))
                    .foregroundColor(T.text3)
                Text("Hook")
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.text2)
                Text("\(items.count)")
                    .font(T.mono(10, .semibold))
                    .foregroundColor(T.text3)
                Image(systemName: "chevron.down")
                    .font(.system(size: 9, weight: .semibold))
                    .foregroundColor(T.text3)
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(T.bgCard)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(T.border, lineWidth: 1))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableButtonStyle())
        .accessibilityIdentifier("05-hook-details-trigger")
    }

    private var hookDetailsSheet: some View {
        let items = executedHooks
        return NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: T.sp2) {
                    if items.isEmpty {
                        Text(String(localized: "本轮暂无已执行的 Hook 明细"))
                            .font(T.font(12))
                            .foregroundColor(T.text3)
                    } else {
                        ForEach(Array(items.enumerated()), id: \.offset) { _, pair in
                            let (exec, eventName) = pair
                            HStack(spacing: T.sp2) {
                                Text(eventName)
                                    .font(T.mono(12, .medium))
                                    .foregroundColor(T.text)
                                    .lineLimit(1)
                                Spacer(minLength: 0)
                                Text(Self.hookSourceLabel(exec.sourceKind))
                                    .font(T.font(11))
                                    .foregroundColor(T.text3)
                                if let ms = exec.durationMs {
                                    Text(Self.hookDurationText(ms))
                                        .font(T.mono(11))
                                        .foregroundColor(T.text3)
                                }
                                Text(Self.hookStatusLabel(exec.displayStatus))
                                    .font(T.font(11, .semibold))
                                    .foregroundColor(Self.hookStatusColor(exec.displayStatus))
                            }
                            .padding(.horizontal, T.sp3)
                            .frame(minHeight: 44)
                            .background(T.bgCard)
                            .clipShape(RoundedRectangle(cornerRadius: T.rS))
                            .overlay(RoundedRectangle(cornerRadius: T.rS).stroke(T.border, lineWidth: 1))
                            .accessibilityIdentifier("05-hook-details-item-\(exec.hookRunId)")
                        }
                    }
                }
                .padding(T.sp4)
                .accessibilityIdentifier("05-hook-details-content")
            }
            .background(T.bgElevated)
            .navigationTitle("Hook")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(String(localized: "收起")) {
                        hookSheetOpen = false
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    /// 来源词表（user | plugin | project）——Android hookSourceLabel 同表
    static func hookSourceLabel(_ kind: String) -> String {
        switch kind {
        case "user": return String(localized: "用户")
        case "plugin": return String(localized: "插件")
        case "project": return String(localized: "项目")
        default: return kind
        }
    }

    static func hookDurationText(_ ms: Int) -> String {
        if ms < 1000 { return "\(ms)ms" }
        let seconds = Double(ms) / 1000
        if seconds < 60 { return String(format: "%.1fs", seconds) }
        return "\(Int(seconds / 60))m\(Int(seconds.truncatingRemainder(dividingBy: 60)))s"
    }

    static func hookStatusLabel(_ status: String) -> String {
        switch status {
        case "running": return String(localized: "运行中")
        case "success", "completed": return String(localized: "成功")
        case "blocked": return String(localized: "已拦截")
        case "failed": return String(localized: "失败")
        case "cancelled": return String(localized: "已取消")
        case "timed_out": return String(localized: "超时")
        default: return status
        }
    }

    static func hookStatusColor(_ status: String) -> Color {
        switch status {
        case "running": return T.accent
        case "success", "completed": return T.green
        case "blocked": return T.orange
        case "failed", "timed_out": return T.red
        default: return T.text3
        }
    }

    // MARK: chips 行（U-01：工作流运行指示 / 活动摘要 / Hook / 面板 / 待办 / 变更 归一为单行 32pt 胶囊条，触控热区 ≥44pt）

    private var chipsRow: some View {
        // 2026-12-20 SE 英文走查：胶囊条溢出时末枚硬切在屏缘（「Workflow 1/」）且无「可横滑」
        // 提示——换带两端渐隐的横滚容器（composer 工具行 D30 同语义；Android 同构
        // Modifier.horizontalEdgeFade）。
        EdgeFadedHorizontalStrip {
            HStack(spacing: T.sp2) {
                if let runningRun = viewModel.workflowRuns.first(where: { $0.rawStatus == "running" }) {
                    runningWorkflowCapsule(runningRun)
                }
                if viewModel.activitySummaryModel.visible {
                    ActivitySummaryRow(model: viewModel.activitySummaryModel)
                }
                if !viewModel.hookInvocations.isEmpty {
                    hookDetailsChip
                }
                ForEach(availableKinds) { kind in
                    chip(kind)
                }
                if let summary = viewModel.conversation?.todoSummary, !summary.isEmpty {
                    todoSummaryCapsule(summary)
                }
                if let latest = viewModel.latestFileChanges {
                    latestChangesCapsule(latest)
                }
                Spacer(minLength: 0)
            }
        }
    }

    private func runningWorkflowCapsule(_ run: WorkflowRunSummary) -> some View {
        let activeAgents = run.actors.filter { $0.rawStatus == "running" || $0.rawStatus == "active" }.count
        return Button {
            withAnimation(.easeInOut(duration: 0.15)) {
                expanded = expanded == .workflow ? nil : .workflow
            }
        } label: {
            HStack(spacing: 5) {
                SpinnerView(color: T.text3, size: 10)
                Text(run.name)
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                if activeAgents > 0 {
                    Text(String(localized: "\(activeAgents) 子代理"))
                        .font(T.font(11, .semibold))
                        .foregroundColor(T.text3)
                }
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(T.bgCard)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(T.borderStrong, lineWidth: 1))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableButtonStyle())
        .accessibilityIdentifier("05-workflow-running")
    }

    @ViewBuilder
    private func todoSummaryCapsule(_ summary: String) -> some View {
        let canOpen = (viewModel.planPanel?.items.isEmpty == false) && onOpenTodos != nil
        Button {
            onOpenTodos?()
        } label: {
            HStack(spacing: 4) {
                Image(systemName: "checklist")
                    .font(.system(size: 10))
                    .foregroundColor(T.text3)
                Text(summary)
                    .font(T.mono(11))
                    .foregroundColor(T.text2)
                if canOpen {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 8, weight: .semibold))
                        .foregroundColor(T.text3)
                }
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(T.bgCard)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(T.border, lineWidth: 1))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!canOpen)
        .accessibilityIdentifier("05-todo-capsule")
    }

    @ViewBuilder
    private func latestChangesCapsule(_ changes: TurnFileChanges) -> some View {
        Button {
            onOpenChanges?()
        } label: {
            HStack(spacing: 4) {
                Image(systemName: "doc.text.magnifyingglass")
                    .font(.system(size: 10))
                    .foregroundColor(T.text2)
                Text(String(localized: "\(changes.files) 个文件"))
                    .font(T.font(12, .semibold))
                    .foregroundColor(T.text2)
                if changes.reverted {
                    Text("已撤销")
                        .font(T.font(11, .medium))
                        .foregroundColor(T.text3)
                } else if changes.discontinuous {
                    Text("独立修改片段")
                        .font(T.font(11, .medium))
                        .foregroundColor(T.text3)
                } else {
                    if changes.additions > 0 {
                        Text("+\(changes.additions)")
                            .font(T.mono(10, .semibold))
                            .foregroundColor(T.green)
                    }
                    if changes.deletions > 0 {
                        Text("-\(changes.deletions)")
                            .font(T.mono(10, .semibold))
                            .foregroundColor(T.red)
                    }
                }
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(T.bgCard)
            .overlay(Capsule().stroke(T.borderStrong, lineWidth: 1))
            .clipShape(Capsule())
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableButtonStyle())
        .disabled(onOpenChanges == nil)
        .accessibilityIdentifier("05-latest-changes-capsule")
    }

    private var availableKinds: [SessionPanelKind] {
        var kinds: [SessionPanelKind] = []
        if viewModel.goalSummary != nil { kinds.append(.goal) }
        if viewModel.planPanel != nil { kinds.append(.plan) }
        if viewModel.workflowRun != nil { kinds.append(.workflow) }
        if !viewModel.backgroundWorks.isEmpty { kinds.append(.works) }
        if !viewModel.subagentSessions.isEmpty { kinds.append(.subagents) }
        return kinds
    }

    private func chip(_ kind: SessionPanelKind) -> some View {
        let selected = expanded == kind
        return Button {
            withAnimation(.easeInOut(duration: 0.15)) {
                expanded = selected ? nil : kind
            }
        } label: {
            HStack(spacing: 4) {
                Image(systemName: kind.icon)
                    .font(.system(size: 10))
                Text(kind.label)
                    .font(T.font(12, .semibold))
                if let badge = badgeText(kind) {
                    Text(badge)
                        .font(T.mono(10, .semibold))
                        .foregroundColor(selected ? T.accentText : T.text3)
                }
            }
            .foregroundColor(selected ? T.accentText : T.text2)
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(selected ? T.accentDim.opacity(0.55) : T.bgCard)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(
                selected ? T.accentText.opacity(0.6) : T.border, lineWidth: 1))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("05-panel-chip-\(kind.rawValue)")
    }

    /// chip 徽标：工作流进度 n/m；后台/子代理条目数；目标暂停标记
    private func badgeText(_ kind: SessionPanelKind) -> String? {
        switch kind {
        case .goal:
            return viewModel.goalSummary?.isPaused == true ? String(localized: "已暂停") : nil
        case .plan:
            return nil
        case .workflow:
            let runs = viewModel.workflowRuns
            if runs.count > 1 {
                let live = runs.filter(\.isLive).count
                return String(localized: "\(live)活/\(runs.count)")
            }
            guard let run = runs.first else { return nil }
            return "\(run.doneCount)/\(run.nodes.count)"
        case .works:
            // 徽标运行中优先（用户裁决「运行中的参考价值更大」，上游 hasBackgroundWork
            // 派生口径同源）：有运行中显示「N 运行中」，全结束显示总数
            let runningCount = viewModel.backgroundWorks.filter(\.isRunning).count
            if runningCount > 0 {
                return String(localized: "\(runningCount) 运行中")
            }
            return "\(viewModel.backgroundWorks.count)"
        case .subagents:
            return "\(viewModel.subagentSessions.count)"
        }
    }

    // MARK: 面板体（数据缺席返回 nil，chips 与面板体同源不会错位）

    @ViewBuilder
    private func panelBody(_ kind: SessionPanelKind) -> some View {
        switch kind {
        case .goal:
            if let goal = viewModel.goalSummary {
                GoalPanelView(goal: goal) {
                    if let message = await viewModel.toggleGoalPause() {
                        showControlFeedback(message)
                    }
                } onEditGoal: {
                    viewModel.editingGoalActive = true
                }
            }
        case .plan:
            if let plan = viewModel.planPanel {
                PlanPanelView(plan: plan)
            }
        case .workflow:
            // 多 run（用户实测：多个工作流并行时此前只显示第一个）——逐 run 卡片；
            // store 排序口径：活 run 在前、新 run 优先（首卡即最新活 run），被替换旧 run
            // 沉底为历史；每 run 独立控制条（取消打到各自 workId）
            let runs = viewModel.workflowRuns
            ForEach(Array(runs.enumerated()), id: \.element.id) { index, run in
                if index > 0, !run.isLive, runs[..<index].contains(where: \.isLive) {
                    historyCaption
                }
                WorkflowPanelContent(
                    run: run,
                    ordinal: index + 1,
                    availableModels: viewModel.modelSelection?.models ?? [],
                    planGroups: viewModel.modelSelection?.planGroups ?? [],
                    hasGoal: viewModel.goalSummary != nil,
                    goalPaused: viewModel.goalSummary?.isPaused ?? false,
                    onPauseGoal: {
                        if let message = await viewModel.toggleGoalPause() {
                            showControlFeedback(message)
                        }
                    },
                    onModelChange: { model in
                        if let message = await viewModel.setSubagentModel(model, workId: run.workId ?? run.id) {
                            showControlFeedback(message)
                        }
                    },
                    onConcurrencyChange: { limit in
                        if let message = await viewModel.setMaxConcurrency(limit, workId: run.workId ?? run.id) {
                            showControlFeedback(message)
                        }
                    },
                    onCancelRun: {
                        if let message = await viewModel.cancelWork(run.workId ?? run.id) {
                            showControlFeedback(message)
                        }
                    },
                    onResumeRun: {
                        if let message = await viewModel.resumeWork(run.workId ?? run.id, name: run.name) {
                            showControlFeedback(message)
                        }
                    },
                    onLoadActorTranscript: { sessionId in
                        await viewModel.storeActorTranscript(sessionId: sessionId)
                    },
                    onQuerySaved: {
                        await viewModel.savedWorkflowForRun(runId: run.id)
                    },
                    onSaveRun: { name, description, scope, overwrite in
                        await viewModel.saveWorkflowRun(
                            runId: run.id, name: name, description: description,
                            scope: scope, overwrite: overwrite)
                    },
                    onRerun: { name, scope in
                        await viewModel.rerunSavedWorkflow(name: name, scope: scope)
                    })
                if index < runs.count - 1 {
                    Divider().overlay(T.border).padding(.vertical, T.sp1)
                }
            }
        case .works:
            WorksPanelView(works: viewModel.backgroundWorks) { workId in
                if let message = await viewModel.cancelWork(workId) {
                    showControlFeedback(message)
                }
            } onResume: { workId, name in
                if let message = await viewModel.resumeWork(workId, name: name) {
                    showControlFeedback(message)
                }
            } onBashOutput: { workId in
                await viewModel.backgroundBashOutput(workId: workId)
            }
        case .subagents:
            SubagentsPanelView(subagents: viewModel.subagentSessions) { sub in
                await openTranscript(sub: sub)
            } onStop: { sub in
                if let message = await viewModel.stopSubagent(sub) {
                    showControlFeedback(message)
                }
            }
        }
    }

    /// 历史 run 分界标注（多 run 面板：活 run 主导，被替换旧 run 沉底保留查看入口）
    private var historyCaption: some View {
        HStack(spacing: T.sp1) {
            Text(String(localized: "历史 run"))
                .font(T.font(11, .semibold))
                .foregroundColor(T.text3)
            Rectangle().fill(T.border).frame(height: 1)
        }
        .padding(.vertical, T.sp1)
        .accessibilityIdentifier("05-wf-history-caption")
    }

    private func openTranscript(sub: SubagentSessionSummary) async {
        transcriptActor = WorkflowActorSummary(
            id: sub.childSessionId,
            name: sub.name ?? sub.agentType ?? String(localized: "子代理"),
            rawStatus: sub.rawStatus ?? "running",
            phaseName: nil,
            sessionId: sub.childSessionId,
            tasksTotal: nil,
            tasksSettled: nil)
        transcriptMessages = []
        transcriptLoading = true
        transcriptMessages = await viewModel.storeActorTranscript(sessionId: sub.childSessionId)
        transcriptLoading = false
    }
}

// MARK: - 目标面板（goal 文本 + 编辑 + 暂停/继续；命令面：sendGoalCommand + pauseGoal/resumeGoal）

struct GoalPanelView: View {
    let goal: RemoteGoalSummary
    var onTogglePause: () async -> Void
    /// P2-5 编辑目标（✏️ → viewModel.editingGoalActive → GoalEditSheet 下发）
    var onEditGoal: () -> Void = {}

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(spacing: T.sp2) {
                Image(systemName: "target")
                    .font(.system(size: 12))
                    .foregroundColor(T.text2)
                Text(String(localized: "当前目标"))
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text)
                Spacer(minLength: 0)
                // 编辑目标（U-07：44×44pt 触控热区包裹紧凑图标胶囊）
                Button {
                    onEditGoal()
                } label: {
                    Image(systemName: "pencil")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundColor(T.text2)
                        .frame(width: 28, height: 28)
                        .background(T.bgInput)
                        .clipShape(Capsule())
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-goal-act-edit")
                .accessibilityLabel(String(localized: "编辑目标"))
                Button {
                    Task { await onTogglePause() }
                } label: {
                    HStack(spacing: 4) {
                        Image(systemName: goal.isPaused ? "play.fill" : "pause.fill")
                            .font(.system(size: 9, weight: .semibold))
                        Text(goal.isPaused ? String(localized: "继续") : String(localized: "暂停"))
                            .font(T.font(11, .semibold))
                    }
                    .foregroundColor(T.accentText)
                    .padding(.horizontal, 10)
                    .frame(minHeight: 28)
                    .background(T.accentDim.opacity(0.5))
                    .clipShape(Capsule())
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-goal-act-pause")
            }
            Text(goal.text)
                .font(T.font(12))
                .foregroundColor(T.text2)
                .lineSpacing(3)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-panel-goal")
    }
}

// MARK: - P2-5 编辑目标 sheet（goal 面板 ✏️；sendGoalCommand 下发，与暂停/继续并存）
//
// 三态：空文本主钮禁用（editQueueItem 同口径）/ 下发中禁用防重 / 失败错误行留 sheet
// 可重发。成功 dismiss + 面板反馈行 3s（成功也提示——setSubagentModel 先例：
// 下发语义非即时可见，state.updated 回流前先给确认）。不设 destructive 确认层：
// 改目标可逆（可再编辑纠正），sheet 内说明行承担知情义务。

struct GoalEditSheet: View {
    let initialText: String
    /// 下发回调（ChatViewModel.sendGoal）：返回错误文案（nil = 成功）
    var onSend: (String) async -> String?
    /// 成功回调（宿主 showControlFeedback 反馈行）
    var onSuccess: () -> Void = {}

    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var sending = false
    @State private var errorText: String?

    private var trimmed: String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        VStack(spacing: 0) {
            Capsule().fill(T.borderStrong).frame(width: 36, height: 4).padding(.top, T.sp2)
            HStack {
                Text(String(localized: "编辑目标"))
                    .font(T.font(17, .bold))
                    .foregroundColor(T.text)
                Spacer()
                Button(String(localized: "取消")) { dismiss() }
                    .font(T.font(14, .medium))
                    .foregroundColor(T.text2)
                    .frame(minWidth: 44, minHeight: 44)
                    .accessibilityIdentifier("05-goal-edit-act-cancel")
            }
            .padding(.horizontal, T.sp4)
            ScrollView {
                VStack(alignment: .leading, spacing: T.sp3) {
                    TextEditor(text: $text)
                        .font(T.font(13))
                        .foregroundColor(T.text)
                        .scrollContentBackground(.hidden)
                        .frame(minHeight: 96, alignment: .topLeading)
                        .padding(T.sp2)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                        .accessibilityIdentifier("05-goal-edit-field")
                    Text(String(localized: "将替换桌面端当前目标，Agent 会按新目标继续执行；进行中的回合不受影响。"))
                        .font(T.font(11))
                        .foregroundColor(T.text3)
                        .lineSpacing(3)
                    Button {
                        send()
                    } label: {
                        HStack(spacing: T.sp2) {
                            if sending {
                                SpinnerView(color: T.onAccent, size: 13)
                            }
                            Text(sending ? String(localized: "下发中…") : String(localized: "下发目标"))
                                .font(T.font(14, .semibold))
                        }
                        .foregroundColor(T.onAccent)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(trimmed.isEmpty || sending ? T.accent.opacity(0.5) : T.accent)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .disabled(trimmed.isEmpty || sending)
                    .accessibilityIdentifier("05-goal-edit-act-send")
                    if let errorText {
                        Text(errorText)
                            .font(T.font(12, .semibold))
                            .foregroundColor(T.red)
                            .accessibilityIdentifier("05-goal-edit-error")
                    }
                }
                .padding(T.sp4)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .background(T.bgElevated)
        .presentationDetents([.large])
        .presentationDragIndicator(.hidden)
        .onAppear {
            // 每次打开预填当前 goal（state.updated 回流后的最新文本；残留编辑不跨次携带）
            text = initialText
            errorText = nil
        }
    }

    private func send() {
        guard !trimmed.isEmpty, !sending else { return }
        sending = true
        errorText = nil
        Task {
            let error = await onSend(trimmed)
            sending = false
            if let error {
                errorText = error // 失败留在 sheet，主钮即重试
            } else {
                dismiss()
                onSuccess()
            }
        }
    }
}

// MARK: - 计划面板（plan 正文只读卡；审批仍走会话流审批卡，不在此重复）

struct PlanPanelView: View {
    let plan: PlanPanelSummary

    /// 计划状态原词 → 本地化文案（宽容映射；未知原词回退原文）
    static func planStatusText(_ raw: String) -> String {
        switch raw {
        case "running", "active": return String(localized: "运行中")
        case "completed", "done": return String(localized: "已完成")
        case "failed", "errored": return String(localized: "失败")
        case "stopped": return String(localized: "已停止")
        case "pending", "draft": return String(localized: "待执行")
        default: return raw
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(spacing: T.sp2) {
                Image(systemName: "list.clipboard")
                    .font(.system(size: 12))
                    .foregroundColor(T.text2)
                Text(plan.title ?? String(localized: "当前计划"))
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                Spacer(minLength: 0)
                if let status = plan.rawStatus, !status.isEmpty {
                    StatusPill(text: Self.planStatusText(status), kind: .tag, compact: true)
                }
            }
            if plan.items.isEmpty {
                // 无 items 的旧桌面形态：整段正文（保留，不丢内容）
                Text(plan.content)
                    .font(T.font(12))
                    .foregroundColor(T.text2)
                    .lineSpacing(3)
                    .frame(maxWidth: .infinity, alignment: .leading)
            } else {
                // 逐条渲染（web todo 列表同构）：字形占固定槽，标题独立成文本 →
                // 换行自然悬挂缩进，而不是顶回字形下面
                VStack(alignment: .leading, spacing: T.sp1) {
                    ForEach(plan.items) { item in
                        HStack(alignment: .top, spacing: 0) {
                            Text(item.glyph)
                                .font(T.font(12))
                                .foregroundColor(item.isDone ? T.green : (item.isRunning ? T.seal : T.text3))
                                .frame(width: T.sp3, alignment: .center)
                            Text(item.title)
                                .font(T.font(12))
                                .foregroundColor(item.isDone ? T.text3 : T.text2)
                                .strikethrough(item.isDone)
                                .lineSpacing(3)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .accessibilityIdentifier("05-plan-item-\(item.id)")
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-panel-plan")
    }
}

// MARK: - 工作流面板（桌面基准：阶段行展开 → 子代理行 → 只读转录；控制条）

struct WorkflowPanelContent: View {
    let run: WorkflowRunSummary
    /// 面板内序号（1 起）：桌面这两类 run 的 name 实测等于通用名「工作流」（或缺席），
    /// 多 run 时一排同名卡无法区分 —— 与 Android 同步改为「运行 N」
    var ordinal: Int? = nil
    let availableModels: [String]
    /// 模型套餐分组（个人套餐/体验套餐；空 = 数据缺席退化为平铺列表）
    var planGroups: [ModelPlanGroup] = []
    /// 会话是否存在 goal（桌面同口径：无 goal 不渲染暂停/继续钮——pauseGoal 对无目标会话是 noop）
    let hasGoal: Bool
    /// 目标暂停态（state.goal 只读回显；暂停/继续下发 pauseGoal/resumeGoal）
    let goalPaused: Bool
    var onPauseGoal: () async -> Void
    var onModelChange: (String?) async -> Void
    var onConcurrencyChange: (Int?) async -> Void
    var onCancelRun: () async -> Void
    var onResumeRun: () async -> Void
    var onLoadActorTranscript: (String) async -> [ChatMessage]
    // G25（2026-11-25）：保存/再次运行（web 完成卡 saveVerb 同构；nil 回调 = 演示态不渲染）
    var onQuerySaved: (() async -> WorkflowRunSavedRef?)?
    var onSaveRun: ((String, String, String, Bool) async -> WorkflowRunSaveOutcome)?
    var onRerun: ((String, String) async -> String?)?

    @State private var expandedPhases: Set<String> = []
    @State private var transcriptActor: WorkflowActorSummary?
    @State private var transcript: [ChatMessage] = []
    @State private var transcriptLoading = false
    @State private var sendingControl = false
    // G25 保存态：已存档引用（非 nil = 卡片翻「再次运行」）、保存表单呈现态
    @State private var savedRef: WorkflowRunSavedRef?
    @State private var saveFormPresented = false
    @State private var saveNotice: String?
    @State private var saveNoticeIsError = false

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            header
            lineageRows
            concurrencyChip
            terminalSection
            if !run.holes.isEmpty {
                holesPanel
            }
            phaseChain
            saveRow
            // U5：已结束但 resumable 的 run 仍需呈现「恢复运行」按钮；
            // controlBar 内部对仅活态有效的暂停目标 / 子代理模型 / 并发控件单独门控。
            if run.isLive || run.resumable {
                controlBar
            }
        }
        .sheet(item: $transcriptActor) { actor in
            ActorTranscriptSheet(
                actor: actor,
                messages: transcript,
                isLoading: transcriptLoading)
        }
        .sheet(isPresented: $saveFormPresented) {
            WorkflowSaveFormSheet(
                initialName: Self.displayRunName(run, ordinal: ordinal),
                initialScope: savedRef?.scope ?? "project",
                perform: { name, description, scope, overwrite in
                    guard let onSaveRun else {
                        return .failed(String(localized: "演示态不支持保存工作流"))
                    }
                    return await onSaveRun(name, description, scope, overwrite)
                },
                onFinished: { outcome in
                    switch outcome {
                    case .saved(let savedName, let savedScope, let overwritten):
                        savedRef = WorkflowRunSavedRef(name: savedName, scope: savedScope)
                        showSaveNotice(
                            overwritten ? String(localized: "已覆盖保存") : String(localized: "已保存"),
                            isError: false)
                    case .targetExists:
                        break // sheet 内已引导覆盖确认，无需面板提示
                    case .failed(let message):
                        showSaveNotice(message, isError: true)
                    }
                })
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-panel-workflow")
        .task {
            // G25：已保存判定（entry 推导得来——用户删档后自动翻回「保存」）
            guard let onQuerySaved else { return }
            savedRef = await onQuerySaved()
        }
        .onAppear {
            // 诊断钩子：-ZCodePanelExpandPhases 冷启自动展开全部阶段行（无点按路径的
            // actor 行/转录入口取证；模式同 -ZCodePanelExpand）
            if ProcessInfo.processInfo.arguments.contains("-ZCodePanelExpandPhases") {
                expandedPhases = Set(run.nodes.map(\.id))
            }
        }
    }

    /// 头部：工作流名 + 五态胶囊 + 进度计数
    /// 卡片标题：真名优先；名字为空**或等于通用名「工作流」**时按序号显示「运行 N」
    /// （桌面实测 name 恒为「工作流」，8 张卡全同名；与 Android 同判据）
    static func displayRunName(_ run: WorkflowRunSummary, ordinal: Int?) -> String {
        let generic = String(localized: "工作流")
        let name = run.name.trimmingCharacters(in: .whitespacesAndNewlines)
        if !name.isEmpty, name != generic { return name }
        if let ordinal { return String(localized: "运行 \(ordinal)") }
        return generic
    }

    private var header: some View {
        HStack(spacing: T.sp2) {
            Image(systemName: "flowchart.fill")
                .font(.system(size: 13))
                .foregroundColor(T.text2)
            Text(Self.displayRunName(run, ordinal: ordinal))
                .font(T.font(13, .semibold))
                .foregroundColor(T.text)
                .lineLimit(1)
            StatusPill(text: Self.runStatusText(run), kind: Self.runPillKind(run), compact: true)
            if run.truncated {
                Text(String(localized: "已截断"))
                    .font(T.font(11))
                    .foregroundColor(T.orange)
            }
            Spacer(minLength: 0)
            Text("\(run.doneCount)/\(run.nodes.count)")
                .font(T.mono(11, .semibold))
                .foregroundColor(run.status == .done ? T.accentText : T.text3)
        }
    }

    // MARK: G25 血缘行（改自 / 已被替代；web WorkflowRunSidePaneSections.tsx:264-304 同构）
    //
    // 上游 supersededBy 可点开后继 run 详情（SidePane 单 run 语境）；iOS 面板是
    // 全部 run 平铺卡，后继 run 的卡片同屏在场——静态行承载同一信息即可达。

    @ViewBuilder
    private var lineageRows: some View {
        if run.resumedFrom != nil || run.supersededBy != nil {
            VStack(alignment: .leading, spacing: 2) {
                if let resumedFrom = run.resumedFrom, !resumedFrom.isEmpty {
                    lineageLabel(icon: "arrow.turn.up.right", text: String(localized: "改自"), ref: resumedFrom)
                }
                if let supersededBy = run.supersededBy, !supersededBy.isEmpty {
                    lineageLabel(icon: "arrow.triangle.branch", text: String(localized: "已被替代，后继"), ref: supersededBy)
                }
            }
        }
    }

    private func lineageLabel(icon: String, text: String, ref: String) -> some View {
        HStack(spacing: T.sp1) {
            Image(systemName: icon)
                .font(.system(size: 9))
                .foregroundColor(T.text3)
            Text(text)
                .font(T.font(11))
                .foregroundColor(T.text3)
            Text(ref)
                .font(T.mono(10))
                .foregroundColor(T.text2)
                .lineLimit(1)
                .truncationMode(.middle)
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: G25 并发冷却 chip（web 并发 chip + RunHolesWaitingChip 同位；live 才渲染）
    //
    // 数据 = run.concurrencyCooldownUntil（解析时刻 + cooldownMs 近似 receivedAt 口径）；
    // 过期即不渲染（state 投影再到达时会刷新）。cap/limit 展示走既有控制条 Menu，
    // 这里只补「限流冷却中」这一缺失状态。

    @ViewBuilder
    private var concurrencyChip: some View {
        if run.isLive, let until = run.concurrencyCooldownUntil, until > Date() {
            HStack(spacing: 4) {
                Image(systemName: "hourglass")
                    .font(.system(size: 9))
                let remaining = Int(until.timeIntervalSinceNow.rounded(.up))
                Text(String(localized: "并发限流冷却 \(remaining)s"))
                    .font(T.font(11, .semibold))
            }
            .foregroundColor(T.orange)
            .padding(.horizontal, T.sp2)
            .padding(.vertical, 3)
            .background(T.orange.opacity(0.12))
            .clipShape(Capsule())
            .accessibilityIdentifier("05-wf-cooldown-chip")
        }
    }

    // MARK: G25 终态区（web WorkflowRunResultSections 同位：完成预览 / 错误面板）

    @ViewBuilder
    private var terminalSection: some View {
        if !run.isLive {
            // completed：resultPreview 预览块（上游 resultPreview :441；缺省不渲染空块）
            if run.rawStatus == "completed", let preview = run.resultPreview, !preview.isEmpty {
                terminalBlock(icon: "checkmark.seal.fill", tint: T.accentText) {
                    Text(preview)
                        .font(T.font(12))
                        .foregroundColor(T.text2)
                        .lineLimit(6)
                }
                .accessibilityIdentifier("05-wf-result")
            }
            // errored：error 正文；stopped：stopReason 文案（词表 user/model/provider/
            // interrupted/superseded——上游 :432-440）；两者正文都缺则不渲染空块
            if run.rawStatus == "errored", let errorText = run.error, !errorText.isEmpty {
                terminalBlock(icon: "exclamationmark.triangle.fill", tint: T.red) {
                    Text(errorText)
                        .font(T.font(12))
                        .foregroundColor(T.text2)
                        .lineLimit(8)
                }
                .accessibilityIdentifier("05-wf-error")
            } else if run.rawStatus == "stopped" {
                if let reasonText = WorkflowRunSummary.stopReasonText(run.stopReason),
                   run.stopReason != nil, reasonText != run.stopReason {
                    terminalBlock(icon: "stop.circle.fill", tint: T.text3) {
                        Text(String(localized: "停止原因：\(reasonText)"))
                            .font(T.font(12))
                            .foregroundColor(T.text3)
                    }
                    .accessibilityIdentifier("05-wf-stopreason")
                }
                if let errorText = run.error, !errorText.isEmpty {
                    terminalBlock(icon: "exclamationmark.triangle.fill", tint: T.red) {
                        Text(errorText)
                            .font(T.font(12))
                            .foregroundColor(T.text2)
                            .lineLimit(8)
                    }
                }
            }
        }
    }

    private func terminalBlock(
        icon: String, tint: Color, @ViewBuilder content: () -> some View
    ) -> some View {
        HStack(alignment: .top, spacing: T.sp2) {
            Image(systemName: icon)
                .font(.system(size: 11))
                .foregroundColor(tint)
            content()
            Spacer(minLength: 0)
        }
        .padding(T.sp2)
        .background(T.bgElevated)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
    }

    // MARK: G25 保存 / 再次运行（web saveVerb「保存/再次运行」同构）

    @ViewBuilder
    private var saveRow: some View {
        if onSaveRun != nil || onRerun != nil {
            HStack(spacing: T.sp2) {
                if let savedRef {
                    // 已保存：主动词翻「再次运行」（startSavedWorkflow {name, scope}）
                    if let onRerun {
                        Button {
                            guard !sendingControl else { return }
                            sendingControl = true
                            Task {
                                if let message = await onRerun(savedRef.name, savedRef.scope) {
                                    showSaveNotice(message, isError: true)
                                } else {
                                    showSaveNotice(String(localized: "已在新会话中启动"), isError: false)
                                }
                                sendingControl = false
                            }
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "arrow.clockwise.circle.fill")
                                    .font(.system(size: 11))
                                Text(String(localized: "再次运行"))
                                    .font(T.font(12, .semibold))
                            }
                        }
                        .buttonStyle(.plain)
                        .foregroundColor(T.seal)
                        .disabled(sendingControl)
                        .accessibilityIdentifier("05-wf-act-rerun")
                    }
                    Text(String(localized: "已保存"))
                        .font(T.font(11))
                        .foregroundColor(T.text3)
                } else if onSaveRun != nil {
                    Button {
                        saveFormPresented = true
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: "square.and.arrow.down")
                                .font(.system(size: 11))
                            Text(String(localized: "保存为工作流"))
                                .font(T.font(12, .semibold))
                        }
                    }
                    .buttonStyle(.plain)
                    .foregroundColor(T.accentText)
                    .accessibilityIdentifier("05-wf-act-save")
                }
                Spacer(minLength: 0)
                if let notice = saveNotice {
                    Text(notice)
                        .font(T.font(11))
                        .foregroundColor(saveNoticeIsError ? T.red : T.text3)
                        .lineLimit(2)
                }
            }
        }
    }

    private func showSaveNotice(_ text: String, isError: Bool) {
        saveNotice = text
        saveNoticeIsError = isError
    }

    // MARK: 阶段链（桌面同构：阶段行 n/m + chevron；展开为子代理实例行）

    /// 3.15.1 留白：脚本 `hole<T>(name)` 停驻等主代理补代码。waiting 行橙色提示，
    /// filled 行灰显留痕（零条时整个区块不渲染）。
    private var holesPanel: some View {
        VStack(alignment: .leading, spacing: T.sp1) {
            HStack(spacing: T.sp1) {
                Image(systemName: "square.dashed")
                    .font(.system(size: 10))
                    .foregroundColor(T.orange)
                Text(String(localized: "留白"))
                    .font(T.font(11, .semibold))
                    .foregroundColor(T.text3)
            }
            ForEach(run.holes) { hole in
                HStack(alignment: .top, spacing: T.sp2) {
                    Image(systemName: hole.isWaiting ? "ellipsis.circle" : "checkmark.circle")
                        .font(.system(size: 11))
                        .foregroundColor(hole.isWaiting ? T.orange : T.text3)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(hole.name)
                            .font(T.font(12, .medium))
                            .foregroundColor(hole.isWaiting ? T.text : T.text3)
                        if let prompt = hole.prompt, !prompt.isEmpty, hole.isWaiting {
                            Text(prompt)
                                .font(T.font(11))
                                .foregroundColor(T.text3)
                                .lineLimit(2)
                        }
                    }
                    Spacer(minLength: 0)
                    Text(hole.isWaiting ? String(localized: "等待补全") : String(localized: "已补全"))
                        .font(T.font(11))
                        .foregroundColor(hole.isWaiting ? T.orange : T.text3)
                }
            }
        }
        .padding(T.sp2)
        .background(T.bgElevated)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-wf-holes")
    }

    private var phaseChain: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(run.nodes.enumerated()), id: \.element.id) { index, node in
                let actors = run.actors(boundTo: node)
                let expanded = expandedPhases.contains(node.id)
                HStack(alignment: .top, spacing: T.sp3) {
                    VStack(spacing: 0) {
                        nodeDot(node)
                        if index < run.nodes.count - 1 {
                            Rectangle()
                                .fill(T.border)
                                .frame(width: 1.5)
                                .frame(maxHeight: .infinity)
                        }
                    }
                    .frame(width: 16)

                    VStack(alignment: .leading, spacing: T.sp1) {
                        // 阶段行（桌面 WorkflowRunPhaseList.tsx 同构：每行都是无条件
                        // toggle——此前有子代理实例才可展开，无实例行点了没反应，
                        // 用户报障「点击工作流某项不展开」；桌面展开为空也翻面）
                        Button {
                            withAnimation(.easeInOut(duration: 0.15)) {
                                if expanded {
                                    expandedPhases.remove(node.id)
                                } else {
                                    expandedPhases.insert(node.id)
                                }
                            }
                        } label: {
                            HStack(spacing: T.sp2) {
                                Text(node.label)
                                    .font(T.font(13, node.status == .running ? .semibold : .regular))
                                    .foregroundColor(node.status == .done ? T.text3 : T.text)
                                    .lineLimit(1)
                                Spacer(minLength: 0)
                                if !actors.isEmpty {
                                    Text("\(actors.filter { $0.status == .done }.count)/\(actors.count)")
                                        .font(T.mono(11, .semibold))
                                        .foregroundColor(T.text3)
                                }
                                Image(systemName: expanded ? "chevron.down" : "chevron.right")
                                    .font(.system(size: 9, weight: .semibold))
                                    .foregroundColor(T.text3)
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("05-wf-phase-\(index)")

                        // 子代理实例行（桌面「N 个任务」同构；sessionId 在场可下钻转录）
                        if expanded {
                            ForEach(actors) { actor in
                                actorRow(actor)
                            }
                            .transition(.opacity)
                        } else if let summary = node.summary, !summary.isEmpty {
                            Text(summary)
                                .font(T.font(11))
                                .foregroundColor(T.text3)
                                .lineLimit(1)
                        }
                    }
                    .padding(.bottom, index < run.nodes.count - 1 ? T.sp3 : 0)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func actorRow(_ actor: WorkflowActorSummary) -> some View {
        let actionable = actor.sessionId != nil
        return Button {
            guard let sessionId = actor.sessionId else { return }
            transcriptActor = actor
            transcript = []
            transcriptLoading = true
            Task {
                transcript = await onLoadActorTranscript(sessionId)
                transcriptLoading = false
            }
        } label: {
            HStack(spacing: T.sp2) {
                Image(systemName: "cpu")
                    .font(.system(size: 11))
                    .foregroundColor(actor.status == .running ? T.blue : T.text3)
                Text(actor.name ?? String(localized: "子代理"))
                    .font(T.font(12, .medium))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                if let total = actor.tasksTotal {
                    Text(String(format: String(localized: "%lld 个任务"), total))
                        .font(T.font(11))
                        .foregroundColor(T.text3)
                }
                Spacer(minLength: 0)
                if actionable {
                    Image(systemName: "chevron.right")
                        .font(.system(size: 9, weight: .semibold))
                        .foregroundColor(T.text3)
                }
                if actor.status == .running {
                    SpinnerView(color: T.blue, size: 11)
                } else if actor.status == .done {
                    Image(systemName: "checkmark.circle")
                        .font(.system(size: 12))
                        .foregroundColor(T.accentText)
                } else {
                    Circle()
                        .strokeBorder(T.borderStrong, lineWidth: 1.2)
                        .frame(width: 10, height: 10)
                }
            }
            .padding(.horizontal, T.sp2)
            .padding(.vertical, 5)
            .background(T.blueDim.opacity(0.5))
            .clipShape(RoundedRectangle(cornerRadius: T.rS))
        }
        .buttonStyle(.plain)
        .disabled(!actionable)
        .padding(.leading, T.sp3)
        .accessibilityIdentifier("05-wf-actor-\(actor.id)")
        .accessibilityHint(actionable ? String(localized: "查看子代理只读转录") : "")
    }

    // MARK: 控制条（暂停/继续 + 子代理模型 + 并发数 + 取消/恢复）

    private var controlBar: some View {
        HStack(spacing: T.sp2) {
            if run.isLive {
                // 目标暂停/继续（桌面顶栏 onPauseGoal/onResumeGoal 同语义；无 goal 不渲染）
                if hasGoal {
                    controlButton(
                        icon: goalPaused ? "play.fill" : "pause.fill",
                        text: goalPaused ? String(localized: "继续目标") : String(localized: "暂停目标")) {
                            await onPauseGoal()
                        }
                        .accessibilityIdentifier("05-wf-act-pause")
                }

                // 子代理模型（amendWorkflowRunSettings.subagentModel；nil = 跟随主模型；
                // 按套餐分组展示——个人套餐/体验套餐，数据缺席退化为平铺列表）
                Menu {
                    MenuPicker(label: String(localized: "跟随主模型"), model: nil, current: run.subagentModel, onPick: pickModel)
                    if groupedModels.isEmpty {
                        ForEach(availableModels, id: \.self) { model in
                            MenuPicker(label: model, model: model, current: run.subagentModel, onPick: pickModel)
                        }
                    } else {
                        ForEach(groupedModels) { group in
                            Section(group.plan) {
                                ForEach(group.models, id: \.self) { model in
                                    MenuPicker(label: model, model: model, current: run.subagentModel, onPick: pickModel)
                                }
                            }
                        }
                    }
                } label: {
                    controlLabel(
                        icon: "cpu",
                        text: run.subagentModel.map { Self.shortModelName($0) }
                            ?? String(localized: "跟随主模型"))
                }
                .accessibilityIdentifier("05-wf-act-model")

                // 并发 agent 数（amendWorkflowRunSettings.maxConcurrency）。上游语义：
                // run.concurrency.limit = 本 run 自己的界；nil = 跟随默认 D（不是「无上限」）。
                Menu {
                    ForEach(concurrencyChoices, id: \.self) { limit in
                        MenuConcurrencyPicker(
                            label: "\(limit)", limit: limit,
                            current: run.concurrencyLimit, onPick: pickConcurrency)
                    }
                    MenuConcurrencyPicker(
                        label: String(localized: "跟随默认"), limit: nil,
                        current: run.concurrencyLimit, onPick: pickConcurrency)
                } label: {
                    controlLabel(
                        icon: "square.stack.3d.up",
                        text: run.concurrencyLimit.map { String(localized: "并发 \($0)") }
                            ?? String(localized: "并发默认"))
                }
                .accessibilityIdentifier("05-wf-act-concurrency")
            }

            Spacer(minLength: 0)

            // 运行取消（live 且 cancellable）/ 恢复（stopped+resumable）
            if run.isLive && run.cancellable {
                controlButton(icon: "stop.fill", text: String(localized: "取消运行")) {
                    await onCancelRun()
                }
                .accessibilityIdentifier("05-wf-act-cancel")
            } else if !run.isLive && run.resumable {
                controlButton(icon: "arrow.clockwise", text: String(localized: "恢复运行")) {
                    await onResumeRun()
                }
                .accessibilityIdentifier("05-wf-act-resume")
            }
        }
    }

    private var groupedModels: [ModelPlanGroup] { planGroups }

    /// 长模型名缩短显示：「account:zai-individual-coding-plan/GLM-5.3-Flash$max」→「GLM-5.3-Flash·max」
    static func shortModelName(_ raw: String) -> String {
        let afterSlash = raw.contains("/")
            ? String(raw.split(separator: "/").last ?? Substring(raw))
            : raw
        let parts = afterSlash.split(separator: "$", maxSplits: 1)
        let name = parts.count > 1 ? "\(parts[0])·\(parts[1])" : afterSlash
        return name
    }

    private var concurrencyChoices: [Int] {
        // 上游允许高于默认 D（可到 1024）；移动端给常用档位，并把当前值纳入，
        // 避免「已设为 20 但菜单里没有 20」。
        let upper = max(16, run.concurrencyLimit ?? 0, run.concurrencyCeiling ?? 0)
        return Array(1...upper)
    }

    private func pickModel(_ model: String?) {
        guard !sendingControl else { return }
        sendingControl = true
        Task {
            await onModelChange(model)
            sendingControl = false
        }
    }

    private func pickConcurrency(_ limit: Int?) {
        guard !sendingControl else { return }
        sendingControl = true
        Task {
            await onConcurrencyChange(limit)
            sendingControl = false
        }
    }

    private func controlButton(
        icon: String, text: String, action: @escaping () async -> Void
    ) -> some View {
        Button {
            Task { await action() }
        } label: {
            controlLabel(icon: icon, text: text)
        }
        .buttonStyle(.plain)
    }

    private func controlLabel(icon: String, text: String) -> some View {
        HStack(spacing: 4) {
            Image(systemName: icon)
                .font(.system(size: 9, weight: .semibold))
            Text(text)
                .font(T.font(11, .semibold))
                .lineLimit(1)
        }
        .foregroundColor(T.text2)
        .padding(.horizontal, T.sp2)
        .padding(.vertical, 4)
        .background(T.bgInput)
        .clipShape(Capsule())
    }

    /// 节点状态圆点（done 复选 / running spinner / failed 红叉 / pending 空心）
    @ViewBuilder
    private func nodeDot(_ node: WorkflowNodeSummary) -> some View {
        switch node.status {
        case .done:
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 14))
                .foregroundColor(T.accentText)
                .frame(width: 16)
        case .running:
            SpinnerView(color: T.blue, size: 14)
                .frame(width: 16)
        case .failed:
            Image(systemName: "xmark.circle.fill")
                .font(.system(size: 14))
                .foregroundColor(T.red)
                .frame(width: 16)
        case .pending:
            Circle().strokeBorder(T.borderStrong, lineWidth: 1.5)
                .frame(width: 13, height: 13)
                .frame(width: 16)
        }
    }

    private static func runStatusText(_ run: WorkflowRunSummary) -> String {
        switch run.rawStatus {
        case "running": return String(localized: "运行中")
        case "completed": return String(localized: "已完成")
        case "errored": return String(localized: "失败")
        case "stopped": return String(localized: "已停止")
        default: return String(localized: "待执行")
        }
    }

    private static func runPillKind(_ run: WorkflowRunSummary) -> PillKind {
        switch run.rawStatus {
        case "running": return .run
        case "completed": return .done
        case "errored": return .err
        case "stopped": return .tag
        default: return .wait
        }
    }
}

// MARK: - G25 保存为工作流表单（name/description/scope + target_exists 覆盖确认）
//
// 上游纪律【实证·zcode-protocol/index.ts:3610-3613】：overwrite 只有在 GUI 已把覆盖
// 警告摆给用户看过才为 true——故 target_exists 不静默重发，confirmationDialog 二次
// 确认后才带 overwrite:true 重试一次。关闭单路径 = 保存成功 dismiss / 取消钮（§5-15）。

struct WorkflowSaveFormSheet: View {
    let initialName: String
    let initialScope: String
    let perform: (String, String, String, Bool) async -> WorkflowRunSaveOutcome
    let onFinished: (WorkflowRunSaveOutcome) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var descriptionText = ""
    @State private var scope = "project"
    @State private var busy = false
    @State private var errorText: String?
    @State private var overwritePrompt = false

    var body: some View {
        NavigationStack {
            Form {
                Section(String(localized: "名称")) {
                    TextField(String(localized: "工作流名称"), text: $name)
                        .accessibilityIdentifier("05-wf-save-name")
                }
                Section(String(localized: "描述")) {
                    TextField(
                        String(localized: "一句话说明（可选）"), text: $descriptionText,
                        axis: .vertical)
                        .lineLimit(2...4)
                        .accessibilityIdentifier("05-wf-save-desc")
                }
                Section(String(localized: "保存位置")) {
                    Picker(String(localized: "范围"), selection: $scope) {
                        Text(String(localized: "项目")).tag("project")
                        Text(String(localized: "全局")).tag("global")
                    }
                    .pickerStyle(.segmented)
                    .accessibilityIdentifier("05-wf-save-scope")
                }
                if let errorText {
                    Section {
                        Text(errorText)
                            .font(T.font(12))
                            .foregroundColor(T.red)
                    }
                }
            }
            .navigationTitle(String(localized: "保存为工作流"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "取消")) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(busy ? String(localized: "保存中…") : String(localized: "保存")) {
                        Task { await submit(overwrite: false) }
                    }
                    .disabled(cleanName.isEmpty || busy)
                    .accessibilityIdentifier("05-wf-save-submit")
                }
            }
            .confirmationDialog(
                String(localized: "同名工作流已存在，覆盖保存？"),
                isPresented: $overwritePrompt, titleVisibility: .visible
            ) {
                Button(String(localized: "覆盖保存"), role: .destructive) {
                    Task { await submit(overwrite: true) }
                }
                Button(String(localized: "取消"), role: .cancel) {}
            }
            .onAppear {
                if name.isEmpty { name = initialName }
                scope = initialScope
            }
        }
    }

    private var cleanName: String {
        name.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func submit(overwrite: Bool) async {
        guard !cleanName.isEmpty, !busy else { return }
        busy = true
        errorText = nil
        let outcome = await perform(cleanName, descriptionText.trimmingCharacters(in: .whitespacesAndNewlines), scope, overwrite)
        busy = false
        switch outcome {
        case .saved:
            onFinished(outcome)
            dismiss()
        case .targetExists:
            overwritePrompt = true
        case .failed(let message):
            errorText = message
        }
    }
}

/// Menu 内选项（SwiftUI Menu content 需要 View；picker 化避免闭包重载歧义）
private struct MenuPicker: View {
    let label: String
    let model: String?
    let current: String?
    let onPick: (String?) -> Void

    var body: some View {
        Button {
            onPick(model)
        } label: {
            if model == current {
                Label(label, systemImage: "checkmark")
            } else {
                Text(label)
            }
        }
    }
}

private struct MenuConcurrencyPicker: View {
    let label: String
    let limit: Int?
    let current: Int?
    let onPick: (Int?) -> Void

    var body: some View {
        Button {
            onPick(limit)
        } label: {
            if current == limit {
                Label(label, systemImage: "checkmark")
            } else {
                Text(label)
            }
        }
    }
}

// MARK: - btw 后台工作面板（cancel/resume 命令面）
//
// UI 口径（2026-10-09 用户裁决「运行中的参考价值更大」）：运行中条目置顶全量显示，
// 已结束（resultPending/failed/cancelled 等）折叠为一行「已完成与已停止」按需展开——
// 默认视图只占运行中的高度，恢复入口保留在折叠组内。运行中判定与状态四态词表
// 均按上游 backgroundWorkSummarySchema（协议文档 §9.13）。

struct WorksPanelView: View {
    let works: [BackgroundWorkSummary]
    var onCancel: (String) async -> Void
    var onResume: (String, String?) async -> Void
    /// G27：后台 bash 输出查询（nil = 演示态不渲染「查看输出」入口）
    var onBashOutput: ((String) async -> BackgroundBashOutputInfo?)?

    @State private var historyExpanded = false
    /// G27 输出下钻 sheet 呈现态（Identifiable 包装——String 不满足 sheet(item:)）
    @State private var bashOutputTarget: BashOutputTarget?

    private var running: [BackgroundWorkSummary] { works.filter(\.isRunning) }
    private var history: [BackgroundWorkSummary] { works.filter { !$0.isRunning } }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp1) {
            ForEach(running) { work in
                row(work)
            }
            if !history.isEmpty {
                Button {
                    withAnimation(.easeInOut(duration: 0.15)) { historyExpanded.toggle() }
                } label: {
                    HStack(spacing: T.sp1) {
                        Image(systemName: "chevron.right")
                            .font(.system(size: 9, weight: .semibold))
                            .foregroundColor(T.text3)
                            .rotationEffect(.degrees(historyExpanded ? 90 : 0))
                        Text(String(localized: "已完成与已停止（\(history.count)）"))
                            .font(T.font(11, .semibold))
                            .foregroundColor(T.text3)
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                    .padding(.horizontal, T.sp2)
                    .padding(.vertical, 5)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-works-history-toggle")
                if historyExpanded {
                    ForEach(history) { work in
                        row(work)
                    }
                    .transition(.opacity)
                }
            }
        }
        .sheet(item: $bashOutputTarget) { target in
            BackgroundBashOutputSheet(workId: target.workId) { wid in
                await onBashOutput?(wid)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-panel-works")
    }

    /// 行状态行：状态文案 + 已运行/耗时（上游 startedAt/endedAt；运行中=至今，已结束=跨度）
    private static func durationText(_ work: BackgroundWorkSummary) -> String? {
        guard let startedAt = work.startedAt else { return nil }
        let end = work.endedAt ?? Date()
        let seconds = Int(end.timeIntervalSince(startedAt).rounded())
        guard seconds >= 0 else { return nil }
        if seconds < 60 { return String(localized: "\(seconds) 秒") }
        let minutes = seconds / 60
        if minutes < 60 { return String(localized: "\(minutes) 分") }
        return String(localized: "\(minutes / 60) 小时 \(minutes % 60) 分")
    }

    private func row(_ work: BackgroundWorkSummary) -> some View {
        HStack(spacing: T.sp2) {
            Image(systemName: "clock.arrow.circlepath")
                .font(.system(size: 11))
                .foregroundColor(work.isRunning ? T.blue : T.text3)
            VStack(alignment: .leading, spacing: 1) {
                Text(work.title ?? work.workId)
                    .font(T.font(12, .medium))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                HStack(spacing: 4) {
                    // blocked = 桌面忙等（上游 backgroundWorkSummarySchema.blocked）
                    if work.blocked {
                        Text(String(localized: "已阻塞"))
                            .font(T.font(11))
                            .foregroundColor(T.orange)
                    }
                    Text(work.parked ? String(localized: "等待后台任务") : work.statusText)
                        .font(T.font(11))
                        .foregroundColor(T.text3)
                    if let duration = Self.durationText(work) {
                        Text("· \(duration)")
                            .font(T.font(11))
                            .foregroundColor(T.text3)
                    }
                }
            }
            Spacer(minLength: 0)
            // G27：查看输出（web background-bash-open 行覆盖按钮移动端化为行内钮；
            // 仅 bash 族有输出面——kind 闭集 bash|subagent|workflow，subagent/workflow
            // 各有专属下钻；回调缺席（演示态）不渲染）
            if onBashOutput != nil, work.kind == "bash" || work.kind == nil {
                rowButton(icon: "doc.text", label: String(localized: "输出")) {
                    bashOutputTarget = BashOutputTarget(workId: work.workId)
                }
                .accessibilityIdentifier("05-works-act-output-\(work.workId)")
            }
            if work.resumable {
                rowButton(icon: "arrow.clockwise", label: String(localized: "恢复")) {
                    await onResume(work.workId, work.title)
                }
                .accessibilityIdentifier("05-works-act-resume-\(work.workId)")
            }
            if work.cancellable {
                rowButton(icon: "stop.fill", label: String(localized: "取消")) {
                    await onCancel(work.workId)
                }
                .accessibilityIdentifier("05-works-act-cancel-\(work.workId)")
            }
        }
        .padding(.horizontal, T.sp2)
        .padding(.vertical, 5)
        .background(work.isRunning ? T.blueDim.opacity(0.5) : T.bgInput.opacity(0.5))
        .clipShape(RoundedRectangle(cornerRadius: T.rS))
    }

    private func rowButton(
        icon: String, label: String, action: @escaping () async -> Void
    ) -> some View {
        Button {
            Task { await action() }
        } label: {
            HStack(spacing: 3) {
                Image(systemName: icon)
                    .font(.system(size: 9, weight: .semibold))
                Text(label)
                    .font(T.font(11, .semibold))
            }
            .foregroundColor(T.text2)
            .padding(.horizontal, T.sp2)
            .padding(.vertical, 3)
            .background(T.bgInput)
            .clipShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

// MARK: - side 子代理面板（运行中子代理实例；行点击 → 只读转录下钻）

struct SubagentsPanelView: View {
    let subagents: [SubagentSessionSummary]
    var onOpen: (SubagentSessionSummary) async -> Void
    var onStop: ((SubagentSessionSummary) async -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp1) {
            ForEach(subagents) { sub in
                HStack(spacing: T.sp1) {
                    Button {
                        Task { await onOpen(sub) }
                    } label: {
                        HStack(spacing: T.sp2) {
                            Image(systemName: "cpu")
                                .font(.system(size: 11))
                                .foregroundColor(sub.status == .running ? T.blue : T.text3)
                            Text(sub.name ?? sub.agentType ?? String(localized: "子代理"))
                                .font(T.font(12, .medium))
                                .foregroundColor(T.text)
                                .lineLimit(1)
                            if let type = sub.agentType, !type.isEmpty {
                                Text(type)
                                    .font(T.mono(10))
                                    .foregroundColor(T.text3)
                                    .lineLimit(1)
                            }
                            Spacer(minLength: 0)
                            Image(systemName: "chevron.right")
                                .font(.system(size: 9, weight: .semibold))
                                .foregroundColor(T.text3)
                            if sub.parked {
                                Text(String(localized: "等待后台任务"))
                                    .font(T.font(11))
                                    .foregroundColor(T.text3)
                            } else if sub.status == .running {
                                SpinnerView(color: T.blue, size: 11)
                            } else {
                                Image(systemName: sub.status == .failed
                                    ? "xmark.circle" : "checkmark.circle")
                                    .font(.system(size: 12))
                                    .foregroundColor(sub.status == .failed ? T.red : T.accentText)
                            }
                        }
                        .padding(.horizontal, T.sp2)
                        .padding(.vertical, 5)
                        .background(T.blueDim.opacity(0.5))
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("05-subagents-row-\(sub.id)")
                    if let onStop, sub.status == .running,
                       sub.stopTaskId != nil, sub.stopExecutionId != nil {
                        Button {
                            Task { await onStop(sub) }
                        } label: {
                            Text(String(localized: "停止"))
                                .font(T.font(11, .semibold))
                                .foregroundColor(T.red)
                                .padding(.horizontal, T.sp2)
                                .padding(.vertical, 5)
                                .background(T.redDim)
                                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("05-subagents-stop-\(sub.id)")
                    }
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-panel-subagents")
    }
}


/// G27 sheet(item:) 的 workId 包装
struct BashOutputTarget: Identifiable {
    let workId: String
    var id: String { workId }
}

// MARK: - G27 后台 bash 输出 sheet（web useBackgroundBashOutput + bash-output pane 同构）
//
// status=="running" 时 1s 轮询（useBackgroundBashOutput.ts:41-59 同频）；output ≤8KB
// 快照式 + truncated 标记 + outputPath；unsupported（旧桌面无该方法）= 如实文案不轮询。

struct BackgroundBashOutputSheet: View {
    let workId: String
    let fetch: (String) async -> BackgroundBashOutputInfo?

    @Environment(\.dismiss) private var dismiss
    @State private var info: BackgroundBashOutputInfo?
    @State private var errorText: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: T.sp2) {
                    if let info {
                        if let status = info.status {
                            Text(status)
                                .font(T.mono(10, .semibold))
                                .foregroundColor(status == "running" ? T.blue : T.text3)
                        }
                        if info.kind != "output" {
                            Text(info.kind == "unsupported"
                                ? String(localized: "当前桌面端不支持后台输出查看")
                                : String(localized: "（当前任务输出不可用）"))
                                .font(T.font(12))
                                .foregroundColor(T.text3)
                        } else if let output = info.output, !output.isEmpty {
                            Text(output)
                                .font(T.mono(11))
                                .foregroundColor(T.text)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(T.sp2)
                                .background(T.bgCode)
                                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                                .textSelection(.enabled)
                        } else {
                            Text("（暂无输出）")
                                .font(T.font(12))
                                .foregroundColor(T.text3)
                        }
                        if info.truncated {
                            Text(String(localized: "输出过长，仅显示末尾部分"))
                                .font(T.font(11))
                                .foregroundColor(T.orange)
                        }
                        if let path = info.outputPath, !path.isEmpty {
                            Text(PathFormatter.middleTruncate(path, maxSegments: 3))
                                .font(T.mono(11))
                                .foregroundColor(T.text3)
                                .lineLimit(1)
                                .truncationMode(.middle)
                        }
                    } else if let errorText {
                        Text(errorText)
                            .font(T.font(12))
                            .foregroundColor(T.red)
                    } else {
                        SpinnerView(size: 14)
                    }
                }
                .padding(T.sp3)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigationTitle(String(localized: "后台输出"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(String(localized: "关闭")) { dismiss() }
                }
            }
        }
        // U9：直接在结构化 .task 内轮询并使用可取消 Task.sleep，页面消失即刻中止轮询
        .task(id: workId) { await poll() }
        .accessibilityIdentifier("05-bash-output-sheet")
    }

    private func poll() async {
        while !Task.isCancelled {
            if let fetched = await fetch(workId) {
                guard !Task.isCancelled else { return }
                info = fetched
                errorText = nil
                // 非 output / 非 running：终态或不可用，停止轮询
                if fetched.kind != "output" || fetched.status != "running" { return }
            } else {
                guard !Task.isCancelled else { return }
                errorText = String(localized: "输出读取失败（连接中断或桌面端不支持）")
                return
            }
            do {
                try await Task.sleep(nanoseconds: 1_000_000_000)
            } catch {
                return
            }
        }
    }
}

// MARK: - 活动摘要行（对齐 Android `ActivitySummaryRow` & web `ConversationStatusPanel`）

struct ActivitySummaryRow: View {
    let model: ActivitySummaryModel
    @State private var expanded = false

    private var labelText: String {
        if model.isRunningAny { return String(localized: "运行中") }
        switch model.result {
        case .failed: return String(localized: "失败")
        case .stopped: return String(localized: "已停止")
        case .completed: return String(localized: "已完成")
        }
    }

    private var accentColor: Color {
        if model.isRunningAny { return T.accentText }
        switch model.result {
        case .failed: return T.red
        case .stopped: return T.text3
        case .completed: return T.green
        }
    }

    private var countText: String? {
        guard let count = model.count else {
            return String(localized: "已完成 若干")
        }
        if count == 0 && !model.isRunningAny { return nil }
        return "\(count)"
    }

    private var hasDetails: Bool {
        !model.running.isEmpty || !model.ended.isEmpty
    }

    var body: some View {
        Button {
            guard hasDetails else { return }
            expanded = true
        } label: {
            HStack(spacing: 5) {
                if !model.avatarSubagents.isEmpty {
                    HStack(spacing: 0) {
                        ForEach(Array(model.avatarSubagents.prefix(3).enumerated()),
                                id: \.element.childSessionId) { index, avatar in
                            SubagentAvatarFace(avatar: avatar)
                                .offset(x: -4 * CGFloat(index))
                                .zIndex(Double(index))
                        }
                    }
                } else if model.isRunningAny {
                    SpinnerView(color: accentColor, size: 10)
                } else {
                    Circle()
                        .fill(accentColor)
                        .frame(width: 6, height: 6)
                }
                Text(labelText)
                    .font(T.font(12, .semibold))
                    .foregroundColor(model.isRunningAny ? T.accentText : T.text2)
                if let countText {
                    Text(countText)
                        .font(T.mono(10, .semibold))
                        .foregroundColor(accentColor)
                }
                if model.isRunningAny && model.failedCount > 0 {
                    Text("· ✕ \(model.failedCount)")
                        .font(T.mono(10, .semibold))
                        .foregroundColor(T.red)
                }
                if hasDetails {
                    Image(systemName: "chevron.down")
                        .font(.system(size: 9, weight: .semibold))
                        .foregroundColor(T.text3)
                }
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 30)
            .background(T.bgCard)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(T.border, lineWidth: 1))
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressableButtonStyle())
        .accessibilityIdentifier("05-activity-summary")
        .sheet(isPresented: $expanded) {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: T.sp2) {
                        ForEach(model.running) { item in
                            ActivityDetailLine(kind: item.kind, title: item.title, result: nil, summary: nil)
                        }
                        ForEach(model.ended) { item in
                            ActivityDetailLine(kind: item.kind, title: item.title, result: item.result, summary: item.summary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(T.sp4)
                    .accessibilityIdentifier("05-activity-summary-details")
                }
                .background(T.bgElevated)
                .navigationTitle(labelText)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(String(localized: "收起")) { expanded = false }
                    }
                }
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
    }
}

private struct ActivityDetailLine: View {
    let kind: ActivityKind
    let title: String
    let result: ActivityResult?
    let summary: String?

    private var iconName: String {
        switch kind {
        case .bash: return "terminal"
        case .workflow: return "flowchart"
        case .subagent: return "person.crop.circle"
        }
    }

    private var statusColor: Color {
        guard let result else { return T.accentText }
        switch result {
        case .completed: return T.green
        case .failed: return T.red
        case .stopped: return T.text3
        }
    }

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: iconName)
                .font(.system(size: 10))
                .foregroundColor(statusColor)
            Text(title)
                .font(T.font(11, .medium))
                .foregroundColor(T.text)
                .lineLimit(1)
            if let summary, !summary.isEmpty {
                Text(summary)
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
    }
}

/// 横滚胶囊条两端渐隐（2026-12-20 SE 英文走查：会话面板条「Workflow 1/」硬切在屏缘，无
/// 「可横滑」提示——与 composer 工具行 D30 同语义的通用版：掩码不叠色，深浅色主题同构；
/// Android 侧同构 `Modifier.horizontalEdgeFade`）。两端按**可视区**定位（不是内容坐标——
/// Android A-D17 实证写在滚动容器内侧时渐隐落在视口之外从未渲染）。
/// internal：Markdown 表格（`MarkdownTableView`）横滚时复用同一套两端渐隐。
struct EdgeFadedHorizontalStrip<Content: View>: View {
    @State private var offsetX: CGFloat = 0
    @State private var contentWidth: CGFloat = 0
    @State private var visibleWidth: CGFloat = 0
    private let fadeWidth: CGFloat = 16
    @ViewBuilder let content: () -> Content

    /// 滚离起点（左侧有被裁内容）→ 起点侧渐隐
    private var fadeLeading: Bool { offsetX > 1 }
    /// 尚未滚到末尾（右侧有被裁内容）→ 末尾侧渐隐
    private var fadeTrailing: Bool {
        contentWidth > visibleWidth + 1 && offsetX + visibleWidth < contentWidth - 1
    }

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            content()
                .background {
                    GeometryReader { proxy in
                        Color.clear
                            .onChange(of: proxy.size.width, initial: true) { _, width in
                                contentWidth = width
                            }
                            .onChange(of: proxy.frame(in: .named(EdgeFadeStripSpace.name)).minX, initial: true) { _, minX in
                                offsetX = -minX
                            }
                    }
                }
        }
        .fixedSize(horizontal: false, vertical: true)
        .coordinateSpace(.named(EdgeFadeStripSpace.name))
        .background {
            GeometryReader { proxy in
                Color.clear
                    .onChange(of: proxy.size.width, initial: true) { _, width in
                        visibleWidth = width
                    }
            }
        }
        .mask {
            HStack(spacing: 0) {
                if fadeLeading {
                    LinearGradient(colors: [.clear, .black], startPoint: .leading, endPoint: .trailing)
                        .frame(width: fadeWidth)
                }
                Rectangle().fill(.black)
                if fadeTrailing {
                    LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: fadeWidth)
                }
            }
        }
    }
}

/// 命名坐标空间名（泛型类型不支持 static 存储属性，须由非泛型类型承载）。
private enum EdgeFadeStripSpace {
    static let name = "sessionPanelsStrip"
}
