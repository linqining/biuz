import Foundation

extension RemoteConversationStore {

    // MARK: 排队消息（桌面 composer pending 队列；state.queue 投影 + 队列命令面）

    /// 排队队列只读投影（state.queue：{items:[{queueItemId, text, delivery{admitted}}], autoDrain}）
    func queueInfo(in conversationID: String) async -> ConversationQueueInfo? {
        guard let queue = snapshotState[conversationID]?.objectValue?["queue"] else { return nil }
        if case .null = queue { return nil }
        guard let d = queue.objectValue else { return nil }
        let items: [RemoteQueueItem] = (d["items"]?.arrayValue ?? []).compactMap { item in
            guard let o = item.objectValue else { return nil }
            guard let id = o["queueItemId"]?.stringValue
                ?? o["itemId"]?.stringValue
                ?? o["id"]?.stringValue else { return nil }
            let text = o["text"]?.stringValue
                ?? o["inputText"]?.stringValue
                ?? o["newText"]?.stringValue
                ?? ""
            let admitted = o["delivery"]?.objectValue?["admitted"]?.stringValue
            let kind = o["kind"]?.stringValue ?? o["type"]?.stringValue
            let isCompact = kind == "compact"
            let displayText = text.isEmpty && isCompact ? "/compact" : text
            let attachmentNames: [String] = (o["attachments"]?.arrayValue ?? []).compactMap { att in
                let obj = att.objectValue
                return obj?["fileName"]?.stringValue
                    ?? obj?["name"]?.stringValue
                    ?? obj?["filename"]?.stringValue
                    ?? obj?["path"]?.stringValue.map { ($0 as NSString).lastPathComponent }
            }
            // 编辑锁宽容解析（snapshot.ts:220-227 strict：editorId/clientId 必填）
            var editLock: QueueItemEditLock?
            if let lockObj = o["editLock"]?.objectValue,
               let lockEditorId = lockObj["editorId"]?.stringValue,
               let lockClientId = lockObj["clientId"]?.stringValue {
                editLock = QueueItemEditLock(
                    editorId: lockEditorId, clientId: lockClientId,
                    inputOrigin: lockObj["inputOrigin"]?.stringValue)
            }
            return RemoteQueueItem(
                id: id, text: displayText, admitted: admitted,
                isCompact: isCompact, attachmentNames: attachmentNames,
                editLock: editLock)
        }
        guard !items.isEmpty else { return nil }
        return ConversationQueueInfo(
            items: items,
            autoDrain: d["autoDrain"]?.boolValue ?? true,
            pauseReason: d["pauseReason"]?.stringValue)
    }

    /// CAS 命令发送 + stale 一次重试（探针实证 2026-10-06：队列准入/排空会在两条
    /// 命令间推进 revision，回填值落后即 `proto.staleRevision`/status "stale"；
    /// stale 回执自带最新 revisionAtDecision——sendCommand 已回填，原样重发一次即命中）
    /// CAS 命令发送 + stale 收敛自愈（官方 sendHostCasCommandV4 的探测-收敛循环
    /// 镜像）。**前置公共步已内建**（2026-10-07 重构下沉）：revision 缺失先
    /// resync+轮询——此前依赖调用点各自 ensureStateRevision，pauseGoal/retryTurn
    /// 漏接导致冷启动首击必撞本地拒发门（P1③）；commandId 全程不变（A12 幂等：
    /// 上游同 (sessionId, commandId) 重试回放 duplicate，不构成双写）。
    func sendCASWithRetry(
        _ type: String, sessionId: String, payload: JSONValue) async -> JSONValue? {
        // 前置公共步（幂等：revision 在案即返回）
        await ensureStateRevision(sessionId)
        let commandId = UUID().uuidString
        var ack = await sendCommand(
            type, sessionId: sessionId, payload: payload, casRevision: true,
            commandId: commandId)
        guard ack?["status"]?.stringValue == "stale" else { return ack }
        // 原样重发一次（revisionAtDecision 已回填最新 revision——探针实证口径）
        ack = await sendCommand(
            type, sessionId: sessionId, payload: payload, casRevision: true,
            commandId: commandId)
        guard ack?["status"]?.stringValue == "stale" else { return ack }
        // 活跃会话兜底（用户报障 2026-10-07「胶囊切换都不行」：agent 运行中 revision
        // 持续前进，重发窗口内可再次 stale）——强制 resync 取权威 revision 后末次重发
        conversationStateRevisions[sessionId] = nil
        await triggerResync(sessionId)
        await ensureStateRevision(sessionId)
        return await sendCommand(
            type, sessionId: sessionId, payload: payload, casRevision: true,
            commandId: commandId)
    }

    /// CAS 前置公共步：revision 缺失（冷启动刚进会话/快照未带 state）先 resync
    /// 拉带 state 的快照并轮询等待（帧异步，固定 0.9s 曾不够）。探针实证：队列
    /// 命令缺此步时冷启动首击必被拒（"CAS commands require baseRevision and
    /// baseLogEpoch"）——switchModelConfig 同款前置，队列五件统一接入。
    /// 直发 forceFullResync 而非 triggerResync（后者 5s 节流——连续 CAS 场景
    /// ensureStateRevision 会被节流吞成纯等待，revision 永远等不到）；等待中段
    /// 再补发一次（首包快照与 resync 帧竞态的双保险）。
    func ensureStateRevision(_ conversationID: String) async {
        guard conversationStateRevisions[conversationID] == nil else { return }
        if let subId = conversationSubscriptionIds[conversationID] {
            await forceFullResync(conversationID: conversationID, subscriptionId: subId)
        }
        for round in 0..<10 {
            if conversationStateRevisions[conversationID] != nil { break }
            try? await Task.sleep(nanoseconds: 300_000_000)
            if round == 4, conversationStateRevisions[conversationID] == nil,
               let subId = conversationSubscriptionIds[conversationID] {
                await forceFullResync(conversationID: conversationID, subscriptionId: subId)
            }
        }
    }

    /// 队列条目立即发送（CAS 类，携 state revision）
    @discardableResult
    func sendQueuedNow(_ conversationID: String, queueItemId: String) async -> JSONValue? {
        await ensureStateRevision(conversationID)
        return await sendCASWithRetry(
            "sendQueuedNow", sessionId: conversationID,
            payload: .object(["queueItemId": .string(queueItemId)]))
    }

    /// 编辑排队文本（editorId：持有编辑锁时必携——原地替换后同一命令释放锁
    /// 【实证·上游仓 command.ts:289-298, 418-419】：已移出 CAS 词表，避免与队列/控制面
    /// 并发推进 revision 发生无意义冲突，改由 editorId 并发锁保障）。
    @discardableResult
    func editQueueItem(_ conversationID: String, queueItemId: String, newText: String, editorId: String? = nil) async -> JSONValue? {
        var payload: [String: JSONValue] = [
            "queueItemId": .string(queueItemId),
            "newText": .string(newText),
        ]
        if let editorId, !editorId.isEmpty {
            payload["editorId"] = .string(editorId)
        }
        return await sendCommand(
            "editQueueItem", sessionId: conversationID,
            payload: .object(payload))
    }

    // MARK: 划词派生（web handleOpenSelectionSideConversationWithPrompt 同构
    // 【实证·上游仓 SessionPane.tsx:2945-2952 + conversationSelection.ts:31-55】）

    /// 划词引用尾块构造（上游 buildPromptWithConversationSelections 逐字移植）：
    /// 引用对象仅保留 {path?, text, agent?, comment?}（内部身份字段不发送）；
    /// 限额 text≤8000/count≤8/总长≤16000 由调用方把关
    nonisolated static func buildPromptWithConversationSelections(
        visibleContent: String, selections: [(text: String, path: String?)]
    ) -> String {
        guard !selections.isEmpty else { return visibleContent }
        // 引用对象仅保留 {path?, text}（内部身份字段不发送）；Codable 属性序 =
        // 上游 stringify 插入序（path 前 text 后）
        struct SelectionQuote: Encodable {
            var path: String?
            var text: String
        }
        let quotes = selections.map { selection in
            SelectionQuote(
                path: selection.path?.trimmingCharacters(in: .whitespaces).isEmpty == true
                    ? nil : selection.path?.trimmingCharacters(in: .whitespaces),
                text: selection.text)
        }
        guard let jsonData = try? JSONEncoder().encode(quotes),
              let jsonString = String(data: jsonData, encoding: .utf8) else { return visibleContent }
        let block = [
            "# userselect:",
            "```userselect",
            jsonString,
            "```",
        ].joined(separator: "\n")
        return visibleContent.isEmpty ? block : "\(visibleContent)\n\n\(block)"
    }

    /// 新建划词派生会话（createSelectionSideSession【实证·上游仓 command.ts:130-136】：
    /// payload {firstInput:{text, modelSelection?}}，父会话由 envelope.sessionId 指定；
    /// ack.result.sessionId = child 会话 id）。非 CAS 命令，直接下发。
    func createSelectionSideSession(_ conversationID: String, firstInputText: String) async -> String? {
        let ack = await sendCommand(
            "createSelectionSideSession", sessionId: conversationID,
            payload: .object(["firstInput": .object(["text": .string(firstInputText)])]))
        let result = ack?["result"]?.objectValue
        guard result?["type"]?.stringValue == "createSelectionSideSession" else { return nil }
        return result?["sessionId"]?.stringValue
    }

    /// 进入队列项编辑（持锁；CLI 内存权威，冻结期间自动续跑停在该项前【实证·上游仓
    /// command.ts:287 + snapshot.ts:223-236】；非 CAS，直接下发）
    func lockQueueItemEdit(_ conversationID: String, queueItemId: String, editorId: String) async -> JSONValue? {
        await sendCommand(
            "lockQueueItemEdit", sessionId: conversationID,
            payload: .object(["queueItemId": .string(queueItemId), "editorId": .string(editorId)]))
    }

