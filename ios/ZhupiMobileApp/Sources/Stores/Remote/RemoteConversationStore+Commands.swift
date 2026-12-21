import Foundation

extension RemoteConversationStore {

    // MARK: 命令面（v3 纠偏口径：客户端发命令、桌面代执行）

    /// sendConversationCommandV4 信封构造：web 端精确形态优先——
    /// {workspacePath, workspaceIdentity?, envelope:{commandId, clientId, type, payload,
    /// issuedAt(epoch ms), revision?}}（bundle: sendConversationCommandV4({...workspace, envelope: t})）。
    /// 实证：envelope.clientId 必须等于连接握手注册值（否则 fault.command.clientMismatch）、
    /// issuedAt 必须 epoch 毫秒数（否则 proto.invalidPayload）、平铺形态服务端直接 TypeError、
    /// CAS 类命令（pauseGoal/switchModelConfig 等）必须携带当前 state revision（否则
    /// "CAS command require base revision"）。平铺形态仅作旧版本兜底重试。
    /// 任务元数据写（setPinned/renameTask/markUnread/clearUnread/deleteTask）的
    /// 归属寻址：web 语义为行自带 workspace——目标会话 workspacePath 优先，未知
    /// 回退连接 workspace（§12-6 收口：跨工作区行的置顶/改名/未读此前落错区被拒）
    func rowWorkspacePath(_ conversationID: String) -> String {
        sessions[conversationID]?.workspacePath.flatMap { $0.isEmpty ? nil : $0 }
            ?? workspace.path
    }

    /// 会话归属 workspace 只读解析（跨 Store 复用——RemoteFileStore 的会话域
    /// 方法按归属寻址，§11.3：conversationFileChangesV4 此前缺 workspace 信封，
    /// 跨工作区会话 getReadOnlyClient 按 undefined 键不命中任何活跃 workspace）
    func conversationWorkspaceTarget(for sessionID: String) -> (path: String, identity: String?) {
        workspaceTarget(for: sessionID, overridePath: nil)
    }

    /// 会话当前 revision/logEpoch 水位（fileChanges 的 base 数据源——web 用当前
    /// 水位而非恒 0；无订阅水位时回退 0/"0" 旧语义）
    func conversationBaseWatermark(for sessionID: String) -> (revision: Int, logEpoch: String) {
        (conversationStateRevisions[sessionID] ?? 0,
         conversationWatermarks[sessionID]?.logEpoch ?? "0")
    }

    /// 会话最近一次 turn 的行游标 `{rowId, entityId}`（供 `conversationFileChangesV4`
    /// 遵循 strict `target: conversationRowTargetSchema`）。优先取 `state.latestFileChanges`
    /// 的目标游标，缺席时回溯已加载行中的最近一条带 `entityId` 的 `turnHeader`（次选任意带
    /// `entityId` 的最后一行）。
    func conversationLatestTurnTarget(for sessionID: String) -> (rowId: Int, entityId: String)? {
        if let latest = snapshotState[sessionID]?.objectValue?["latestFileChanges"]?.objectValue,
           let rowId = latest["rowId"]?.intValue,
           let entityId = latest["entityId"]?.stringValue, !entityId.isEmpty {
            return (rowId, entityId)
        }
        guard let table = rows[sessionID] else { return nil }
        let descending = table.keys.sorted().reversed()
        for rowId in descending {
            guard let d = table[rowId]?.json.objectValue,
                  d["kind"]?.stringValue == "turnHeader",
                  let entityId = d["entityId"]?.stringValue, !entityId.isEmpty else { continue }
            return (rowId, entityId)
        }
        return nil
    }

    /// zcode-task 行级写的统一寻址（2026-10-08 回归审核轮 §11.2/§11.3）：path 与
    /// identity 都取**行归属工作区**——setArchived 既有口径（:2209-2217）抽公共；
    /// 此前 setPinned/renameTask/setTaskUnread 只带行归属 path 不带归属 identity，
    /// deleteTask 更是行 path + 连接区 identity 混搭——identity 在场即压倒 path
    /// （resolveWorkspaceKey = identity || path，taskIndexRepo.ts:169-171），跨区
    /// 行在 identity 型工作区上写落错区或被拒。
    func taskWriteTarget(_ conversationID: String) -> (path: String, identity: String?) {
        let path = sessions[conversationID]?.workspacePath.flatMap { $0.isEmpty ? nil : $0 }
            ?? archivedTaskWorkspaces[conversationID]?.path
            ?? workspace.path
        let identity = archivedTaskWorkspaces[conversationID]?.identity
            ?? bootstrapWorkspaces.first { $0.path == path }?.workspaceIdentity
        return (path, (identity?.isEmpty == true) ? nil : identity)
    }

    /// 写命令的 workspace 寻址目标：目标会话自带 workspacePath 优先（跨工作区会话
    /// 写必须带会话自己的 workspace——web workspaceConnectionRegistry 同构）；
    /// override（createSession 的目标 workspace）次之；归属未知回退连接 workspace。
    /// identity 解析顺序：归属=连接 workspace 时用连接身份；否则查 server-info
    /// 工作区清单；解析不出则不携键（web scope 转换器口径）。
    func workspaceTarget(for sessionId: String?, overridePath: String?) -> (path: String, identity: String?) {
        let rowPath = sessionId.flatMap { sessions[$0]?.workspacePath }
            .flatMap { $0.isEmpty ? nil : $0 }
        let path = overridePath ?? rowPath ?? workspace.path
        let identity: String?
        if path == workspace.path {
            identity = workspace.workspaceIdentity
        } else {
            identity = allWorkspaces.first { $0.path == path }?.workspaceIdentity
        }
        return (path, identity)
    }

