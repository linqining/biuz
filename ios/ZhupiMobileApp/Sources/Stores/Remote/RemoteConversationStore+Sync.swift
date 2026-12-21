import Foundation

extension RemoteConversationStore {

    // MARK: 消息

    func cachedMessages(in conversationID: String) async -> [ChatMessage] {
        messages[conversationID] ?? []
    }

    func messages(in conversationID: String) async -> [ChatMessage] {
        // keep-warm 窗口内重开：取消退订定时器 = 缓存命中零 RPC（design-spec §3.5）
        keepWarmTasks[conversationID]?.cancel()
        keepWarmTasks[conversationID] = nil
        touchLRU(conversationID)
        await ensureConversationSubscribed(conversationID)
        // 拉历史分页（rowsRange 向前，limit ≤200）
        if rows[conversationID]?.isEmpty ?? true {
            // P0：订阅快照通常自带尾部行窗口（web 同构——首屏=快照，rowsRange 只管
            // 向旧翻页）。快照帧与 ack 有竞态（帧 handler 于 ack 后注册），短暂等
            // 快照落表再决定回退拉取，避免「快照 + rowsRange(200)」双份行载荷
            for _ in 0..<6 {
                if !(rows[conversationID]?.isEmpty ?? true) { break }
                try? await Task.sleep(nanoseconds: 100_000_000)
            }
            if rows[conversationID]?.isEmpty ?? true {
                await loadHistory(conversationID: conversationID, beforeRowId: nil)
            }
        }
        return messages[conversationID] ?? []
    }

    /// 向上分页（M8 单飞 + 游标校验 + 仅 RPC 失败退避重试）：
    /// 取 rows 最小 rowId 为游标拉更早一页，仅合并 rowId < oldest 的行；
    /// 正常到顶返回 0 行不再误等 1.2s 重试，仅 RPC/传输错误时退避重试一次。
    @discardableResult
    func loadOlder(conversationID: String) async -> Bool {
        if let existing = inFlightLoadOlder[conversationID] {
            return await existing.value
        }
        let task = Task { [weak self] () -> Bool in
            guard let self else { return false }
            return await self.performLoadOlder(conversationID: conversationID)
        }
        inFlightLoadOlder[conversationID] = task
        let result = await task.value
        inFlightLoadOlder.removeValue(forKey: conversationID)
        return result
    }

    private func performLoadOlder(conversationID: String) async -> Bool {
        guard let oldest = rows[conversationID]?.keys.min() else { return false }
        var outcome = await loadHistoryResult(
            conversationID: conversationID, beforeRowId: oldest,
            timeout: Self.pageFetchTimeout)
        // 中继瞬断会让单页拉取抛错：仅真实 RPC 失败时退避重试一次（正常到顶不白等 1.2s）
        if outcome.failed {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            outcome = await loadHistoryResult(
                conversationID: conversationID, beforeRowId: oldest,
                timeout: Self.pageFetchTimeout)
        }
        rebuildMessages(conversationID)
        yieldReplacedSyncingBaseline(conversationID)
        return outcome.hasMore
    }

    /// 精确「还有更早历史」判定（快照尾窗 firstRowId 驱动；web hasOlderRows
    /// conversationProjectionStore.ts:255-260 同构）：行表非空且最小 rowId > firstRowId
    /// ⇔ 有更早；== firstRowId ⇔ 已到顶。nil = 快照未携 firstRowId（旧桌面/平数组形）
    /// ——调用方回退探针语义（loadOlder 探测回收）。
    func hasOlderRows(in conversationID: String) async -> Bool? {
        guard let table = rows[conversationID], !table.isEmpty else { return false }
        guard let first = conversationFirstRowIds[conversationID] else { return nil }
        return (table.keys.min() ?? 0) > first
    }