    /// 释放队列项编辑锁（取消编辑 / 解除其他端遗留锁；payload 仅 queueItemId
    /// 【实证·上游仓 command.ts:288】；非 CAS，直接下发）
    func releaseQueueItemEdit(_ conversationID: String, queueItemId: String) async -> JSONValue? {
        await sendCommand(
            "releaseQueueItemEdit", sessionId: conversationID,
            payload: .object(["queueItemId": .string(queueItemId)]))
    }

    /// 队列条目删除（CAS 类）
    @discardableResult
    func deleteQueueItem(_ conversationID: String, queueItemId: String) async -> JSONValue? {
        await ensureStateRevision(conversationID)
        return await sendCASWithRetry(
            "deleteQueueItem", sessionId: conversationID,
            payload: .object(["queueItemId": .string(queueItemId)]))
    }

    /// 队列条目重排（beforeQueueItemId=nil = 移到队尾；CAS 类——置顶报
    /// "CAS commands require baseRevision" 的根因就是漏携）
    @discardableResult
    func reorderQueueItem(_ conversationID: String, queueItemId: String, beforeQueueItemId: String?) async -> JSONValue? {
        await ensureStateRevision(conversationID)
        return await sendCASWithRetry(
            "reorderQueueItem", sessionId: conversationID,
            payload: .object([
                "queueItemId": .string(queueItemId),
                "beforeQueueItemId": beforeQueueItemId.map { .string($0) } ?? .null,
            ]))
    }

    /// 自动排空开关（CAS 类）
    @discardableResult
    func setAutoDrain(_ conversationID: String, enabled: Bool) async -> JSONValue? {
        await ensureStateRevision(conversationID)
        return await sendCASWithRetry(
            "setAutoDrain", sessionId: conversationID,
            payload: .object(["autoDrain": .bool(enabled)]))
    }

    // MARK: v4 命令扩容（发送层；P1/P2 波次 UI 的命令数据源）
    //
    // 边界口径不变：全部「客户端发命令、桌面代执行」（ReadOnlyGate 对 v4 type 仅拦
    // applyFileRewind，本节 type 构造性放行；ReadOnlyGateTests 已断言其中
    // editUserQuery/compact/sendGoalCommand/startSavedWorkflow）。payload 形状除逐条
    // 注明【实证】外均为【宽容】：协议文档 §7.2 只记词表、字段名零取证（桌面端不在线
    // 无法活体补证），键名取仓内最强先例构造——接入 UI 前先探针定形（「实施第一步即探针」口径），禁止把本节键名当唯一真相回写文档。

    /// 协作模式切换（「会话模式」胶囊）。§7.2:414 CAS 权威全集
    /// 成员【移植级】——ensureStateRevision + sendCASWithRetry（新 CAS 命令沿用纪律）。
    /// payload {mode}【实证 web bundle】：`switchCollaborationMode:Ta({mode:La([
    /// \`build\`,\`edit\`,\`plan\`,\`yolo\`])})`——4 档全集（Qme：build=Ask before
    /// changes / edit=Edit automatically / plan=Plan mode / yolo=Full access）；
    /// 键名 mode 同源实证。
    @discardableResult
    func switchCollaborationMode(_ conversationID: String, mode: String) async -> JSONValue? {
        await ensureStateRevision(conversationID)
        return await sendCASWithRetry(
            "switchCollaborationMode", sessionId: conversationID,
            payload: .object(["mode": .string(mode)]))
    }

    /// 投递/跟随模式（投递 Menu：立即/排队/引导）。CAS 权威全集成员。
    /// A-2 修正（web 实证 bundle）：mode 枚举仅 `queue|guide`——「立即」不是
    /// followupMode 值（web 默认 queue，立即语义由 sendText 逐消息
    /// requestedDelivery:"startNow" 承载）。now 档由 ChatViewModel 拦截不下发
    /// （仅本地态持久化），本方法只应收到 queue/guide。
    /// payload {mode}【宽容：键名未取证】。
    @discardableResult
    func setFollowupMode(_ conversationID: String, mode: String) async -> JSONValue? {
        await ensureStateRevision(conversationID)
        return await sendCASWithRetry(
            "setFollowupMode", sessionId: conversationID,
            payload: .object(["mode": .string(mode)]))
    }

    /// 助手消息轻反馈（点赞/点踩反馈行）。row-target + CAS 双类成员
    /// （§7.2:414）。游标照 retryTurn 先例 {target:{rowId, entityId}}；value 三态：
    /// true=赞 / false=踩 / nil=取消（置 null）。A-1 修正（web 实证 bundle）：
    /// feedback 值域 `like|dislike`（可 null）——原 positive/negative 是协议文档
    /// 「未取证」候选被当事实实现，zod invalid_enum_value 全拒。entityId 缺失拒发
    /// （retryTurn 同纪律：行元数据精确游标缺失不得虚构）。
    @discardableResult
    func setAssistantFeedback(
        _ conversationID: String, rowId: Int, entityId: String?, value: Bool?) async -> JSONValue? {
        guard let entityId, !entityId.isEmpty else { return nil }
        await ensureStateRevision(conversationID)
        var payload: [String: JSONValue] = ["target": .object([
            "rowId": .int(rowId),
            "entityId": .string(entityId),
        ])]
        payload["feedback"] = value.map { .string($0 ? "like" : "dislike") } ?? .null
        return await sendCASWithRetry(
            "setAssistantFeedback", sessionId: conversationID, payload: .object(payload))
    }

    /// 编辑用户消息并重发（「编辑重发」sheet；§7.2:404「rewind 后以新文本
    /// 重发，与 retryTurn 同族」——CAS + row-target 双类）。游标 = 消息行 rowId +
    /// 行元数据 entityId（CAS 双字段 baseRevision/baseLogEpoch 由信封层自取，非本 API
    /// 参数）；新文本键名取同族实证先例 editQueueItem 的 newText【宽容：editUserQuery
    /// 本体 payload 未取证，"text" 为备选】。C-2 修正：显式携 workspaceMode:
    /// "preserve"（web 实证 bundle——`preserve|rewind` 枚举、默认 preserve，web 调用
    /// 点恒带该键；rewind 语义入口接入时再切换）。entityId 缺失拒发（retryTurn 同纪律）。
    @discardableResult
    func editUserQuery(
        _ conversationID: String, rowId: Int, entityId: String?, newText: String) async -> JSONValue? {
        guard let entityId, !entityId.isEmpty else { return nil }
        await ensureStateRevision(conversationID)
        return await sendCASWithRetry(
            "editUserQuery", sessionId: conversationID,
            payload: .object([
                "target": .object([
                    "rowId": .int(rowId),
                    "entityId": .string(entityId),
                ]),
                "newText": .string(newText),
                "workspaceMode": .string("preserve"),
            ]))
    }

    /// 压缩上下文（contextMeter 点击确认后下发）。非 CAS 全集成员——
    /// 普通信封直发；payload {}【宽容：早期推测形态，未取证】。
    @discardableResult
    func compact(_ conversationID: String) async -> JSONValue? {
        await sendCommand("compact", sessionId: conversationID, payload: .object([:]))
    }

    /// 挂起交互「稍后处理」（审批卡第三动作）。协议文档 0 记录（仅
    /// web接口对齐盘点报告.md:32/:82 词表提及）；payload {interactionId}【宽容：
    /// 键名照 resolveInteraction 实证先例，命令本体/回执/桌面重提醒行为全部未取证】。
    @discardableResult
    func snoozeInteractionAutoResolution(
        _ conversationID: String, interactionId: String) async -> JSONValue? {
        await sendCommand(
            "snoozeInteractionAutoResolution", sessionId: conversationID,
            payload: .object(["interactionId": .string(interactionId)]))
    }

    /// 目标下发（goal 面板「编辑目标」sheet）。§四口径清理：web CAS 词表
    /// （bundle Jle 15 命令实证）确无 sendGoalCommand——属 input 类，baseRevision
    /// 可选，改普通信封直发（原 ensureStateRevision+sendCASWithRetry 是超集做法）。
    /// payload {text}【宽容：键名取 state.goal 宽容解析键组首位
    /// （goalSummary 同序 text→description→content→prompt→goal），其余为备选】。
    @discardableResult
    func sendGoalCommand(_ conversationID: String, text: String) async -> JSONValue? {
        await sendCommand(
            "sendGoalCommand", sessionId: conversationID,
            payload: .object(["text": .string(text)]))
    }

