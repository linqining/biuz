import Foundation

extension RemoteConversationStore {

    // MARK: 桌面 workflow 运行进度（要求 5 / G-008 · 只读；不新增任何发送命令）
    //
    // 数据面（桌面开源 v3.14.3 权威 schema）：
    // 通路 B 主源——conversation state.workflowRuns（workflowRunsStateSchema {revision, runs[]}）：
    //   冷快照必带、state.updated 键级替换、专属增量 op 仅 workflowRun.updated/removed 两个
    //   （header 键整键替换 + actors/nodes 条目按 (siteId, ordinal) 整条替换，绝无字段级深合并）。
    // 旧兼容——workflowRun 单数键（上轮要求 5 实现）与 conversationWorkflowRunsV4 只读兜底。
    // resumable/truncated 等 CLI 算好字段只透传展示，绝不自推导（桌面基准纪律）。

    /// 会话全部 workflow run（多 run 面板数据源；活 run 优先、同名取最新活 run、stale 仲裁降级）。
    // 数据源合并：通路 B 表（主）+ sessions-index activity 补表外 run（A' 摘要投影/事件重建）。
    // stale 仲裁（实测案例）：表内 run 可能滞留「运行中」而 sessions-index 已遗忘（被取代/
    // 清理）——activity 非空且不含该 id → 降级为 stopped，取消不再打到死 workId
    // （background_task_not_found）。多 run 场景手机端此前只显示第一个（用户实测反馈）。
    // 排序（2026-10-06 用户反馈口径）：活优先；分区内 startedAt/updatedAt 降序（缺席回退
    // 表序倒序）；同名多活仅最新保持活态（supersede 滞留旧 run 不再主导显示）。
    func workflowRuns(in conversationID: String) async -> [WorkflowRunSummary] {
        let wfDiag = UserDefaults.standard.string(forKey: "diag.wf.mode") != nil
        // ⓪ 镜像水合：快照尚未到/本次缺席时，用上次落盘的 run 状态先渲染（有真数据即被覆盖）
        if workflowRunTables[conversationID]?.runs.isEmpty ?? true,
           let mirror = loadWorkflowMirror(conversationID) {
            workflowRunTables[conversationID] = (revision: 0, runs: mirror)
        }
        var results: [WorkflowRunSummary] = []
        if let table = workflowRunTables[conversationID], !table.runs.isEmpty {
            results = table.runs.compactMap(Self.parseWorkflowRun)
        }
        let tableIds = Set(results.map(\.id))
        let activity = Self.parseWorkflowActivity(sessions[conversationID]?.workflowActivity)
        let activityIds = Set(activity?.runs.map(\.id) ?? [])
        // 表外 run 补充：activity 有而表没有（新 run 尚未随 state 快照/增量到达）
        if let activity {
            let firstLiveIndex = activity.runs.firstIndex(where: { $0.isLive })
            for (index, run) in activity.runs.enumerated() where !tableIds.contains(run.id) {
                // 首个活 run 走事件重建（通路 C，完整节点/actors）；其余降级摘要投影
                if index == firstLiveIndex, run.isLive, results.allSatisfy({ !$0.isLive }),
                   let rebuilt = await rebuildWorkflowRunFromEvents(conversationID, runId: run.id) {
                    results.append(rebuilt)
                    continue
                }
                results.append(Self.projectActivityRun(run))
            }
        }
        // stale 仲裁（doc 见函数头）
        if activity != nil, !activityIds.isEmpty {
            results = results.map { run in
                guard run.isLive, !activityIds.contains(run.id) else { return run }
                var demoted = run
                demoted.rawStatus = "stopped"
                return demoted
            }
        }
        // 同一 workflow 取最新活 run（用户真机反馈 2026-10-06：桌面 supersede 换 run 后
        // 旧 run 的 running 状态可能滞留，移动端面板被旧 run 的计划/进度主导）——
        // 同名多活时仅最新活 run 保持活态，其余降级 stopped（不再主导显示，取消命令
        // 也不再打到滞留活态的旧 workId）。「同一 workflow」以 name 相同为宽容近似
        // （runId 不同、同名；改名 supersede 不识别，仅回落到下方排序兜底）。
        let recency: (WorkflowRunSummary) -> Date = { $0.updatedAt ?? $0.startedAt ?? .distantPast }
        var demotedIds: Set<String> = []
        for (_, group) in Dictionary(grouping: results.filter(\.isLive), by: \.name) where group.count > 1 {
            // 最新活 run：时间戳新者优先；时间戳同/缺席按表序靠后者（桌面追加新 run 在尾，
            // workflowRun(in:) runs?.last 同先例）
            let newest = group.enumerated().max { lhs, rhs in
                let l = recency(lhs.element), r = recency(rhs.element)
                if l != r { return l < r }
                return lhs.offset < rhs.offset
            }
            guard let newest else { continue }
            for run in group where run.id != newest.element.id {
                demotedIds.insert(run.id)
            }
        }
        if !demotedIds.isEmpty {
            results = results.map { run in
                guard demotedIds.contains(run.id) else { return run }
                var demoted = run
                demoted.rawStatus = "stopped"
                return demoted
            }
        }
        // 活优先；分区内新 run 在前（startedAt/updatedAt 降序，缺席同分按表序倒序）——
        // 面板首卡即最新活 run，被替换旧 run 沉底为历史（UI 另有「历史」分界标注）
        let sorted = results.enumerated()
            .sorted { lhs, rhs in
                if lhs.element.isLive != rhs.element.isLive { return lhs.element.isLive }
                let l = recency(lhs.element), r = recency(rhs.element)
                if l != r { return l > r }
                return lhs.offset > rhs.offset
            }
            .map(\.element)
        if wfDiag {
            UserDefaults.standard.set(
                "multi 表=\(tableIds.count) activity=\(activityIds.count) → \(sorted.map { "\($0.id.prefix(14)):\($0.rawStatus)" }.joined(separator: ", "))",
                forKey: "diag.wf.multi")
            if !workflowApiDiagDone.contains(conversationID),
               let primary = sorted.first(where: \.isLive) ?? sorted.first {
                workflowApiDiagDone.insert(conversationID)
                Task { await self.workflowApiDiagDump(conversationID: conversationID, runId: primary.id) }
            }
        }
        return sorted
    }