    func ensureConversationSubscribed(_ conversationID: String) async {
        guard conversationSubscriptions[conversationID] == nil, connection != nil else {
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set(
                    "guard 拦截 already=\(conversationSubscriptions[conversationID] != nil) connection=\(connection != nil)",
                    forKey: "diag.sub.entry")
            }
            return
        }
        // M7 单飞守卫：并发调用复用同一在途订阅，避免重复向桌面建订阅覆盖句柄泄漏
        if let inFlight = inFlightConversationSubscriptions[conversationID] {
            await inFlight.value
            return
        }
        let generation = (conversationSubscriptionGeneration[conversationID] ?? 0) + 1
        conversationSubscriptionGeneration[conversationID] = generation
        let task = Task { [weak self] in
            guard let self else { return }
            await self.performConversationSubscribe(conversationID, generation: generation)
        }
        inFlightConversationSubscriptions[conversationID] = task
        await task.value
        if conversationSubscriptionGeneration[conversationID] == generation {
            inFlightConversationSubscriptions.removeValue(forKey: conversationID)
        }
    }

    private func performConversationSubscribe(_ conversationID: String, generation: Int) async {
        guard conversationSubscriptions[conversationID] == nil, let connection else { return }
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            UserDefaults.standard.set("进入", forKey: "diag.sub.entry")
        }
        let topic = "conversation/\(conversationID)"
        do {
            // 帧 handler 先于订阅调用注册【工程纪律 3】+ ACK 激活屏障 + M7 FIFO 帧路由
            await frameBarrier.begin(conversationID)
            await connection.setFrameHandler(topic: topic) { [weak self] frame in
                self?.enqueueFrame(.conversation(conversationID, frame))
            }
            // 丢帧自愈：conversation assembler 是单键（多会话共用），dropped 时对全部
            // 已保存 subscriptionId 的订阅逐个 resync（幂等；无水位传 null 走全量快照）
            await connection.setFrameDropHandler(key: "conversation") { [weak self] in
                guard let self else { return }
                Task { await self.resyncAllConversations() }
            }
            // 服务端签名要求 topic + sessionId + workspace 信封（zcodeAgent.ts:144-146）
            let target = workspaceTarget(for: conversationID, overridePath: nil)
            await connection.ensureConversationFrameStream(
                workspacePath: target.path, workspaceIdentity: target.identity)
            let arg = RPCValue.jsonObject { builder in
                builder.set("topic", topic)
                applySessionTarget(&builder, sessionID: conversationID)
            }
            UserDefaults.standard.set(
                String(describing: arg.jsonValue).prefix(600),
                forKey: "diag.wire.sub.\(conversationID.prefix(14))")
            let reply = try await connection.call("zcode-agent", "subscribeConversationV4", arg)
            UserDefaults.standard.set(
                String(describing: reply.jsonValue).prefix(400), forKey: "diag.sub.reply")
            UserDefaults.standard.synchronize()
            let ack = reply.jsonValue?.objectValue?["ack"]?.objectValue
            guard let subscriptionId = ack?["subscriptionId"]?.stringValue
                ?? reply.jsonValue?["subscriptionId"]?.stringValue else {
                await frameBarrier.abort(conversationID)
                let detail = String(localized: "订阅会话失败 · 回执缺 subscriptionId（丢帧自愈链不可用）")
                loadFailures[conversationID] = detail
                UserDefaults.standard.set(
                    "sub ERR \(detail) reply=\(String(describing: reply.jsonValue).prefix(200))",
                    forKey: "diag.conv.\(conversationID.prefix(14))")
                await reconcileViaReadSession(conversationID)
                return
            }
            // M7 世代校验：若订阅在途期间已被 dispose/新一轮取代，立即退订迟到 subId 避免桌面句柄泄漏
            guard conversationSubscriptionGeneration[conversationID] == generation else {
                await frameBarrier.abort(conversationID)
                let unsubArg = RPCValue.jsonObject { builder in
                    builder.set("topic", topic)
                    builder.set("subscriptionId", subscriptionId)
                    applySessionTarget(&builder, sessionID: conversationID)
                }
                _ = try? await connection.call("zcode-agent", "unsubscribeConversationV4", unsubArg)
                return
            }
            conversationSubscriptionIds[conversationID] = subscriptionId
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set(
                    "subId=\(subscriptionId) reply=\(String(describing: reply.jsonValue).prefix(280))",
                    forKey: "diag.sub.reply")
            }
            switch await frameBarrier.finish(conversationID) {
            case .frames(let stagedFrames):
                for frame in stagedFrames {
                    handleConversationFrame(conversationID, frame: frame)
                }
            case .overflow:
                await forceFullResync(conversationID: conversationID, subscriptionId: subscriptionId)
            case .empty:
                break
            }
            conversationSubscriptions[conversationID] = EventSubscription { [weak self] in
                guard let self else { return }
                Task { await self.disposeConversation(conversationID) }
            }
            UserDefaults.standard.set(
                "sub ok rows=\(rows[conversationID]?.count ?? -1)",
                forKey: "diag.conv.\(conversationID.prefix(14))")
            loadFailures[conversationID] = nil
        } catch {
            // 订阅未成立：暂存帧整体丢弃（未取得订阅的帧不可信）
            await frameBarrier.abort(conversationID)
            let detail: String
            if let rpcError = error as? RPCError {
                detail = "name=\(rpcError.name) msg=\(rpcError.message) detail=\(rpcError.detail.map(String.init(describing:)) ?? "nil")"
            } else {
                detail = String(describing: error)
            }
            UserDefaults.standard.set(
                "sub ERR \(detail)",
                forKey: "diag.conv.\(conversationID.prefix(14))")
            // 失败透出（read 面协议 conversationLoadFailure）：UI 错误态+重试的数据源
            loadFailures[conversationID] = Self.loadFailureText(verb: String(localized: "订阅会话"), error: error)
            // 订阅失败兜底第二步（调研 plan）：readSession（只读恢复）对账展示态，
            // 修正 pendingInteractionSummary 等角标；消息仍以可用流/分页为准。
            await reconcileViaReadSession(conversationID)
        }
    }

    /// readSession 对账（runtimePolicy=existing-only：只读恢复，不拉起 Agent）
    func reconcileViaReadSession(_ conversationID: String) async {
        guard let connection else { return }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        builder.set("runtimePolicy", "existing-only")
        do {
            let result = try await connection.call(
                "zcode-agent", "readSession", .json(.object(builder.fields)),
                timeout: Self.historyFetchTimeout)
            guard let dict = result.jsonValue?.objectValue else { return }
            // 回执宽容：pendingInteractionSummary 可能在顶层或 session 包裹内
            let summary = dict["pendingInteractionSummary"]
                ?? dict["session"]?.objectValue?["pendingInteractionSummary"]
            if let summary {
                pendingInteractions[conversationID] = .array(summary.arrayValue ?? [])
                if var sessionSummary = sessions[conversationID],
                   let pending = summary.objectValue {
                    sessionSummary.pendingPermissionCount = pending["permissionCount"]?.intValue ?? 0
                    sessionSummary.pendingUserInputCount = pending["userInputCount"]?.intValue ?? 0
                    sessions[conversationID] = sessionSummary
                    yieldConversationsReplaced()
                }
            }
        } catch {
            // 对账失败：维持现有展示态
        }
    }

    func resyncAllConversations() async {
        guard let connection else { return }
        for (conversationID, subscriptionId) in conversationSubscriptionIds {
            var builder = JSONObjectBuilder()
            builder.set("subscriptionId", subscriptionId)
            if let logEpoch = conversationWatermarks[conversationID]?.logEpoch {
                let seq = conversationWatermarks[conversationID]?.seq ?? 0
                builder.set("base", .object(["logEpoch": .string(logEpoch), "seq": .int(seq)]))
            } else {
                builder.set("base", JSONValue.null)
            }
            // workspace 信封随订阅同源（ownership 匹配，forceFullResync 同注）
            applySessionTarget(&builder, sessionID: conversationID)
            _ = try? await connection.call(
                "zcode-agent", "resyncConversationV4", .json(.object(builder.fields)))
        }
    }

    /// 会话关闭释放（2026-10-08 回归审核轮 §11.1#2；2026-11-25 批5 keep-warm 化）：
    /// 关闭 = 置 30s keep-warm 定时器（web sessionDataLayer 同构），窗口内重开即
    /// 缓存命中；到期 disposeConversation 真退订（携 subscriptionId + 回收帧 handler/
    /// 水位/revision，**保 rows/messages 缓存**——重开由 ensureConversationSubscribed
    /// 幂等重订 + 快照权威替换，rows 非空不重拉历史）。定时器自身持有 dispose 语义，
    /// 不再经 EventSubscription.cancel 触发（避免双重 dispose；disposeConversation
    /// 幂等门 `removeValue != nil` 兜底）。
    func closeConversation(_ conversationID: String) async {
        keepWarmTasks[conversationID]?.cancel()
        guard conversationSubscriptions[conversationID] != nil else { return }
        keepWarmTasks[conversationID] = Task { [weak self] in
            try? await Task.sleep(nanoseconds: Self.keepWarmNanos)
            guard !Task.isCancelled else { return }
            await self?.expireKeepWarm(conversationID)
        }
    }

    /// keep-warm 到期（actor 隔离入口）：真退订 + 清定时器句柄
    func expireKeepWarm(_ conversationID: String) async {
        keepWarmTasks[conversationID] = nil
        await disposeConversation(conversationID)
    }

    /// 行缓存 LRU（design-spec §3.5）：touch 访问序；超上限淘汰「最久未访问且当前
    /// 无订阅」的会话行/消息（订阅中的会话不淘汰——淘汰它的行表会破坏在订流）。
    func touchLRU(_ conversationID: String) {
        conversationAccessOrder.removeAll { $0 == conversationID }
        conversationAccessOrder.append(conversationID)
        while conversationAccessOrder.count > Self.maxCachedConversations {
            // 只淘汰「最久未访问且当前无订阅」的会话；若所有缓存均在订阅中则跳出，避免死循环
            guard let evictIndex = conversationAccessOrder.firstIndex(where: {
                conversationSubscriptions[$0] == nil
            }) else { break }
            let oldest = conversationAccessOrder.remove(at: evictIndex)
            rows.removeValue(forKey: oldest)
            messages.removeValue(forKey: oldest)
            keepWarmTasks[oldest]?.cancel()
            keepWarmTasks[oldest] = nil
        }
    }

    func disposeConversation(_ conversationID: String) async {
        // M7：先递增世代（即使当前无已登记句柄，也可截停正在途中的 subscribeConversationV4）
        conversationSubscriptionGeneration[conversationID, default: 0] += 1
        inFlightConversationSubscriptions.removeValue(forKey: conversationID)
        guard let connection, conversationSubscriptions.removeValue(forKey: conversationID) != nil else { return }
        let subscriptionId = conversationSubscriptionIds.removeValue(forKey: conversationID)
        await frameBarrier.abort(conversationID)
        await connection.removeFrameHandler(topic: "conversation/\(conversationID)")
        conversationWatermarks.removeValue(forKey: conversationID)
        // 水位与 revision 同清（2026-10-08 回归审核轮 §11.3）
        conversationStateRevisions.removeValue(forKey: conversationID)
        snapshotState.removeValue(forKey: conversationID)
        pendingInteractions.removeValue(forKey: conversationID)
        // M6：keep-warm 到期后若仍留有旧行缓存供下次快速首屏，必须记入 fullResyncSnapshotsPending，
        // 保证冷重订收到的首帧权威快照整表替换旧行，不残留断订期间已被删除/rewind 或跨纪元的幽灵行
        if !(rows[conversationID]?.isEmpty ?? true) {
            fullResyncSnapshotsPending.insert(conversationID)
        }
        let arg = RPCValue.jsonObject { builder in
            builder.set("topic", "conversation/\(conversationID)")
            // subscriptionId 必带（2026-10-08 回归审核轮 §11.1#2）：上游
            // unsubscribeV4Route 按 subscriptionId 精确匹配路由
            // （zcodeAgentService.ts:1696-1710），不中即静默 return——此前缺省
            // 时退订恒为空操作，桌面侧订阅与帧 emitter 单调增长
            if let subscriptionId {
                builder.set("subscriptionId", subscriptionId)
            }
            applySessionTarget(&builder, sessionID: conversationID)
        }
        _ = try? await connection.call("zcode-agent", "unsubscribeConversationV4", arg)
    }

    /// 历史拉取/readSession 对账的 RPC 超时预算（connection.call 缺省 30s）。
    /// 用户真机实证（2026-10-06）：桌面端正执行大型 workflow 时初始 conversationRowsRangeV4
    /// 30s 超时（TimeoutError）——繁忙桌面单次调用可能超 30s，放大到 60s（仍有限，
    /// 不为绕超时无限挂起 UI）。
    static let historyFetchTimeout: TimeInterval = 60

    /// 向上翻页单页预算（用户 2026-10-06「加载更早消息一直等待」：翻页曾共用 60s
    /// 初始预算 + 自带重试，最长 ~2 分钟转圈）。翻页是用户滚顶触发的轻交互，
    /// 快速失败交给「再点一次」比重挂着好；初始全量拉取仍用 60s+自动重试
    static let pageFetchTimeout: TimeInterval = 20

    /// 超时错误判定（ChannelClient/RelayChannelClient 超时统一 name="TimeoutError"）
    nonisolated static func isTimeoutError(_ error: Error) -> Bool {
        (error as? RPCError)?.name == "TimeoutError"
    }

    /// 拉一页历史行；返回是否还有更早数据（回执 hasMore 缺席时以「非空页」近似）。
    @discardableResult
    func loadHistory(
        conversationID: String, beforeRowId: Int?, retryOnTimeout: Bool = true,
        timeout: TimeInterval = RemoteConversationStore.historyFetchTimeout
    ) async -> Bool {
        await loadHistoryResult(
            conversationID: conversationID,
            beforeRowId: beforeRowId,
            retryOnTimeout: retryOnTimeout,
            timeout: timeout).hasMore
    }

    private func loadHistoryResult(
        conversationID: String, beforeRowId: Int?, retryOnTimeout: Bool = true,
        timeout: TimeInterval = RemoteConversationStore.historyFetchTimeout
    ) async -> (hasMore: Bool, failed: Bool) {
        guard let connection else { return (false, true) }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: conversationID)
        builder.set("limit", 200)
        if let beforeRowId {
            builder.set("beforeRowId", beforeRowId)
        }
        do {
            let result = try await connection.call(
                "zcode-agent", "conversationRowsRangeV4", .json(.object(buildFields(builder))),
                timeout: timeout)
            guard let dict = result.jsonValue?.objectValue else { return (false, false) }
            if let atEpoch = dict["atLogEpoch"]?.stringValue,
               let currentEpoch = conversationWatermarks[conversationID]?.logEpoch,
               !currentEpoch.isEmpty, atEpoch != currentEpoch {
                UserDefaults.standard.set(
                    "rowsRange epoch 失配作废（at=\(atEpoch) current=\(currentEpoch)）",
                    forKey: "diag.rowsrange.\(conversationID.prefix(14))")
                return (false, false)
            }
            // M8：向上翻页游标守卫——只接收严格早于 beforeRowId 的行，防越界或重复行污染窗口
            let pageRows = (dict["rows"]?.arrayValue ?? []).compactMap { row -> RowRecord? in
                guard let rowId = row.objectValue?["rowId"]?.intValue else { return nil }
                if let beforeRowId, rowId >= beforeRowId { return nil }
                return RowRecord(rowId: rowId, json: row)
            }
            var table = rows[conversationID] ?? [:]
            for record in pageRows { table[record.rowId] = record }
            rows[conversationID] = table
            rebuildMessages(conversationID)
            let pageIds = pageRows.map(\.rowId).sorted()
            UserDefaults.standard.set(
                "cursor=\(beforeRowId.map(String.init) ?? "nil") page=\(pageRows.count)"
                    + (pageIds.isEmpty ? "" : " range=[\(pageIds.first!)..\(pageIds.last!)]")
                    + " table=\(table.count)"
                    + " hasMoreField=\(dict["hasMore"]?.boolValue.map(String.init) ?? "absent")"
                    + " respKeys=\(dict.keys.sorted().prefix(8))",
                forKey: "diag.rowsrange.ok")
            loadFailures[conversationID] = nil
            return (dict["hasMore"]?.boolValue ?? (!pageRows.isEmpty), false)
        } catch {
            if retryOnTimeout, beforeRowId == nil, Self.isTimeoutError(error) {
                UserDefaults.standard.set(
                    "rowsRange TIMEOUT 首败，1.2s 后重试一次",
                    forKey: "diag.rowsrange.\(conversationID.prefix(14))")
                try? await Task.sleep(nanoseconds: 1_200_000_000)
                return await loadHistoryResult(
                    conversationID: conversationID, beforeRowId: nil, retryOnTimeout: false)
            }
            let detail: String
            if let rpcError = error as? RPCError {
                detail = "name=\(rpcError.name) msg=\(rpcError.message) detail=\(rpcError.detail.map(String.init(describing:)) ?? "nil")"
            } else {
                detail = String(describing: error)
            }
            UserDefaults.standard.set(
                "rowsRange ERR \(detail)",
                forKey: "diag.rowsrange.\(conversationID.prefix(14))")
            loadFailures[conversationID] = Self.loadFailureText(verb: String(localized: "拉取历史"), error: error)
            return (false, true)
        }
    }

    /// 加载失败 → 用户可读文本（与 diag 键同行同源；RpcError 取 name+message，
    /// 其余原样描述。重试按钮经 messages(in:) 重入——订阅守卫对失败态放行、
    /// rows 空表重新分页拉取）
    nonisolated static func loadFailureText(verb: String, error: Error) -> String {
        if let rpcError = error as? RPCError {
            let base = String(localized: "\(verb)失败 · \(rpcError.name)：\(rpcError.message)")
            // 超时场景注明桌面端可能繁忙（繁忙桌面/大会话初始拉取易超时，已自动重试过仍失败）
            if rpcError.name == "TimeoutError" {
                return base + String(localized: " · 桌面端可能繁忙，可稍后重试")
            }
            return base
        }
        return String(localized: "\(verb)失败 · \(String(describing: error))")
    }

    /// 会话最近一次加载失败文本（nil = 无失败——含「订阅/拉取都成功但行为空」的
    /// 正常空会话；空/载/失败三态由 UI 据此区分）。瞬时传输故障（中继桥退化重建/
    /// 订阅超时）打开会话即触发，重试经 messages(in:) 重入。
    func conversationLoadFailure(in conversationID: String) async -> String? {
        loadFailures[conversationID]
    }

    func buildFields(_ builder: JSONObjectBuilder) -> [String: JSONValue] {
        builder.fields
    }

    // MARK: 行模型 → ChatMessage 映射

    /// 帧路由（ACK 激活屏障口）：订阅回执未抵达期间到达的帧进暂存，subId 落库后
    /// 由 finish 原序回放（官方 conversationProjectionStore「subscriptionId 先入
    /// store 再 activate」同构）；已激活（subId 在案）直通处理。
    func routeConversationFrame(_ conversationID: String, frame: V4TopicFrame) async {
        if conversationSubscriptionIds[conversationID] == nil,
           await frameBarrier.isInFlight(conversationID) {
            await frameBarrier.stage(conversationID, frame: frame)
            return
        }
        handleConversationFrame(conversationID, frame: frame)
    }

    func handleConversationFrame(_ conversationID: String, frame: V4TopicFrame) {
        // 帧过滤（2026-10-08 回归审核轮 §11.2，官方 conversationProjectionStore.ts:606-621 同构）：
        // ① subscriptionId 过滤——旧订阅迟到帧直接丢（退订此前不带 subId 恒无效，桌面侧
        //    旧订阅必然在场，其迟到帧回写旧状态是实害）；帧缺 subId（旧桌面）不过滤。
        // ② fromSeq 连续性——已知水位且 delta 帧断档（fromSeq > 水位+1）时不猜、不写投影、
        //    不推进水位，转全量 resync 恢复；迟到帧（toSeq ≤ 水位）静默丢。
        if let knownSubId = conversationSubscriptionIds[conversationID],
           !frame.subscriptionId.isEmpty, frame.subscriptionId != knownSubId {
            return
        }
        if let (_, lastSeq) = conversationWatermarks[conversationID], frame.snapshot == nil {
            if frame.toSeq <= lastSeq { return }
            // 【实证·上游仓 conversationProjectionStore.ts:988 + transport.ts:184】
            // 增量区间为半开 (fromSeq, toSeq]，连续性充要条件是 fromSeq == lastSeq；
            // 此前写 fromSeq > lastSeq + 1 会漏掉单序号断档（如 last=10, from=11, to=12 丢掉 seq 11）。
            if frame.fromSeq != lastSeq {
                if let subId = conversationSubscriptionIds[conversationID] {
                    if UserDefaults.standard.bool(forKey: "diag.wf.mode") {
                        UserDefaults.standard.set(
                            "帧断档（last=\(lastSeq) from=\(frame.fromSeq)）→ 全量 resync",
                            forKey: "diag.watchdog.\(conversationID.prefix(14))")
                    }
                    Task { await forceFullResync(conversationID: conversationID, subscriptionId: subId) }
                }
                return
            }
        }
        // ③ 旧快照整帧丢弃（2026-11-24 与 Android 同步，用户报障「移动端落后桌面端，
        //    消息被覆盖，新的消息不见只有旧的」）：快照路径此前**没有任何时序校验**——
        //    迟到的 resync/重放快照会把 rows 按旧内容合并甚至整表替换，并把水位写回旧值；
        //    水位一回退，后续新增量又被 `toSeq <= 水位` 当重复帧丢掉（表现为一直落后）。
        //    判据只信确凿的旧证据：同纪元 toSeq 严格小于水位、或哨兵帧 revision 严格更小；
        //    纪元换代或本会话正等待主动触发的 forceFullResync 快照时一律放行。
        if let snapshot = frame.snapshot,
           !fullResyncSnapshotsPending.contains(conversationID) {
            let dict = snapshot.objectValue
            let stale = Self.shouldDropStaleSnapshot(
                frameToSeq: frame.toSeq,
                frameRevision: dict?["revision"]?.intValue,
                watermarkSeq: conversationWatermarks[conversationID]?.seq,
                watermarkEpoch: conversationWatermarks[conversationID]?.logEpoch,
                snapshotEpoch: dict?["logEpoch"]?.stringValue,
                knownRevision: conversationStateRevisions[conversationID])
            if stale { return }
        }
        // 水位记录（resync base）：logEpoch 仅快照携带，缺席沿用旧值
        let previousEpoch = conversationWatermarks[conversationID]?.logEpoch
        let nextEpoch = frame.snapshot?.objectValue?["logEpoch"]?.stringValue ?? previousEpoch
        // 水位只前进不后退：同纪元内取 max（换代时以新帧为准，新纪元 seq 从头编排）
        let previousSeq = conversationWatermarks[conversationID]?.seq
        let nextSeq: Int
        if let nextEpoch, let previousEpoch, nextEpoch == previousEpoch, let previousSeq {
            nextSeq = max(frame.toSeq, previousSeq)
        } else {
            nextSeq = frame.toSeq
        }
        conversationWatermarks[conversationID] = (nextEpoch, nextSeq)
        if let snapshot = frame.snapshot {
            if let dict = snapshot.objectValue {
                // 快照顶层 revision（会话快照可能无 state 键但带顶层 revision——CAS 用）
                if let revision = dict["revision"]?.intValue {
                    conversationStateRevisions[conversationID] = revision
                }
                // 全量 resync 语义标记回收：forceFullResync（base=null）后的第一帧
                // 快照按权威全集整表替换（桌面已移除的行不残留——P2，2026-10-07
                // 审查轮）；常规订阅快照仍按 rowId 键级合并（尾部窗口覆盖，旧行
                // 保留——web 冷/热判定同构）。
                // A9 补齐（2026-10-08 回归审核轮 §11.2）：logEpoch 换代（CLI 重启/
                // 重建/fork 会重新编号 rowId）时同样整表替换——rowId 只在一个 epoch
                // 内有意义，跨纪元键级合并会把两个纪元的行拼进同表（官方
                // conversationProjectionStore.ts:660-671「snapshot → 整体替换」）
                let snapshotEpoch = dict["logEpoch"]?.stringValue
                let epochChanged = previousEpoch != nil && snapshotEpoch != nil
                    && snapshotEpoch != previousEpoch
                let replaceWholeTable =
                    fullResyncSnapshotsPending.remove(conversationID) != nil || epochChanged
                // 快照 rows 双形态（2026-11-26 长会话首帧根修）：上游 wire 真值 = 尾窗
                // 对象形 `{window:[…], totalCount, firstRowId}`【实证·上游仓 snapshot.ts:
                // 511-520 + materialization/index.ts conversationWireSnapshot slice(-60)；
                // web conversationProjectionStore.ts:257 即按对象形读】——旧实现按数组读
                // 恒 nil → **快照行从未上表**，每次进会话白等 600ms 再兜底 rowsRange(200)
                // 全量拉（「长会话加载慢」根因）。平数组形保留兼容（E2E 替身/未知旧桌面）。
                // firstRowId = 全序首行 rowId（window 首行等于它 ⇔ 已到顶）；快照缺席不动旧值。
                let rowsWindow = dict["rows"]?.objectValue
                let rowsArray = rowsWindow?["window"]?.arrayValue ?? dict["rows"]?.arrayValue
                if let firstRowId = rowsWindow?["firstRowId"]?.intValue {
                    conversationFirstRowIds[conversationID] = firstRowId
                }
                if let rowsArray {
                    var table: [Int: RowRecord] = replaceWholeTable
                        ? [:] : (rows[conversationID] ?? [:])
                    for row in rowsArray {
                        if let rowId = row.objectValue?["rowId"]?.intValue {
                            table[rowId] = RowRecord(rowId: rowId, json: row)
                        }
                    }
                    rows[conversationID] = table
                } else if replaceWholeTable {
                    rows[conversationID] = [:]
                }
                // 快照 state 双形态（2026-10-08 回归审核轮 §11.1#1）：上游 main 的
                // conversationSnapshotSchema 已扁平化（queue/pendingInteractions/
                // workflowRuns/goal/plan 等全在快照顶层，snapshot.ts:470-509；CLI 发布
                // 器与 host 转发均扁平直通），旧桌面为嵌套 state 键（真机 diag 实证
                // state.revision）。合并视图 = 嵌套 state ∪ 顶层扁平键——两种桌面
                // 形态下投影都成立；下游（refreshPendingInteractions/applyWorkflowRuns
                // State/goal·plan 面板）继续按统一 merged state 读键。
                let stateKeys: Set<String> = [
                    "control", "availability", "inputRouting", "meta", "sharedContextImport",
                    "config", "modelTransition", "usage", "queue", "pendingInteractions",
                    "pendingCommands", "backgroundWorks", "subagents", "workflowRuns",
                    "goal", "plan", "workspaceHookAdmission", "runtimeInitialization",
                    // v4.0.0 增补（2026-11-24 与 Android 同步）：白名单漏键 = 全量快照
                    // 把这些键**静默丢弃**——活动摘要在 iOS 上一直算不出来即此因
                    "activitySummaryDismissed", "activityAvatarDismissed", "completedActivityCount", "subagentProjection",
                    // G24（2026-11-25）：工作区 MCP 准入待审核快照（snapshot.ts:531-536
                    // {pendingCount, bundleDigest, workspaceIdentity?}，顶层 nullable optional
                    // :592【实证·上游仓】）
                    "workspaceMcpAdmission",
                    // v4.2.0 最新文件改动摘要（snapshot.ts:596）
                    "latestFileChanges",
                ]
                var merged: [String: JSONValue] = dict["state"]?.objectValue ?? [:]
                var hasState = !merged.isEmpty
                for (key, value) in dict where stateKeys.contains(key) {
                    merged[key] = value
                    hasState = true
                }
                // 会话级模型选择的扁平位（上游 session-config.ts:7 为
                // config.modelSelection）：兼容投影到既有 state.modelSelection 读法
                if merged["modelSelection"] == nil || merged["modelSelection"] == .null {
                    let config = dict["config"]?.objectValue
                        ?? dict["state"]?.objectValue?["config"]?.objectValue
                    if let selection = config?["modelSelection"], selection != .null {
                        merged["modelSelection"] = selection
                        hasState = true
                    }
                }
                if hasState {
                    let state = JSONValue.object(merged)
                    snapshotState[conversationID] = state
                    if let revision = merged["revision"]?.intValue {
                        conversationStateRevisions[conversationID] = revision
                    }
                    // 一次性取证：CAS baseRevision 的真实来源（快照顶层/state/帧序号；验收后移除）
                    if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
                       UserDefaults.standard.string(forKey: "diag.rev.dump") == nil {
                        let revisionLike = dict.filter { key, _ in
                            key.lowercased().contains("revision") || key.lowercased().contains("epoch") || key.lowercased().contains("seq")
                        }.map { "\($0)=\(String(describing: $1).prefix(40))" }.joined(separator: " ")
                        UserDefaults.standard.set(
                            "frameSeq=\(frame.toSeq) top[\(revisionLike)] state[revision=\(String(describing: merged["revision"]).prefix(20))]",
                            forKey: "diag.rev.dump")
                        UserDefaults.standard.synchronize()
                    }
                    refreshPendingInteractions(conversationID, state: state)
                    // 重连兜底（用户报障「重连之后审核弹窗没有显示」）：store 重连重建后
                    // pendingInteractions 缓存为空；若快照带 state 但该键缺席（挂起交互
                    // 在断线期间无变化→增量恢复不补发），全量 resync 一次补齐
                    if state.objectValue?["pendingInteractions"] == nil,
                       pendingInteractions[conversationID] == nil,
                       !pendingRecoveryRequested.contains(conversationID) {
                        pendingRecoveryRequested.insert(conversationID)
                        Task { [weak self] in
                            await self?.forceFullResyncForPending(conversationID)
                        }
                    }
                    // workspace hook 审核补拉（web 对齐）：state 声明有 hook 准入
                    // （workspaceHookAdmission 非空——web state schema 键，bundle 取证）
                    // 而 pendingInteractions 缺席/无 hook 交互时，主动
                    // requestWorkspaceHookReview 重发审核（web pending 补拉同路径）。
                    // admission 形状未取证（Vee 在共享 chunk）——digest 宽容读取，
                    // 读不出即静默跳过；每会话每次连接期至多一次。
                    if let admission = state.objectValue?["workspaceHookAdmission"]?.objectValue,
                       admission["bundleDigest"]?.stringValue?.isEmpty == false,
                       currentPendingInteraction(conversationID, kinds: ["workspaceHookReview"]) == nil,
                       !hookReviewRecoveryRequested.contains(conversationID) {
                        hookReviewRecoveryRequested.insert(conversationID)
                        Task { [weak self] in
                            await self?.requestWorkspaceHookReview(conversationID, base: admission)
                        }
                    }
                    // G-008：冷快照必带 workflowRuns（snapshot.ts:497-499——漏这一处，
                    // 刷新/重连后正在跑的 run 会静默消失）；键级整体替换
                    if let runsState = state.objectValue?["workflowRuns"] {
                        applyWorkflowRunsState(conversationID, runsState)
                    }
                    // 面板态（goal/plan/backgroundWorks/subagents）随快照到达
                    yieldPanelState(conversationID)
                }
                // 要求 5：快照内 workflowRun 单数键（旧实现兼容；缺席保持既有缓存）
                if let run = Self.extractWorkflowRun(dict) {
                    workflowRunStates[conversationID] = run
                }
            }
        }
        var stateChanged = false
        for delta in frame.deltas {
            if applyDelta(conversationID, delta) {
                stateChanged = true
            }
        }
        if stateChanged {
            yieldPanelState(conversationID)
        }
        rebuildMessages(conversationID)
    }

    /// 返回 true 表示本条 delta 改变了会话状态/面板投影（state.updated / workflowRun.*），
    /// 由 handleConversationFrame 帧末合并广播一次 yieldPanelState。
    @discardableResult
    func applyDelta(_ conversationID: String, _ delta: JSONValue) -> Bool {
        guard case .object(let dict) = delta else { return false }
        switch dict["op"]?.stringValue {
        case "row.appended":
            guard let row = dict["row"], let rowId = row.objectValue?["rowId"]?.intValue else { return false }
            rows[conversationID, default: [:]][rowId] = RowRecord(rowId: rowId, json: row)
            return false
        case "row.upserted":
            // 【实证·上游仓 apply.ts:87-98】：未加载窗口外 rowId 必须 no-op，禁止凭空插入造成分页空洞
            guard let row = dict["row"], let rowId = row.objectValue?["rowId"]?.intValue else { return false }
            guard rows[conversationID]?[rowId] != nil else { return false }
            rows[conversationID]?[rowId] = RowRecord(rowId: rowId, json: row)
            return false
        case "row.removed":
            guard let fromRowId = dict["fromRowId"]?.intValue else { return false }
            var table = rows[conversationID] ?? [:]
            for key in table.keys where key >= fromRowId {
                table.removeValue(forKey: key)
            }
            rows[conversationID] = table
            if let firstRowId = conversationFirstRowIds[conversationID], fromRowId <= firstRowId {
                conversationFirstRowIds.removeValue(forKey: conversationID)
            }
            return false
        case "row.delta":
            // 流式逐字追加：仅允许作用于流式态行（服务端保证）；path ∈ text|inputText|output.text|summaryText
            guard let rowId = dict["rowId"]?.intValue,
                  let append = dict["append"]?.stringValue else { return false }
            guard var record = rows[conversationID]?[rowId],
                  case .object(var rowDict) = record.json else { return false }
            let path = dict["path"]?.stringValue ?? "text"
            appendText(&rowDict, path: path, append: append)
            record.json = .object(rowDict)
            rows[conversationID]?[rowId] = record
            return false
        case "state.updated":
            guard let patch = dict["patch"]?.objectValue else { return false }
            var current = snapshotState[conversationID]?.objectValue ?? [:]
            for (key, value) in patch {
                current[key] = value // 键级整体替换，不深合并
            }
            let merged = JSONValue.object(current)
            snapshotState[conversationID] = merged
            if let revision = patch["revision"]?.intValue {
                conversationStateRevisions[conversationID] = revision
            }
            refreshPendingInteractions(conversationID, state: merged)
            // G-008：state.updated 的 workflowRuns 键（delta.ts:50；键级整体替换，无深合并）
            if let runsState = patch["workflowRuns"] {
                applyWorkflowRunsState(conversationID, runsState)
            }
            // state.patch 内也可能携带 workflowRun 单数键（旧实现兼容）
            if let run = patch["workflowRun"] {
                workflowRunStates[conversationID] = run
            }
            // 任意非空 state patch 均触发一次面板/状态投影刷新（涵盖 modelSelection/collaborationMode/
            // followupMode/workspaceHookAdmission/workflowRuns/phase 等此前未列举的键）
            return !patch.isEmpty
        case "workflowRun.updated":
            // G-008：专属增量 op 之一（delta.ts:122）——header 键整键替换（run patch +
            // cleared 清除）+ actors/nodes 条目按 (siteId, ordinal) 整条替换/移除；
            // 绝无字段级深合并
            applyWorkflowRunUpdated(conversationID, dict)
            return true
        case "workflowRun.removed":
            // G-008：run 被生产者淘汰（delta.ts:140；只有生产者淘汰且必须说出来）
            if let runId = dict["runId"]?.stringValue,
               var table = workflowRunTables[conversationID] {
                table.runs.removeAll {
                    $0.objectValue?["runId"]?.stringValue == runId
                }
                if let revision = dict["revision"]?.intValue {
                    table.revision = max(table.revision, revision)
                }
                workflowRunTables[conversationID] = table
            }
            workflowRunStates.removeValue(forKey: conversationID)
            return true
        default:
            return false
        }
    }

    /// streamablePath：text | inputText | output.text | summaryText（core.ts 口径）
    func appendText(_ row: inout [String: JSONValue], path: String, append: String) {
        switch path {
        case "text", "inputText", "summaryText":
            let existing = row[path]?.stringValue ?? ""
            row[path] = .string(existing + append)
        case "output.text":
            var output = row["output"]?.objectValue ?? [:]
            let existing = output["text"]?.stringValue ?? ""
            output["text"] = .string(existing + append)
            row["output"] = .object(output)
        default:
            break
        }
    }

    func refreshPendingInteractions(_ conversationID: String, state: JSONValue) {
        if let array = state.objectValue?["pendingInteractions"]?.arrayValue {
            pendingInteractions[conversationID] = .array(array)
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
                UserDefaults.standard.set(
                    "n=\(array.count) kinds=\(array.compactMap { ($0.objectValue?["kind"] ?? $0.objectValue?["payload"]?.objectValue?["kind"])?.stringValue }.joined(separator: ","))",
                    forKey: "diag.pend.\(conversationID.prefix(14))")
            }
        }
        // 会话级模型选择（桌面 composer 改的是会话级选择——workspace 级
        // model-selection.getView/onDidChange 不覆盖会话级变更，chips 同步以此为权威源）
        //
        // 权威源 = **state.config.modelSelection**（2026-11-24 与 Android 同步）：上游
        // session-config.ts:5-7 明确 config 区是「Session 接受并持久化的稀疏选择意图」，
        // switchModelConfig 走 setModel→onModelSelected→config 投影；顶层 state.modelSelection
        // 在真机上会滞后（Android 实证：顶层还是 GLM-5.4、config 已是 deepseek），
        // 且桌面切模的 delta 只带 config 区时，只读顶层**连更新都不会发生**。
        // 顶层仅作旧桌面兜底。
        let configSelection = state.objectValue?["config"]?.objectValue?["modelSelection"]
        let topLevelSelection = state.objectValue?["modelSelection"]
        if let ms = configSelection, !ms.isNull {
            sessionModelSelections[conversationID] = ms
        } else if let ms = topLevelSelection, !ms.isNull {
            sessionModelSelections[conversationID] = ms
        }
        // 会话协作模式（state.config.mode 权威源；nil/空 = 桌面尚未投影，不落）
        if let config = state.objectValue?["config"]?.objectValue,
           let mode = config["mode"]?.stringValue, !mode.isEmpty {
            sessionCollaborationModes[conversationID] = mode
        }
    }

    /// `state.subagents` → 完整子代理投影（v4.0.0 subagentProjectionStateSchema）。
    /// running/ended/endedTotal 三面；旧桌面不发该键 → nil。
    func subagentProjection(in conversationID: String) -> SubagentProjectionState? {
        guard let dict = snapshotState[conversationID]?.objectValue?["subagents"]?.objectValue
        else { return nil }
        func list(_ key: String) -> [SubagentRuntimeSummary] {
            (dict[key]?.arrayValue ?? []).compactMap { item in
                guard let d = item.objectValue, let childId = d["childSessionId"]?.stringValue
                else { return nil }
                func millis(_ v: JSONValue?) -> Int? {
                    // 毫秒数优先、ISO 兜底（复用既有的双形态解析，与服务端两代口径一致）
                    guard let v else { return nil }
                    if let n = v.intValue { return n }
                    if let s = v.stringValue,
                       let date = RemoteConversationStore.workflowRunTimestamp(["t": .string(s)], "t") {
                        return Int(date.timeIntervalSince1970 * 1000)
                    }
                    return nil
                }
                return SubagentRuntimeSummary(
                    childSessionId: childId,
                    subagentType: d["subagentType"]?.stringValue ?? "",
                    title: d["title"]?.stringValue ?? "",
                    summary: d["summary"]?.stringValue,
                    status: d["status"]?.stringValue ?? "",
                    agentId: d["agentId"]?.stringValue,
                    toolCallId: d["toolCallId"]?.stringValue,
                    startedAt: millis(d["startedAt"]),
                    endedAt: millis(d["endedAt"]),
                    parked: d["parked"]?.boolValue ?? false)
            }
        }
        return SubagentProjectionState(
            revision: dict["revision"]?.intValue ?? 0,
            childSessionIds: (dict["childSessionIds"]?.arrayValue ?? []).compactMap { $0.stringValue },
            running: list("running"),
            endedTotal: dict["endedTotal"]?.intValue ?? 0,
            ended: list("ended"))
    }

    /// `state.activitySummaryDismissed` → 活动摘要忽略集（v4.0.0）。
    func activitySummaryDismissed(in conversationID: String) -> ActivitySummaryDismissed? {
        parseActivityDismissed(key: "activitySummaryDismissed", in: conversationID)
    }

    /// `state.activityAvatarDismissed` → 活动计数与头像组边界（v4.2.0）。
    func activityAvatarDismissed(in conversationID: String) -> ActivitySummaryDismissed? {
        parseActivityDismissed(key: "activityAvatarDismissed", in: conversationID)
    }

    func parseActivityDismissed(key: String, in conversationID: String) -> ActivitySummaryDismissed? {
        guard let d = snapshotState[conversationID]?.objectValue?[key]?.objectValue
        else { return nil }
        func ids(_ field: String) -> [String] {
            (d[field]?.arrayValue ?? []).compactMap { $0.stringValue }
        }
        let at: Int? = RemoteConversationStore
            .workflowRunTimestamp(d, "at")
            .map { Int($0.timeIntervalSince1970 * 1000) }
        return ActivitySummaryDismissed(
            at: at,
            workIds: ids("workIds"),
            subagentIds: ids("subagentIds"),
            workflowRunIds: ids("workflowRunIds"))
    }

    /// G24：`state.workspaceMcpAdmission` → 工作区 MCP 待审核快照（pendingCount>0 =
    /// 指示条在场；键缺席/null = 无准入面不渲染）
    func workspaceMcpAdmission(in conversationID: String) -> WorkspaceMcpAdmissionState? {
        guard let d = snapshotState[conversationID]?.objectValue?["workspaceMcpAdmission"]?.objectValue
        else { return nil }
        let count = d["pendingCount"]?.intValue ?? 0
        return WorkspaceMcpAdmissionState(
            pendingCount: count,
            bundleDigest: d["bundleDigest"]?.stringValue,
            workspaceIdentity: d["workspaceIdentity"]?.stringValue)
    }

    /// `state.completedActivityCount` → 完整历史里成功的独立 child 与 Workflow 数（不含 Bash）。
    /// nil = 字段缺席（旧桌面）或完整历史读取失败——两种都不显示计数（不显示 0）。
    func completedActivityCount(in conversationID: String) -> Int? {
        snapshotState[conversationID]?.objectValue?["completedActivityCount"]?.intValue
    }

    /// `state.latestFileChanges` → 最近一轮文件变更摘要（v4.2.0；nil = 无变更/旧桌面）。
    func latestFileChanges(in conversationID: String) -> TurnFileChanges? {
        guard let row = snapshotState[conversationID]?.objectValue?["latestFileChanges"]?.objectValue else {
            return nil
        }
        return Self.parseTurnFileChanges(row, rowId: row["rowId"]?.intValue)
    }

    /// `turnHeader.fileChanges` 解析（同构 Android `RemoteConversationStoreSync.kt`）。
    nonisolated static func parseTurnFileChanges(
        _ row: [String: JSONValue],
        rowId: Int? = nil
    ) -> TurnFileChanges? {
        let ch: [String: JSONValue]
        if let nested = row["fileChanges"]?.objectValue {
            ch = nested
        } else if row["files"] != nil || row["additions"] != nil || row["deletions"] != nil {
            ch = row
        } else {
            return nil
        }
        let files = ch["files"]?.intValue ?? 0
        let additions = ch["additions"]?.intValue ?? 0
        let deletions = ch["deletions"]?.intValue ?? 0
        let reverted = ch["state"]?.stringValue == "reverted"
        let discontinuous = ch["discontinuous"]?.boolValue ?? false
        guard files > 0 || additions > 0 || deletions > 0 || reverted || discontinuous else {
            return nil
        }
        return TurnFileChanges(
            files: files,
            additions: additions,
            deletions: deletions,
            reverted: reverted,
            discontinuous: discontinuous,
            targetRowId: rowId ?? row["rowId"]?.intValue,
            targetEntityId: Self.rowEntityId(row))
    }

    /// 会话协作模式投影（state.config.mode；nil = 桌面尚未投影——订阅快照未到或
    /// 旧桌面无该键。ChatViewModel 以此为 chip 权威显示源，桌面改回/工具路径
    /// enterPlanMode 皆回流，脱钩自愈）
    func sessionCollaborationMode(in conversationID: String) async -> String? {
        sessionCollaborationModes[conversationID]
    }

    /// 会话级模型选择（state.modelSelection：{providerId, modelId, options:{reasoningLevel}}）。
    /// providerId 是 getView 失败时同模型/思考档切换的唯一权威 provider 源（2026-10-09
    /// 真机报障「模型/思考强度不可选但继承正常」根因：getView 空表 → provider 解析
    /// 恒空串 → switchModelConfig 被桌面拒——provider 必填【实证·上游仓 command.ts:211】）
    func sessionModelSelection(in conversationID: String) async -> (model: String, thought: String?, provider: String?)? {
        guard let ms = sessionModelSelections[conversationID]?.objectValue else { return nil }
        guard let model = ms["modelId"]?.stringValue ?? ms["model"]?.stringValue else { return nil }
        let thought = ms["options"]?.objectValue?["reasoningLevel"]?.stringValue
            ?? ms["thought"]?.stringValue
        let provider = (ms["providerId"]?.stringValue ?? ms["provider"]?.stringValue)
            .flatMap { $0.isEmpty ? nil : $0 }
        return (model, thought, provider)
    }

    nonisolated static func parseTimelineMarker(_ row: [String: JSONValue]) -> TimelineMarkerInfo? {
        guard let marker = row["marker"]?.objectValue,
              let type = marker["type"]?.stringValue else { return nil }
        return TimelineMarkerInfo(
            type: type,
            origin: marker["origin"]?.stringValue,
            status: marker["status"]?.stringValue ?? marker["outcome"]?.stringValue,
            fromProvider: marker["fromProvider"]?.stringValue,
            fromModel: marker["fromModel"]?.stringValue,
            toProvider: marker["toProvider"]?.stringValue,
            toModel: marker["toModel"]?.stringValue,
            iteration: marker["iteration"]?.intValue,
            parentSessionId: marker["parentSessionId"]?.stringValue,
            parentRowId: marker["parentRowId"]?.intValue)
    }

    /// turnHeader 行 → 工作流完成卡（纯函数，单测锁定）。只认四件齐备【实证·上游仓
    /// workflowTurnCompletion.ts:35-49 同缝】：origin=="backgroundResult"、
    /// originMeta.backgroundSource=="workflow"、载荷 kind=="terminal" 且
    /// status=="completed"（errored/stopped 不画卡——通知行已说错误；升级/批量/bash/
    /// subagent 通知一律不是）。name 取 originMeta.title（CLI workflowTaskSubject 权威，
    /// 不本地化）；artifacts 上界 8 由服务端保证，客户端不再裁。
    nonisolated static func parseWorkflowCompletionRow(_ row: [String: JSONValue]) -> WorkflowCompletionCard? {
        guard row["kind"]?.stringValue == "turnHeader",
              row["origin"]?.stringValue == "backgroundResult" else { return nil }
        let meta = row["originMeta"]?.objectValue
        guard meta?["backgroundSource"]?.stringValue == "workflow" else { return nil }
        let notification = meta?["workflowNotification"]?.objectValue
        guard notification?["kind"]?.stringValue == "terminal",
              notification?["status"]?.stringValue == "completed" else { return nil }
        let name = (meta?["title"]?.stringValue ?? "").trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return nil }
        let artifacts: [WorkflowCompletionArtifact] = (notification?["artifacts"]?.arrayValue ?? []).compactMap { item in
            guard let d = item.objectValue,
                  let id = d["id"]?.stringValue, !id.isEmpty else { return nil }
            return WorkflowCompletionArtifact(
                id: id,
                kind: d["kind"]?.stringValue ?? "file",
                title: d["title"]?.stringValue,
                version: d["version"]?.intValue ?? 1,
                primary: d["primary"]?.boolValue == true,
                description: d["description"]?.stringValue,
                bytes: nil,
                itemCount: nil)
        }
        return WorkflowCompletionCard(
            runId: meta?["workId"]?.stringValue ?? "",
            name: name,
            durationMs: notification?["durationMs"]?.intValue,
            artifacts: artifacts,
            truncated: notification?["artifactsTruncated"]?.boolValue == true)
    }

    /// `state.control.lastError` → SessionErrorInfo（纯函数，单测锁定）。
    ///
    /// 用户报障「执行错误在 app 端无显示」：web 把 `control.lastError` 渲染成常驻错误横幅
    /// （`ChatErrorBanner`），双端此前**从未读这个键**——快照白名单里它被整体保存，但零消费点，
    /// 于是 provider/runtime/tool/network 四类错误在移动端全部静默。
    ///
    /// 【实证·上游仓 SessionPane.tsx:506-523 `toComposerUiError` 字段直透 +
    /// ChatErrorBanner.tsx:191-215 props】。message 为空即无错误（不画空横幅）。
    nonisolated static func parseSessionError(_ control: [String: JSONValue]?) -> SessionErrorInfo? {
        guard let raw = control?["lastError"]?.objectValue else { return nil }
        let message = (raw["message"]?.stringValue ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !message.isEmpty else { return nil }
        // 详情/追踪 ID 缺失即 nil——web 据此决定「展开详情」钮是否渲染
        func nonEmptyString(_ key: String) -> String? {
            let trimmed = raw[key]?.stringValue?
                .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? nil : trimmed
        }
        return SessionErrorInfo(
            code: raw["code"]?.stringValue ?? "",
            message: message,
            detail: nonEmptyString("detail"),
            traceId: nonEmptyString("traceId"),
            recoverable: raw["recoverable"]?.boolValue == true,
            source: raw["source"]?.stringValue,
            at: raw["at"]?.doubleValue ?? 0)
    }

    /// `state.control.apiRetry` → ApiRetryState（纯函数）。缺 attempt 视为无重试态。
    nonisolated static func parseApiRetry(_ control: [String: JSONValue]?) -> ApiRetryState? {
        guard let raw = control?["apiRetry"]?.objectValue,
              let attempt = raw["attempt"]?.intValue else { return nil }
        return ApiRetryState(
            attempt: attempt,
            maxAttempts: raw["maxAttempts"]?.intValue ?? 0,
            nextRetryAt: raw["nextRetryAt"]?.doubleValue,
            reasonCode: raw["reasonCode"]?.stringValue)
    }

    /// 会话当前投影错误（`ConversationStore.sessionError` 实现）。
    func sessionError(in conversationID: String) -> SessionErrorInfo? {
        Self.parseSessionError(
            (snapshotState[conversationID]?.objectValue?["control"]?.objectValue))
    }

    /// 会话当前 provider 重试态（`ConversationStore.apiRetryState` 实现）。
    func apiRetryState(in conversationID: String) -> ApiRetryState? {
        Self.parseApiRetry(
            (snapshotState[conversationID]?.objectValue?["control"]?.objectValue))
    }

    /// turnHeader 行 → 回合工时投影（纯函数，单测锁定）。
    ///
    /// 【实证·上游仓 conversationTurnWorkSegments.ts:11-48 + 10-protocol-spec.md 4.4.2】
    /// 规则逐条对齐 web `resolveConversationTurnWorkStatus` / `resolveConversationTurnWorkDurationMs`：
    /// - `executionKind == "controlOnly"` → nil（compact/modelChange 等控制轮不显工时，
    ///   否则 `/compact` 轮会凭 session 级 hook 冒出莫名计时）
    /// - 时长：`activeMs` 优先（排除等待的权威工时）→ 否则 `endedAt - startedAt`（≥0）
    ///   → 否则 nil（运行中由 UI 用 startedAt 对当前时钟求差；**完成态绝不吃当前时钟**）
    /// - 状态：`state == running` → running；`completedInterrupted`/`failed` → interrupted；
    ///   其余 → completed
    /// - 全无工时信息且非运行 → nil（不画空状态行）
    nonisolated static func parseTurnWork(_ row: [String: JSONValue]) -> TurnWorkStatus? {
        guard row["executionKind"]?.stringValue != "controlOnly" else { return nil }
        let rawState = row["state"]?.stringValue ?? ""
        let running = rawState == "running"
        let startedAt = row["startedAt"]?.doubleValue
        var durationMs: Int?
        if let active = row["activeMs"]?.intValue {
            durationMs = active
        } else if let started = row["startedAt"]?.doubleValue,
                  let ended = row["endedAt"]?.doubleValue, ended >= started {
            durationMs = Int((ended - started).rounded())
        }
        // 非运行态且没有权威时长 = 无可显示内容（web hasWork 同判）
        guard running || durationMs != nil else { return nil }
        let state: TurnWorkStatus.State
        if running {
            state = .running
        } else if rawState == "completedInterrupted" || rawState == "failed" {
            state = .interrupted
        } else {
            state = .completed
        }
        return TurnWorkStatus(state: state, durationMs: durationMs, startedAt: startedAt)
    }

    /// 工作流产物内容分块读（conversationWorkflowRunArtifactReadV4【实证·上游仓
    /// workflow-artifacts.ts:221-268 + zcodeAgentService.ts:5369-5389】：≤512KiB 一块、
    /// 授权在 CLI 侧 journal 行、sessionId 必须是 run 的 parentSessionId——寻址沿用
    /// applySessionTarget 会话归属 workspace 同族）。拼装至 nextOffset==null，总量随
    /// 上游 ARTIFACT_CAPS.maxFileBytes=20MB 钳制；任一块失败回 nil（UI 层如实上屏）
    func workflowArtifactContent(
        sessionID: String, runId: String, artifactId: String, version: Int
    ) async -> (data: Data, mediaType: String)? {
        guard let connection else { return nil }
        var offset = 0
        var data = Data()
        var mediaType = "application/octet-stream"
        for _ in 0..<40 {
            var builder = JSONObjectBuilder()
            applySessionTarget(&builder, sessionID: sessionID)
            builder.set("runId", runId)
            builder.set("artifactId", artifactId)
            builder.set("version", version)
            builder.set("offset", offset)
            builder.set("limit", 512 * 1024)
            guard let result = try? await connection.call(
                "zcode-agent", "conversationWorkflowRunArtifactReadV4",
                .json(.object(builder.fields))) else { return nil }
            // 回执宽容：顶层 / {result:{…}} 双形态（store 既有读面同口径）
            let value = result.jsonValue
            let dict = value?.objectValue?["dataBase64"] != nil
                ? value?.objectValue : value?["result"]?.objectValue
            guard let b64 = dict?["dataBase64"]?.stringValue,
                  let chunk = Data(base64Encoded: b64) else { return nil }
            if let mt = dict?["mediaType"]?.stringValue, !mt.isEmpty { mediaType = mt }
            data.append(chunk)
            guard let next = dict?["nextOffset"]?.intValue else { break }
            offset = next
        }
        return data.isEmpty ? nil : (data, mediaType)
    }

    /// 行集合 → ChatMessage 序列（mappingToApp 第 2 条）。
    /// 乐观回显去重：服务端同文本 userInput 行抵达后移除在途回显（防快照/重连双气泡）。
    func rebuildMessages(_ conversationID: String) {
        let table = rows[conversationID] ?? [:]
        var result: [ChatMessage] = []
        var serverUserTexts: Set<String> = []
        var serverSourceCommandIds: Set<String> = []
        // 工作流完成卡轮尾落卡（桌面 WorkflowCompletionCard 同位形）：通知行是轮的
        // turnHeader（轮首），卡在轮尾——缓存到下一个轮边界（任一 turnHeader 行）或行
        // 序列末尾再落，digest 文本在前、卡在后（2026-10-09 用户看桌面截图点单）
        var pendingWorkflowCompletion: (rowId: Int, card: WorkflowCompletionCard)?
        // 回合工时投影（2026-11-28 用户「web 底下有工作中和时间，这个要补上」）：
        // turnHeader 是轮边界，`startedAt`/`endedAt`/`activeMs`/`state` 是该轮**权威工时**
        // 【实证·上游仓 conversationTurnWorkSegments.ts:11-22 + protocol-spec 4.4.2】。
        // 此前双端把 turnHeader 只用于工作流完成卡，工时四键全部丢弃——于是
        // 「工作中/已工作 N 秒」在 App 上根本没有数据来源（web 轮头状态行读的正是这几个键）。
        //
        // 落法：记录每个轮边界在 result 中的落点（不进消息流），循环结束后按段统一打标——
        // 避免改动既有十余处 append 调用点（散行在第一个边界之前 → turnIndex 保持 -1）。
        var turnBoundaries: [(start: Int, work: TurnWorkStatus?, changes: TurnFileChanges?)] = []
        for rowId in table.keys.sorted() {
            guard let record = table[rowId],
                  let row = record.json.objectValue,
                  let kind = row["kind"]?.stringValue else { continue }
            if kind == "turnHeader", let pending = pendingWorkflowCompletion {
                result.append(ChatMessage(
                    id: "row-\(pending.rowId)-wfdone", role: .agent, text: "",
                    timestamp: Date(), rowKind: "workflowCompletion",
                    workflowCompletion: pending.card))
                pendingWorkflowCompletion = nil
            }
            switch kind {
            case "userInput":
                let text = row["text"]?.stringValue ?? ""
                serverUserTexts.insert(text)
                if let sourceCommandId = row["sourceCommandId"]?.stringValue, !sourceCommandId.isEmpty {
                    serverSourceCommandIds.insert(sourceCommandId)
                }
                result.append(ChatMessage(
                    id: "row-\(rowId)", role: .user,
                    text: text,
                    timestamp: Date(),
                    // G-014：桌面随行下发的图片/文件附件（截图类用户消息常见）
                    attachments: Self.extractAttachmentRefs(row),
                    // P1-3 编辑重发行游标（userInput 行此前只取 text+attachments；
                    // 仅取 entityId，无 turnId 回退——C-1 修正：游标缺失返回 nil →
                    // UI 不渲染入口、store 拒发，retryTurn 同纪律）
                    entityId: Self.rowEntityId(row),
                    rowKind: "userInput"))
            case "assistantText":
                let state = row["state"]?.stringValue ?? "complete"
                // P1-3 反馈态服务端回读（web 实证 bundle bX(row)：行上 feedback
                // "like"|"dislike"|缺席三态；写命令 setAssistantFeedback 后服务端
                // 行增量回流本字段，重进会话快照行同样携带——缺失即 nil 不虚构）
                let feedback: Bool?
                switch row["feedback"]?.stringValue {
                case "like": feedback = true
                case "dislike": feedback = false
                default: feedback = nil
                }
                result.append(ChatMessage(
                    id: "row-\(rowId)", role: .agent,
                    text: row["text"]?.stringValue ?? "",
                    status: state == "streaming" ? .streaming : .done,
                    timestamp: Date(),
                    // P1-3 助手反馈行游标（仅取 entityId，C-1 修正同上）
                    entityId: Self.rowEntityId(row),
                    rowKind: "assistantText",
                    feedback: feedback))
            case "reasoning":
                // 项 4：reasoning → ThinkingContent 折叠块（不再 💭 前缀平铺进正文流）
                let state = row["state"]?.stringValue ?? "complete"
                let text = row["text"]?.stringValue ?? ""
                guard !text.isEmpty else { continue }
                let messageID = "row-\(rowId)"
                let thinkingState: ThinkingState
                switch state {
                case "streaming":
                    thinkingState = .streaming
                    if reasoningStartedAt[messageID] == nil {
                        reasoningStartedAt[messageID] = Date()
                    }
                case "error", "cancelled", "interrupted", "aborted":
                    thinkingState = .interrupted
                default:
                    thinkingState = .done
                    if let startedAt = reasoningStartedAt[messageID] {
                        reasoningDuration[messageID] = Date().timeIntervalSince(startedAt)
                    }
                }
                result.append(ChatMessage(
                    id: messageID, role: .agent,
                    text: "",
                    status: thinkingState == .streaming ? .streaming : .done,
                    timestamp: Date(),
                    thinking: ThinkingContent(
                        text: text,
                        state: thinkingState,
                        startedAt: reasoningStartedAt[messageID],
                        duration: reasoningDuration[messageID])))
            case "todo", "todos", "plan", "taskPlan", "todoList":
                // 行级 plan/todo 兜底（当前桌面 v4 的 todos 挂在会话 state 而非行；
                // 若服务端未来下发行形态则按宽容 schema 解析）
                if let todos = Self.parseTodoRow(row, rowId: rowId), !todos.isEmpty {
                    result.append(ChatMessage(
                        id: "row-\(rowId)", role: .agent,
                        text: "",
                        status: .done,
                        timestamp: Date(),
                        todos: todos))
                }
            case "toolCall":
                result.append(Self.toolCallRowMessage(
                    row, rowId: rowId, id: "row-\(rowId)", includeRetryCursor: true))
            case "subagent":
                result.append(ChatMessage(
                    id: "row-\(rowId)", role: .agent,
                    text: String(localized: "🤖 子智能体 · \(row["subagentType"]?.stringValue ?? "")：\(row["summaryText"]?.stringValue ?? "")"),
                    timestamp: Date()))
            case "artifact":
                let name = row["displayName"]?.stringValue
                    ?? row["name"]?.stringValue ?? String(localized: "产物")
                let type = row["artifactType"]?.stringValue
                    ?? row["type"]?.stringValue ?? "file"
                result.append(ChatMessage(
                    id: "row-\(rowId)", role: .agent,
                    text: String(localized: "📦 产物 · \(name)（\(type)）"),
                    timestamp: Date(),
                    attachments: Self.extractAttachmentRefs(row)))
            case "unreadable":
                // 服务端对新形态行的降级标记（web ConversationRowView.tsx:2075-2076
                // 「本 build 读不懂该行」中性行同构）——前向兼容：不静默丢行
                let detail = row["detail"]?.stringValue
                    ?? row["message"]?.stringValue
                    ?? String(localized: "本端暂不支持渲染该行")
                result.append(ChatMessage(
                    id: "row-\(rowId)", role: .agent, text: "⚠️ \(detail)",
                    timestamp: Date(), rowKind: "unreadable"))
            case "worktreeCreated":
                // 可展开输出块（web ConversationRowView.tsx:1745-1747）——移动端暂无
                // worktree 面板，按中性行兜底（不静默丢行）
                let name = row["name"]?.stringValue ?? row["worktreeName"]?.stringValue ?? ""
                result.append(ChatMessage(
                    id: "row-\(rowId)", role: .agent,
                    text: String(localized: "🌿 新建工作树\(name.isEmpty ? "" : " · \(name)")"),
                    timestamp: Date(), rowKind: "unreadable"))
            case "turnHeader":
                // 轮边界：记录本轮的权威工时与文件变更投影（含"当前没有消息"的轮——它的工时
                // 可能属于紧随其后的行；落点取当前 result.count，打标阶段按段闭区间）
                turnBoundaries.append((
                    start: result.count,
                    work: Self.parseTurnWork(row),
                    changes: Self.parseTurnFileChanges(row, rowId: rowId)))
                // 工作流完成通知轮（origin=backgroundResult + workflow 通知 terminal
                // completed）→ 轮尾落完成卡；其余 turnHeader 维持不进消息流
                if let card = Self.parseWorkflowCompletionRow(row) {
                    pendingWorkflowCompletion = (rowId, card)
                }
            case "timelineMarker":
                if let marker = Self.parseTimelineMarker(row), marker.isVisible {
                    result.append(ChatMessage(
                        id: "row-\(rowId)", role: .agent, text: "",
                        status: .done, timestamp: Date(),
                        rowKind: "timelineMarker",
                        timelineMarker: marker))
                }
            default:
                // hookInvocation / 不可见 timelineMarker 不进消息流
                break
            }
        }
        if let pending = pendingWorkflowCompletion {
            result.append(ChatMessage(
                id: "row-\(pending.rowId)-wfdone", role: .agent, text: "",
                timestamp: Date(), rowKind: "workflowCompletion",
                workflowCompletion: pending.card))
        }
        // 回合打标（turnIndex + turnWork）：第 i 个边界起、第 i+1 个边界前的所有消息
        // 属于第 i 轮；第一个边界之前的散行（在途回显等）保持 -1 不参与轮尾行。
        // 工时取该轮边界的投影——同一轮内所有消息共享同一份（与 Android emit 同口径）。
        if !turnBoundaries.isEmpty {
            for (offset, boundary) in turnBoundaries.enumerated() {
                let end = offset + 1 < turnBoundaries.count
                    ? turnBoundaries[offset + 1].start : result.count
                guard boundary.start < end else { continue }
                for index in boundary.start..<end {
                    result[index].turnIndex = offset
                    result[index].turnWork = boundary.work
                    result[index].turnChanges = boundary.changes
                }
            }
        }
        // 诊断：行数/消息数/行类型直方图（空列表类问题现场取证）
        let kindHist = Dictionary(
            grouping: table.values.compactMap { $0.json.objectValue?["kind"]?.stringValue },
            by: { $0 })
            .map { "\($0.key):\($0.value.count)" }
            .sorted()
            .joined(separator: ",")
        UserDefaults.standard.set(
            "rows=\(table.count) msg=\(result.count) kinds=[\(kindHist)]",
            forKey: "diag.convbuild.\(conversationID.prefix(14))")
        // §11 diag.feedback.*：行级反馈态回读取证（点赞重载丢失修复的读路径验证；
        // 值=「rowId:like/dislike」列表，空列表=该会话行全无 feedback 字段）
        let feedbackRows = result
            .compactMap { message -> String? in
                guard let value = message.feedback else { return nil }
                return "\(message.id):\(value ? "like" : "dislike")"
            }
            .joined(separator: ",")
        UserDefaults.standard.set(
            feedbackRows.isEmpty ? "none" : feedbackRows,
            forKey: "diag.feedback.\(conversationID.prefix(14))")
        // 在途回显：服务端行 sourceCommandId 与发送 commandId 相等（精确）或同文本
        // （旧行兜底）任一命中即消费掉；未抵达的按锚点插入保持时间序
        // （服务端不回推用户行时，回显应位于其发送后的助手回复之前）
        if var outstanding = pendingLocalSends[conversationID], !outstanding.isEmpty {
            var consumedIDs: [String] = []
            for (echoID, entry) in outstanding
            where serverSourceCommandIds.contains(entry.commandId)
                || serverUserTexts.contains(entry.text) {
                consumedIDs.append(echoID)
            }
            for echoID in consumedIDs {
                outstanding.removeValue(forKey: echoID)
            }
            pendingLocalSends[conversationID] = outstanding
            var insertedCount = 0
            for (echoID, entry) in outstanding.sorted(by: { $0.value.anchor < $1.value.anchor }) {
                let index = min(max(0, entry.anchor + insertedCount), result.count)
                result.insert(ChatMessage(id: echoID, role: .user, text: entry.text, timestamp: Date()),
                              at: index)
                insertedCount += 1
            }
        }
        // 项 3：会话 state.todos（桌面 v4 口径：todos 挂在 state 而非独立行）→ 流末尾
        // 常驻流程面板消息（id 固定 "state-todos"，随 state.updated 增量刷新）。
        // 置于回显插入之后：回显锚点语义仍基于行数，不受面板消息影响。
        // 「显示思考过程」关闭（web isConversationReasoningRowVisible.tsx:2052-2056 同构）：
        // 每轮（自上一条 user 行起计）只保留首条 reasoning，其余隐藏——不删投影行，
        // 仅收敛消息流呈现（ChatView 随设置变更写入 showThinkingProcess 并触发重载）
        if !showThinkingProcess {
            var inTurnReasoningSeen = false
            result = result.compactMap { message in
                if message.role == .user { inTurnReasoningSeen = false; return message }
                if message.thinking != nil {
                    if inTurnReasoningSeen { return nil }
                    inTurnReasoningSeen = true
                }
                return message
            }
        }
        if let stateTodos = Self.parseStateTodos(snapshotState[conversationID]) {
            result.removeAll { $0.id == "state-todos" }
            result.append(ChatMessage(
                id: "state-todos", role: .agent,
                text: "",
                status: .done,
                timestamp: Date(),
                todos: stateTodos))
        }
        // 回显被服务端行消费 / row.removed 等导致列表收缩时，append/update 差分事件
        // 无法表达删除——补发 messagesReplaced 全量事件（ChatViewModel 幂等替换）
        let didShrink = result.count < (lastYieldedMessages[conversationID]?.count ?? 0)
        messages[conversationID] = result
        yieldMessageEvents(conversationID, latest: result)
        if didShrink {
            yieldToAll(.messagesReplaced(
                conversationID: conversationID, messages: messages[conversationID] ?? []))
        }
    }

    /// 行 → 附件引用列表（G-014 宽容解析：attachments 数组（字符串或 {ref} 对象）、
    /// 顶层 ref、artifact 行的 ref 字段；无附件返回空数组）
    nonisolated static func extractAttachmentRefs(_ row: [String: JSONValue]) -> [String] {
        var refs: [String] = []
        func push(_ value: JSONValue?) {
            guard let value else { return }
            if let s = value.stringValue, !s.isEmpty { refs.append(s) }
            if let r = value.objectValue?["ref"]?.stringValue, !r.isEmpty { refs.append(r) }
        }
        if let list = row["attachments"]?.arrayValue { list.forEach(push) }
        if refs.isEmpty { push(row["ref"]) }
        return refs
    }

    /// 行元数据游标提取（P1-3：setAssistantFeedback/editUserQuery/retryTurn/forkAssistant
    /// 的 entityId）。C-1 修正（web 一致性审查报告 §三）：web 语义是 entityId 缺失即
    /// 不构造 target、不出入口（bundle 实证 `e.entityId?{rowId,entityId}:null`，
    /// 无 turnId 回退——turnId 冒充 entityId 被服务端拒）。缺失/空串返回 nil。
    nonisolated static func rowEntityId(_ row: [String: JSONValue]) -> String? {
        guard let id = row["entityId"]?.stringValue, !id.isEmpty else { return nil }
        return id
    }

    func yieldMessageEvents(_ conversationID: String, latest: [ChatMessage]) {
        let previous = lastYieldedMessages[conversationID] ?? []
        // 回显消费即中段变更（尾部「删回显+加行」总数不变，append 语义表达不了——
        // 2026-10-08 用户报障「消息重复」根因：走 append 分支后 ViewModel 里的回显
        // 永不移除）。共享前缀任一 id 错位即发全量 replaced，驱动订阅方整表重建。
        let headDrifted = previous.count > 0
            && zip(previous, latest).contains { $0.id != $1.id }
        // 首帧 / 头部插入（loadOlder 前置历史）/ 收缩：尾部 append 语义表达不了，发全量 replaced
        if previous.isEmpty || previous.first?.id != latest.first?.id || latest.count < previous.count
            || headDrifted {
            yieldToAll(.messagesReplaced(conversationID: conversationID, messages: latest))
        } else {
            for (index, message) in latest.enumerated() where index >= previous.count {
                yieldToAll(.messageAppended(conversationID: conversationID, message: message))
            }
            for message in latest where previous.contains(where: { $0.id == message.id && $0 != message }) {
                yieldToAll(.messageUpdated(conversationID: conversationID, message: message))
            }
        }
        lastYieldedMessages[conversationID] = latest
    }


    func yieldToAll(_ event: ConversationEvent) {
        for continuation in continuations.values {
            continuation.yield(event)
        }
    }

    /// toolName → ToolKind（bash/edit/read/ask/browser 五类；未知归 bash）
    static func mapToolKind(_ toolName: String?) -> ToolKind {
        switch (toolName ?? "").lowercased() {
        // todo 必须**先于** read/write：`TodoList` 含 "list"、`TodoWrite` 含 "write"，
        // 排在后面前者会被吞成「读取」、后者被吞成「编辑」（与 Android ToolDisplay.familyOf
        // 同序；web toolIdentity 的 todo 族优先级同样最高）。
        case let name where name.contains("todo"):
            return .todo
        case let name where name.contains("bash") || name.contains("shell") || name.contains("terminal"):
            return .bash
        case let name where name.contains("edit") || name.contains("write") || name.contains("patch") || name.contains("apply"):
            return .edit
        case let name where name.contains("read") || name.contains("grep") || name.contains("glob") || name.contains("search") || name.contains("list"):
            return .read
        case let name where name.contains("ask") || name.contains("question"):
            return .ask
        case let name where name.contains("browser") || name.contains("navigate"):
            return .browser
        // G1（2026-11-25）：mcp/webfetch/search 三族专属判定（toolIdentity.ts 同序——
        // webfetch 先于 search：WebFetch 含 "fetch"、Grep/Glob 已被 read 族吞，Search
        // 工具名含 "search" 独立族）
        case let name where name.contains("mcp"):
            return .mcp
        case let name where name.contains("webfetch") || name.contains("fetch") || name.contains("web_fetch"):
            return .webfetch
        case let name where name.contains("websearch"):
            return .search
        default:
            return .bash
        }
    }

    /// inputStreaming|pendingApproval|running → .running；success → .done；error|cancelled → .failed
    static func mapToolStatus(_ status: String) -> ToolCallStatus {
        switch status {
        case "success": return .done
        case "error", "cancelled": return .failed
        default: return .running
        }
    }

    /// toolCall 行 → 工具卡消息（主会话 rebuildMessages 与子代理转录 actorTranscript
    /// 共用同一份行映射，防两处漂移；2026-10-08 用户报障「子代理转录只有工具名没有
    /// 具体信息」的根修——原轻量映射只拼 toolName 概要，输入/输出全丢）。
    /// includeRetryCursor=false（子代理只读转录）不带 entityId——G-015 工具卡「重试」
    /// 门槛（entityId 在场才渲染）使转录内天然不出现下发不出去的死入口。
    /// 行 → 工具结果图片列表（2026-11-27）。
    ///
    /// **权威位置**：`output.display.media[]`，单项 `{mimeType, data(base64), artifactUri?}`，
    /// wire 上限 4 条 / data ≤349528 字符【实证·上游仓 toolDisplay.ts:110-120】。
    ///
    /// 宽容三重（历史/变体兼容，失败一律降级为「没有这张图」而非崩）：
    /// ① `display` 可能在 `output` 下，也可能抬到行顶层（`row.display`）—— 两处都试；
    /// ② `media` 也可写作 `images`（上游 cuaScreenshotDetails 递归找 `{mimeType,data}`
    ///    的宽松口径【实证·cuaScreenshotDetails.ts:35-46】）；
    /// ③ 只看 `image/*`——video/pdf 有各自的附件通道，混进来会渲染成坏图。
    nonisolated static func extractToolResultImages(_ row: [String: JSONValue]) -> [ToolCallImage] {
        let displayObjects = [
            row["output"]?.objectValue?["display"]?.objectValue,
            row["display"]?.objectValue,
            row["output"]?.objectValue?["result"]?.objectValue?["display"]?.objectValue,
        ].compactMap { $0 }
        var images: [ToolCallImage] = []
        for display in displayObjects {
            guard let media = (display["media"]?.arrayValue ?? display["images"]?.arrayValue) else {
                continue
            }
            for item in media {
                guard let dict = item.objectValue,
                      let mimeType = dict["mimeType"]?.stringValue
                        ?? dict["mime_type"]?.stringValue,
                      mimeType.hasPrefix("image/") else { continue }
                // 【实证·上游仓 toolDisplay.ts:221】：node_repl_images 使用 base64 键，cua media 使用 data 键
                let base64 = (dict["base64"]?.stringValue ?? dict["data"]?.stringValue)
                    .flatMap { $0.isEmpty ? nil : $0 }
                let artifactUri = dict["artifactUri"]?.stringValue
                    ?? dict["uri"]?.stringValue
                // data 与 artifactUri 都没有 = 无法展示的空条目，不入列
                guard base64 != nil || artifactUri != nil else { continue }
                let fingerprint = String(
                    (base64 ?? artifactUri ?? "").prefix(24).hashValue, radix: 16)
                let image = ToolCallImage(
                    id: "img-\(mimeType)-\(fingerprint)-\(images.count)",
                    mimeType: mimeType,
                    base64: base64,
                    artifactUri: artifactUri)
                if image.isRenderable { images.append(image) }
            }
        }
        return images
    }

    static func toolCallRowMessage(
        _ row: [String: JSONValue], rowId: Int, id: String, includeRetryCursor: Bool
    ) -> ChatMessage {
        let status = row["status"]?.stringValue ?? "running"
        let outputText = row["output"]?.objectValue?["text"]?.stringValue
            ?? row["outputPreview"]?.objectValue?["text"]?.stringValue
            ?? row["progress"]?.objectValue?["previewLine"]?.stringValue
            ?? row["progress"]?.objectValue?["message"]?.stringValue
            ?? row["progress"]?.objectValue?["text"]?.stringValue
        // G-020：workflow 启动类工具调用（CreateWorkflow/AmendWorkflow/StartSavedWorkflow）
        // 宽容取关联 runId（行 result/回执内 runId 键）；G-015：行元数据 entityId 作重试游标
        let toolName = (row["toolName"]?.stringValue ?? "").lowercased()
        let workflowRunId = toolName.contains("workflow")
            ? (row["result"]?.objectValue?["runId"]?.stringValue
                ?? row["runId"]?.stringValue
                ?? row["output"]?.objectValue?["runId"]?.stringValue)
            : nil
        let outputDisplay = row["output"]?.objectValue?["display"]?.objectValue
        let rowDisplay = row["display"]?.objectValue
        let toolCall = ToolCall(
            id: row["toolCallId"]?.stringValue ?? "tool-\(rowId)",
            kind: Self.mapToolKind(row["toolName"]?.stringValue),
            target: row["inputText"]?.stringValue ?? row["toolName"]?.stringValue ?? "",
            status: Self.mapToolStatus(status),
            duration: nil,
            addedLines: outputDisplay?["additions"]?.intValue
                ?? rowDisplay?["additions"]?.intValue
                ?? rowDisplay?["addedLines"]?.intValue,
            removedLines: outputDisplay?["deletions"]?.intValue
                ?? rowDisplay?["deletions"]?.intValue
                ?? rowDisplay?["removedLines"]?.intValue,
            output: outputText,
            diff: nil,
            entityId: includeRetryCursor ? row["entityId"]?.stringValue : nil,
            workflowRunId: workflowRunId,
            images: Self.extractToolResultImages(row))
        // 2026-11-25 批5（design-spec §3.4）：TodoWrite/TodoRead 工具行解析出待办清单
        // → 消息携带 todos，ToolCallCardView 的 .todo 族渲染结构化待办卡（不再裸 JSON）；
        // 解析不出（非清单形状/整组失败）回退原始工具卡
        let todoSteps = ToolPlanAdapter.isTodoPlanToolName(row["toolName"]?.stringValue)
            ? ToolPlanAdapter.planSteps(inputText: row["inputText"]?.stringValue, outputText: outputText)
            : nil
        return ChatMessage(
            id: id, role: .agent,
            text: "",
            status: status == "running" || status == "inputStreaming" || status == "pendingApproval" ? .streaming : .done,
            timestamp: Date(),
            toolCall: toolCall,
            todos: todoSteps,
            // 工具结果的 artifact 引用（2026-11-28，用户第三次报障「图片还是不能查看」）。
            //
            // 真机 diag 实证：Read 读图后桌面把字节落成
            // `zcode-artifact://sess_…/tool-result-…`（diag.attachment.last 显示
            // mediaType=image/png bytes=162781——**能读到**），而 toolCallRowMessage
            // 此前**不提取任何 ref**，于是 AttachmentStripView 永远收不到图。
            // 直接复用 userInput/artifact 行同一个 extractAttachmentRefs（宽容多键），
            // 命中即由现成的 AttachmentStripView（attachmentPreview 分块读 →
            // 缩略图 → 全屏 → 存相册）渲染，无需另起通道。
            attachments: Self.extractAttachmentRefs(row))
    }

    // MARK: plan/todo 步骤解析（项 3）

    /// 会话 state → [TodoItem]（2026-11-25 批5 待办统一，design-spec §3.4）：
    /// 权威源 = `state.plan.items`（v4.0.0 planStateSchema【实证·上游仓 snapshot.ts:504-507】
    /// items[] = {id, content, status: pending|inProgress|completed}；web「待办」胶囊
    /// PlanStatusSection 同源）；旧键 `todos / todoGroups.todos`（todos[] = {content,
    /// status, priority}）保留兜底。plan.items 在场但整组不可解析 → 返回 nil（权威
    /// 缺席不落旧键，防两源拼凑）。空/缺失返回 nil（不渲染面板）。
    static func parseStateTodos(_ state: JSONValue?) -> [TodoItem]? {
        guard let dict = state?.objectValue else { return nil }
        if let planItems = dict["plan"]?.objectValue?["items"]?.arrayValue {
            if let todos = parseTodoItems(planItems, idPrefix: "plan-item") {
                return todos
            }
            if !planItems.isEmpty { return nil }
        }
        let items = dict["todos"]?.arrayValue
            ?? dict["todoGroups"]?.objectValue?["todos"]?.arrayValue
            ?? []
        return parseTodoItems(items, idPrefix: "state-todo")
    }

    /// 行级 todo/plan 兜底解析：行内 todos/items/steps/plan 数组，或行本身即单条 todo
    static func parseTodoRow(_ row: [String: JSONValue], rowId: Int) -> [TodoItem]? {
        let items = row["todos"]?.arrayValue
            ?? row["items"]?.arrayValue
            ?? row["steps"]?.arrayValue
            ?? row["plan"]?.arrayValue
        if let items, !items.isEmpty {
            return parseTodoItems(items, idPrefix: "row-todo-\(rowId)")
        }
        // 单条形态：行自身携带 content/title + status
        if let title = row["content"]?.stringValue ?? row["title"]?.stringValue ?? row["label"]?.stringValue,
           !title.isEmpty {
            let status = row["status"]?.stringValue ?? row["state"]?.stringValue ?? "pending"
            return [TodoItem(
                id: row["id"]?.stringValue ?? "row-todo-\(rowId)",
                title: title,
                state: mapTodoStatus(status))]
        }
        return nil
    }

    static func parseTodoItems(_ items: [JSONValue], idPrefix: String) -> [TodoItem]? {
        var todos: [TodoItem] = []
        for (index, item) in items.enumerated() {
            guard let dict = item.objectValue else { continue }
            // 步骤标题：content（桌面 v4）为主，title/label/text 兼容
            guard let title = dict["content"]?.stringValue
                ?? dict["title"]?.stringValue
                ?? dict["label"]?.stringValue
                ?? dict["text"]?.stringValue,
                  !title.isEmpty else { continue }
            todos.append(TodoItem(
                id: dict["id"]?.stringValue ?? "\(idPrefix)-\(index)",
                title: title,
                state: mapTodoStatus(
                    dict["status"]?.stringValue ?? dict["state"]?.stringValue ?? "pending")))
        }
        return todos.isEmpty ? nil : todos
    }

    /// 步骤状态宽容映射：completed→done；in_progress/inprogress→now（planStateSchema
    /// 的 inProgress 小写归一——此前混写 case "inProgress" 在 lowercased 值上永不命中）；
    /// failed/error→failed（朱批 扩展）
    static func mapTodoStatus(_ raw: String) -> TodoState {
        switch raw.lowercased() {
        case "completed", "done", "success": return .done
        case "in_progress", "inprogress", "running", "active", "now": return .now
        case "failed", "error", "cancelled", "aborted": return .failed
        default: return .todo
        }
    }


    /// 旧快照判定（纯函数，可单测）：只信**确凿的旧证据**，宁放勿误杀。
    ///
    /// 背景（2026-11-24 与 Android 同步修）：用户报障「移动端落后桌面端，消息被覆盖，
    /// 新的消息不见只有旧的」。快照帧此前没有任何时序校验——迟到的 resync/重放快照会
    /// 把 rows 按旧内容合并甚至整表替换、并把水位写回旧值；水位一回退，后续新增量又被
    /// `toSeq <= 水位` 当重复帧丢掉，表现为「一直落后、只看到旧的」。
    ///
    /// 三条判据（任一成立即丢）：
    /// 1. **纪元换代优先认新**：快照 logEpoch 与水位不同 → 不丢（CLI 重启/fork 会重新
    ///    编号 rowId，seq 从头编排，按 seq 比必误杀）。
    /// 2. `toSeq > 0` 且不大于已知水位 → 旧帧（`toSeq == 0` 是部分桌面的快照哨兵，不据此判）。
    /// 3. 快照 revision 严格小于已知会话 revision → 旧状态。
    static func shouldDropStaleSnapshot(
        frameToSeq: Int,
        frameRevision: Int?,
        watermarkSeq: Int?,
        watermarkEpoch: String?,
        snapshotEpoch: String?,
        knownRevision: Int?
    ) -> Bool {
        if let snapshotEpoch, let watermarkEpoch, snapshotEpoch != watermarkEpoch {
            return false
        }
        // ⚠ 判据必须**互斥**（2026-11-25 回归修正）：seq 有值就只由 seq 决定。
        // 曾把 revision 当独立判据叠加，而「快照顶层 revision」与「state.updated patch.revision」
        // 未必同源同域——那样一个 toSeq 更新的合法快照会被 revision 单独判死，
        // 连带把快照携带的 pendingInteractions（审批卡）一起丢掉（用户报「iOS 端审批没看到」）。
        // revision 只在哨兵帧（toSeq == 0，seq 无法判定）时才作为兜底证据。
        // 仅当 toSeq 严格小于已知水位时判旧；等水位快照（如空闲 resync / 换订快照）放行。
        if frameToSeq > 0, let watermarkSeq { return frameToSeq < watermarkSeq }
        if let frameRevision, let knownRevision, frameRevision < knownRevision { return true }
        return false
    }
}