    /// 启动已保存工作流（「工作流库」行卡「启动」/完成卡「再次运行」）。
    /// 【实证·上游仓 useSavedWorkflowLauncher.ts:159-214 + command.ts:378-387】：
    /// - `conversationID == nil` 时按上游两步式启动：① `createSession` 建空会话
    ///   （`{workspaceId}`, `sessionId: null`, 无 `firstInput`）；② 向该 `createdSessionId`
    ///   发 `startSavedWorkflow`（`{name, scope?, args?}`）；② 失败或被拒时尽力发
    ///   `deleteSession` 回收空会话，避免留下孤儿空会话；② 成功时把 `createdSessionId`
    ///   写回 `sessions` 投影并附入回执 `sessionId`（及 `result.sessionId`）供调用方导航。
    /// - `conversationID != nil` 时直接向指定会话发送 `startSavedWorkflow`。
    @discardableResult
    func startSavedWorkflow(
        _ conversationID: String?, name: String, scope: String? = nil,
        args: [String: JSONValue]?) async -> JSONValue? {
        var payload: [String: JSONValue] = ["name": .string(name)]
        if let scope, !scope.isEmpty {
            payload["scope"] = .string(scope)
        }
        if let args, !args.isEmpty { payload["args"] = .object(args) }
        if let conversationID, !conversationID.isEmpty {
            return await sendCommand(
                "startSavedWorkflow", sessionId: conversationID, payload: .object(payload))
        }
        // ① 先建空会话（上游 useSavedWorkflowLauncher.ts:160-183）
        let wsPath = workspace.path.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !wsPath.isEmpty else {
            return .object([
                "status": .string("rejected"),
                "reasonCode": .string("client.missingWorkspace"),
                "message": .string("当前工作区路径为空，无法创建工作流会话"),
            ])
        }
        let createAck = await sendCommand(
            "createSession", sessionId: nil,
            payload: .object(["workspaceId": .string(wsPath)]),
            timeout: 60)
        guard let createAck else { return nil }
        if CommandAck(createAck).isFailure { return createAck }
        let createdSessionId = createAck["result"]?.objectValue?["sessionId"]?.stringValue
            ?? createAck["result"]?.objectValue?["session"]?.objectValue?["sessionId"]?.stringValue
            ?? createAck["sessionId"]?.stringValue
        guard let createdSessionId, !createdSessionId.isEmpty else {
            return .object([
                "status": .string("rejected"),
                "reasonCode": .string("client.missingSessionId"),
                "message": .string("createSession 回执缺少 sessionId"),
            ])
        }
        // ② 向新会话下发 startSavedWorkflow（上游 useSavedWorkflowLauncher.ts:186-196）
        let startAck = await sendCommand(
            "startSavedWorkflow", sessionId: createdSessionId, payload: .object(payload))
        guard let startAck, !CommandAck(startAck).isFailure else {
            // 启动被拒/未送达：尽力回收刚建的空会话（上游 useSavedWorkflowLauncher.ts:208, 213）
            _ = await sendCommand("deleteSession", sessionId: createdSessionId, payload: .object([:]))
            return startAck
        }
        // 新会话即刻入 sessions 表并附 sessionId 进回执供调用方导航
        var created = SessionSummary(
            sessionId: createdSessionId,
            title: name,
            phase: "running",
            lastActivityAt: Date(),
            lastAssistantPreview: nil)
        created.workspacePath = wsPath
        sessions[createdSessionId] = created
        yieldConversationsReplaced()
        if var dict = startAck.objectValue {
            dict["sessionId"] = .string(createdSessionId)
            if var resultDict = dict["result"]?.objectValue, resultDict["sessionId"] == nil {
                resultDict["sessionId"] = .string(createdSessionId)
                dict["result"] = .object(resultDict)
            }
            return .object(dict)
        }
        return startAck
    }

    /// P-10：拉取已保存工作流清单（`zcode-agent.listSavedWorkflows`）
    func listSavedWorkflows() async -> [SavedWorkflowSummary] {
        guard let connection else { return [] }
        var builder = JSONObjectBuilder()
        builder.set("workspacePath", workspace.path)
        if let identity = workspace.workspaceIdentity, !identity.isEmpty {
            builder.set("workspaceIdentity", identity)
        }
        guard let result = try? await connection.call(
            "zcode-agent", "listSavedWorkflows", .json(.object(builder.fields))) else {
            return []
        }
        let items = result.jsonValue?["workflows"]?.arrayValue
            ?? result.jsonValue?["savedWorkflows"]?.arrayValue
            ?? result.jsonValue?["items"]?.arrayValue
            ?? result.jsonValue?.arrayValue
            ?? []
        return Self.parseSavedWorkflows(items)
    }