    func sendCommand(
        _ type: String, sessionId: String?, payload: JSONValue,
        casRevision: Bool = false, workspacePathOverride: String? = nil,
        commandId: String? = nil, timeout: TimeInterval = 30
    ) async -> JSONValue? {
        guard let connection else { return nil }
        // CAS 类命令携当前 state 定位：baseRevision（state.revision）+
        // baseLogEpoch（订阅水位——桌面校验两者必须同时在场，缺一必拒）
        var cas: (revision: Int, logEpoch: String)?
        if casRevision {
            cas = conversationStateRevisions[sessionId ?? ""].flatMap { revision in
                conversationWatermarks[sessionId ?? ""]?.logEpoch
                    .map { (revision: revision, logEpoch: $0) }
            }
        }
        // 信封单点构造（官方 commandFactory.ts:51-70 镜像）：构造即校验（payload
        // strip 规范化 + 可信字段黑名单 + CAS 词表门 + 信封 schema 复核）。本方法是
        // 全仓唯一合法的 sendConversationCommandV4 构造点（AGENTS §5-2）。workspace
        // 信封按目标会话归属寻址（v1.16 实证：此前恒带连接 workspace，跨工作区写全
        // 被桌面拒）；identity 缺席不携键（web scope 转换器同构）
        let target = workspaceTarget(for: sessionId, overridePath: workspacePathOverride)
        let request = ConversationCommandRequest(
            type: type,
            sessionId: sessionId,
            payload: payload,
            casRevision: cas,
            workspacePath: target.path,
            workspaceIdentity: target.identity,
            commandId: commandId ?? UUID().uuidString)
        let built: ConversationCommandFactory.Built
        switch ConversationCommandFactory.build(
            request,
            clientId: connection.registeredClientId,
            issuedAt: Int(Date().timeIntervalSince1970 * 1000)
        ) {
        case .failure(let rejection):
            // 本地拒发（client.casRevisionUnavailable / client.schemaViolation）：
            // 合成拒收回执走调用方既有失败呈现（假成功禁令 §5-12），不空耗注定
            // 被拒或违规的写。schemaViolation 落 diag 供取证（复用 diag.cmd.shape 键）
            if rejection.reasonCode == "client.schemaViolation" {
                UserDefaults.standard.set(
                    "\(type): \(rejection.message)", forKey: "diag.cmd.shape")
            }
            return rejection.syntheticAck
        case .success(let value):
            built = value
        }
        do {
            let ack = try await connection.call(
                "zcode-agent", "sendConversationCommandV4", .json(built.outer), timeout: timeout)
            if let json = ack.jsonValue {
                // 回执 revisionAtDecision 回填为最新 state revision（CAS 后续命令用）
                if let sessionId, let decided = json["revisionAtDecision"]?.intValue, decided > 0 {
                    conversationStateRevisions[sessionId] = decided
                }
                if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                    UserDefaults.standard.set(
                        "type=\(type) ok warnings=\(built.warnings.prefix(2).joined(separator: " | "))",
                        forKey: "diag.cmd.shape")
                }
            }
            _lastCommandErrorText = ""
            return ack.jsonValue
        } catch {
            // 「平铺形态兜底」已移除（2026-10-07 重构）：兜底用新 commandId 重发违反
            // A12 幂等纪律（首次若实际执行仅回执丢失 = 双写）；嵌套形态自 v1.20 起
            // 为多轮探针实证唯一主路（队列 CAS/stop/createSession 全 accepted）
            // 写失败错误原文落地（§5-12：RPCError.message 服务端 fault 原文，禁静默
            // 吞成 nil——此前 createSession 失败只见「创建请求未送达」，真实拒因丢失）
            _lastCommandErrorText = (error as? RPCError)?.message
                ?? String(describing: error).prefix(300).description
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set(
                    "type=\(type) envErr=\(String(describing: error).prefix(300))",
                    forKey: "diag.cmd.err")
                UserDefaults.standard.synchronize()
            }
            return nil
        }
    }

    /// 发送消息：sendText 信封真实下发（桌面端 agent 开跑）+ 本地乐观回显。
    /// 服务端 userInput 行抵达（同文本）后经 rebuildMessages 去重，避免双气泡；
    /// 回显按「发送时已知行数」锚点插入保持时间序（服务端不回推用户行时也不乱序）；
    /// 下发失败（连接断开/边界拦截）撤销回显，如实反馈未送达。
    func send(_ text: String, in conversationID: String) async -> Bool {
        await sendWithAttachments(
            text, attachments: [], requestedDelivery: nil, modelSelection: nil,
            in: conversationID)
    }



    /// 最近一次命令的传输层错误原文（RPCError.message / 异常描述）。
    /// 反馈/重发这类「点了没反应」的动作需要它——此前只落 `diag.cmd.err`（且仅
    /// diag 模式下），UI 只能给一句笼统的「命令未送达」（2026-11-25 用户报
    /// 「会话里的点赞点击没反应」，真机 diag 实证 ack=nil 而原文被吞）。
    func lastCommandErrorText() async -> String? {
        let text = _lastCommandErrorText.trimmingCharacters(in: .whitespacesAndNewlines)
        return text.isEmpty ? nil : text
    }

    func sendRejectionText(in conversationID: String) async -> String? {
        sendRejections[conversationID]
    }

    /// sendText 回执判定【实证·上游仓 command.ts commandAckSchema】：status ∈
    /// accepted|rejected|stale|duplicate|noop|failed。经 CommandAck 统一解析
    /// （六态词表 + reasonCode/message——message 兼容普通 fault 文本与 zod issue
    /// 数组两形态；旧桌面缺 status 字段按成功，不破坏现有可用路径）。
    /// 返回 nil = 送达；非 nil = 拒因文案。
    nonisolated static func sendTextRejectionText(_ ack: JSONValue?) -> String? {
        guard ack?.objectValue != nil else {
            // §11.2：回执缺席 = 连接断开**或超时**——超时时桌面可能已受理（上游靠
            // pendingCommandRegistry 先记账再对账区分；移动端无该机制，如实提示
            // 歧义，防止用户在假阴性下重发造成双开 turn）
            return String(localized: "消息未送达 · 连接中断或超时（超时时桌面可能仍在处理，重发前建议先确认会话列表，避免重复发送）")
        }
        return CommandAck(ack).failureText
    }

    /// 携附件发送（P1-1）：attachments 非空时 sendText payload 附加 `attachments`
    /// 对象数组。B-1（web 对齐）：元素键 `{ref, fileName, mime, bytes}`——bundle 三处
    /// 独立构造同形（上传收口/粘贴/选择器路径）、sendText schema
    /// `attachments: ta(Do).optional()`【移植·bundle 逆向】；首击回执待真机探针。
    /// ack 非 nil 时回执可查；未送达撤销乐观回显 + send 返回 false 如实反馈。
    /// requestedDelivery（P1-2 投递模式联动）：非空时随 sendText payload 下发——
    /// "queue" 形态已探针活体验证（runQueueCASProbeDiag），"guide" 属 sendText
    /// 三路 admission 词表【移植 session-flow.ts】；nil/空串不携带键。A-2 修正：
    /// now 档由调用方恒携 "startNow"（web delivery 枚举【实证】），不再保守缺省。
    /// modelSelection（P0 修复 2026-10-07）：新建会话 draft 路径的会话前选择随首条
    /// sendText 下发【实证·上游仓 command.ts sendText schema modelSelection 可选、
    /// 迁移注释明说第一方发送端显式携带；形状同 firstInput.modelSelection】。
    func sendWithAttachments(
        _ text: String, attachments: [OutgoingAttachment], requestedDelivery: String?,
        modelSelection: NewSessionModelSelection?,
        in conversationID: String) async -> Bool {
        await performSend(
            text, attachments: attachments, requestedDelivery: requestedDelivery,
            modelSelection: modelSelection,
            heldQueueDisposition: nil, expectedHeldQueueItemIds: nil,
            in: conversationID)
    }

    /// held 态确认重发（§11.2）：disposition ∈ clearQueueAndSend|keepQueueAndSend
    /// + expectedHeldQueueItemIds（CLI 在执行 clear/keep 前校验集合一致——
    /// command.ts:78-95；stale 拒绝 guard.heldQueueConfirmationStale 同链再确认）
    @discardableResult
    func sendHeldConfirmed(
        _ text: String, attachments: [OutgoingAttachment],
        disposition: String, expectedHeldQueueItemIds: [String],
        requestedDelivery: String?, modelSelection: NewSessionModelSelection?,
        in conversationID: String) async -> Bool {
        await performSend(
            text, attachments: attachments, requestedDelivery: requestedDelivery,
            modelSelection: modelSelection,
            heldQueueDisposition: disposition,
            expectedHeldQueueItemIds: expectedHeldQueueItemIds,
            in: conversationID)
    }

    /// 最近一次发送是否卡在 held 确认（确认弹层数据源；成功重发/新发送即清）
    func heldQueueConfirmationPending(in conversationID: String) async -> Bool {
        heldQueuePending[conversationID] == true
    }

    /// 当前挂起队列条目 id 集（快照 state.queue.items[].queueItemId）
    func queueHeldItemIds(in conversationID: String) async -> [String] {
        let items = snapshotState[conversationID]?.objectValue?["queue"]?
            .objectValue?["items"]?.arrayValue ?? []
        return items.compactMap {
            $0.objectValue?["queueItemId"]?.stringValue
                ?? $0.objectValue?["itemId"]?.stringValue
                ?? $0.objectValue?["id"]?.stringValue }
    }

    func performSend(
        _ text: String, attachments: [OutgoingAttachment], requestedDelivery: String?,
        modelSelection: NewSessionModelSelection?,
        heldQueueDisposition: String?, expectedHeldQueueItemIds: [String]?,
        in conversationID: String) async -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || !attachments.isEmpty else { return false }
        let echoID = "local-send-\(UUID().uuidString)"
        // 信封 commandId 前置生成并登记到回显条目（A12 幂等：重发不变）——服务端
        // userInput 行 sourceCommandId 即它，精确消费回显的依据
        let commandId = UUID().uuidString
        let anchor = rows[conversationID]?.count ?? 0
        pendingLocalSends[conversationID, default: [:]][echoID] =
            (text: trimmed, anchor: anchor, commandId: commandId)
        let echo = ChatMessage(id: echoID, role: .user, text: trimmed, timestamp: Date())
        messages[conversationID, default: []].append(echo)
        // 订阅方实收基线同步记账（2026-10-09 用户报障「刚发消息两条、重进一条」残留根因：
        // 直发 append 不更新 lastYieldedMessages，后续 rebuild 差分以**不含回显**的陈旧
        // previous 比对——[A,B]→[A,B,服务端行] 成「纯尾部新增」只发 append，ViewModel
        // 里的回显永不撤除 → 双气泡；重进后全量重投影才收敛。凡绕过 yieldMessageEvents
        // 直发事件，基线必须同步，否则下一次差分必然误判）
        lastYieldedMessages[conversationID, default: []].append(echo)
        yieldToAll(.messageAppended(conversationID: conversationID, message: echo))
        var payload: [String: JSONValue] = ["text": .string(trimmed)]
        if let requestedDelivery, !requestedDelivery.isEmpty {
            payload["requestedDelivery"] = .string(requestedDelivery)
        }
        if let selection = modelSelection {
            // 形同 firstInput.modelSelection（web U7e）：档位缺席时整个 options 略去
            var selectionPayload: [String: JSONValue] = [
                "providerId": .string(selection.providerId),
                "modelId": .string(selection.modelId),
            ]
            if !selection.reasoningLevel.isEmpty {
                selectionPayload["options"] = .object(
                    ["reasoningLevel": .string(selection.reasoningLevel)])
            }
            payload["modelSelection"] = .object(selectionPayload)
        }
        if !attachments.isEmpty {
            // B-1：元素键 {ref, fileName, mime, bytes}（web wire 同形）
            payload["attachments"] = .array(attachments.map { att in
                .object([
                    "ref": .string(att.ref),
                    "fileName": .string(att.fileName),
                    "mime": .string(att.mime),
                    "bytes": .int(att.bytes),
                ])
            })
        }
        // held 确认重发载荷（§11.2：仅确认路径携带——常规发送不携）
        if let heldQueueDisposition, !heldQueueDisposition.isEmpty {
            payload["heldQueueDisposition"] = .string(heldQueueDisposition)
        }
        if let expectedHeldQueueItemIds, !expectedHeldQueueItemIds.isEmpty {
            payload["expectedHeldQueueItemIds"] = .array(
                expectedHeldQueueItemIds.map { .string($0) })
        }
        let ack = await sendCommand(
            "sendText", sessionId: conversationID, payload: .object(payload), commandId: commandId)
        if let rejection = Self.sendTextRejectionText(ack) {
            // 未送达（连接断开/桌面拒收）：撤销乐观回显（在途表同步清除），下次重试
            // 不产生重影；拒因在案供 UI 错误行据实呈现（写面禁假成功 §5.12——
            // rejected 回执此前被当作「任务已发送」，用户侧表现为「发了没有回复」）
            pendingLocalSends[conversationID]?.removeValue(forKey: echoID)
            messages[conversationID]?.removeAll { $0.id == echoID }
            yieldReplacedSyncingBaseline(conversationID)
            sendRejections[conversationID] = rejection
            // held 态识别（§11.2，服务端 session-flow.ts:41-45 + web SessionPane.tsx
            // :2886-2887）：缺 disposition / 确认过期（队列在确认窗口内变化）→
            // 标记待确认，UI 弹「清空/保留并发送」；其余失败不标记
            let reason = CommandAck(ack).reasonCode
            heldQueuePending[conversationID] =
                reason == "heldQueueDispositionRequired"
                || reason == "guard.heldQueueConfirmationStale"
            return false
        }
        sendRejections[conversationID] = nil
        heldQueuePending[conversationID] = nil
        // 首条消息发出后桌面端会生成标题（title_source=generated）——登记兜底刷新窗口
        registerMetaRefreshIfNeeded(conversationID)
        // 投影 watchdog（P0-2，官方 expectAcceptedInputProjection 同构：
        // conversationProjectionStore.ts:1247-1274 sendText ACK 后 2s 投影静默 →
        // requestRecovery）：sendText 被桌面接受但 2s 后行表仍无该会话的行
        // （ userInput 行/快照/增量任一未达——真机 sess_e8677b05 帧 workspace 错位
        // 的兜底出口），主动 same-sub 全量 resync 拉一次。幂等：行已增长即放弃。
        scheduleProjectionWatchdog(
            conversationID: conversationID, anchorRows: anchor + 1, commandId: commandId)
        return true
    }

    /// sendText 投影 watchdog：2s 后行数未越过锚点（服务端 userInput 行未达/快照
    /// 未重放）→ 强制全量 resync 一次。行在 watchdog 窗口内正常到达则无事发生。
    /// 队列感知（2026-10-08 回归审核轮 §11.2，官方 conversationProjectionStore.ts:78-88
    /// 同构）：命中锚定 commandId 的 queue 条目（sourceCommandId）也算收口——
    /// requestedDelivery=queue / 桌面 followupMode=queue 的投递不产生行，
    /// 此前每条排队消息都误触发一次全量 resync。
    func scheduleProjectionWatchdog(
        conversationID: String, anchorRows: Int, commandId: String
    ) {
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            guard let self else { return }
            guard (await self.rows[conversationID]?.count ?? 0) < anchorRows else { return }
            let queued = await self.snapshotState[conversationID]?.objectValue?["queue"]?
                .objectValue?["items"]?.arrayValue ?? []
            if queued.contains(where: {
                $0.objectValue?["sourceCommandId"]?.stringValue == commandId }) {
                return
            }
            guard let subId = await self.conversationSubscriptionIds[conversationID] else { return }
            UserDefaults.standard.set(
                "sendText accepted 后 2s 投影静默（anchor=\(anchorRows) rows=\(await self.rows[conversationID]?.count ?? -1)）→ resync",
                forKey: "diag.watchdog.\(conversationID.prefix(14))")
            await self.forceFullResync(conversationID: conversationID, subscriptionId: subId)
        }
    }

    // MARK: 发送后元数据兜底刷新（标题/预览；2026-10-08 报障「新会话标题不回填」）

    /// 仅占位标题（"新会话"/空串）登记——桌面自动命名只发生在这类会话上；
    /// 用户命名/已回填标题的会话不值得周期拉取
    func registerMetaRefreshIfNeeded(_ conversationID: String) {
        let currentTitle = sessions[conversationID]?.title ?? ""
        let placeholder = String(localized: "新会话")
        guard currentTitle.isEmpty || currentTitle == placeholder else { return }
        let now = Date()
        metaRefreshDeadline[conversationID] = now.addingTimeInterval(600)
        metaRefreshNextTry[conversationID] = now.addingTimeInterval(15)
    }

    /// conversations() 前置调用：到期会话单区 listSessions 拉一次，字段级回填
    /// 标题/预览/活跃时间（只改 sessions 既有行，不新增行——新增行归
    /// sessions-index/bootstrap 通道）。目标会话标题落定即注销；30s 重试至窗口过期。
    func refreshDueSessionMeta() async {
        guard connection != nil, !metaRefreshNextTry.isEmpty else { return }
        let now = Date()
        // 值拷贝快照遍历（循环内会改原表——Swift 字典迭代期变更即崩）
        let dueSnapshot = metaRefreshNextTry
        for (conversationID, nextTry) in dueSnapshot {
            guard now >= nextTry else { continue }
            if now > (metaRefreshDeadline[conversationID] ?? .distantPast) {
                metaRefreshNextTry.removeValue(forKey: conversationID)
                metaRefreshDeadline.removeValue(forKey: conversationID)
                continue
            }
            metaRefreshNextTry[conversationID] = now.addingTimeInterval(30)
            let path = sessions[conversationID]?.workspacePath ?? workspace.path
            do {
                var builder = JSONObjectBuilder()
                builder.set("workspacePath", path)
                let result = try await connection?.call(
                    "zcode-agent", "listSessions", .json(.object(builder.fields)))
                let items = result?.jsonValue?.arrayValue
                    ?? result?.jsonValue?["sessions"]?.arrayValue
                    ?? []
                var targetTitleFilled = false
                for item in items {
                    guard let summary = SessionSummary.parse(item),
                          var existing = sessions[summary.sessionId] else { continue }
                    if localTitleOverrides[summary.sessionId] == nil,
                       !summary.title.isEmpty, summary.title != existing.title {
                        existing.title = summary.title
                        if summary.sessionId == conversationID {
                            targetTitleFilled = true
                        }
                    }
                    if let preview = summary.lastAssistantPreview, !preview.isEmpty,
                       preview != existing.lastAssistantPreview {
                        existing.lastAssistantPreview = preview
                    }
                    if let at = summary.lastActivityAt,
                       existing.lastActivityAt == nil || at > (existing.lastActivityAt ?? .distantPast) {
                        existing.lastActivityAt = at
                    }
                    if let status = summary.taskStatus {
                        existing.taskStatus = status
                    }
                    sessions[summary.sessionId] = existing
                }
                if targetTitleFilled {
                    metaRefreshNextTry.removeValue(forKey: conversationID)
                    metaRefreshDeadline.removeValue(forKey: conversationID)
                }
            } catch {
                // 到期未拉到：30s 后本方法再试；窗口（10min）过期静默放弃
            }
        }
    }

    /// 停止当前 turn（任务页「停止」入口；RemoteTaskStore 委托至此）。
    /// 统一信封纪律——此前自造平铺信封（clientId 硬编码 + ISO issuedAt + 缺 workspace
    /// 信封）被桌面端拒绝（协议文档 §7.1 反面教材，已修）。
    /// §四口径清理：去掉多余的 reason:"user-requested"（web schema 非 strict 曾被
    /// strip 后 accepted，探针实证无害——现按 web 同形收敛为空 payload）。
    @discardableResult
    /// 停止当前 turn。expectedForegroundExecutionId 竞态保护（2026-10-08 回归审核轮
    /// §11.3，command.ts:144-147【实证·上游仓】）：来自 state.control.activeWorks——
    /// CLI 用它拒绝「会误杀后续无关执行的迟到 Stop」（当前 turn 恰收尾、队列下一
    /// turn 已启动的窗口）。best-effort：投影缺席则不带（旧桌面/无 activeWorks 均旧
    /// 语义，不带不破坏）。
    func stopTurn(sessionId: String) async -> JSONValue? {
        var payload: [String: JSONValue] = [:]
        let activeWorks = snapshotState[sessionId]?.objectValue?["control"]?
            .objectValue?["activeWorks"]?.arrayValue ?? []
        if let execId = activeWorks.compactMap({
                $0.objectValue?["foregroundExecutionId"]?.stringValue }).first, !execId.isEmpty {
            payload["expectedForegroundExecutionId"] = .string(execId)
        }
        return await sendCommand("stop", sessionId: sessionId, payload: .object(payload))
    }

    /// 提问应答：解析最新 userInput/elicitation 类挂起交互 → resolveInteraction
    /// （interactionId + answer 对象）。A-3 修正：answer 恒为对象——提问族
    /// `{freeText}`（web 实证 bundle：answer schema {optionId?, freeText?, action?,
    /// content?}，裸字符串被 zod expected object 拒）；无挂起交互则静默（无对象可应答）。
    func answerQuestion(_ reply: String, in conversationID: String, questionID: String) async {
        let trimmed = reply.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard let interaction = currentPendingInteraction(conversationID, kinds: ["userInput", "elicitation", "question"]) else {
            return
        }
        guard let interactionId = Self.interactionId(of: interaction) else { return }
        await resolveInteractionRaw(
            conversationID, interactionId: interactionId, answer: .object(["freeText": .string(trimmed)]))
    }

    /// 新建会话（去重入口）：同 (标题, 目录, 执行端, 模型选择) 的并发创建合并为
    /// 一次 createSession 下发、共享同一结果（用户报障 2026-10-08「相同请求没有
    /// 做去重拦截」——超时等待窗内重复点按「开始任务」曾产生多份桌面会话，A12
    /// 防双写）。真实流程在 performCreateConversation；请求完成后即出去重窗
    /// （完成后再次提交 = 用户有意的重试，不拦）。
    func createConversation(title: String, directory: String, executor: ExecutorKind,
                            modelSelection: NewSessionModelSelection? = nil) async -> Conversation {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedDirectory = directory.trimmingCharacters(in: .whitespacesAndNewlines)
        let dedupKey = [trimmed, trimmedDirectory, executor.rawValue,
                        modelSelection?.providerId ?? "",
                        modelSelection?.modelId ?? "",
                        modelSelection?.reasoningLevel ?? ""].joined(separator: "\u{1F}")
        if let existing = inFlightCreates[dedupKey] {
            return await existing.value
        }
        let empty = Conversation(id: "", title: trimmed.isEmpty ? String(localized: "新会话") : trimmed,
                                 summary: "", directory: directory, updatedAt: Date())
        let task = Task<Conversation, Never> { [weak self] in
            guard let self else { return empty }
            let conversation = await self.performCreateConversation(
                title: title, directory: directory, executor: executor,
                modelSelection: modelSelection)
            await self.clearInFlightCreate(dedupKey)
            return conversation
        }
        inFlightCreates[dedupKey] = task
        return await task.value
    }

    func clearInFlightCreate(_ key: String) {
        inFlightCreates[key] = nil
    }


    /// 新建会话实体流程：标题/首条指令非空时以 createSession+firstInput 一次下发（桌面端
    /// 立即开跑首条 turn，边界内允许）；为空时保持 draft 空会话 + 转正写。
    /// modelSelection 非空时随 firstInput.modelSelection 下发（会话前模型选择，
    /// 字段形同 web：{providerId, modelId, options:{reasoningLevel}}）。
    /// 失败如实上抛（返回空 id Conversation + lastCreateFailureText 原文）——
    /// 此前 sessionId 取不到时兜底 `UUID()` 假成功（用户报障「创建之后再电脑端
    /// 看不到」：桌面端 zod 拒收后移动端凭空造了个本地会话），已废除。
    func performCreateConversation(title: String, directory: String, executor: ExecutorKind,
                                           modelSelection: NewSessionModelSelection? = nil) async -> Conversation {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        // 项 2：directory 参数承载项目层选择（项目胶囊）→ createSession workspaceId；
        // 未绑定（空）时回退连接时装配的 workspace（既有口径不变）
        let trimmedDirectory = directory.trimmingCharacters(in: .whitespacesAndNewlines)
        var payload: [String: JSONValue] = [
            "workspaceId": .string(trimmedDirectory.isEmpty ? workspace.path : trimmedDirectory)
        ]
        if !trimmed.isEmpty {
            var firstInput: [String: JSONValue] = ["text": .string(trimmed)]
            if let selection = modelSelection {
                // 形同 web U7e：档位缺席时整个 options 略去（不send空串）
                var selectionPayload: [String: JSONValue] = [
                    "providerId": .string(selection.providerId),
                    "modelId": .string(selection.modelId)
                ]
                if !selection.reasoningLevel.isEmpty {
                    selectionPayload["options"] = .object([
                        "reasoningLevel": .string(selection.reasoningLevel)
                    ])
                }
                firstInput["modelSelection"] = .object(selectionPayload)
            }
            payload["firstInput"] = .object(firstInput)
        }
        guard connection != nil else {
            _lastCreateFailureText = String(localized: "未连接桌面端")
            return Conversation(id: "", title: trimmed.isEmpty ? String(localized: "新会话") : trimmed,
                                summary: "", directory: directory, updatedAt: Date())
        }
        let ack = await sendCommand(
            "createSession", sessionId: nil, payload: .object(payload),
            // 信封 workspacePath 与 workspaceId 同源（web 同构：create 在目标 workspace
            // 里建）——此前恒带连接 workspace，远控上下文绑在其他 workspace 时
            // createSession 被拒（真机报障「新建会话不行/建后找不到」）
            workspacePathOverride: trimmedDirectory.isEmpty ? nil : trimmedDirectory,
            // 创建为重命令（桌面端携 firstInput 立即开跑首条 turn）：30s 缺省预算在
            // 桌面繁忙/中继高延迟下超时（真机报障 2026-10-08「创建超时失败」）→ 60s
            // 专项预算（§9.1.4 历史拉取同族治理）。**不做超时自动重发**（写命令，
            // 回执丢失场景重发有双创建风险——如实失败 + 去重拦截 + 列表自然对账）
            timeout: 60)
        let sessionId = ack?["result"]?.objectValue?["sessionId"]?.stringValue
            ?? ack?["sessionId"]?.stringValue
        guard let sessionId, !sessionId.isEmpty else {
            // createSession 被拒/未送达：如实失败（上游 schema strict——firstInput
            // 载荷任一键不合形即整条拒收，如 providerId 空串 min(1)）。拒因原文上屏
            // （§5-12）：ack==nil = 传输层失败（最近一次 RPCError 原文）；ack 在场 =
            // 服务端六态回执（CommandAck.failureText 组装 reasonCode+message）
            if let ack {
                _lastCreateFailureText = CommandAck(ack).failureText
                    ?? String(localized: "桌面端回执缺少 sessionId（创建被拒，请检查模型选择后重试）")
            } else {
                let transport = await lastCommandErrorText().trimmingCharacters(in: .whitespacesAndNewlines)
                if transport.contains("超时") {
                    // 超时专属口径：请求可能已在桌面端落地（回执未归）——指引查列表，
                    // 不纵容连续重试（配合在途去重，重试语义 = 用户有意为之）
                    _lastCreateFailureText = String(localized: "创建请求超时 · 桌面端可能仍在处理，可稍后在会话列表查看，请勿连续重试")
                } else {
                    _lastCreateFailureText = transport.isEmpty
                        ? String(localized: "创建请求未送达 · 连接中断或桌面端拒收")
                        : String(localized: "创建请求未送达 · \(transport)")
                }
            }
            return Conversation(id: "", title: trimmed.isEmpty ? String(localized: "新会话") : trimmed,
                                summary: "", directory: directory, updatedAt: Date())
        }
        _lastCreateFailureText = ""
        _lastCommandErrorText = ""
        // 新会话即刻入 sessions 表（标题/归属/时间与创建参数同源）——否则列表一重载
        // （conversations() 走 sessions 投影）新建行就消失，直到桌面 sessions-index
        // 推送才回来（真机报障「新建会话后找不到」）
        var created = SessionSummary(
            sessionId: sessionId,
            title: trimmed.isEmpty ? String(localized: "新会话") : trimmed,
            phase: trimmed.isEmpty ? "draft" : "running",
            lastActivityAt: Date(),
            lastAssistantPreview: nil)
        created.workspacePath = trimmedDirectory.isEmpty ? workspace.path : trimmedDirectory
        sessions[sessionId] = created
        if trimmed.isEmpty {
            // draft 空会话：promote 转正写 task index，重启后不丢
            await promoteDeferredDraftSession(sessionId: sessionId)
        }
        let conversation = Conversation(
            id: sessionId, title: trimmed.isEmpty ? String(localized: "新会话") : trimmed,
            summary: trimmed.isEmpty ? String(localized: "空会话 · 可在输入框发起首条任务") : String(localized: "已发送首条指令 · 桌面端执行中"),
            directory: directory, updatedAt: Date(),
            isRunning: !trimmed.isEmpty)
        yieldToAll(.conversationUpdated(conversation))
        yieldConversationsReplaced()
        return conversation
    }

    func lastCreateFailureText() async -> String { _lastCreateFailureText }

    func lastCommandErrorText() async -> String { _lastCommandErrorText }

    /// draft 转正（named gap：移动端新建空会话重启后丢失）：promoteDeferredDraftSession
    /// 把 v4 draft 会话写入 task index（session 类元数据写，不驱动 agent），
    /// 使其持久化并在桌面端可见。失败静默（draft 语义保留，可重建）。
    func promoteDeferredDraftSession(sessionId: String) async {
        guard let connection else { return }
        var builder = JSONObjectBuilder()
        builder.set("sessionId", sessionId)
        _ = try? await connection.call(
            "zcode-session", "promoteDeferredDraftSession", .json(.object(builder.fields)))
    }

    // MARK: 列表态变更（本地 override + zcode-task 双写）

    /// 置顶：本地 override 即时反馈 + setTaskPinned 远端写（修复重启后置顶丢失）。
    /// 远端失败回滚本地态；服务端 sessions-index 投影 pinned 时以快照兜底。
    func setPinned(_ pinned: Bool, conversationID: String) async {
        let previous = localPinnedOverrides[conversationID]
        localPinnedOverrides[conversationID] = pinned
        yieldConversationsReplaced()
        guard let connection else { return }
        let target = taskWriteTarget(conversationID)
        var builder = JSONObjectBuilder()
        builder.set("taskId", conversationID)
        builder.set("workspacePath", target.path)
        if let identity = target.identity {
            builder.set("workspaceIdentity", identity)
        }
        builder.set("pinned", pinned)
        do {
            _ = try await connection.call("zcode-task", "setTaskPinned", .json(.object(builder.fields)))
            // membership 集同步维护（sessions-index 行不含 pinned 字段——schema 冻结【实证·
            // 上游仓】，写后不等全量刷新；桌面侧 tasks-index.sqlite 为权威，下次 membership
            // 刷新对账）
            if pinned {
                pinnedTaskIds.insert(conversationID)
                archivedTaskIds.remove(conversationID)
            } else {
                pinnedTaskIds.remove(conversationID)
            }
            _lastTaskWriteFailureText = ""
        } catch {
            if let previous {
                localPinnedOverrides[conversationID] = previous
            } else {
                localPinnedOverrides.removeValue(forKey: conversationID)
            }
            yieldConversationsReplaced()
            _lastTaskWriteFailureText = Self.loadFailureText(verb: String(localized: "置顶"), error: error)
        }
    }

    /// 归档/取消归档：archiveTask / unarchiveTask（取消归档此前误发 archiveTask，
    /// named gap P1-6 修复）。本地 override 即时反馈 + 归档缓存维护，失败回滚。
    /// ⑥写目标修正（2026-10-06 真机报障「归档的数据没了」）：workspacePath/
    /// workspaceIdentity 取**任务自带归属工作区**（web 同款【移植·bundle 逆向】：
    /// `archiveTask/unarchiveTask {taskId: t.taskId, workspacePath: t.workspacePath,
    /// ...t.workspaceIdentity?{workspaceIdentity}}` 多处同构）——主列表跨工作区后，
    /// 此前误发当前连接 workspace.path，跨区任务的归档落错工作区（或被桌面拒），
    /// 归档区随之查不到。归属反查序：sessions 行（sessions-index/bootstrap 合并）
    /// → listArchivedTasks 行缓存 → 当前工作区兜底（局域网单区行为不变）。
    func setArchived(_ archived: Bool, conversationID: String) async {
        let resolvedPath: String
        if let own = sessions[conversationID]?.workspacePath
            ?? archivedTaskWorkspaces[conversationID]?.path, !own.isEmpty {
            resolvedPath = own
        } else {
            resolvedPath = workspace.path
        }
        let targetIdentity = archivedTaskWorkspaces[conversationID]?.identity
            ?? bootstrapWorkspaces.first { $0.path == resolvedPath }?.workspaceIdentity
        let previous = localArchivedOverrides[conversationID]
        let previousCache = localArchivedCache[conversationID]
        localArchivedOverrides[conversationID] = archived
        if archived {
            // 归档行动作即写入本地缓存（「已归档」分区即时呈现，不依赖 listArchivedTasks 回执）
            var conversation: Conversation?
            if let summary = sessions[conversationID] {
                conversation = Conversation(
                    id: summary.sessionId,
                    title: localTitleOverrides[conversationID] ?? summary.title,
                    summary: summary.lastAssistantPreview ?? String(localized: "已归档"),
                    directory: resolvedPath,
                    updatedAt: summary.lastActivityAt ?? Date.distantPast)
            }
            if conversation == nil {
                conversation = localArchivedCache[conversationID]
            }
            if var cached = conversation {
                cached.isArchived = true
                localArchivedCache[conversationID] = cached
            }
        } else {
            localArchivedCache.removeValue(forKey: conversationID)
        }
        yieldConversationsReplaced()
        guard let connection else { return }
        var builder = JSONObjectBuilder()
        builder.set("taskId", conversationID)
        builder.set("workspacePath", resolvedPath)
        if let targetIdentity, !targetIdentity.isEmpty {
            builder.set("workspaceIdentity", targetIdentity)
        }
        do {
            if archived {
                _ = try await connection.call("zcode-task", "archiveTask", .json(.object(builder.fields)))
            } else {
                _ = try await connection.call("zcode-task", "unarchiveTask", .json(.object(builder.fields)))
            }
            // 写成功即维护 membership 集（sortedConversations join 数据源；不等下一次全量刷新）
            if archived {
                archivedTaskIds.insert(conversationID)
                pinnedTaskIds.remove(conversationID)
            } else {
                archivedTaskIds.remove(conversationID)
            }
            _lastArchiveFailureText = ""
        } catch {
            // 写失败按原值精确回滚（移除原本不存在的 override 键、恢复旧归档缓存；
            // archivedTaskIds 在 RPC 成功前尚未修改，绝不能在此误删已归档项）
            if let previous {
                localArchivedOverrides[conversationID] = previous
            } else {
                localArchivedOverrides.removeValue(forKey: conversationID)
            }
            if let previousCache {
                localArchivedCache[conversationID] = previousCache
            } else {
                localArchivedCache.removeValue(forKey: conversationID)
            }
            if let rpcError = error as? RPCError {
                _lastArchiveFailureText = "\(rpcError.name): \(rpcError.message)"
            } else {
                _lastArchiveFailureText = String(describing: error).prefix(240).description
            }
            yieldConversationsReplaced()
        }
    }

    /// 重命名（P1-5）：renameTask 双写 + 本地标题 override 即时反馈，失败回滚 +
    /// 拒因上屏（§11.2 写面禁静默——此前 catch 只回滚，「点了没反应」无从分诊）。
    func renameConversation(_ title: String, conversationID: String) async {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let previous = localTitleOverrides[conversationID]
        localTitleOverrides[conversationID] = trimmed
        yieldConversationsReplaced()
        guard let connection else { return }
        let target = taskWriteTarget(conversationID)
        var builder = JSONObjectBuilder()
        builder.set("taskId", conversationID)
        builder.set("workspacePath", target.path)
        if let identity = target.identity {
            builder.set("workspaceIdentity", identity)
        }
        builder.set("title", trimmed)
        do {
            _ = try await connection.call("zcode-task", "renameTask", .json(.object(builder.fields)))
            _lastTaskWriteFailureText = ""
        } catch {
            if let previous {
                localTitleOverrides[conversationID] = previous
            } else {
                localTitleOverrides.removeValue(forKey: conversationID)
            }
            yieldConversationsReplaced()
            _lastTaskWriteFailureText = Self.loadFailureText(verb: String(localized: "改名"), error: error)
        }
    }

    /// G43 批量删除已归档任务（web archivedTaskDeletion.ts:58-100 同构——同一
    /// workspace 一次 RPC 让桌面统一发事件；归档 guard 在桌面逐项事务，一项失败
    /// 不回滚其它）。【实证·上游仓 zcodeTaskServiceAdapter.ts:3059】params
    /// {workspacePath, workspaceIdentity?, taskIds[]} → {deletedTaskIds, skippedTaskIds,
    /// failedTaskIds}。归档行自带 workspacePath（listArchivedTasks 行 :209），分块按它；
    /// identity 查 allWorkspaces（:470 同源）。
    func deleteArchivedTasks(
        _ conversations: [Conversation]
    ) async -> (deleted: Int, skipped: Int, failed: Int, unavailable: Int) {
        guard let connection else {
            return (0, 0, 0, conversations.count)
        }
        var groups: [String: (identity: String?, ids: [String])] = [:]
        for row in conversations {
            let path = row.directory.isEmpty ? workspace.path : row.directory
            if groups[path] == nil {
                groups[path] = (
                    allWorkspaces.first(where: { $0.path == path })?.workspaceIdentity,
                    []
                )
            }
            groups[path]?.ids.append(row.id)
        }
        var deleted = 0
        var skipped = 0
        var failed = 0
        for (path, group) in groups {
            var builder = JSONObjectBuilder()
            builder.set("workspacePath", path)
            if let identity = group.identity {
                builder.set("workspaceIdentity", identity)
            }
            builder.set(
                "taskIds",
                .array(group.ids.map { .string($0) }))
            guard let result = try? await connection.call(
                "zcode-task", "deleteArchivedTasks", .json(.object(builder.fields))) else {
                failed += group.ids.count
                continue
            }
            let dict = result.jsonValue?.objectValue ?? [:]
            let ok = Set(dict["deletedTaskIds"]?.arrayValue?.compactMap(\.stringValue) ?? [])
            let skip = Set(dict["skippedTaskIds"]?.arrayValue?.compactMap(\.stringValue) ?? [])
            deleted += group.ids.filter { ok.contains($0) }.count
            skipped += group.ids.filter { skip.contains($0) }.count
            failed += group.ids.filter { !ok.contains($0) && !skip.contains($0) }.count
        }
        return (deleted, skipped, failed, 0)
    }

    /// 标记未读（P1-5）：本地置位 + setTaskUnread unread:true（compare-and-clear 的反向）。
    /// 写失败回滚本地置位 + 拒因上屏（写面禁静默 §5-12；回滚=可见失败，下次快照真置位
    /// 会再同步）。
    func markUnread(conversationID: String) async {
        localUnreadFlags[conversationID] = true
        yieldConversationsReplaced()
        guard let connection else { return }
        let target = taskWriteTarget(conversationID)
        var builder = JSONObjectBuilder()
        builder.set("taskId", conversationID)
        builder.set("workspacePath", target.path)
        if let identity = target.identity {
            builder.set("workspaceIdentity", identity)
        }
        builder.set("unread", true)
        do {
            _ = try await connection.call("zcode-task", "setTaskUnread", .json(.object(builder.fields)))
            _lastTaskWriteFailureText = ""
        } catch {
            localUnreadFlags[conversationID] = nil
            yieldConversationsReplaced()
            _lastTaskWriteFailureText = Self.loadFailureText(verb: String(localized: "标记未读"), error: error)
        }
    }

    /// 已读清零：本地清除未读置位 + setTaskUnread（不抹掉服务端待批/待答计数，
    /// 审批计数权威在 sessions-index 实时推送，已读不等于已审批）。
    func markRead(conversationID: String) async {
        localUnreadFlags[conversationID] = nil
        yieldConversationsReplaced()
        guard let connection else { return }
        let target = taskWriteTarget(conversationID)
        var builder = JSONObjectBuilder()
        builder.set("taskId", conversationID)
        builder.set("workspacePath", target.path)
        if let identity = target.identity {
            builder.set("workspaceIdentity", identity)
        }
        builder.set("unread", false)
        _ = try? await connection.call("zcode-task", "setTaskUnread", .json(.object(builder.fields)))
    }

    /// 已归档会话（P1-6）：listArchivedTasks 只读拉取 + 本地归档动作缓存合并。
    /// 失败时以本地缓存呈现（本次会话内归档的行不丢）。取证口：diag.archived。
    /// ⑥重写（2026-10-06 真机报障「归档的数据没了」）：拉取范围 = 全工作区（连接层
    /// 采集清单 ∪ bootstrap.tasks 派生 ∪ 当前工作区，按 path 去重），web FTt 同构
    /// 【移植·bundle 逆向】（`e.scopes.map(s => listArchivedTasks(v4(s)))` 逐区并发后
    /// 扁平合并、单区失败跳过）——此前只查当前工作区，主列表是跨工作区的（bootstrap
    /// 合并），其它工作区归档的行从主列表（archived 滤除）与归档区（查不到）同时消失；
    /// 实测 diag.archived：listArchivedTasks(mtt_mobile) 回 `[]` 而用户确有归档行。
    /// 行内 workspaceIdentity 携带口径同 web v4 转换器（`{workspacePath,
    /// workspaceIdentity?}`，身份缺席不携键）。
    func archivedConversations() async -> [Conversation] {
        var result: [String: Conversation] = localArchivedCache
        guard let connection else {
            return result.values.sorted { $0.updatedAt > $1.updatedAt }
        }
        let scopes = Self.membershipScopes(
            all: allWorkspaces, bootstrap: bootstrapWorkspaces, current: workspace)
            .filter { !$0.pinned }
        var fetched = 0
        var firstError: String?
        // 逐 scope **并发**拉取（web `e.scopes.map(s => listArchivedTasks(...))` 同构；
        // 此前串行——26 区串行 RTT 累计数十秒，展开归档区长时间假空态，用户报障
        // 「归档的会话又丢了」的感知成因之一）
        await withTaskGroup(of: (String, [JSONValue], String?).self) { group in
            for scope in scopes {
                group.addTask { [connection] in
                    var builder = JSONObjectBuilder()
                    builder.set("workspacePath", scope.path)
                    if let identity = scope.identity, !identity.isEmpty {
                        builder.set("workspaceIdentity", identity)
                    }
                    do {
                        let result0 = try await connection.call(
                            "zcode-task", "listArchivedTasks", .json(.object(builder.fields)))
                        let dict = result0.jsonValue?.objectValue ?? [:]
                        let items = dict["items"]?.arrayValue ?? dict["tasks"]?.arrayValue
                            ?? result0.jsonValue?.arrayValue ?? []
                        return (scope.path, items, nil)
                    } catch {
                        return (scope.path, [], String(describing: error).prefix(240).description)
                    }
                }
            }
            for await (scopePath, items, error) in group {
                if let error, firstError == nil { firstError = "\(scopePath.suffix(40)): \(error)" }
                fetched += items.count
                for item in items {
                    guard let taskId = item.objectValue?["taskId"]?.stringValue ?? item.objectValue?["sessionId"]?.stringValue else { continue }
                    let summary = SessionSummary.parse(item)
                    // 归属以行自带字段为准（缺席回退查询 scope），unarchive 写目标据此反查
                    let rowPath = summary?.workspacePath
                        ?? item.objectValue?["workspacePath"]?.stringValue
                        ?? scopePath
                    let rowIdentity: String? = (item.objectValue?["workspaceIdentity"]?.stringValue)
                        .flatMap { $0.isEmpty ? nil : $0 }
                    archivedTaskWorkspaces[taskId] = (rowPath, rowIdentity)
                    let conversation = Conversation(
                        id: taskId,
                        title: summary?.title ?? item.objectValue?["title"]?.stringValue ?? String(localized: "已归档会话"),
                        summary: summary?.lastAssistantPreview ?? item.objectValue?["lastAssistantPreview"]?.stringValue ?? String(localized: "已归档"),
                        directory: rowPath,
                        updatedAt: summary?.lastActivityAt ?? Date.distantPast,
                        isArchived: true)
                    result[taskId] = conversation
                }
            }
        }
        // membership 集同步（主列表 isArchived 过滤 join 数据源）
        archivedTaskIds.formUnion(result.keys)
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set(
                "scopes=\(scopes.count) items=\(fetched)"
                    + (firstError.map { " err=\($0)" } ?? "")
                    + " cached=\(localArchivedCache.count)",
                forKey: "diag.archived")
            UserDefaults.standard.synchronize()
        }
        return result.values.sorted { $0.updatedAt > $1.updatedAt }
    }

    /// 删除任务（桌面失败任务「清理」同口径：zcode-task.deleteTask {taskId, workspacePath,
    /// workspaceIdentity?}；归档区删除同款。桌面代执行写，ReadOnlyGate 已放行）
    func deleteTask(_ conversationID: String) async -> Bool {
        guard let connection else { return false }
        // 行归属统一寻址（此前行 path + 连接区 identity 混搭——§11.3，见 taskWriteTarget 注）
        let target = taskWriteTarget(conversationID)
        var builder = JSONObjectBuilder()
        builder.set("taskId", conversationID)
        builder.set("workspacePath", target.path)
        if let identity = target.identity {
            builder.set("workspaceIdentity", identity)
        }
        do {
            _ = try await connection.call(
                "zcode-task", "deleteTask", .json(.object(builder.fields)))
            _lastTaskWriteFailureText = ""
            return true
        } catch {
            _lastTaskWriteFailureText = Self.loadFailureText(verb: String(localized: "删除"), error: error)
            return false
        }
    }

    // MARK: 交互辅助

    func currentPendingInteraction(_ conversationID: String, kinds: [String]) -> JSONValue? {
        guard let array = pendingInteractions[conversationID]?.arrayValue else { return nil }
        return array.first { item in
            guard let kind = item.objectValue?["kind"]?.stringValue else { return false }
            return kinds.contains(kind)
        }
    }

    /// pendingInteractions 数组 → 移动端投影（ChatView 审批卡数据源）
    func pendingInteractionList(in conversationID: String) async -> [RemotePendingInteraction] {
        guard let array = pendingInteractions[conversationID]?.arrayValue else { return [] }
        return array.compactMap(Self.parseInteraction)
    }

    /// 3.16.2 运行时初始化态（initializing/ready/failed）。旧桌面无此键 → nil，不阻塞。
    func runtimeInitialization(in conversationID: String) async -> RuntimeInitializationInfo? {
        guard let raw = snapshotState[conversationID]?.objectValue?["runtimeInitialization"]?
            .objectValue,
            let status = raw["status"]?.stringValue, !status.isEmpty else { return nil }
        return RuntimeInitializationInfo(
            status: status,
            attemptId: raw["attemptId"]?.stringValue,
            reasonCode: raw["reasonCode"]?.stringValue,
            message: raw["message"]?.stringValue)
    }

    /// 3.17.2 输入预测（ghost hint）：只读、无状态查询，不改会话、不做 CAS。
    /// 能力门 `hello.capabilities.inputPrediction === true` 才发（inputPredictionAvailable）；
    /// 任何异常 / 非 show 决策一律 nil（无 hint），不提示用户、不重试
    /// 【实证·上游仓 docs/web-remote-control/mobile-input-prediction.md +
    /// zcode-protocol-v4/input-prediction/contract.ts strict schema +
    /// zcodeAgentService.ts:7012 失败统一回 unavailable 不抛错】。
    /// 请求 = 会话 target（workspace 寻址，A7）+ revision（当前 state 缓存，缓存键的一部分）
    /// + draft（超 4000 截断；空 = 预测下一条完整输入）+ requestId（原样回声供调用方丢过期）。
    /// 回包 requestId 由调用方核对最新值；revision 失配同样由调用方丢弃。
    func inputPrediction(in conversationID: String, draft: String, requestId: String) async -> InputPredictionResult? {
        guard let connection, await connection.inputPredictionAvailable() else { return nil }
        let revision = conversationStateRevisions[conversationID] ?? 0
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        builder.set("revision", revision)
        let clampedDraft = String(draft.prefix(4000))
        if !clampedDraft.isEmpty {
            builder.set("draft", clampedDraft)
        }
        builder.set("requestId", String(requestId.prefix(128)))
        do {
            // 手机侧超时 25s 略长于 CLI 20s，让服务端降级结果先到达（spec 手机端建议④）
            let result = try await connection.call(
                "zcode-agent", "conversationInputPredictionV4", .json(.object(buildFields(builder))),
                timeout: 25)
            guard let dict = result.jsonValue?.objectValue,
                  let decision = dict["decision"]?.stringValue else { return nil }
            let candidates = (dict["candidates"]?.arrayValue ?? []).compactMap { item -> InputPredictionResult.Candidate? in
                guard let text = item.objectValue?["text"]?.stringValue,
                      let confidence = item.objectValue?["confidence"]?.doubleValue else { return nil }
                return InputPredictionResult.Candidate(text: text, confidence: confidence)
            }
            return InputPredictionResult(
                decision: decision,
                candidates: candidates,
                requestId: dict["requestId"]?.stringValue,
                revision: revision)
        } catch {
            return nil
        }
    }

    /// 交互投影解析（宽容：id/interactionId 二选一；命令/路径/影响/title/options 就近取）
    nonisolated static func parseInteraction(_ json: JSONValue) -> RemotePendingInteraction? {
        guard let dict = json.objectValue else { return nil }
        let payload = dict["payload"]?.objectValue ?? [:]
        guard let id = Self.interactionId(of: json),
              let kind = dict["kind"]?.stringValue ?? payload["kind"]?.stringValue else { return nil }
        var interaction = RemotePendingInteraction(id: id, kind: kind)
        interaction.title = dict["title"]?.stringValue
            ?? dict["toolName"]?.stringValue
            ?? payload["title"]?.stringValue
            ?? payload["toolName"]?.stringValue
        // 2026-10-08 报障「plan 模式审核没出来」根因：上游 ExitPlanMode 挂起交互
        // kind="userInput"，plan_approval 只在 payload.schema.interaction
        // 【实证·上游仓 product-projection.ts:3117-3134 schema:{interaction:"plan_approval",
        // toolName} + interaction-broker.ts:286】——按 schema 归位 kind，审批卡才出得来。
        // AskUserQuestion 同为 kind="userInput" 但 schema 无此键，不受影响。
        let schemaInteraction = payload["schema"]?.objectValue?["interaction"]?.stringValue
            ?? dict["schema"]?.objectValue?["interaction"]?.stringValue
        if interaction.kind == "userInput", schemaInteraction == "plan_approval" {
            interaction.kind = "plan_approval"
            // 审批卡标题用审核原因（payload.prompt），工具名退居兜底
            if let prompt = payload["prompt"]?.stringValue, !prompt.isEmpty {
                interaction.title = prompt
            }
        }
        let detailObj = payload["detail"]?.objectValue ?? dict["detail"]?.objectValue
        interaction.command = dict["command"]?.stringValue
            ?? dict["inputText"]?.stringValue
            ?? payload["command"]?.stringValue
            ?? detailObj?["command"]?.stringValue
            ?? payload["inputText"]?.stringValue
            ?? payload["text"]?.stringValue
        interaction.path = dict["path"]?.stringValue
            ?? dict["workspacePath"]?.stringValue
            ?? payload["path"]?.stringValue
            ?? detailObj?["file_path"]?.stringValue
            ?? detailObj?["path"]?.stringValue
            ?? payload["workspacePath"]?.stringValue
        interaction.impact = dict["impact"]?.stringValue
            ?? dict["description"]?.stringValue
            ?? payload["impact"]?.stringValue
            ?? payload["summary"]?.stringValue
            ?? payload["description"]?.stringValue
        interaction.options = (dict["options"]?.arrayValue ?? payload["options"]?.arrayValue ?? [])
            .compactMap { element -> RemoteInteractionOption? in
                // A-3（A-3）：options 保留 (id,label,kind)——应答时原样回传
                // optionId，kind 为上游 permissionOptionSchema 权威字段（snapshot.ts:266-271）。
                if let text = element.stringValue, !text.isEmpty {
                    return RemoteInteractionOption(id: text, label: text)
                }
                guard let object = element.objectValue else { return nil }
                let id = object["id"]?.stringValue ?? object["optionId"]?.stringValue
                let label = object["label"]?.stringValue ?? object["title"]?.stringValue
                guard let id, !id.isEmpty else { return nil }
                return RemoteInteractionOption(
                    id: id,
                    label: label ?? id,
                    description: object["description"]?.stringValue,
                    kind: object["kind"]?.stringValue)
            }
        // userInput / AskUserQuestion / MCP elicitation：题目列表（上游
        // userInputRequestPayloadSchema.questions，options 元素用 value/label，
        // 与权限族 optionId 形态不同）；旧形态无 questions 时用 prompt+options。
        if interaction.isUserInput {
            // 提问卡标题优先 prompt（此前 title 先被 toolName 占位，prompt 永远进不来）
            if let prompt = payload["prompt"]?.stringValue ?? dict["prompt"]?.stringValue,
               !prompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                interaction.title = prompt
            }
            let questions = Self.parseQuestions(
                payload["questions"]?.arrayValue
                    ?? dict["questions"]?.arrayValue
                    ?? payload["input"]?.objectValue?["questions"]?.arrayValue
                    ?? [])
            interaction.questions = questions
            interaction.freeTextEnabled = payload["freeText"]?.boolValue
                ?? dict["freeText"]?.boolValue
                ?? questions.contains(where: { $0.options.isEmpty })
            // 既无选项也无题目 = 纯自由输入（避免出现无可操作控件的卡）
            if questions.isEmpty && interaction.options.isEmpty {
                interaction.freeTextEnabled = true
            }
            interaction.sensitive = payload["sensitive"]?.boolValue
                ?? dict["sensitive"]?.boolValue
                ?? false
        }
        // G-017：plan_approval 计划文本。宽容链：renderContext.plan / 顶层 plan /
        // payload.input.plan（上游实证：request.input.plan 为计划正文，
        // zcodeTaskServiceAdapter.ts:4944-4947「直接取 schema ?? input 会丢 input.plan」）
        let renderContext = payload["renderContext"]?.objectValue
            ?? dict["renderContext"]?.objectValue
        if renderContext?["kind"]?.stringValue == "plan_approval",
           let plan = renderContext?["plan"]?.stringValue, !plan.isEmpty {
            interaction.planText = plan
        } else if let plan = payload["plan"]?.stringValue ?? dict["plan"]?.stringValue, !plan.isEmpty {
            interaction.planText = plan
        } else if let plan = payload["input"]?.objectValue?["plan"]?.stringValue, !plan.isEmpty {
            interaction.planText = plan
        }
        // workspace hook 信任审核：payload 宽容解析审核项（列表键/元素键均未取证，
        // 共享 chunk schema——见 parseHookReviewItems 注释）
        if kind == "workspaceHookReview" {
            interaction.hookReviewItems = Self.parseHookReviewItems(payload: payload, dict: dict)
        }
        // G21 权限卡反馈文本框开关（snapshot.ts:277 permissionRequestPayloadSchema.freeText
        // 【实证·上游仓】——true 且存在拒绝类选项时 UI 显示可选输入行，反馈随 deny 进
        // answer.freeText；permission 之外不读）
        if interaction.isPermission {
            interaction.permissionFreeText = payload["freeText"]?.boolValue
                ?? dict["freeText"]?.boolValue ?? false
        }
        // G23 插件安装卡字段族（pluginInstall.ts pluginInstallRequestPayloadSchema
        // 【实证·上游仓】：pluginId/name/displayName/description/icon/reason/
        // action "install"|"enable"/scope "user"|"workspace"）
        if kind == "pluginInstall" {
            interaction.pluginName = payload["displayName"]?.stringValue
                ?? payload["name"]?.stringValue
                ?? dict["displayName"]?.stringValue
                ?? dict["name"]?.stringValue
                ?? interaction.title
            interaction.pluginDescription = payload["description"]?.stringValue
                ?? dict["description"]?.stringValue
            interaction.pluginReason = payload["reason"]?.stringValue
                ?? dict["reason"]?.stringValue
            interaction.pluginScope = payload["scope"]?.stringValue
                ?? dict["scope"]?.stringValue
            interaction.pluginAction = payload["action"]?.stringValue
                ?? dict["action"]?.stringValue
        }
        // G33 行内自动决议倒计时（interactionAutoResolutionSchema snapshot.ts:329-341
        // 两态【实证·上游仓】：hiddenGrace/visibleCountdown {startedAt,visibleAt,deadlineAt}
        // | snoozed {startedAt,snoozedAt}；时间字段毫秒/ISO 双形态宽容，同 workflowRunTimestamp）
        if let auto = payload["autoResolution"]?.objectValue ?? dict["autoResolution"]?.objectValue {
            interaction.autoResolutionState = auto["state"]?.stringValue
            interaction.autoResolutionDeadline = Self.interactionTimestamp(auto, "deadlineAt")
            interaction.autoResolutionVisibleAt = Self.interactionTimestamp(auto, "visibleAt")
            interaction.autoResolutionSnoozedAt = Self.interactionTimestamp(auto, "snoozedAt")
        }
        return interaction
    }

    /// 交互时间字段双形态宽容解析（workflowRunTimestamp 同口径；毫秒数/ISO）
    nonisolated static func interactionTimestamp(
        _ dict: [String: JSONValue], _ key: String
    ) -> Date? {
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

    /// userInput questions[] 宽容解析（上游元素：{question, header, options[{value,label,
    /// description?, preview?}], multiSelect?}；options 缺席 = 自由文本题）。
    nonisolated static func parseQuestions(_ array: [JSONValue]) -> [RemoteInteractionQuestion] {
        array.enumerated().compactMap { index, element in
            guard let object = element.objectValue,
                  let question = object["question"]?.stringValue,
                  !question.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                return nil
            }
            let options = (object["options"]?.arrayValue ?? []).compactMap {
                option -> RemoteInteractionOption? in
                if let text = option.stringValue, !text.isEmpty {
                    return RemoteInteractionOption(id: text, label: text)
                }
                guard let dict = option.objectValue else { return nil }
                let value = dict["value"]?.stringValue
                    ?? dict["optionId"]?.stringValue
                    ?? dict["id"]?.stringValue
                guard let value, !value.isEmpty else { return nil }
                return RemoteInteractionOption(
                    id: value,
                    label: dict["label"]?.stringValue ?? dict["title"]?.stringValue ?? value,
                    description: dict["description"]?.stringValue)
            }
            return RemoteInteractionQuestion(
                id: "q\(index)",
                question: question,
                header: object["header"]?.stringValue,
                options: options,
                multiSelect: object["multiSelect"]?.boolValue ?? false)
        }
    }

    /// workspaceHookReview 审核项宽容解析。元素 schema（web Hae/Nee 同层）在共享
    /// chunk、webshell2.js 未含【未取证】——列表键链 reviewItems|items|hooks|
    /// reviewFlowItems（payload 优先、顶层次之）；元素 id 链 reviewItemId|id|hookId
    /// （reviewItemId 为 web 应答键实证，排首位）；展示/信任态字段同宽容。
    /// 解析不出任何项 → 空数组（卡片呈「审核项未同步」+ 重发请求入口，不虚构条目）。
    nonisolated static func parseHookReviewItems(
        payload: [String: JSONValue], dict: [String: JSONValue]
    ) -> [WorkspaceHookReviewItem] {
        let rawItems = payload["reviewItems"]?.arrayValue
            ?? payload["items"]?.arrayValue
            ?? payload["hooks"]?.arrayValue
            ?? payload["reviewFlowItems"]?.arrayValue
            ?? dict["reviewItems"]?.arrayValue
            ?? dict["items"]?.arrayValue
        guard let rawItems else { return [] }
        return rawItems.compactMap { element in
            guard let object = element.objectValue else { return nil }
            guard let id = object["reviewItemId"]?.stringValue
                ?? object["id"]?.stringValue
                ?? object["hookId"]?.stringValue,
                !id.isEmpty else { return nil }
            return WorkspaceHookReviewItem(
                id: id,
                title: object["displayName"]?.stringValue
                    ?? object["title"]?.stringValue
                    ?? object["name"]?.stringValue
                    ?? object["hookName"]?.stringValue,
                detail: object["displayCommand"]?.stringValue
                    ?? object["summary"]?.stringValue
                    ?? object["description"]?.stringValue
                    ?? object["command"]?.stringValue,
                trustState: object["trustState"]?.stringValue)
        }
    }

    /// 交互 id 宽容解析（id / interactionId / payload.interactionId）
    nonisolated static func interactionId(of json: JSONValue) -> String? {
        guard let dict = json.objectValue else { return nil }
        return dict["id"]?.stringValue
            ?? dict["interactionId"]?.stringValue
            ?? dict["payload"]?.objectValue?["interactionId"]?.stringValue
    }

    /// 交互应答信封下发：resolveInteraction（interactionId + answer）。
    /// A-3 修正（web 实证 bundle）：answer 恒为对象，按交互族分形——权限审批
    /// `{optionId}`（按钮即选项）、计划确认 `{action:"accept"|"decline"|"cancel",
    /// content?}`、提问 `{freeText}` 或 `{optionId}`；payload 恒 `{interactionId,
    /// answer}` 两键，web 调用点即此形态（无顶层平铺——approved/scope/text 是
    /// wire 不存在的键，strip 后 answer 退化空对象 = 假成功）。
    /// 返回命令回执供调用方如实反馈（nil = 未送达；rejected 时携 reasonCode）。
    @discardableResult
    func resolveInteractionRaw(_ conversationID: String, interactionId: String, answer: JSONValue) async -> JSONValue? {
        await sendCommand(
            "resolveInteraction", sessionId: conversationID,
            payload: .object([
                "interactionId": .string(interactionId),
                "answer": answer,
            ]))
    }

    // MARK: 会话全文检索（G-018：listTaskList searchQuery 透传 + snippets 摘要）

    /// 桌面基准（taskIndexRepo.ts:317-330）：searchable_text 全文匹配，命中给 snippets[]。
    /// 会话与任务在桌面同源（zcode-task 索引），故会话侧检索复用 listTaskList searchQuery。
    /// 失败返回空数组（调用方回退本地过滤，不崩）。
    func searchSessions(_ query: String) async -> [Conversation] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, let connection else { return [] }
        var builder = JSONObjectBuilder()
        // 参数形状对齐上游 ZCodeTaskListQuery（zcodeTaskListTypes.ts:12-18：
        // {kind, workspaceScopes, sortBy, search?, limit?}——2026-10-08 回归审核轮
        // §11.1#7：此前只发 {workspacePath, searchQuery}——键名臆造 + 缺必填
        // kind/workspaceScopes，调用恒 fault 被 try? 吞成空，远端全文检索死路）。
        // scopes 覆盖 bootstrap 已知全工作区（web 全局检索同口径），缺省回退当前区。
        builder.set("kind", "timeline")
        let scopes: [[String: JSONValue]] = bootstrapWorkspaces.isEmpty
            ? [["workspacePath": .string(workspace.path)]]
            : bootstrapWorkspaces.map { ws in
                var scope: [String: JSONValue] = ["workspacePath": .string(ws.path)]
                if let identity = ws.workspaceIdentity, !identity.isEmpty {
                    scope["workspaceIdentity"] = .string(identity)
                }
                return scope
            }
        builder.set("workspaceScopes", .array(scopes.map { .object($0) }))
        builder.set("sortBy", "updated")
        builder.set("limit", 50)
        builder.set("search", trimmed)
        guard let result = try? await connection.call(
            "zcode-task", "listTaskList", .json(.object(builder.fields))),
            let items = result.jsonValue?["items"]?.arrayValue ?? result.jsonValue?.arrayValue else {
            return []
        }
        return items.compactMap { item in
            guard let d = item.objectValue,
                  let id = d["taskId"]?.stringValue ?? d["sessionId"]?.stringValue else { return nil }
            var conversation = Conversation(
                id: id,
                title: d["title"]?.stringValue ?? String(localized: "未命名会话"),
                summary: d["lastAssistantPreview"]?.stringValue ?? "",
                directory: d["workspacePath"]?.stringValue ?? workspace.path,
                updatedAt: (d["lastActivityAt"]?.intValue
                    ?? d["updatedAt"]?.intValue
                    ?? d["createdAt"]?.intValue).map {
                    Date(timeIntervalSince1970: Double($0) / 1000)
                } ?? .distantPast)
            // snippets 命中摘要（验收②）：join 展示首条命中片段
            if let snippets = d["snippets"]?.arrayValue?.compactMap(\.stringValue), !snippets.isEmpty {
                conversation.summary = snippets.first ?? conversation.summary
                conversation.todoSummary = String(localized: "全文命中")
            }
            return conversation
        }
    }

    // MARK: composer 触发候选面（2026-11-26 web promptInputTriggers 对位：
    // `$` 技能 / `@` 插件——数据源均为手机 allowlist 频道
    // 【实证·上游仓 windowHostAttachmentRpcPolicy.ts:21-78】）

    /// `$` 技能候选：skills 频道 list {workspacePath}（上游 ISkillsService.list
    /// 【skills.ts:16-22】，回执 SkillsListResult {skills, capability, diagnostics}
    /// 【skills-types.ts:55-59】）。过滤与去重走静态同款（单测锁定）。
    func skills() async -> [SkillInfo] {
        guard let connection else { return [] }
        var builder = JSONObjectBuilder()
        builder.set("workspacePath", workspace.path)
        if let identity = workspace.workspaceIdentity, !identity.isEmpty {
            builder.set("workspaceIdentity", identity)
        }
        guard let result = try? await connection.call(
            "skills", "list", .json(.object(builder.fields))),
            let items = result.jsonValue?["skills"]?.arrayValue else {
            return []
        }
        let parsed = items.compactMap { item -> SkillInfo? in
            guard let d = item.objectValue else { return nil }
            guard let name = d["name"]?.stringValue, !name.isEmpty else { return nil }
            return SkillInfo(
                id: d["id"]?.stringValue ?? name,
                name: name,
                description: d["description"]?.stringValue ?? "",
                path: d["path"]?.stringValue ?? "",
                scope: d["scope"]?.stringValue ?? "workspace",
                enabled: d["enabled"]?.boolValue ?? true,
                pluginName: d["pluginName"]?.stringValue)
        }
        return Self.filterSkillsForMentionPanel(parsed)
    }

    /// 同名折叠 + glm 源过滤（web skillsMentionProvider.ts:22-38 + skillSourceFilter.ts:9-33
    /// 同规；静态供单测）。
    static func filterSkillsForMentionPanel(_ skills: [SkillInfo]) -> [SkillInfo] {
        func isZcodeSkill(_ skill: SkillInfo) -> Bool {
            if skill.scope == "plugin" { return true }
            if skill.id.hasPrefix("glm:") { return true }
            let normalized = skill.path.replacingOccurrences(of: "\\", with: "/").lowercased()
            return normalized.contains("/.zcode/skills/")
                || normalized.contains("/.zcode/cli/plugins/cache/")
        }
        let scopePriority = ["workspace": 0, "plugin": 1, "user": 2]
        var byName: [String: SkillInfo] = [:]
        var order: [String] = []
        for skill in skills where skill.enabled && isZcodeSkill(skill) {
            let key = skill.name.lowercased()
            if let current = byName[key] {
                if (scopePriority[skill.scope] ?? 3) < (scopePriority[current.scope] ?? 3) {
                    byName[key] = skill
                }
            } else {
                byName[key] = skill
                order.append(key)
            }
        }
        return order.compactMap { byName[$0] }
    }

    /// `@` 插件候选：zcode-agent 频道 getPluginReferenceCatalog（web composer 唯一
    /// 插件引用源【zcodeAgentService.ts:5384-5391】）。session-owned 冻结 catalog 属
    /// 桌面进程内语义，移动端按 workspace 当前 catalog 读（草稿/会话候选一致，登记差异）。
    /// 只留 enabled 且无同名冲突（冲突项上游禁选 fail closed 同规）。
    func pluginCatalog() async -> [PluginCatalogEntry] {
        guard let connection else { return [] }
        var builder = JSONObjectBuilder()
        builder.set("workspacePath", workspace.path)
        if let identity = workspace.workspaceIdentity, !identity.isEmpty {
            builder.set("workspaceIdentity", identity)
        }
        guard let result = try? await connection.call(
            "zcode-agent", "getPluginReferenceCatalog", .json(.object(builder.fields))),
            let items = result.jsonValue?["plugins"]?.arrayValue else {
            return []
        }
        return items.compactMap { item -> PluginCatalogEntry? in
            guard let d = item.objectValue,
                  let pluginId = d["pluginId"]?.stringValue, !pluginId.isEmpty else { return nil }
            let conflicts = d["conflictingPluginIds"]?.arrayValue?.compactMap(\.stringValue) ?? []
            return PluginCatalogEntry(
                pluginId: pluginId,
                name: d["name"]?.stringValue ?? pluginId,
                marketplace: d["marketplace"]?.stringValue ?? "",
                description: d["description"]?.stringValue ?? "",
                enabled: d["enabled"]?.boolValue ?? true,
                conflicted: !conflicts.isEmpty)
        }
        .filter { $0.enabled && !$0.conflicted }
    }

}