    /// 通路 A 摘要投影（阶段链 only；列表内 activity-only run 用）
    nonisolated static func projectActivityRun(_ run: SessionWorkflowRunSummary) -> WorkflowRunSummary {
        WorkflowRunSummary(
            id: run.id,
            name: run.name ?? String(localized: "工作流"),
            rawStatus: run.rawStatus,
            stopReason: nil,
            resumable: false,
            truncated: false,
            nodes: run.phases.map {
                WorkflowNodeSummary(id: $0.id, label: $0.name, status: $0.status)
            },
            actors: [])
    }

    func workflowRun(in conversationID: String) async -> WorkflowRunSummary? {
        let wfDiag = UserDefaults.standard.string(forKey: "diag.wf.mode") != nil
        // 多源列表命中 → 首个（活优先）即为主 run
        if let primary = await workflowRuns(in: conversationID).first {
            if wfDiag {
                UserDefaults.standard.set(
                    "path1 命中 → name=\(primary.name) status=\(primary.rawStatus) nodes=\(primary.nodes.count) actors=\(primary.actors.count)",
                    forKey: "diag.wf.path")
            }
            return primary
        }
        if wfDiag {
            UserDefaults.standard.set(
                "path1 空 · 表=\(workflowRunTables[conversationID]?.runs.count ?? 0)",
                forKey: "diag.wf.path")
        }
        // ② 单数键旧兼容
        if let cached = workflowRunStates[conversationID] {
            return Self.parseWorkflowRun(cached)
        }
        // ②.5 终极自愈：表空 + 无缓存（快照 state.workflowRuns 间歇缺席）→ 一次性发
        // resync(base:null) 重取全量快照（含 state），帧到后经 applyWorkflowRunsState
        // 填表+落镜像；2.5s 后 nudge 一次 UI 刷新让 observe 重查。置于 ③ 之前：
        // RPC 抛错/空表/解析失败等一切后续路径都能被兜住
        if !workflowResyncTriggered.contains(conversationID),
           conversationSubscriptionIds[conversationID] != nil {
            workflowResyncTriggered.insert(conversationID)
            if wfDiag {
                UserDefaults.standard.set("触发表缺失全量 resync", forKey: "diag.wf.path")
            }
            let subId = conversationSubscriptionIds[conversationID]
            Task { [weak self] in
                guard let self, let subId else { return }
                await self.forceFullResync(conversationID: conversationID, subscriptionId: subId)
                try? await Task.sleep(nanoseconds: 2_500_000_000)
                await self.nudgeWorkflowRefresh(conversationID: conversationID)
            }
        }
        // ③ 只读 RPC 兜底（一次，失败不重复）
        guard let connection, !workflowRunFetched.contains(conversationID) else { return nil }
        workflowRunFetched.insert(conversationID)
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        builder.set("workspacePath", workspace.path)
        guard let result = try? await connection.call(
            "zcode-agent", "conversationWorkflowRunsV4", .json(.object(builder.fields))) else {
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set("RPC 兜底调用失败", forKey: "diag.wf.rpc")
            }
            return nil
        }
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set("RPC 响应: \(String(describing: result.jsonValue).prefix(1200))", forKey: "diag.wf.rpc")
            if !workflowApiDiagDone.contains(conversationID) {
                workflowApiDiagDone.insert(conversationID)
                Task { await self.workflowApiDiagDump(conversationID: conversationID, runId: "") }
            }
        }
        // 回执宽容：顶层 {runs:[…]} / {result:{runs|workflowRun}} / 单 run 对象
        let value = result.jsonValue
        let runs = value?["runs"]?.arrayValue
            ?? value?["result"]?.objectValue?["runs"]?.arrayValue
            ?? value?["result"]?.objectValue?["workflowRuns"]?.objectValue?["runs"]?.arrayValue
        let run = runs?.last ?? value?["result"]?.objectValue?["workflowRun"] ?? value?["workflowRun"]
        // G-019：历史 run（无实时 nodes/actors）→ 走 RunEvents 分页重建（通路 C）
        if let run, let parsed = Self.parseWorkflowRun(run) {
            workflowRunStates[conversationID] = run
            return parsed
        }
        if let runId = run?.objectValue?["runId"]?.stringValue
            ?? run?.objectValue?["id"]?.stringValue {
            if let rebuilt = await rebuildWorkflowRunFromEvents(conversationID, runId: runId) {
                return rebuilt
            }
        }
        return nil
    }


    /// pending 兜底：base null 全量 resync（快照必带 state.pendingInteractions）；
    /// 订阅缺失时先走既有自愈链
    func forceFullResyncForPending(_ conversationID: String) async {
        if conversationSubscriptionIds[conversationID] == nil {
            await ensureConversationSubscribed(conversationID)
        }
        guard let subId = conversationSubscriptionIds[conversationID] else { return }
        await forceFullResync(conversationID: conversationID, subscriptionId: subId)
    }

    func forceFullResync(conversationID: String, subscriptionId: String) async {
        guard let connection else { return }
        var builder = JSONObjectBuilder()
        builder.set("subscriptionId", subscriptionId)
        builder.set("base", JSONValue.null)
        // workspace 信封必须与订阅一致【实证·上游仓 zcodeAgentConnectionScope.resyncOwned：
        // ownership 按 `workspaceKey(params)` 匹配订阅登记——订阅改按会话归属寻址后，
        // resync 缺 workspace/带错 workspace 都会 fault.subscription.notOwned】
        applySessionTarget(&builder, sessionID: conversationID)
        // 全量语义标记：下一帧快照 rows 整表替换（handleConversationFrame 回收）
        fullResyncSnapshotsPending.insert(conversationID)
        _ = try? await connection.call(
            "zcode-agent", "resyncConversationV4", .json(.object(builder.fields)))
    }

    /// resync 帧处理后 nudge：全量替换一次现有消息（幂等），驱动 observe 重查 workflowRun
    func nudgeWorkflowRefresh(conversationID: String) {
        yieldReplacedSyncingBaseline(conversationID)
    }

    /// 绕过 yieldMessageEvents 的直发全量替换：lastYieldedMessages 必须与订阅方实收
    /// 保持一致（见 performSend 回显记账注释——基线失同步 = 下一次差分误判）
    func yieldReplacedSyncingBaseline(_ conversationID: String) {
        let latest = messages[conversationID] ?? []
        lastYieldedMessages[conversationID] = latest
        yieldToAll(.messagesReplaced(conversationID: conversationID, messages: latest))
    }

    /// workflowRuns 状态键 → 表（整键替换；无 runs 数组形态忽略）
    func applyWorkflowRunsState(_ conversationID: String, _ value: JSONValue) {
        guard let dict = value.objectValue,
              let runs = dict["runs"]?.arrayValue else {
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set("state.workflowRuns 形态不合: \(String(describing: value).prefix(200))", forKey: "diag.wf.state")
            }
            return
        }
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set("state.workflowRuns runs=\(runs.count) revision=\(dict["revision"]?.intValue ?? -1) sample=\(runs.first.map { String(describing: $0).prefix(400) } ?? "nil")", forKey: "diag.wf.state")
        }
        workflowRunTables[conversationID] = (
            revision: dict["revision"]?.intValue ?? 0,
            runs: runs
        )
        persistWorkflowMirror(conversationID, runs)
        // 取证门槛：表一填充即 dump 一次（不依赖 observe 的再查询时机）
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
           !workflowApiDiagDone.contains(conversationID) {
            let runId = runs.last?.objectValue?["runId"]?.stringValue
                ?? runs.last?.objectValue?["id"]?.stringValue
            if let runId {
                workflowApiDiagDone.insert(conversationID)
                Task { await self.workflowApiDiagDump(conversationID: conversationID, runId: runId) }
            }
        }
    }

    /// 校验 workflowRun.updated 未知 run 诞生所需的完整必填 header 键
    /// （【实证·上游仓 workflow-runs-delta.ts:132-136 + workflow-runs.ts:419-582】：
    /// runId / status / usage / lastEventSequence 齐备才允许诞生，残缺增量必须 no-op）。
    nonisolated static func isCompleteWorkflowRunHeader(_ header: [String: JSONValue]) -> Bool {
        guard let runId = header["runId"]?.stringValue, !runId.isEmpty,
              let status = header["status"]?.stringValue, !status.isEmpty,
              header["usage"]?.objectValue != nil,
              header["lastEventSequence"]?.intValue != nil else {
            return false
        }
        return true
    }

    /// workflowRun.updated（delta.ts:122；workflow-runs-delta.ts:309-348）：
    /// - revision 取 max（合并后的增量序不保证最后一条 revision 最高）；
    /// - 未知 run 仅当 header 必填键齐全时诞生，残缺 patch 按 no-op 处理（只跟进 revision）；
    /// - header 键整键替换（run patch + cleared 清除）+ actors/nodes 按 (siteId, ordinal) 整条 upsert/移除。
    func applyWorkflowRunUpdated(_ conversationID: String, _ dict: [String: JSONValue]) {
        guard let runId = dict["runId"]?.stringValue else { return }
        var table = workflowRunTables[conversationID] ?? (revision: 0, runs: [])
        if let revision = dict["revision"]?.intValue {
            table.revision = max(table.revision, revision)
        }
        var index = table.runs.firstIndex {
            $0.objectValue?["runId"]?.stringValue == runId
        }
        // ① 新建条目（run 完整 header 齐备且表中无此 run；残缺 patch 只更新 revision 不造幽灵行）
        if index == nil {
            guard let fullRun = dict["run"]?.objectValue,
                  Self.isCompleteWorkflowRunHeader(fullRun) else {
                if workflowRunTables[conversationID] != nil {
                    workflowRunTables[conversationID] = table
                }
                return
            }
            table.runs.append(.object(fullRun))
            index = table.runs.count - 1
        }
        guard var entry = index.flatMap({ table.runs[$0].objectValue }) else { return }

        // ② header 键整键替换：run patch 逐键覆盖 + cleared 键删除（无深合并）
        if let runPatch = dict["run"]?.objectValue {
            for (key, value) in runPatch { entry[key] = value }
        }
        for key in dict["cleared"]?.arrayValue?.compactMap(\.stringValue) ?? [] {
            entry.removeValue(forKey: key)
        }
        // ③ actors/nodes 条目按 (siteId, ordinal) 整条替换/移除（workflow-runs-delta.ts 规则）
        func upsertEntries(_ key: String, incoming: [JSONValue]?, removed: [JSONValue]?) {
            var list = entry[key]?.arrayValue ?? []
            for ref in removed ?? [] {
                guard let d = ref.objectValue,
                      let siteId = d["siteId"]?.stringValue,
                      let ordinal = d["ordinal"]?.intValue else { continue }
                list.removeAll {
                    $0.objectValue?["siteId"]?.stringValue == siteId
                        && $0.objectValue?["ordinal"]?.intValue == ordinal
                }
            }
            for item in incoming ?? [] {
                guard let d = item.objectValue,
                      let siteId = d["siteId"]?.stringValue,
                      let ordinal = d["ordinal"]?.intValue else { continue }
                if let at = list.firstIndex(where: {
                    $0.objectValue?["siteId"]?.stringValue == siteId
                        && $0.objectValue?["ordinal"]?.intValue == ordinal
                }) {
                    list[at] = item   // 条目整条替换
                } else {
                    list.append(item)
                }
            }
            entry[key] = .array(list)
        }
        upsertEntries("actors", incoming: dict["actors"]?.arrayValue,
                      removed: dict["removedActors"]?.arrayValue)
        upsertEntries("nodes", incoming: dict["nodes"]?.arrayValue,
                      removed: dict["removedNodes"]?.arrayValue)

        if let index {
            table.runs[index] = .object(entry)
            workflowRunTables[conversationID] = table
            persistWorkflowMirror(conversationID, table.runs)
        }
    }

    /// 工作流状态镜像（快照 state.workflowRuns 间歇缺席自愈；同 server.configs.mirror 模式）：
    /// 快照/增量一到即落盘（截尾 4 条），冷启动表空时水合，面板不再依赖投递时序
    func persistWorkflowMirror(_ conversationID: String, _ runs: [JSONValue]) {
        let capped = Array(runs.suffix(4))
        guard let data = try? JSONEncoder().encode(capped),
            !data.isEmpty else { return }
        UserDefaults.standard.set(data, forKey: "wf.runs.mirror.\(conversationID)")
    }

    func loadWorkflowMirror(_ conversationID: String) -> [JSONValue]? {
        guard let data = UserDefaults.standard.data(forKey: "wf.runs.mirror.\(conversationID)"),
              let runs = try? JSONDecoder().decode([JSONValue].self, from: data),
              !runs.isEmpty else { return nil }
        return runs
    }

    /// 从快照/op 信封提取 run 负载（多键宽容；无 run 形态返回 nil）
    nonisolated static func extractWorkflowRun(_ dict: [String: JSONValue]) -> JSONValue? {
        let candidate = dict["workflowRun"]
            ?? dict["run"]
            ?? dict["payload"]
            ?? dict["delta"]
        if let candidate { return candidate }
        // 信封自身即 run 对象形态（含 runId/status 等特征键）
        let hasRunShape = dict["runId"] != nil || dict["workflowRunId"] != nil
            || (dict["status"] != nil && dict["nodes"] != nil)
        return hasRunShape ? JSONValue.object(dict) : nil
    }

    /// G-007 通路 A：workflowActivity → 会话行迷你轨道投影（sessionWorkflowActivitySchema：
    /// {runs[≤4]}，run 摘要 {runId, name?, status 五态, phases[{name,status 四态,alongside?}],
    /// currentPhase?, agentsWorking}；宽容解析，无有效 run 返回 nil）
    nonisolated static func parseWorkflowActivity(_ json: JSONValue?) -> WorkflowActivitySummary? {
        guard let runs = json?.objectValue?["runs"]?.arrayValue, !runs.isEmpty else { return nil }
        let parsed: [SessionWorkflowRunSummary] = runs.compactMap { run in
            guard let dict = run.objectValue,
                  let runId = dict["runId"]?.stringValue ?? dict["id"]?.stringValue else { return nil }
            let phases: [SessionWorkflowPhase] = (dict["phases"]?.arrayValue ?? []).compactMap { phase in
                guard let d = phase.objectValue,
                      let name = d["name"]?.stringValue, !name.isEmpty else { return nil }
                return SessionWorkflowPhase(
                    name: name,
                    status: WorkflowStepStatus.map(d["status"]?.stringValue),
                    alongside: d["alongside"]?.arrayValue?.compactMap(\.intValue) ?? [])
            }
            return SessionWorkflowRunSummary(
                id: runId,
                name: dict["name"]?.stringValue,
                rawStatus: dict["status"]?.stringValue ?? "pending",
                phases: phases,
                currentPhase: dict["currentPhase"]?.stringValue,
                agentsWorking: dict["agentsWorking"]?.intValue ?? 0)
        }
        return parsed.isEmpty ? nil : WorkflowActivitySummary(runs: parsed)
    }

    /// run 时间字段双形态宽容解析（lastActivityAt 同口径：毫秒数优先，ISO 字符串兜底；
    /// startedAt/updatedAt 未在桌面 §10 词表取证——缺席返回 nil，排序回退表序）
    nonisolated static func workflowRunTimestamp(
        _ dict: [String: JSONValue], _ key: String
    ) -> Date? {
        // 数值时间戳：>1e11 视为毫秒（含带小数的毫秒），>1e8 视为秒；更小值不认（防脏数据）
        if let value = dict[key]?.doubleValue, value > 0 {
            if value > 100_000_000_000 { return Date(timeIntervalSince1970: value / 1000) }
            if value > 100_000_000 { return Date(timeIntervalSince1970: value) }
        }
        if let iso = dict[key]?.stringValue {
            let formatter = ISO8601DateFormatter()
            formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
            if let date = formatter.date(from: iso) { return date }
            return ISO8601DateFormatter().date(from: iso)
        }
        return nil
    }

    /// run 负载 → 只读投影（G-008 增强：五态原词/actors 子代理实例/阶段链按声明表推导/
    /// 容量计数/concurrency/truncated/resumable 透传；宽容解析，无阶段且无节点返回 nil）
    nonisolated static func parseWorkflowRun(_ json: JSONValue) -> WorkflowRunSummary? {
        guard let dict = json.objectValue else { return nil }
        let id = dict["runId"]?.stringValue
            ?? dict["workflowRunId"]?.stringValue
            ?? dict["id"]?.stringValue ?? "workflow-run"
        let name = dict["name"]?.stringValue
            ?? dict["workflowName"]?.stringValue
            ?? dict["title"]?.stringValue
            ?? dict["displayName"]?.stringValue
            ?? String(localized: "工作流")
        let rawStatus = dict["status"]?.stringValue ?? "pending"
        let currentPhase = dict["currentPhase"]?.stringValue

        // 阶段链（M9 对齐上游 workflow-runs.ts:518-534）：优先声明全表 phaseNames[]（保留未进入的
        // 前方站点），再补并已进入表 phases[{name,rounds}] 中额外动态阶段；均缺席时退化为节点首现序 + currentPhase
        var stationNames: [String] = []
        for name in dict["phaseNames"]?.arrayValue?.compactMap(\.stringValue) ?? []
        where !name.isEmpty && !stationNames.contains(name) {
            stationNames.append(name)
        }
        for phase in dict["phases"]?.arrayValue ?? [] {
            if let name = phase.objectValue?["name"]?.stringValue,
               !name.isEmpty, !stationNames.contains(name) {
                stationNames.append(name)
            }
        }
        let rawNodes = dict["nodes"]?.arrayValue ?? []
        if stationNames.isEmpty {
            var seen: [String] = []
            for node in rawNodes {
                if let phaseName = node.objectValue?["phaseName"]?.stringValue, !seen.contains(phaseName) {
                    seen.append(phaseName)
                }
            }
            stationNames = seen
            if let currentPhase, !stationNames.contains(currentPhase) {
                stationNames.append(currentPhase)
            }
        }

        // 每站状态：节点证据优先（outcome failed/cancelled → failed；七相位中
        // dispatched/executing/waiting/repairing/nudged → running；全部 settled ok → done），
        // 无节点时控制流已进入（currentPhase）→ running，否则 pending
        var nodes: [WorkflowNodeSummary] = []
        for (index, station) in stationNames.enumerated() {
            let stationNodes = rawNodes.filter {
                $0.objectValue?["phaseName"]?.stringValue == station
            }
            var status: WorkflowStepStatus = .pending
            if !stationNodes.isEmpty {
                if stationNodes.contains(where: {
                    let outcome = $0.objectValue?["outcome"]?.stringValue
                    return outcome == "failed" || outcome == "cancelled"
                }) {
                    status = .failed
                } else if stationNodes.contains(where: {
                    guard let phase = $0.objectValue?["phase"]?.stringValue else { return false }
                    return ["dispatched", "executing", "waiting", "repairing", "nudged"].contains(phase)
                }) {
                    status = .running
                } else if stationNodes.allSatisfy({
                    $0.objectValue?["phase"]?.stringValue == "settled"
                        && $0.objectValue?["outcome"]?.stringValue == "ok"
                }) {
                    status = .done
                }
            } else if currentPhase == station {
                status = .running
            }
            nodes.append(WorkflowNodeSummary(
                id: "station-\(index)-\(station)",
                label: station,
                status: status,
                isSubagent: false,
                summary: nil))
        }

        // 子代理实例（actors[]：waiting|running|completed + phaseName）
        let actors: [WorkflowActorSummary] = (dict["actors"]?.arrayValue ?? []).compactMap { actor in
            guard let d = actor.objectValue,
                  let siteId = d["siteId"]?.stringValue,
                  let ordinal = d["ordinal"]?.intValue else { return nil }
            let tasksTotal = d["tasksTotal"]?.intValue
                ?? d["nodesTotal"]?.intValue
                ?? d["stations"]?.intValue
            let tasksSettled = d["tasksSettled"]?.intValue
                ?? d["nodesSettled"]?.intValue
            return WorkflowActorSummary(
                id: "\(siteId)#\(ordinal)",
                name: d["name"]?.stringValue,
                rawStatus: d["status"]?.stringValue ?? "waiting",
                phaseName: d["phaseName"]?.stringValue,
                sessionId: d["sessionId"]?.stringValue ?? d["childSessionId"]?.stringValue,
                tasksTotal: tasksTotal,
                tasksSettled: tasksSettled)
        }

        guard !nodes.isEmpty || !actors.isEmpty else { return nil }

        // 无站/无戳兜底【实证·上游仓 instance-phases.ts phasesOf + workflow-graph
        // withImplicitPhase 同构，2026-10-08 取证】：
        // ① 全程无站（旧 CLI 无 phase() 标记）但有实例 → 合成隐式「工作流」单站承接，
        //    否则实例无处渲染、面板只剩头部；
        // ② 有站且有词汇（任一节点/实例带 phaseName 出生戳）、存在无戳实例（首个标记
        //    前出生，或旧 CLI 不带戳）→ 表头合成「未分组」站承接——无戳 ↔ 无名站是
        //    同一事实的两面。
        let hasVocabulary = actors.contains { $0.phaseName != nil }
            || rawNodes.contains { $0.objectValue?["phaseName"]?.stringValue != nil }
        var finalNodes = nodes
        if finalNodes.isEmpty, !actors.isEmpty {
            finalNodes.append(WorkflowNodeSummary(
                id: "station-implicit",
                label: String(localized: "工作流"),
                status: WorkflowStepStatus.mapRunStatus(rawStatus)))
        } else if hasVocabulary, !finalNodes.isEmpty,
                  actors.contains(where: { $0.phaseName == nil }) {
            let unphased = actors.filter { $0.phaseName == nil }
            let unphasedStatus: WorkflowStepStatus
            if unphased.contains(where: { $0.status == .running }) {
                unphasedStatus = .running
            } else if unphased.contains(where: { $0.status == .failed }) {
                unphasedStatus = .failed
            } else if unphased.allSatisfy({ $0.status == .done }) {
                unphasedStatus = .done
            } else {
                unphasedStatus = .pending
            }
            finalNodes.insert(
                WorkflowNodeSummary(
                    id: WorkflowRunSummary.unphasedStationID,
                    label: String(localized: "未分组"),
                    status: unphasedStatus),
                at: 0)
        }

        // 子代理模型宽容解析（字符串直传；对象形态取 modelId|name|id）
        let subagentModel: String? = {
            switch dict["subagentModel"] {
            case .string(let s): return s
            case .object(let o):
                return o["modelId"]?.stringValue ?? o["name"]?.stringValue ?? o["id"]?.stringValue
            default: return nil
            }
        }()
        // workId：取消/恢复/设置命令的定位键（web 端 resumeWorkflowRun 以 runId 充当
        // workId；run 对象自带 workId 字段时优先）
        let workId = dict["workId"]?.stringValue ?? id
        // 完成卡 join 面三源（2026-10-09 工作流完成卡轮）：
        // tokens = usage.spentTokens；阶段数 = phases 表 → phaseNames → nodes 去重
        // phaseName（与 finalNodes 同序口径，取首源计数）；产物 brief = artifacts 元素的
        // id+bytes+itemCount（workflowRunArtifactSummarySchema 子集宽容读）
        let spentTokens = dict["usage"]?.objectValue?["spentTokens"]?.intValue
        let phasesArray = dict["phases"]?.arrayValue
        let phaseNamesArray = dict["phaseNames"]?.arrayValue
        let phaseCount: Int? = {
            if let phaseNamesArray, !phaseNamesArray.isEmpty {
                var seen: Set<String> = []
                for name in phaseNamesArray {
                    if let n = name.stringValue, !n.isEmpty { seen.insert(n) }
                }
                for phase in phasesArray ?? [] {
                    if let n = phase.objectValue?["name"]?.stringValue, !n.isEmpty { seen.insert(n) }
                }
                return seen.isEmpty ? nil : seen.count
            }
            if let phasesArray, !phasesArray.isEmpty { return phasesArray.count }
            // 节点即阶段站（label=display 阶段名）——去重计数
            let distinct = Set(finalNodes.map(\.label))
            return distinct.isEmpty ? nil : distinct.count
        }()
        let artifactBriefs: [WorkflowArtifactBrief] = (dict["artifacts"]?.arrayValue ?? []).compactMap { item in
            guard let d = item.objectValue, let aid = d["id"]?.stringValue, !aid.isEmpty else { return nil }
            return WorkflowArtifactBrief(id: aid, bytes: d["bytes"]?.intValue, itemCount: d["itemCount"]?.intValue)
        }
        // 3.15.1 留白：holes[]（零条键缺席）；`concurrency.limit` 才是本 run 自己的界，
        // ceiling 是默认并发 D（UI 读数优先 limit）。
        let holes: [WorkflowHoleInfo] = (dict["holes"]?.arrayValue ?? []).compactMap { item in
            guard let d = item.objectValue,
                  let siteId = d["siteId"]?.stringValue,
                  let name = d["name"]?.stringValue, !name.isEmpty else { return nil }
            let ordinal = d["ordinal"]?.intValue ?? 0
            return WorkflowHoleInfo(
                id: "\(siteId)#\(ordinal)",
                name: name,
                state: d["state"]?.stringValue ?? "waiting",
                prompt: d["prompt"]?.stringValue)
        }
        let concurrencyLimit = dict["concurrency"]?.objectValue?["limit"]?.intValue
            ?? dict["maxConcurrency"]?.intValue
        // G25（2026-11-25）：血缘/终态/用量/并发对象形态（上游 workflowRunSchema
        // workflow-runs.ts:419-583【实证·上游仓】；旧桌面缺键 → nil，UI 分支不渲染）
        let cooldownMs = dict["concurrency"]?.objectValue?["cooldownMs"]?.intValue
        return WorkflowRunSummary(
            id: id,
            name: name,
            rawStatus: rawStatus,
            stopReason: dict["stopReason"]?.stringValue,
            resumable: dict["resumable"]?.boolValue ?? false,
            truncated: dict["truncated"]?.boolValue ?? false,
            nodes: finalNodes,
            actors: actors,
            artifactsCount: dict["artifacts"]?.arrayValue?.count ?? 0,
            spentTokens: spentTokens,
            phaseCount: phaseCount,
            artifactBriefs: artifactBriefs,
            pendingQuestionsCount: dict["pendingQuestions"]?.arrayValue?.count ?? 0,
            concurrency: dict["concurrency"]?.intValue
                ?? dict["concurrency"]?.objectValue?["active"]?.intValue,
            concurrencyCeiling: dict["concurrencyCeiling"]?.intValue
                ?? dict["concurrency"]?.objectValue?["ceiling"]?.intValue
                ?? dict["maxConcurrency"]?.intValue,
            concurrencyLimit: concurrencyLimit,
            holes: holes,
            subagentModel: subagentModel,
            cancellable: dict["cancellable"]?.boolValue ?? true,
            workId: workId,
            hasPhaseVocabulary: hasVocabulary,
            startedAt: workflowRunTimestamp(dict, "startedAt"),
            updatedAt: workflowRunTimestamp(dict, "updatedAt"),
            error: dict["error"]?.stringValue,
            resultPreview: dict["resultPreview"]?.stringValue,
            resumedFrom: dict["resumedFrom"]?.stringValue,
            supersededBy: dict["supersededBy"]?.stringValue,
            usageNodesUsed: dict["usage"]?.objectValue?["nodesUsed"]?.intValue,
            concurrencyCap: dict["concurrency"]?.objectValue?["cap"]?.intValue,
            concurrencyCooldownMs: cooldownMs,
            concurrencyCooldownUntil: (cooldownMs ?? 0) > 0
                ? Date().addingTimeInterval(Double(cooldownMs!) / 1000)
                : nil,
            failureCode: dict["failureCode"]?.stringValue)
    }

    // MARK: 会话面板（goal / plan / btw 后台工作 / side 子代理）
    //
    // 数据源：conversation state.{goal,plan,backgroundWorks,subagents} 只读投影
    // （桌面 state patch schema 同键；快照/state.updated 键级替换，applyDelta 统一
    // 广播 panelStateUpdated）。控制面：pauseGoal/resumeGoal/cancelBackgroundWork/
    // resumeWorkflowRun/amendWorkflowRunSettings 全部走 sendConversationCommandV4
    // （web 端 v4-pane 同构造；ReadOnlyGate command 类放行）。

    /// 面板态变更广播（快照 state 与 state.updated 应用点各一处）
    func yieldPanelState(_ conversationID: String) {
        // 一次性面板字段取证（diag.wf.mode 开启时）：goal/plan/works/subagents 原始 JSON
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
           !workflowApiDiagDone.contains("panels:\(conversationID)") {
            workflowApiDiagDone.insert("panels:\(conversationID)")
            let state = snapshotState[conversationID]?.objectValue ?? [:]
            let keys = state.keys.sorted().joined(separator: ",")
            UserDefaults.standard.set(
                "keys=\(keys) goal=\(String(describing: state["goal"]).prefix(300)) plan=\(String(describing: state["plan"]).prefix(300)) works=\(String(describing: state["backgroundWorks"]).prefix(300)) subs=\(String(describing: state["subagents"]).prefix(300))",
                forKey: "diag.state.panels")
        }
        yieldToAll(.panelStateUpdated(conversationID: conversationID))
    }

    func goalSummary(in conversationID: String) async -> RemoteGoalSummary? {
        guard let goal = snapshotState[conversationID]?.objectValue?["goal"] else { return nil }
        if case .null = goal { return nil }
        guard let d = goal.objectValue else { return nil }
        // objective = 上游 main 权威键（goalStateSchema，snapshot.ts:405-410——含
        // targetId/objective/summaryTitle/iterations）；其余为旧桌面宽容形态
        let text = d["objective"]?.stringValue
            ?? d["text"]?.stringValue
            ?? d["description"]?.stringValue
            ?? d["content"]?.stringValue
            ?? d["prompt"]?.stringValue
            ?? d["goal"]?.stringValue
        guard let text, !text.isEmpty else { return nil }
        let status = d["status"]?.stringValue
        let paused = d["paused"]?.boolValue ?? (status == "paused" || status == "pausing")
        return RemoteGoalSummary(text: text, rawStatus: status, isPaused: paused)
    }

    func planPanel(in conversationID: String) async -> PlanPanelSummary? {
        guard let plan = snapshotState[conversationID]?.objectValue?["plan"] else { return nil }
        if case .null = plan { return nil }
        guard let d = plan.objectValue else { return nil }
        // 正文多形态：content/text/markdown/body 直取；items（上游 main 权威键——
        // planStateSchema {items:[{id, content, status: pending|inProgress|completed}],
        // updatedAt}，snapshot.ts:419-446）/entries/steps 数组逐行拼
        var content = d["content"]?.stringValue
            ?? d["text"]?.stringValue
            ?? d["markdown"]?.stringValue
            ?? d["body"]?.stringValue
        // 结构化条目（UI 逐条渲染：字形独立前置槽 → 换行悬挂缩进）；同时保留拼串回退
        let entries = d["items"]?.arrayValue ?? d["entries"]?.arrayValue ?? d["steps"]?.arrayValue ?? []
        let planItems: [PlanItem] = entries.compactMap { e in
            if let o = e.objectValue {
                let title = o["content"]?.stringValue ?? o["title"]?.stringValue
                    ?? o["text"]?.stringValue ?? ""
                // 旧桌面用 completed 布尔：归一到 v4 三态词表
                var word = o["status"]?.stringValue
                if word == nil, o["completed"]?.boolValue == true { word = "completed" }
                return title.isEmpty ? nil : PlanItem(title: title, statusWord: word)
            }
            guard let raw = e.stringValue, !raw.isEmpty else { return nil }
            return PlanItem(title: raw, statusWord: nil)
        }
        if content == nil || content?.isEmpty == true, !planItems.isEmpty {
            content = planItems.map { "\($0.glyph) \($0.title)" }.joined(separator: "\n")
        }
        guard let content, !content.isEmpty else { return nil }
        return PlanPanelSummary(
            title: d["title"]?.stringValue ?? d["name"]?.stringValue,
            content: content,
            rawStatus: d["status"]?.stringValue,
            items: planItems,
            completedCount: planItems.filter { $0.isDone }.count,
            totalCount: planItems.count)
    }

    /// `hookInvocation` 行 → 本轮 Hook 汇总（不新增状态：从已落库的行表**按需派生**）。
    ///
    /// 此前这两类行在投影里被字符串层面直接丢弃（"hookInvocation / timelineMarker 不进
    /// 消息流"），用户无处可看本轮 Hook 执行了什么。行确实不该进消息流（与桌面同口径），
    /// 但数据要能读——与会话面板的 goal/plan/works 同一读法。
    func hookInvocations(in conversationID: String) async -> [HookInvocationInfo] {
        guard let table = rows[conversationID] else { return [] }
        return table.keys.sorted().compactMap { rowId in
            guard let row = table[rowId]?.json.objectValue else { return nil }
            let kind = row["kind"]?.stringValue ?? row["rowKind"]?.stringValue ?? ""
            guard kind == "hookInvocation" else { return nil }
            let executions = (row["executions"]?.arrayValue ?? []).compactMap { item -> HookExecutionInfo? in
                guard let d = item.objectValue, let runId = d["hookRunId"]?.stringValue else { return nil }
                func millis(_ key: String) -> Int? {
                    guard let v = d[key] else { return nil }
                    if let n = v.intValue { return n }
                    if let iso = v.stringValue,
                       let date = RemoteConversationStore.workflowRunTimestamp([key: .string(iso)], key) {
                        return Int(date.timeIntervalSince1970 * 1000)
                    }
                    return nil
                }
                return HookExecutionInfo(
                    hookRunId: runId,
                    hookIndex: d["hookIndex"]?.intValue ?? 0,
                    didExecute: d["didExecute"]?.boolValue ?? false,
                    state: d["state"]?.stringValue ?? "",
                    outcome: d["outcome"]?.stringValue,
                    blockReason: d["blockReason"]?.stringValue,
                    startedAt: millis("startedAt"),
                    endedAt: millis("endedAt"),
                    durationMs: d["durationMs"]?.intValue,
                    displayName: d["displayName"]?.stringValue ?? "",
                    sourceKind: d["sourceKind"]?.stringValue ?? "",
                    pluginName: d["pluginName"]?.stringValue,
                    toolName: d["toolName"]?.stringValue)
            }
            return HookInvocationInfo(
                hookInvocationId: row["hookInvocationId"]?.stringValue ?? "row-\(rowId)",
                hookEventName: row["hookEventName"]?.stringValue ?? "",
                hookCount: row["hookCount"]?.intValue ?? 1,
                state: row["state"]?.stringValue ?? "",
                lane: row["lane"]?.stringValue,
                anchorToolCallId: row["anchorToolCallId"]?.stringValue,
                executions: executions)
        }
    }

    func backgroundWorks(in conversationID: String) async -> [BackgroundWorkSummary] {
        let raw = snapshotState[conversationID]?.objectValue?["backgroundWorks"]
        let array = raw?.arrayValue ?? raw?.objectValue?["works"]?.arrayValue ?? []
        return array.compactMap { item in
            guard let d = item.objectValue else { return nil }
            guard let workId = d["workId"]?.stringValue ?? d["id"]?.stringValue else { return nil }
            let status = d["status"]?.stringValue ?? d["state"]?.stringValue
            return BackgroundWorkSummary(
                workId: workId,
                title: d["title"]?.stringValue ?? d["name"]?.stringValue ?? d["kind"]?.stringValue,
                kind: d["kind"]?.stringValue ?? d["type"]?.stringValue,
                rawStatus: status,
                cancellable: d["cancellable"]?.boolValue ?? (status == "running"),
                resumable: d["resumable"]?.boolValue ?? false,
                runId: d["runId"]?.stringValue,
                sessionId: d["sessionId"]?.stringValue ?? d["childSessionId"]?.stringValue,
                startedAt: Self.workflowRunTimestamp(d, "startedAt"),
                endedAt: Self.workflowRunTimestamp(d, "endedAt"),
                blocked: d["blocked"]?.boolValue ?? false,
                parked: d["parked"]?.boolValue ?? false)
        }
    }

    func subagentSessions(in conversationID: String) async -> [SubagentSessionSummary] {
        let raw = snapshotState[conversationID]?.objectValue?["subagents"]
        // 桌面形态 {running:[...]}（web 端 subagents?.running.map(childSessionId)）；兼容裸数组
        let array = raw?.objectValue?["running"]?.arrayValue
            ?? raw?.objectValue?["all"]?.arrayValue
            ?? raw?.arrayValue ?? []
        return array.compactMap { item in
            guard let d = item.objectValue,
                  let childSessionId = d["childSessionId"]?.stringValue ?? d["sessionId"]?.stringValue
            else { return nil }
            let stop = d["stopControl"]?.objectValue
            return SubagentSessionSummary(
                childSessionId: childSessionId,
                agentId: d["agentId"]?.stringValue,
                agentType: d["subagentType"]?.stringValue
                    ?? d["agentType"]?.stringValue
                    ?? d["type"]?.stringValue,
                name: d["title"]?.stringValue
                    ?? d["name"]?.stringValue
                    ?? d["agentName"]?.stringValue,
                rawStatus: d["status"]?.stringValue ?? "running",
                parked: d["parked"]?.boolValue ?? false,
                stopTaskId: stop?["taskId"]?.stringValue,
                stopExecutionId: stop?["executionId"]?.stringValue)
        }
    }

    /// 停止运行中或等待后台工作的子代理（stopSubagent {taskId, executionId}；command.ts:215-220）
    @discardableResult
    func stopSubagent(_ conversationID: String, taskId: String, executionId: String) async -> JSONValue? {
        guard !taskId.isEmpty, !executionId.isEmpty else { return nil }
        return await sendCommand(
            "stopSubagent", sessionId: conversationID,
            payload: .object([
                "taskId": .string(taskId),
                "executionId": .string(executionId),
            ]))
    }

    /// 目标暂停/继续（pauseGoal / resumeGoal；CAS 类命令必须携带当前 state revision）。
    /// 返回命令回执（nil = 未送达；回执内 status/error 供调用方反馈）
    @discardableResult
    func setGoalPaused(_ paused: Bool, conversationID: String) async -> JSONValue? {
        await sendCASWithRetry(
            paused ? "pauseGoal" : "resumeGoal", sessionId: conversationID,
            payload: .object([:]))
    }

    /// 取消后台工作（cancelBackgroundWork {workId}；workflow run 的 workId 即 runId）
    @discardableResult
    func cancelWork(_ conversationID: String, workId: String) async -> JSONValue? {
        await sendCommand(
            "cancelBackgroundWork", sessionId: conversationID,
            payload: .object(["workId": .string(workId)]))
    }

    /// 恢复工作流运行（resumeWorkflowRun {workId, name?}）
    @discardableResult
    func resumeWorkflowRun(_ conversationID: String, workId: String, name: String?) async -> JSONValue? {
        var payload: [String: JSONValue] = ["workId": .string(workId)]
        if let name, !name.isEmpty { payload["name"] = .string(name) }
        return await sendCommand("resumeWorkflowRun", sessionId: conversationID, payload: .object(payload))
    }

    /// 工作流运行设置（amendWorkflowRunSettings；nil 参数不携带该键，.some(nil) 显式置 null）
    @discardableResult
    func amendWorkflowRunSettings(
        _ conversationID: String, workId: String,
        subagentModel: String??, maxConcurrency: Int??) async -> JSONValue? {
        var payload: [String: JSONValue] = ["workId": .string(workId)]
        if let model = subagentModel {
            payload["subagentModel"] = model.map { .string($0) } ?? .null
        }
        if let limit = maxConcurrency {
            payload["maxConcurrency"] = limit.map { .int($0) } ?? .null
        }
        return await sendCommand("amendWorkflowRunSettings", sessionId: conversationID, payload: .object(payload))
    }

}