    static func parseSavedWorkflows(_ items: [JSONValue]) -> [SavedWorkflowSummary] {
        var seen = Set<String>()
        var output: [SavedWorkflowSummary] = []
        for item in items {
            guard let dict = item.objectValue,
                  let rawName = dict["name"]?.stringValue
                      ?? dict["workflowName"]?.stringValue
                      ?? dict["id"]?.stringValue else { continue }
            let name = rawName.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !name.isEmpty else { continue }
            let scope = dict["scope"]?.stringValue
            let desc = (dict["description"]?.stringValue
                ?? dict["meta"]?.objectValue?["description"]?.stringValue
                ?? dict["path"]?.stringValue
                ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let summary = SavedWorkflowSummary(name: name, description: desc, scope: scope)
            if seen.insert(summary.id).inserted {
                output.append(summary)
            }
        }
        return output
    }

    // MARK: 工作流 run 保存（G25，2026-11-25）
    //
    // web 完成卡「保存/再次运行」读写面【实证·上游仓 zcodeAgentWorkflowParams.ts:53-74 +
    // zcodeAgentService.ts:5789-5818 + zcode-protocol/index.ts:3599-3680】：
    // - 已保存判定 = `findSavedWorkflowForRun`（wire 方法名 = 服务接口名，远控经
    //   zcode-agent 频道按服务方法名透传，同 conversationWorkflowRunsV4 先例）——
    //   params {workspace 信封, runId}；回执 `{entry?{name,scope,path…}, match?, runArgs?}`，
    //   entry 缺席 = 未保存（判定的答案是推导得来的：用户删掉已存档后自动不再算数）。
    // - 保存 = `saveSavedWorkflowFromRun`：**不收脚本只收 runId**（脚本取 journal 里
    //   实际执行的那份）；params {workspace 信封, runId, name, meta:{description,…},
    //   scope?("project"|"global" 缺省 project), overwrite?}；回执 union ok:true
    //   {name,scope,path,overwritten,shadowing?} | ok:false {reason: invalid_name|
    //   run_not_found|script_missing|target_exists|compile_failed|write_error}。
    //   target_exists 仅在用户已见过覆盖警告后带 overwrite:true 重发（覆盖是用户决定，
    //   不是保存副作用）；写面不自动重试（防双写，与 setting.update 同纪律）。

    /// 这次 run 对应的已保存工作流（nil = 未保存或查询失败——失败不挡保存，上游同口径：
    /// 「探测失败不该挡住保存，agent 仍会用 target_exists 给出最终答案」）
    func savedWorkflowForRun(in conversationID: String, runId: String) async -> WorkflowRunSavedRef? {
        guard let connection else { return nil }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        builder.set("runId", runId)
        guard let result = try? await connection.call(
            "zcode-agent", "findSavedWorkflowForRun", .json(.object(builder.fields))) else {
            return nil
        }
        let entry = result.jsonValue?["entry"]?.objectValue
        guard let name = entry?["name"]?.stringValue, !name.isEmpty else { return nil }
        return WorkflowRunSavedRef(name: name, scope: entry?["scope"]?.stringValue ?? "project")
    }

    /// 从 run 保存工作流（完成卡「保存」；name 必填，description 进 meta.description）
    func saveWorkflowRun(
        in conversationID: String, runId: String, name: String, description: String,
        scope: String, overwrite: Bool
    ) async -> WorkflowRunSaveOutcome {
        guard let connection else {
            return .failed(String(localized: "未连接桌面端"))
        }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        builder.set("runId", runId)
        builder.set("name", name)
        builder.set("meta", .object(["description": .string(description)]))
        builder.set("scope", scope)
        if overwrite { builder.set("overwrite", true) }
        guard let result = try? await connection.call(
            "zcode-agent", "saveSavedWorkflowFromRun", .json(.object(builder.fields))) else {
            return .failed(String(localized: "连接中断或超时，请检查桌面端状态"))
        }
        let value = result.jsonValue
        if value?["ok"] == .bool(true) {
            let savedName = value?["name"]?.stringValue ?? name
            let savedScope = value?["scope"]?.stringValue ?? scope
            let overwritten = value?["overwritten"]?.boolValue ?? false
            return .saved(name: savedName, scope: savedScope, overwritten: overwritten)
        }
        let reason = value?["reason"]?.stringValue ?? "unknown"
        if reason == "target_exists" { return .targetExists }
        let detail = value?["detail"]?.stringValue
        return .failed(detail ?? reason)
    }

    // MARK: G27 后台 bash 输出（2026-11-25）
    //
    // 【实证·上游仓 zcodeAgentService.ts:7632-7650】：wire = zcode-agent 频道
    // `backgroundBashOutputV4`，params {sessionId, workId}（strict，无 offset——
    // 全量有界快照式，output ≤8192 字节 + truncated 标记）；回执 union
    // {kind:"output", status, output, truncated, outputPath} |
    // {kind:"unavailable"|"unsupported"|"read_failed", workId, code?}。
    // unsupported（旧桌面无该方法）由 UI 降级隐藏入口。ReadOnlyGate 已放行只读面。

    /// 后台 bash 输出快照（works 面板行「查看输出」数据源；nil = 调用失败）
    func backgroundBashOutput(in conversationID: String, workId: String) async -> BackgroundBashOutputInfo? {
        guard let connection else { return nil }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        builder.set("workId", workId)
        guard let result = try? await connection.call(
            "zcode-agent", "backgroundBashOutputV4", .json(.object(builder.fields))) else {
            return nil
        }
        guard let d = result.jsonValue?.objectValue else { return nil }
        let kind = d["kind"]?.stringValue ?? "read_failed"
        if kind == "output" {
            return BackgroundBashOutputInfo(
                kind: kind,
                status: d["status"]?.stringValue,
                output: d["output"]?.stringValue,
                truncated: d["truncated"]?.boolValue ?? false,
                outputPath: d["outputPath"]?.stringValue,
                code: nil)
        }
        return BackgroundBashOutputInfo(
            kind: kind, status: nil, output: nil, truncated: false,
            outputPath: nil, code: d["code"]?.stringValue)
    }

    // MARK: workspace hook 信任审核（web 对齐 2026-10-06：respond/request/toggle/revoke 四命令）
    //
    // 背景：桌面工作区启用 hooks 时会话挂起 payload.kind='workspaceHookReview' 的
    // pendingInteraction（与 permission 审批卡同卡的姊妹 kind），web 以
    // respondWorkspaceHookReview 应答。四命令均非 CAS（bundle Jle 15 命令词表取证，
    // 均不在集内）——普通信封直发。
    //
    // 应答基座 M8e（bundle function M8e 定义逐字取证【移植·bundle 逆向】）：
    // {sessionId, taskId, runId, remoteSessionId?, workspaceIdentity, bundleDigest,
    //  reviewFlowId, generation, interactionId}——全部来自交互 payload 本身（web 调用
    // 点 `qU(a, o.sessionId, 'respondWorkspaceHookReview', {...M8e(o), decision})`，
    // o 即交互 payload），移动端从缓存 pendingInteractions 原样透传，不臆造字段。

    /// 当前挂起的 workspaceHookReview 交互 payload（M8e 字段族来源；无挂起返回 nil）
    func workspaceHookReviewPayload(_ conversationID: String) -> [String: JSONValue]? {
        guard let interaction = currentPendingInteraction(conversationID, kinds: ["workspaceHookReview"]) else {
            return nil
        }
        return interaction.objectValue?["payload"]?.objectValue ?? interaction.objectValue
    }

    /// M8e 基座 + 附加键。基座严格取 M8e 九键（sessionId/taskId/runId/remoteSessionId/
    /// workspaceIdentity/bundleDigest/reviewFlowId/generation/interactionId）——web
    /// 是 `{...M8e(o), decision}` 构造新对象，**不是整个 payload 透传**；多余键
    /// （kind/summary/reviewItems 等）不携带，防 strict schema 拒收（A-4 同教训）。
    /// sessionId/interactionId 缺席时以会话 id/交互 id 兜底（信封 sessionId 恒在场
    /// 纪律同源）。
    func hookReviewCommandPayload(
        _ conversationID: String, interactionId: String?,
        extra: [String: JSONValue]
    ) -> JSONValue? {
        guard let cached = workspaceHookReviewPayload(conversationID) else { return nil }
        var base: [String: JSONValue] = [:]
        for key in ["sessionId", "taskId", "runId", "remoteSessionId", "workspaceIdentity",
                    "bundleDigest", "reviewFlowId", "generation", "interactionId"] {
            if let value = cached[key], value != .null {
                base[key] = value
            }
        }
        if base["sessionId"] == nil { base["sessionId"] = .string(conversationID) }
        if base["interactionId"] == nil, let interactionId, !interactionId.isEmpty {
            base["interactionId"] = .string(interactionId)
        }
        for (key, value) in extra { base[key] = value }
        return .object(base)
    }

    /// 应答信任审核（web 实证唯一 action：`decision:{action:'trust_selected',
    /// reviewItemIds:[…]}`——reviewItemIds 为所选审核项 id 列表，web 逐项按钮即
    /// 单元素数组；decision 完整枚举 schema Hae 在共享 chunk 未取证，本端只发
    /// trust_selected）。payload 缓存不在场（交互已被桌面撤下/未同步）返回 nil，
    /// 调用方如实提示不虚构成功。非 CAS，普通信封直发。
    @discardableResult
    func respondWorkspaceHookReview(
        _ conversationID: String, reviewItemIds: [String]
    ) async -> JSONValue? {
        guard !reviewItemIds.isEmpty else { return nil }
        let interactionId = workspaceHookReviewPayload(conversationID)?["interactionId"]?.stringValue
        guard let payload = hookReviewCommandPayload(
            conversationID, interactionId: interactionId,
            extra: ["decision": .object([
                "action": .string("trust_selected"),
                "reviewItemIds": .array(reviewItemIds.map { .string($0) }),
            ])]) else { return nil }
        return await sendCommand(
            "respondWorkspaceHookReview", sessionId: conversationID, payload: payload)
    }

    /// 主动请求（重发）信任审核。web 两调用点取证：payload 恒 4 键
    /// `{sessionId, remoteSessionId?, workspaceIdentity, bundleDigest}`（remoteSessionId
    /// 在场才携）；已知 reasonCode：workspace_hooks_interaction_timeout（web 侧 5s
    /// 超时 N8e=5e3）/ workspace_hooks_require_trust_capable_host。digest 来源为
    /// 缓存交互 payload；无 digest 可携返回 nil 由调用方降级（不盲发空 digest）。
    /// schema Nee 在共享 chunk【未取证】。
    @discardableResult
    func requestWorkspaceHookReview(_ conversationID: String) async -> JSONValue? {
        await requestWorkspaceHookReview(
            conversationID, base: workspaceHookReviewPayload(conversationID) ?? [:])
    }

    /// 请求核心：base 为 M8e 字段族来源（挂起交互 payload 或 state.workspaceHookAdmission）
    func requestWorkspaceHookReview(
        _ conversationID: String, base: [String: JSONValue]
    ) async -> JSONValue? {
        var payload: [String: JSONValue] = ["sessionId": .string(conversationID)]
        if let remoteSessionId = base["remoteSessionId"]?.stringValue, !remoteSessionId.isEmpty {
            payload["remoteSessionId"] = .string(remoteSessionId)
        }
        if let identity = base["workspaceIdentity"]?.stringValue, !identity.isEmpty {
            payload["workspaceIdentity"] = .string(identity)
        }
        guard let digest = base["bundleDigest"]?.stringValue, !digest.isEmpty else { return nil }
        payload["bundleDigest"] = .string(digest)
        return await sendCommand(
            "requestWorkspaceHookReview", sessionId: conversationID, payload: .object(payload))
    }

    /// 单条审核项信任开关（schema 取证：`{reviewItemId: string(min1,trim), enabled:
    /// bool}` + M8e 基座【移植·bundle 逆向】）。web bundle 仅 schema 无调用点——
    /// enabled 语义（信任粒度还是启用开关）未取证，UI 面以 respond 实证路径承载，
    /// 本方法暂无 UI 入口（见协议文档条目【宽容】注）。
    @discardableResult
    func toggleWorkspaceHookReviewItem(
        _ conversationID: String, reviewItemId: String, enabled: Bool
    ) async -> JSONValue? {
        guard !reviewItemId.isEmpty else { return nil }
        guard let payload = hookReviewCommandPayload(
            conversationID, interactionId: nil,
            extra: ["reviewItemId": .string(reviewItemId), "enabled": .bool(enabled)]) else {
            return nil
        }
        return await sendCommand(
            "toggleWorkspaceHookReviewItem", sessionId: conversationID, payload: payload)
    }

    /// 撤销已信任 hook 项（schema 取证：union 首臂 `{reviewItemIds: string[](min1)}` +
    /// M8e 基座；第二臂 ite 在共享 chunk形态未取证【宽容】）。写桌面信任账本——
    /// 调用方（UI）必须带确认弹层后才可达。web bundle 仅 schema 无调用点。
    @discardableResult
    func revokeWorkspaceHookTrust(
        _ conversationID: String, reviewItemIds: [String]
    ) async -> JSONValue? {
        guard !reviewItemIds.isEmpty else { return nil }
        guard let payload = hookReviewCommandPayload(
            conversationID, interactionId: nil,
            extra: ["reviewItemIds": .array(reviewItemIds.map { .string($0) })]) else {
            return nil
        }
        return await sendCommand(
            "revokeWorkspaceHookTrust", sessionId: conversationID, payload: payload)
    }

    // MARK: 诊断探针（-ZCodeDiagQueueCASProbe new：PTY 受限期间的活体验证入口）

    /// 队列 CAS 命令链路一次性实证（用户报障「置顶 require baseRevision and
    /// baseLogEpoch」+「新建会话模型思考强度不能选」的修复验证）：
    /// 探针会话（首条指令=极小 no-op 回复，session 需真实存在才能收命令——draft
    /// 被 proto.sessionNotFound 拒，探针实证）内依次 setAutoDrain(false) →
    /// sendText×2（requestedDelivery:"queue" 队列准入，第二条携 modelSelection——
    /// 与 firstInput.modelSelection 同构 schema，验收桌面是否接受该形态）→
    /// reorder 置顶 → edit → delete×2 → setAutoDrain(true) 回原 → deleteTask 清场。
    /// 每步 ack 落 diag.qcas.N 供回读。仅 "new" 目标生效（绝不触碰既有会话）。
    func runQueueCASProbeDiag(target: String) async {
        guard target == "new" else {
            UserDefaults.standard.set("refused: target=\(target) 仅支持 new", forKey: "diag.qcas.0")
            return
        }
        func note(_ n: Int, _ what: String, _ ack: JSONValue?) {
            UserDefaults.standard.set(
                "\(what) ack=\(String(describing: ack).prefix(3000))", forKey: "diag.qcas.\(n)")
            UserDefaults.standard.synchronize()
        }
        // ① 探针会话：带首条指令（极小 no-op，agent 只回 ok；draft 会话 sessionNotFound
        // 收不了任何命令——首轮实证）。直接 sendCommand 并落 raw ack 全文（排查
        // sessionId 提取链路：本地 UUID 兜底会让 sendText sessionNotFound）
        let rawAck = await sendCommand("createSession", sessionId: nil, payload: .object([
            "workspaceId": .string(workspace.path),
            "firstInput": .object(["text": .string(
                "只回复ok，勿执行任何操作——移动端验收探针会话（可删除）")]),
        ]))
        note(0, "createSession raw", rawAck)
        guard let sessionId = rawAck?["result"]?.objectValue?["sessionId"]?.stringValue
            ?? rawAck?["result"]?.objectValue?["session"]?.objectValue?["sessionId"]?.stringValue
            ?? rawAck?["sessionId"]?.stringValue else {
            note(13, "ABORT: createSession ack 无 sessionId 可提取", rawAck)
            return
        }
        _ = await messages(in: sessionId) // 建订阅（快照到位才有 revision）
        // 实证（v4/v5 轮）：全新会话 resync 拉不到 revision（state 随首个 turn 才建），
        // 首条 accepted 命令的 revisionAtDecision 回填才是引导路径（sendCommand 已做）
        // ② sendText 队列准入×2（趁首条 turn 在跑/刚收尾即入队；其二携 modelSelection
        // 验 schema——web Ce 同构）。sendText 非 CAS， accepted 回执回填 revision
        var payload1: [String: JSONValue] = [
            "text": .string("【移动端验收探针】队列链路测试消息一（探针自动清理）"),
            "requestedDelivery": .string("queue"),
        ]
        note(2, "sendText#1 queue", await sendCommand(
            "sendText", sessionId: sessionId, payload: .object(payload1)))
        // ③ 关自动排空（CAS #1；revision 已由上一条回执回填，冷启动引导完成）
        note(3, "setAutoDrain(false)", await setAutoDrain(sessionId, enabled: false))
        var payload2: [String: JSONValue] = [
            "text": .string("【移动端验收探针】队列链路测试消息二（探针自动清理）"),
            "requestedDelivery": .string("queue"),
        ]
        if let selection = await modelSelectionView(), let model = selection.activeModel {
            var selectionPayload: [String: JSONValue] = [
                "providerId": .string(selection.provider(forRowKey: nil, model: model) ?? ""),
                "modelId": .string(model),
            ]
            if let level = selection.activeThoughtLevel, !level.isEmpty {
                selectionPayload["options"] = .object(["reasoningLevel": .string(level)])
            }
            payload2["modelSelection"] = .object(selectionPayload)
        }
        note(4, "sendText#2 queue+modelSelection", await sendCommand(
            "sendText", sessionId: sessionId, payload: .object(payload2)))
        // state delta 异步回流：轮询等两条都进队（最多 ~5s）
        var queueNow: ConversationQueueInfo?
        for _ in 0..<10 {
            try? await Task.sleep(nanoseconds: 500_000_000)
            queueNow = await queueInfo(in: sessionId)
            if queueNow?.items.count ?? 0 >= 2 { break }
        }
        if let queue = queueNow {
            let dump = queue.items.map { "\($0.id.prefix(8)):\(String($0.text.suffix(10)))" }
                .joined(separator: " | ")
            note(5, "queue(items=\(queue.items.count) autoDrain=\(queue.autoDrain)) \(dump)",
                 .object(["ok": .bool(true)]))
        } else {
            note(5, "queue EMPTY", .object(["ok": .bool(false)]))
        }
        // ④ 置顶（用户报障点）：把队尾条目移到队首之前（CAS #2）
        guard let queueBefore = queueNow, queueBefore.items.count >= 2 else {
            note(6, "ABORT: 队列不足两条（queue 准入未生效，后续 CAS 步跳过）",
                 .object(["ok": .bool(false)]))
            return
        }
        let tail = queueBefore.items.last!
        let head = queueBefore.items.first!
        note(6, "reorder 置顶(\(tail.id.prefix(8))→before \(head.id.prefix(8)))",
             await reorderQueueItem(sessionId, queueItemId: tail.id, beforeQueueItemId: head.id))
        try? await Task.sleep(nanoseconds: 1_000_000_000)
        if let after = await queueInfo(in: sessionId) {
            let dump = after.items.map { "\($0.id.prefix(8)):\(String($0.text.suffix(10)))" }
                .joined(separator: " | ")
            note(7, "queue-after(items=\(after.items.count)) \(dump)", .object(["ok": .bool(true)]))
        } else {
            note(7, "queue-after EMPTY", .object(["ok": .bool(false)]))
        }
        // ⑤ 编辑 + 删除（CAS #3/#4）+ 恢复自动排空（CAS #5）
        note(8, "edit(\(head.id.prefix(8)))", await editQueueItem(
            sessionId, queueItemId: head.id,
            newText: "【移动端验收探针】已编辑（探针自动清理）"))
        note(9, "delete#1", await deleteQueueItem(sessionId, queueItemId: head.id))
        note(10, "delete#2", await deleteQueueItem(sessionId, queueItemId: tail.id))
        note(11, "setAutoDrain(true)", await setAutoDrain(sessionId, enabled: true))
        // ⑥ 清场：探针会话从 task index 删除（会话域订阅残留随连接生命周期回收）
        let cleaned = await deleteTask(sessionId)
        note(12, "deleteTask", .object(["ok": .bool(cleaned)]))
    }

    /// stop 命令活体验证探针（-ZCodeDiagStopProbe new；PTY 受限期间无点按路径）：
    /// `stop` 是唯一从未对真实桌面验证过的信封类型（曾由 RemoteTaskStore 自造平铺
    /// 信封，必被拒——修复后走统一 sendCommand）。流程：探针会话（首条指令让 agent
    /// 慢回复以拉长 turn）→ 等 turn 起来（revision 到位）→ stopTurn 下发 stop →
    /// ack 落 diag.stop.N → deleteTask 清场。仅 "new" 目标生效。
    func runStopProbeDiag(target: String) async {
        guard target == "new" else {
            UserDefaults.standard.set("refused: target=\(target) 仅支持 new", forKey: "diag.stop.0")
            return
        }
        func note(_ n: Int, _ what: String, _ ack: JSONValue?) {
            UserDefaults.standard.set(
                "\(what) ack=\(String(describing: ack).prefix(1200))", forKey: "diag.stop.\(n)")
            UserDefaults.standard.synchronize()
        }
        let rawAck = await sendCommand("createSession", sessionId: nil, payload: .object([
            "workspaceId": .string(workspace.path),
            "firstInput": .object(["text": .string(
                "请慢慢数数从1到30，每个数之间间隔约2秒，全部数完后只回复\"done\"——移动端验收探针会话（可删除）")]),
        ]))
        note(0, "createSession", rawAck)
        guard let sessionId = rawAck?["result"]?.objectValue?["sessionId"]?.stringValue else {
            note(3, "ABORT: 无 sessionId", rawAck)
            return
        }
        _ = await messages(in: sessionId)
        // 等 turn 起来：revision 到位（state 随首个 turn 创建）再停，保证停的是活 turn
        var revisionArrived = false
        await ensureStateRevision(sessionId)
        for _ in 0..<20 {
            if conversationStateRevisions[sessionId] != nil { revisionArrived = true; break }
            try? await Task.sleep(nanoseconds: 500_000_000)
        }
        note(1, "revision-ready(\(revisionArrived))",
             .object(["revision": .int(conversationStateRevisions[sessionId] ?? 0)]))
        guard revisionArrived else {
            note(3, "ABORT: turn 未起来（无 revision）", .object(["ok": .bool(false)]))
            return
        }
        try? await Task.sleep(nanoseconds: 3_000_000_000) // 让 turn 确实在跑
        let stopAck = await stopTurn(sessionId: sessionId)
        note(2, "stopTurn", stopAck)
        try? await Task.sleep(nanoseconds: 1_500_000_000)
        let cleaned = await deleteTask(sessionId)
        note(3, "deleteTask", .object(["ok": .bool(cleaned)]))
    }

    /// 探针残留清理（-ZCodeDiagCleanupProbe）：两段式——① listTaskList 标题匹配
    /// 「探针」条目：deleteTask(taskId)（task index 条目）+ deleteSession(sessionId)
    /// （会话本体，web 同款回收命令；只删 task 不删 session 时 sessions-index 仍投影
    /// ——2026-10-06 实证残留根因）；② 既有探针轮已知 sessionId 直删会话本体。
    /// 回执落 diag.cleanup。
    func runCleanupProbeDiag() async {
        func note(_ what: String) {
            UserDefaults.standard.set(what, forKey: "diag.cleanup")
            UserDefaults.standard.synchronize()
        }
        guard let connection else {
            note("ERR no connection")
            return
        }
        // 形状同 RemoteTaskStore.refresh（kind+workspaceScopes+sortBy+limit，缺类被拒）
        var builder = JSONObjectBuilder()
        builder.set("kind", "timeline")
        builder.set("workspaceScopes", .array([.object([
            "workspacePath": .string(workspace.path),
        ])]))
        builder.set("sortBy", "updated")
        builder.set("limit", 200)
        let result = try? await connection.call(
            "zcode-task", "listTaskList", .json(.object(builder.fields)))
        // ① 标题匹配条目：task 条目 + 会话本体都删
        var removed: [String] = []
        var sessionIds: [String] = [
            // ② 既有探针轮已知 sessionId（diag.qcas.0 / diag.stop.0 留痕）
            "sess_00874b4f-b144-4075-a0d3-1b39bd8b5bfa",
            "sess_81a9345e-44bb-4e61-9623-8c9b982d1940",
            "sess_ea37e618-fb66-41b9-bf8c-5baade22593f",
            "sess_31817bda-31a2-44a0-b76a-b9a7321eb0df",
        ]
        if let items = result?.jsonValue?["items"]?.arrayValue {
            for item in items {
                guard let d = item.objectValue else { continue }
                let title = d["title"]?.stringValue ?? ""
                guard title.contains("探针") || title.contains("请慢慢数数") else { continue }
                if let taskId = d["taskId"]?.stringValue {
                    let ok = await deleteTask(taskId)
                    removed.append("task \(taskId.prefix(10)) ok=\(ok)")
                }
                if let sessionId = d["sessionId"]?.stringValue { sessionIds.append(sessionId) }
            }
        }
        // deleteSession：会话本体回收（非 CAS，sessionId 走信封；accepted/noop 均为终态）
        for sessionId in sessionIds {
            let ack = await sendCommand("deleteSession", sessionId: sessionId, payload: .object([:]))
            removed.append("sess \(sessionId.prefix(12)) \(ack?["status"]?.stringValue ?? "nil")"
                + " reason=\(ack?["reasonCode"]?.stringValue ?? "-")"
                + " msg=\(String(describing: ack?["message"]).prefix(160))")
        }
        note("removed=[\(removed.joined(separator: " | "))]")
    }

    /// 主模型/思考强度切换（switchModelConfig {provider, model, thought}；web 端模型选择器
    /// 同构造，CAS 类命令携当前 state revision。thought 缺席传空串（schema K() 必填字符串）；
    /// 成功后 model-selection onDidChange 回流驱动 chips 同步）
    @discardableResult
    func switchModelConfig(
        _ conversationID: String, provider: String, model: String, thought: String?) async -> JSONValue? {
        // CAS 前置：revision 缺失时 resync + 轮询（探针实证的队列同款，公共步ensureStateRevision）
        await ensureStateRevision(conversationID)
        // stale 原样重发一次（sendCASWithRetry，队列五件/模式胶囊同款）——活跃会话
        // state revision 持续前进，单发必撞 proto.staleRevision（diag.wf.control.ui 实证
        // 2026-10-07：ack status=stale reasonCode=proto.staleRevision revisionAtDecision=12119，
        // 用户报障「composer 胶囊切换都不行」= 模型/思考两颗皆此因）
        return await sendCASWithRetry(
            "switchModelConfig", sessionId: conversationID,
            payload: .object([
                "provider": .string(provider),
                "model": .string(model),
                "thought": .string(thought ?? ""),
            ]))
    }

    func triggerResync(_ conversationID: String) async {
        if let last = lastResyncAt[conversationID], Date().timeIntervalSince(last) < 5 {
            return
        }
        lastResyncAt[conversationID] = Date()
        guard let subId = conversationSubscriptionIds[conversationID] else { return }
        await forceFullResync(conversationID: conversationID, subscriptionId: subId)
    }

    // MARK: P2 批次：retryTurn / fork / 分组写面 / RunEvents 重建 / 子代理转录
    //
    // 边界口径（与前批一致）：均为「客户端发命令、桌面代执行」或索引元数据写；
    // 文件直写类维持 ReadOnlyGate 拦截。

    /// G-015：失败 turn 重试——携行元数据精确游标 {rowId, entityId} 下发 retryTurn
    /// （execution 词表成员，ReadOnlyGate command 类放行）。entityId 缺失时调用方
    /// 不渲染入口；此实现再兜一层（不虚构「已重试」）。web vle/yle 双集合成员：
    /// 须携 baseRevision+baseLogEpoch（CAS+row-target 双类），否则桌面拒。
    /// 回执返回供调用方如实反馈（2026-10-07 重构：此前 `_ =` 丢弃——被拒时纯静默）
    @discardableResult
    func retryTurn(_ conversationID: String, rowId: Int, entityId: String?) async -> JSONValue? {
        guard let entityId, !entityId.isEmpty else { return nil }
        var target: [String: JSONValue] = ["rowId": .int(rowId)]
        target["entityId"] = .string(entityId)
        return await sendCASWithRetry(
            "retryTurn",
            sessionId: conversationID,
            payload: .object(["target": .object(target)]))
    }

    /// G-018：会话派生——forkAssistant。B-9 修正（web 实证 bundle）：主路改走
    /// sendConversationCommandV4 命令（payload {target:{rowId, entityId}}，CAS 词表
    /// Jle/Yle 双集成员——web 调用点 fr(`forkAssistant`,{target:e},…,revision,
    /// logEpoch) 恒携 CAS 双字段），回执 result 为判别联合：type=="forkAssistant"
    /// 时 result.sessionId 即新会话 id（type 缺席/不符时 web 不消费，如实返回 nil）。
    /// 行游标取该会话已加载行表中最新的携带 entityId 的行（列表级「派生会话」入口
    /// 无消息上下文；「从某条消息 fork」的显式游标入口待 UI 接入时扩展形参）。
    /// 回退：行表无可用游标（如 draft/未订阅行）时走原 channel RPC
    /// （"zcode-agent","forkAssistant"——文档记实证可用，但与 web 不同面，桌面收紧
    /// 即失效，仅作 v4 无 target 时的兜底）。
    func forkConversation(_ conversationID: String, explicitTarget: (rowId: Int, entityId: String)?) async -> String? {
        let table = rows[conversationID] ?? [:]
        let cursor: (rowId: Int, entityId: String)?
        if let explicitTarget {
            // 显式行游标（UI「从某条消息 fork」入口；注释预告的形参扩展点）
            cursor = explicitTarget
        } else {
            cursor = table.keys.sorted().reversed()
                .compactMap { rowId -> (rowId: Int, entityId: String)? in
                    guard let row = table[rowId]?.json.objectValue,
                          let entityId = row["entityId"]?.stringValue, !entityId.isEmpty else { return nil }
                    return (rowId, entityId)
                }
                .first
        }
        if let cursor {
            await ensureStateRevision(conversationID)
            let ack = await sendCASWithRetry(
                "forkAssistant", sessionId: conversationID,
                payload: .object(["target": .object([
                    "rowId": .int(cursor.rowId),
                    "entityId": .string(cursor.entityId),
                ])]))
            let result = ack?["result"]?.objectValue
            // web 精确口径：result 为判别联合（Xle），type=="forkAssistant" 时
            // sessionId 即新会话 id；type 缺席/不符时 web 不消费——如实返回 nil
            guard result?["type"]?.stringValue == "forkAssistant" else { return nil }
            return result?["sessionId"]?.stringValue
        }
        // 回退：channel RPC（B-9 前实现，payload 为会话定位字段组）
        guard let connection else { return nil }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        guard let result = try? await connection.call(
            "zcode-agent", "forkAssistant", .json(.object(builder.fields))) else {
            return nil
        }
        let value = result.jsonValue
        return value?["result"]?.objectValue?["sessionId"]?.stringValue
            ?? value?["sessionId"]?.stringValue
            ?? value?["result"]?.objectValue?["id"]?.stringValue
    }

    // MARK: 会话分组管理写面（G-017；v1.39 重接上游 task-groups 频道真实 API）。
    // 【实证·上游仓】channels.ts:124 频道名 `task-groups`；移动端 allowlist
    // windowHostAttachmentRpcPolicy.ts:40 在位；服务面 task-groups/index.ts:46-131
    // 五方法 read/save/ungroup/move/admit，参数 strict zod。旧 zcode-task.
    // createTaskGroup/renameTaskGroup/updateTaskGroupColor/deleteTaskGroup/
    // listGroupedTaskViewStructure/applyGroupedTaskViewOrder 六命令在上游源码
    // 零命中（2026-11-07 取证）——旧链恒静默无效，整段撤除。
    // 返回值统一 nil=成功、非 nil=失败原因——写面禁止静默（失败必须回传 UI 如实提示）。

    /// 传输层错误原文（AGENTS §5-12：RPCError 非 LocalizedError，localizedDescription
    /// 会丢服务端 fault message——写面失败一律取 message 原文上屏）
    static func rpcErrorText(_ error: Error) -> String {
        (error as? RPCError)?.message ?? error.localizedDescription
    }

    /// 上游 identity → hostId（remote-workspace-identity.ts:166 镜像）：
    /// 解析不出远程身份 → "local"；解析成功 = identity 去掉尾部 ":/path" 的
    /// authority 段。服务端 taskSchema refine 要求 hostId 与 identity 派生值逐字
    /// 相等（task-groups/index.ts:26-30），不一致整条 move 被
    /// `task-group.host-identity-mismatch` 拒。
    static func taskGroupHostID(identity rawIdentity: String?) -> String {
        guard let rawIdentity, rawIdentity.hasPrefix("remote:") else { return "local" }
        let identity = String(rawIdentity.dropFirst("remote:".count))
        let kinds: [String: (segments: Int, slashTerminatedLast: Bool)] = [
            "ssh": (3, true), "wsl": (1, false), "docker": (1, false), "server": (1, false),
        ]
        guard let kindEnd = identity.firstIndex(of: ":"),
              let spec = kinds[String(identity[..<kindEnd])] else { return "local" }
        var cursor = identity.index(after: kindEnd)
        for i in 0..<spec.segments {
            // ssh 第三段（username）以 ":/" 收口；上游 cursor = next + 1（停在 "/" 上）
            let separator = (spec.slashTerminatedLast && i == spec.segments - 1) ? ":/" : ":"
            guard let range = identity.range(of: separator, range: cursor..<identity.endIndex),
                  range.lowerBound > cursor else { return "local" }
            cursor = identity.index(after: range.lowerBound)
        }
        // wsl 可选 user 段：路径必须以 "/" 开头，否则再消费一段（上游同判）
        if identity.hasPrefix("wsl:"), cursor < identity.endIndex, identity[cursor] != "/" {
            guard let userEnd = identity[cursor...].firstIndex(of: ":"), userEnd > cursor else {
                return "local"
            }
            cursor = identity.index(after: userEnd)
        }
        guard cursor < identity.endIndex, identity[cursor] == "/" else { return "local" }
        var authority = String(identity[..<cursor])
        if authority.hasSuffix(":") { authority.removeLast() }
        return "remote:" + authority
    }

    /// G-017 移入分组（v1.39 task-groups 真实 API）：read 取结构（同名组复用真实
    /// id + 本会话原组作 sourceGroupId）→ 无同名组则 save 建组（回执携规范 id）→
    /// move 单节点搬移（无 anchor = 组首；sourceGroupId 不匹配表示另一客户端已整理，
    /// 桌面回 `task-group.stale-source`，如实失败不自动重试）。
    /// 返回 nil=成功；非 nil=失败原因（UI 如实提示，禁止静默）。
    func moveConversationToGroup(_ conversationID: String, groupName: String) async -> String? {
        guard let connection else { return String(localized: "未连接桌面端") }
        let title = groupName.trimmingCharacters(in: .whitespacesAndNewlines)
        // save schema：title trim().min(1).max(200)（task-groups/index.ts:50-56）
        guard !title.isEmpty, title.count <= 200 else {
            return String(localized: "分组名称需为 1–200 个字符")
        }
        // ① 当前结构（组定位 + 会话原组；read 无参、不写数据）
        let structure: DesktopTaskGrouping
        do {
            let result = try await connection.call("task-groups", "read", .undefined)
            guard let parsed = RemoteTaskStore.parseGroupedTaskView(result.jsonValue) else {
                return String(localized: "桌面分组结构不可读，未移动（\(groupName)）")
            }
            structure = parsed
        } catch {
            return String(localized: "获取桌面分组结构失败（\(Self.rpcErrorText(error))）")
        }
        // ② 目标组：同名（title 精确相等）复用；不存在则 save 建组
        let targetGroupID: String
        if let existing = structure.groups.first(where: { $0.name == title }) {
            targetGroupID = existing.id
        } else {
            do {
                targetGroupID = try await saveTaskGroup(title: title)
            } catch {
                return String(localized: "创建分组失败（\(Self.rpcErrorText(error))）")
            }
        }
        // ③ 原组（members 里本会话所在组；不在任何组 = 顶层 null）
        let sourceGroupID = structure.groups.first { $0.taskIDs.contains(conversationID) }?.id
        // ④ 任务引用须与桌面任务事实逐字一致（hostId 由 identity 派生；
        //    task-groups/index.ts:18-30 + 服务端 resolveTasks 校验）
        let target = workspaceTarget(for: conversationID, overridePath: nil)
        var taskEntry: [String: JSONValue] = [
            "hostId": .string(Self.taskGroupHostID(identity: target.identity)),
            "workspacePath": .string(target.path),
            "taskId": .string(conversationID),
        ]
        if let identity = target.identity, !identity.isEmpty {
            taskEntry["workspaceIdentity"] = .string(identity)
        }
        var builder = JSONObjectBuilder()
        builder.set("node", .object(["type": .string("task"), "task": .object(taskEntry)]))
        builder.set("sourceGroupId", sourceGroupID.map { JSONValue.string($0) } ?? .null)
        builder.set("groupId", .string(targetGroupID))
        do {
            _ = try await connection.call("task-groups", "move", .json(.object(builder.fields)))
            return nil
        } catch {
            return String(localized: "移入分组失败（\(Self.rpcErrorText(error))）")
        }
    }

    /// task-groups.save 建组（input {title}，回执即 TaskGroup {id,title,…}）
    func saveTaskGroup(title: String) async throws -> String {
        guard let connection else {
            throw RPCError(message: String(localized: "未连接桌面端"), name: "NotConnected")
        }
        var builder = JSONObjectBuilder()
        builder.set("title", title)
        let result = try await connection.call(
            "task-groups", "save", .json(.object(builder.fields)))
        let value = result.jsonValue
        let groupId = value?["id"]?.stringValue
            ?? value?["result"]?.objectValue?["id"]?.stringValue
        guard let groupId, !groupId.isEmpty else {
            throw RPCError(message: String(localized: "建组回执缺 id"), name: "MalformedResult")
        }
        return groupId
    }

    /// 显式新建空分组（save {title}；title trim 1–200；返回 nil=成功、非 nil=失败原因）
    func createTaskGroup(title: String) async -> String? {
        guard connection != nil else { return String(localized: "未连接桌面端") }
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 200 else {
            return String(localized: "分组名称需为 1–200 个字符")
        }
        do {
            _ = try await saveTaskGroup(title: trimmed)
            return nil
        } catch {
            return String(localized: "创建分组失败（\(Self.rpcErrorText(error))）")
        }
    }

    /// 重命名分组（save {id,title}；title trim 1–200）
    func renameTaskGroup(groupId: String, title: String) async -> String? {
        guard let connection else { return String(localized: "未连接桌面端") }
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.count <= 200 else {
            return String(localized: "分组名称需为 1–200 个字符")
        }
        var builder = JSONObjectBuilder()
        builder.set("id", groupId)
        builder.set("title", trimmed)
        do {
            _ = try await connection.call("task-groups", "save", .json(.object(builder.fields)))
            return nil
        } catch {
            return String(localized: "重命名分组失败（\(Self.rpcErrorText(error))）")
        }
    }

    /// G36 组置顶排序（move 组节点形态；2026-11-25 wire 取证【实证·上游仓
    /// task-groups/index.ts:31-34 nodeSchema 判别联合 + repository.ts:189-202 moveInside】：
    /// ① group 节点 `{type:"group", groupId}` strict 合法；② 组只能在**顶层**重排——
    /// `input.groupId || !hasGroup → invalid-group`，故 groupId 恒 null；③ sourceGroupId
    /// 对组节点恒 null（parent(null)===null 需相等）；④ **无 anchor 时 index=0 = 置顶**
    /// （destination.splice(0,0,node)）。失败如实透出（stale-source/invalid-group 词表）。
    func pinTaskGroupToTop(groupId: String) async -> String? {
        guard let connection else { return String(localized: "未连接桌面端") }
        var builder = JSONObjectBuilder()
        builder.set(
            "node",
            .object(["type": .string("group"), "groupId": .string(groupId)]))
        builder.set("sourceGroupId", .null)
        builder.set("groupId", .null)
        do {
            _ = try await connection.call("task-groups", "move", .json(.object(builder.fields)))
            return nil
        } catch {
            return String(localized: "置顶失败（\(Self.rpcErrorText(error))）")
        }
    }

    /// G36 组排序「上移一位」（move 组节点 + anchor 形态【实证·上游仓 repository.ts
    /// :199-202——destination.findIndex(anchor) → splice(index+0,0,node) 即插到 anchor
    /// 之前；anchor = task-groups.read `order` 数组中目标组的前一个 {type:"group",key}】）。
    /// 首组无上移语义（index 已 0）。
    func moveTaskGroupUp(groupId: String, beforeGroupKey: String) async -> String? {
        guard let connection else { return String(localized: "未连接桌面端") }
        var builder = JSONObjectBuilder()
        builder.set(
            "node",
            .object(["type": .string("group"), "groupId": .string(groupId)]))
        builder.set("sourceGroupId", .null)
        builder.set("groupId", .null)
        builder.set(
            "anchor",
            .object([
                // 【实证·上游仓 task-groups/index.ts:31-34】nodeSchema.group 为 .strict()，字段名是 groupId 非 key
                "node": .object(["type": .string("group"), "groupId": .string(beforeGroupKey)]),
                "side": .string("before"),
            ]))
        do {
            _ = try await connection.call("task-groups", "move", .json(.object(builder.fields)))
            return nil
        } catch {
            return String(localized: "上移失败（\(Self.rpcErrorText(error))）")
        }
    }

    /// 分组颜色（save {id,color}；色值域 7 档，与上游 zod enum 逐字同表）
    func updateTaskGroupColor(groupId: String, color: String) async -> String? {
        guard let connection else { return String(localized: "未连接桌面端") }
        let palette: Set<String> = ["gray", "red", "orange", "yellow", "green", "blue", "purple"]
        guard palette.contains(color) else {
            return String(localized: "分组颜色不支持（\(color)）")
        }
        var builder = JSONObjectBuilder()
        builder.set("id", groupId)
        builder.set("color", color)
        do {
            _ = try await connection.call("task-groups", "save", .json(.object(builder.fields)))
            return nil
        } catch {
            return String(localized: "更新分组颜色失败（\(Self.rpcErrorText(error))）")
        }
    }

    /// 解散分组（ungroup 参数为裸 groupId 字符串；桌面把组内任务原位提升到顶层，
    /// 幂等——组不存在也成功。语义是「取消分组」而非仅删空组）
    func deleteTaskGroup(groupId: String) async -> String? {
        guard let connection else { return String(localized: "未连接桌面端") }
        do {
            _ = try await connection.call("task-groups", "ungroup", .json(.string(groupId)))
            return nil
        } catch {
            return String(localized: "取消分组失败（\(Self.rpcErrorText(error))）")
        }
    }

    /// G-019 通路 C：历史 run 事件分页重建（实时表为空时兜底）——
    /// conversationWorkflowRunEventsV4（journal-backed）宽容拉 ≤2 页，按 type 名重建
    /// 阶段链（phase-entered/phase-* 事件的 phase 名首现序）与 actor 概要，事件计数入面板。
    /// 分页形状对齐上游（2026-10-08 回归审核轮 §11.1#8，transport.ts:599-628）：
    /// 请求 strict {sessionId, runId, afterSequence?, limit≤500}、回执 {events[], hasMore}
    /// ——此前发 cursor 读 nextCursor 均为臆造键，恒截断在第一页。
    func rebuildWorkflowRunFromEvents(_ conversationID: String, runId: String) async -> WorkflowRunSummary? {
        guard let connection else { return nil }
        var events: [JSONValue] = []
        var afterSequence: Int?
        for _ in 0..<2 {
            var builder = JSONObjectBuilder()
            applySessionTarget(&builder, sessionID: conversationID)
            builder.set("runId", runId)
            builder.set("limit", 500)
            if let afterSequence {
                builder.set("afterSequence", .int(afterSequence))
            }
            guard let result = try? await connection.call(
                "zcode-agent", "conversationWorkflowRunEventsV4", .json(.object(builder.fields))) else {
                break
            }
            let page = result.jsonValue?["events"]?.arrayValue
                ?? result.jsonValue?["result"]?.objectValue?["events"]?.arrayValue
                ?? []
            events.append(contentsOf: page)
            // 下一页游标 = 末条事件 sequence（上游无 nextCursor 键）
            let hasMore = result.jsonValue?["hasMore"]?.boolValue
                ?? result.jsonValue?["result"]?.objectValue?["hasMore"]?.boolValue
                ?? false
            if !hasMore || page.isEmpty { break }
            afterSequence = page.last?.objectValue?["sequence"]?.intValue
            if afterSequence == nil { break }
        }
        guard !events.isEmpty else { return nil }

        var stationNames: [String] = []
        var actors: [WorkflowActorSummary] = []
        var rawStatus: String?
        var stopReason: String?
        for event in events {
            guard let d = event.objectValue,
                  let type = d["type"]?.stringValue ?? d["kind"]?.stringValue else { continue }
            let payload = d["payload"]?.objectValue ?? d["data"]?.objectValue ?? [:]
            switch true {
            case type.contains("phase"):
                if let name = payload["phase"]?.stringValue ?? payload["phaseName"]?.stringValue,
                   !stationNames.contains(name) {
                    stationNames.append(name)
                }
            case type.contains("actor"):
                if let siteId = payload["siteId"]?.stringValue,
                   let ordinal = payload["ordinal"]?.intValue,
                   !actors.contains(where: { $0.id == "\(siteId)#\(ordinal)" }) {
                    actors.append(WorkflowActorSummary(
                        id: "\(siteId)#\(ordinal)",
                        name: payload["name"]?.stringValue,
                        rawStatus: payload["status"]?.stringValue ?? "waiting",
                        phaseName: payload["phaseName"]?.stringValue ?? payload["phase"]?.stringValue,
                        sessionId: payload["sessionId"]?.stringValue ?? payload["childSessionId"]?.stringValue,
                        tasksTotal: nil,
                        tasksSettled: nil))
                }
            case type.contains("run-settled"), type.contains("settled"):
                rawStatus = payload["status"]?.stringValue ?? rawStatus
                stopReason = payload["stopReason"]?.stringValue ?? stopReason
            default:
                break
            }
        }
        guard !stationNames.isEmpty || !actors.isEmpty else { return nil }
        let nodes = stationNames.enumerated().map { index, name in
            WorkflowNodeSummary(id: "event-station-\(index)-\(name)", label: name, status: .done)
        }
        return WorkflowRunSummary(
            id: runId,
            name: String(localized: "工作流"),
            rawStatus: rawStatus ?? "completed",
            stopReason: stopReason,
            resumable: false,
            truncated: true,
            nodes: nodes,
            actors: actors,
            artifactsCount: 0,
            pendingQuestionsCount: 0,
            concurrency: nil,
            concurrencyCeiling: nil,
            subagentModel: nil,
            cancellable: false)
    }

    /// G-021：子代理只读转录——按 actor.sessionId 拉一页 rowsRange（无新协议，纯只读）。
    /// 行映射与主会话 rebuildMessages 同构（2026-10-08 用户报障「子代理转录只有工具名
    /// 没有具体信息」：toolCall 行完整映射为可展开工具卡（命令/输出/增删行数，共用
    /// toolCallRowMessage）、reasoning 行映射为思考折叠块、userInput/assistantText
    /// 原文进气泡/正文；无游标 = 桌面回最新一页，主会话 loadHistory 同语义）。
    func actorTranscript(sessionId: String, limit: Int) async -> [ChatMessage] {
        guard let connection else { return [] }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: sessionId)
        builder.set("limit", max(1, min(limit, 200)))
        guard let result = try? await connection.call(
            "zcode-agent", "conversationRowsRangeV4", .json(.object(builder.fields))),
            let rows = result.jsonValue?["rows"]?.arrayValue ?? result.jsonValue?.arrayValue else {
            return []
        }
        var messages: [ChatMessage] = []
        for (index, row) in rows.enumerated() {
            guard let d = row.objectValue else { continue }
            let rowId = d["rowId"]?.intValue ?? index
            let id = "transcript-\(sessionId)-\(rowId)"
            switch d["kind"]?.stringValue ?? "" {
            case "userInput":
                let text = d["text"]?.stringValue ?? ""
                guard !text.isEmpty else { break }
                messages.append(ChatMessage(
                    id: id, role: .user, text: text, timestamp: Date(),
                    attachments: Self.extractAttachmentRefs(d)))
            case "assistantText":
                let text = d["text"]?.stringValue ?? ""
                guard !text.isEmpty else { break }
                messages.append(ChatMessage(id: id, role: .agent, text: text, timestamp: Date()))
            case "reasoning":
                // 历史快照一次性到达，无流式时序：固定 done 态（UI 退化为字数摘要）
                let text = d["text"]?.stringValue ?? ""
                guard !text.isEmpty else { break }
                messages.append(ChatMessage(
                    id: id, role: .agent, text: "", status: .done, timestamp: Date(),
                    thinking: ThinkingContent(text: text, state: .done, startedAt: nil, duration: nil)))
            case "toolCall":
                // 只读转录不带重试游标（includeRetryCursor: false → 无「重试」死入口）
                messages.append(Self.toolCallRowMessage(
                    d, rowId: rowId, id: id, includeRetryCursor: false))
            case "subagent":
                messages.append(ChatMessage(
                    id: id, role: .agent,
                    text: String(localized: "🤖 子智能体 · \(d["subagentType"]?.stringValue ?? "")：\(d["summaryText"]?.stringValue ?? "")"),
                    timestamp: Date()))
            case "artifact":
                let name = d["displayName"]?.stringValue
                    ?? d["name"]?.stringValue ?? String(localized: "产物")
                let type = d["artifactType"]?.stringValue
                    ?? d["type"]?.stringValue ?? "file"
                messages.append(ChatMessage(
                    id: id, role: .agent,
                    text: String(localized: "📦 产物 · \(name)（\(type)）"),
                    timestamp: Date(),
                    attachments: Self.extractAttachmentRefs(d)))
            default:
                break // turnHeader / hookInvocation / timelineMarker 不进转录流（主会话同口径）
            }
        }
        return messages
    }

    // MARK: 轮维度文件变更明细（conversationFileChangesV4）

    /// 按 turnHeader 行游标拉取单轮文件改动列表（`conversationFileChangesV4`）。
    /// 失败向上抛出真实 RPC 拒因（UI 层透传错误信息，不吞错）。
    func turnFileChanges(
        in sessionID: String,
        targetRowId: Int,
        targetEntityId: String
    ) async throws -> [TurnFileChangeItem] {
        guard let connection, !sessionID.isEmpty, !targetEntityId.isEmpty else { return [] }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: sessionID)
        builder.set("target", .object([
            "rowId": .int(targetRowId),
            "entityId": .string(targetEntityId),
        ]))
        let base = conversationBaseWatermark(for: sessionID)
        builder.set("baseRevision", base.revision)
        builder.set("baseLogEpoch", base.logEpoch)
        let result = try await connection.call(
            "zcode-agent", "conversationFileChangesV4", .json(.object(builder.fields)))
        guard let dict = result.jsonValue?.objectValue else {
            throw RPCError(message: String(localized: "conversationFileChangesV4 回执非对象"), name: "badReply")
        }
        return (dict["items"]?.arrayValue ?? []).compactMap { item in
            guard let d = item.objectValue,
                  let path = d["path"]?.stringValue, !path.isEmpty else { return nil }
            let diffLines = Self.parseTurnPatches(d["patches"]?.arrayValue ?? [], path: path)
            return TurnFileChangeItem(
                path: path,
                additions: d["additions"]?.intValue ?? 0,
                deletions: d["deletions"]?.intValue ?? 0,
                patches: diffLines)
        }
    }

    private static func parseTurnPatches(_ patches: [JSONValue], path: String) -> [DiffLine] {
        var result: [DiffLine] = []
        var lineIdx = 0
        for patchVal in patches {
            guard let hunk = patchVal.objectValue else { continue }
            var oldNum = hunk["oldStart"]?.intValue ?? 1
            let oldLines = hunk["oldLines"]?.intValue ?? 0
            var newNum = hunk["newStart"]?.intValue ?? 1
            let newLines = hunk["newLines"]?.intValue ?? 0
            result.append(DiffLine(
                id: "\(path)-hunk-\(lineIdx)",
                kind: .hunk,
                oldNumber: nil,
                newNumber: nil,
                text: "@@ -\(oldNum),\(oldLines) +\(newNum),\(newLines) @@"))
            lineIdx += 1
            for rawVal in hunk["lines"]?.arrayValue ?? [] {
                guard let raw = rawVal.stringValue else { continue }
                if raw.hasPrefix("+") {
                    result.append(DiffLine(
                        id: "\(path)-\(lineIdx)", kind: .add,
                        oldNumber: nil, newNumber: newNum, text: String(raw.dropFirst())))
                    newNum += 1
                } else if raw.hasPrefix("-") {
                    result.append(DiffLine(
                        id: "\(path)-\(lineIdx)", kind: .del,
                        oldNumber: oldNum, newNumber: nil, text: String(raw.dropFirst())))
                    oldNum += 1
                } else {
                    let body = raw.hasPrefix(" ") ? String(raw.dropFirst()) : raw
                    result.append(DiffLine(
                        id: "\(path)-\(lineIdx)", kind: .ctx,
                        oldNumber: oldNum, newNumber: newNum, text: body))
                    oldNum += 1
                    newNum += 1
                }
                lineIdx += 1
            }
        }
        return result
    }

}
