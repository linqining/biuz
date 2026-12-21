import XCTest
@testable import ZhupiMobile

// MARK: - ProtocolSchema 引擎 + CommandSchemas 词表/ACK 单测（构造与校验同源的门面）

final class ProtocolSchemaTests: XCTestCase {

    // MARK: 引擎语义（zod 映射）

    private let shape = PObjectShape(fields: [
        "a": .required(.nonEmptyString),
        "b": .optional(.integer(min: 0, max: 10)),
    ])

    func testStripRemovesUnknownKeyWithWarning() {
        // zod 默认 strip：未知键剥离后放行，但本地显性告警（上游此路静默）
        let result = PValidator.validate(
            .object(["a": .string("x"), "junk": .int(1)]),
            schema: .object(shape))
        XCTAssertTrue(result.isValid)
        XCTAssertEqual(result.value?.objectValue?.keys.sorted(), ["a"])
        XCTAssertTrue(result.warnings.contains { $0.contains("junk") })
    }

    func testStrictRejectsUnknownKey() {
        let strict = PObjectShape(fields: ["a": .required(.string)], strict: true, deny: [])
        let result = PValidator.validate(
            .object(["a": .string("x"), "junk": .int(1)]), schema: .object(strict))
        XCTAssertFalse(result.isValid)
        XCTAssertTrue(result.errors.contains { $0.contains("junk") })
    }

    func testRequiredKeyMissingIsError() {
        let result = PValidator.validate(.object([:]), schema: .object(shape))
        XCTAssertFalse(result.isValid)
        // 双语稳健：断言路径前缀（zh「a: 缺失必填键」/ en「a: missing required key」
        // 同构）——错误文案已本地化，en 态下中文关键词不在场，不锁自然语言措辞
        XCTAssertTrue(result.errors.contains { $0.contains("a:") })
    }

    func testNullableRequiredKeyMustBePresentButMayBeNull() {
        // 信封 sessionId 语义（A1）：键缺席=错；null=对
        let nullableShape = PObjectShape(fields: ["sessionId": .requiredNullable(.nonEmptyString)])
        XCTAssertFalse(PValidator.validate(.object([:]), schema: .object(nullableShape)).isValid)
        XCTAssertTrue(PValidator.validate(
            .object(["sessionId": .null]), schema: .object(nullableShape)).isValid)
        XCTAssertTrue(PValidator.validate(
            .object(["sessionId": .string("sess_1")]), schema: .object(nullableShape)).isValid)
    }

    func testEnumRejectsWrongValue() {
        // A-1 教训回归：setAssistantFeedback 值域 like|dislike，positive/negative 必拒
        let feedback = PObjectShape(fields: [
            "feedback": .requiredNullable(.enumeration("like", "dislike"))])
        XCTAssertFalse(PValidator.validate(
            .object(["feedback": .string("positive")]), schema: .object(feedback)).isValid)
        XCTAssertTrue(PValidator.validate(
            .object(["feedback": .string("like")]), schema: .object(feedback)).isValid)
        XCTAssertTrue(PValidator.validate(
            .object(["feedback": .null]), schema: .object(feedback)).isValid)
    }

    func testDenyKeyIsHardErrorEvenInStripMode() {
        // 服务端注入字段（connectionId 等）：携带即违规（A11/v1.14 先例）
        let result = PValidator.validate(
            .object(["a": .string("x"), "connectionId": .string("forged")]),
            schema: .object(shape))
        XCTAssertFalse(result.isValid)
        XCTAssertTrue(result.errors.contains { $0.contains("connectionId") })
    }

    func testStrictBase64PaddingAndSizeLimit() {
        XCTAssertEqual(PValidator.strictBase64ByteLength("QQ=="), 1)   // "A"
        XCTAssertEqual(PValidator.strictBase64ByteLength("QUI="), 2)   // "AB"
        XCTAssertEqual(PValidator.strictBase64ByteLength("QUJD"), 3)   // "ABC"，无 padding
        XCTAssertNil(PValidator.strictBase64ByteLength("QQ="))         // 长度非 4 倍数
        XCTAssertNil(PValidator.strictBase64ByteLength("QQ==Q"))       // '=' 出现在尾部之外
        XCTAssertNil(PValidator.strictBase64ByteLength("===="))        // padding >2
        XCTAssertNil(PValidator.strictBase64ByteLength("QUJ!"))        // 非字母表

        let chunk = PSchema.strictBase64(maxBytes: 512 * 1024)
        XCTAssertTrue(PValidator.validate(.string("QUJD"), schema: chunk).isValid)
        XCTAssertFalse(PValidator.validate(.string("QUJD"), schema: .strictBase64(maxBytes: 2)).isValid)
    }

    func testArrayElementAndMaxItems() {
        let schema = PSchema.array(.nonEmptyString, maxItems: 1)
        XCTAssertTrue(PValidator.validate(
            .array([.string("x")]), schema: schema).isValid)
        XCTAssertFalse(PValidator.validate(
            .array([.string("x"), .string("y")]), schema: schema).isValid)
        XCTAssertFalse(PValidator.validate(
            .array([.string("")]), schema: schema).isValid)
    }

    // MARK: 权威词表（上游 v4.2.0 command.ts:411-437 逐字）

    func testCASVocabularyMatchesUpstream() {
        let expectedCAS: Set<String> = [
            "applyFileRewind", "forkAssistant", "editUserQuery", "retryTurn",
            "setAssistantFeedback", "sendQueuedNow", "reorderQueueItem",
            "deleteQueueItem", "setAutoDrain", "switchModelConfig",
            "switchCollaborationMode", "setFollowupMode", "pauseGoal", "resumeGoal",
        ]
        XCTAssertEqual(CommandSchemas.commandsRequiringBaseRevision, expectedCAS)
        XCTAssertEqual(CommandSchemas.commandsRequiringBaseRevision.count, 14)
        let expectedRowTargeting: Set<String> = [
            "applyFileRewind", "forkAssistant", "editUserQuery", "retryTurn",
            "setAssistantFeedback", "setHighspeedMetrics",
        ]
        XCTAssertEqual(CommandSchemas.rowTargetingCommands, expectedRowTargeting)
        // v4.2.0：setHighspeedMetrics 仅需 baseLogEpoch（行定位），不走 baseRevision CAS；其余 5 条仍属 CAS 子集
        XCTAssertTrue(
            CommandSchemas.rowTargetingCommands
                .subtracting(["setHighspeedMetrics"])
                .isSubset(of: CommandSchemas.commandsRequiringBaseRevision))
    }

    func testRowTargetIsStrict() {
        // core.ts:10-15 conversationRowTargetSchema .strict()
        let result = PValidator.validate(
            .object(["rowId": .int(3), "entityId": .string("e1"), "extra": .bool(true)]),
            schema: CommandSchemas.rowTarget())
        XCTAssertFalse(result.isValid)
        XCTAssertTrue(result.errors.contains { $0.contains("extra") })
        XCTAssertTrue(PValidator.validate(
            .object(["rowId": .int(3), "entityId": .string("e1")]),
            schema: CommandSchemas.rowTarget()).isValid)
    }

    func testAttachmentBeginParamsEnforceLimitsAndRegex() {
        func beginDict() -> [String: JSONValue] {
            [
                "uploadId": .string("u.1_-x:y"),
                "sessionId": .string("sess_1"),
                "fileName": .string("a.png"),
                "mime": .string("image/png"),
                "totalBytes": .int(1024),
                "totalChunks": .int(1),
                "checksum": .string("sha256:" + String(repeating: "a", count: 64)),
            ]
        }
        let schema = PSchema.object(CommandSchemas.attachmentBeginParamsShape())
        XCTAssertTrue(PValidator.validate(.object(beginDict()), schema: schema).isValid)

        var over = beginDict()
        over["totalBytes"] = .int(CommandSchemas.attachmentMaxBytes + 1)
        XCTAssertFalse(PValidator.validate(.object(over), schema: schema).isValid)

        var badChecksum = beginDict()
        badChecksum["checksum"] = .string("md5:xyz")
        XCTAssertFalse(PValidator.validate(.object(badChecksum), schema: schema).isValid)

        var forged = beginDict()
        forged["connectionId"] = .string("forged")
        XCTAssertFalse(PValidator.validate(.object(forged), schema: schema).isValid)
    }

    // MARK: ACK 解析（command.ts:430-443 + 中继 ack 包裹宽容）

    func testAckParsingTopLevelAndWrapped() {
        let top = CommandAck(.object([
            "status": .string("accepted"), "revisionAtDecision": .int(5)]))
        XCTAssertEqual(top.status, "accepted")
        XCTAssertFalse(top.isFailure)

        let wrapped = CommandAck(.object(["ack": .object([
            "status": .string("rejected"),
            "reasonCode": .string("proto.invalidPayload"),
            "message": .string(#"[{"code":"invalid_enum_value","message":"Invalid enum value"}]"#),
        ])]))
        XCTAssertTrue(wrapped.isFailure)
        XCTAssertEqual(wrapped.reasonCode, "proto.invalidPayload")
        // zod issue 数组形态：取首条 message 字段
        XCTAssertTrue(wrapped.failureText?.contains("Invalid enum value") == true)
    }

    func testAckFailureVocabulary() {
        for status in ["rejected", "stale", "failed"] {
            XCTAssertTrue(CommandAck(.object(["status": .string(status)])).isFailure, status)
        }
        for status in ["accepted", "duplicate", "noop"] {
            XCTAssertFalse(CommandAck(.object(["status": .string(status)])).isFailure, status)
        }
        // 宽容：status 缺席（旧桌面）与非词表遗留值（applied/ok 旧通道回执）按成功
        XCTAssertFalse(CommandAck(.object(["commandId": .string("c")])).isFailure)
        XCTAssertFalse(CommandAck(.object(["status": .string("applied")])).isFailure)
    }

    /// 权威成功判定（2026-10-09「计划模式丢失」修复）：落本机持久化/chip 态只认
    /// 六态词表内非失败态；status 缺席/词表外 = 未知态，读面宽容但不得落盘
    func testAckAuthoritativeSuccess() {
        for status in ["accepted", "duplicate", "noop"] {
            let ack = CommandAck(.object(["status": .string(status)]))
            XCTAssertTrue(ack.isAuthoritativeSuccess, status)
            XCTAssertFalse(ack.isFailure, status)
        }
        // 未知态：读面宽容（isFailure=false）但非权威成功
        let absent = CommandAck(.object(["commandId": .string("c")]))
        XCTAssertFalse(absent.isFailure, "宽容成功读面不变")
        XCTAssertFalse(absent.isAuthoritativeSuccess, "status 缺席不得落盘")
        let legacy = CommandAck(.object(["status": .string("applied")]))
        XCTAssertFalse(legacy.isFailure)
        XCTAssertFalse(legacy.isAuthoritativeSuccess, "词表外遗留值不得落盘")
        for status in ["rejected", "stale", "failed"] {
            let ack = CommandAck(.object(["status": .string(status)]))
            XCTAssertTrue(ack.isFailure, status)
            XCTAssertFalse(ack.isAuthoritativeSuccess, status)
        }
    }

    func testFirstReadableMessagePlainVsZod() {
        XCTAssertEqual(CommandAck.firstReadableMessage("boom"), "boom")
        XCTAssertEqual(
            CommandAck.firstReadableMessage(#"code=x,"message": "预期 string"更多"#),
            "预期 string")
        XCTAssertNil(CommandAck.firstReadableMessage(nil))
        XCTAssertNil(CommandAck.firstReadableMessage(""))
        // 超长原文截断
        XCTAssertEqual(CommandAck.firstReadableMessage(String(repeating: "a", count: 300))?.count, 160)
    }

    func testClientPrefixedRejectionReadsAsLocalBlock() {
        // client.* 前缀 = 本地拒发（命令未发出）——failureText 必须区分「本地拦截」
        // 与「桌面端拒绝」两支（2026-10-08 用户反馈：本地拒发误导排查方向）。
        // 双语稳健：断言结构信号（reasonCode 原文在场 / 异支词表缺席），不锁自然
        // 语言措辞——failureText 已本地化，en 态下中文措辞不在场
        let local = CommandAck(.object([
            "status": .string("rejected"),
            "reasonCode": .string("client.casRevisionUnavailable"),
            "message": .string("会话状态 revision 未就绪（快照未到达），命令未发出"),
        ]))
        XCTAssertTrue(local.isFailure)
        let localText = local.failureText ?? ""
        XCTAssertTrue(localText.contains("client.casRevisionUnavailable"), localText)
        XCTAssertTrue(localText.contains("revision"), localText)
        XCTAssertFalse(localText.contains("proto.invalidPayload"), localText)

        // 服务端拒因走另一支（reasonCode 同样原样在场）
        let remote = CommandAck(.object([
            "status": .string("rejected"),
            "reasonCode": .string("proto.invalidPayload"),
            "message": .string("Invalid input"),
        ]))
        let remoteText = remote.failureText ?? ""
        XCTAssertTrue(remoteText.contains("proto.invalidPayload"), remoteText)
        XCTAssertFalse(remoteText.contains("client.casRevisionUnavailable"), remoteText)
    }

    func testHandshakeRequiredDetection() {
        // 真机取证形态：name="Error"、message="fault.connection.handshakeRequired"
        let err = RPCError(message: "fault.connection.handshakeRequired", name: "Error")
        XCTAssertTrue(err.isHandshakeRequired)
        XCTAssertFalse(RPCError(message: "RPC 超时", name: "TimeoutError").isHandshakeRequired)
    }

    // MARK: 2026-12-20 UI 走查——存活探测「服务端 fault ≠ 死连接」回归门

    func testTransportFailureClassification() {
        // 客户端本地抛出（无 detail）且 name 属传输词表 = 这条连接不可信
        XCTAssertTrue(RPCError(message: "RPC 超时：zcode-agent.listSessions", name: "TimeoutError").isTransportFailure)
        XCTAssertTrue(RPCError(message: "连接已关闭", name: "ConnectionClosed").isTransportFailure)
        XCTAssertTrue(RPCError(message: "未连接桌面端", name: "NotConnected").isTransportFailure)
        XCTAssertTrue(RPCError(message: "通道未就绪（state=Closed）", name: "NotInitialized").isTransportFailure)
        XCTAssertTrue(RPCError(message: "发送失败", name: "SendFailed").isTransportFailure)
        // 服务端 fault 恒携 detail 错误对象——回执到了就证明连接是活的（即便名为 TimeoutError）
        let fault = RPCError(
            message: "stub.methodNotImplemented:conversationRowsRangeV4",
            name: "TimeoutError",
            detail: .object(["name": .string("TimeoutError")])
        )
        XCTAssertFalse(fault.isTransportFailure)
        XCTAssertFalse(RPCError(message: "未知 RPC 错误", name: "Error").isTransportFailure)
        XCTAssertFalse(RPCError(message: "fault.connection.handshakeRequired", name: "Error").isTransportFailure)
    }

    // MARK: 2026-12-21 UI 走查 F-1——网络恢复触发掉线自动重连（Android onNetworkRestored 同构）回归门

    /// 判定纯函数：只在「曾连接后掉线、退避窗口已耗尽」的 .disconnected 触发；自动重连进行中 /
    /// 10s 节流窗内 / 从未连上的 .connectFailed / 连接流程中一律不动。
    @MainActor
    func testNetworkRestoredReconnectPolicy() {
        let server = ServerConfig(id: "s", name: "desktop", host: "127.0.0.1", port: 1, useTLS: false, token: "")
        let now = Date()
        func triggers(_ mode: AppSession.Mode, auto: Bool = false, lastStarted: Date? = nil) -> Bool {
            AppSession.networkRestoredTriggersReconnect(
                mode: mode, isAutoReconnecting: auto, lastStartedAt: lastStarted, now: now)
        }
        XCTAssertTrue(triggers(.disconnected(server, "连接已关闭")), "掉线态 + 窗口已耗尽 → 触发")
        XCTAssertTrue(triggers(.disconnected(server, "x"), lastStarted: now.addingTimeInterval(-11)), "过 10s 节流窗 → 触发")
        XCTAssertFalse(triggers(.disconnected(server, "x"), lastStarted: now.addingTimeInterval(-9.9)), "节流窗内不重复触发")
        XCTAssertFalse(triggers(.disconnected(server, "x"), auto: true), "自动重连进行中不重复起循环")
        XCTAssertFalse(triggers(.connected(server)))
        XCTAssertFalse(triggers(.connecting(server)))
        XCTAssertFalse(triggers(.connectFailed(server, .timeout(endpoint: "server-info"))), "从未连上不走网络恢复面")
        XCTAssertFalse(triggers(.demo))
    }

    // MARK: 2026-12-21 UI 走查 F-2——活体掉线门页「上次连接」回归门（Android applyConnectSuccess 同构）

    /// 落点服务器：记本次连接时间（覆盖旧值）、名称缺省时回填桌面端自报名（已有名称不覆盖），
    /// 其余字段原样——mode 持有的与注册表写入的是同一份。
    @MainActor
    func testConnectedLandingServerCarriesThisConnection() {
        let stale = Date(timeIntervalSince1970: 1_700_000_000)
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let unnamed = ServerConfig(
            id: "s1", name: nil, host: "127.0.0.1", port: 3000, useTLS: false, token: "t",
            lastConnectedAt: stale, preferredWorkspacePath: "/w")
        let landed = AppSession.connectedLandingServer(unnamed, desktopName: "书桌上的 Mac", now: now)
        XCTAssertEqual(landed.lastConnectedAt, now, "落点服务器带本次连接时间（不是连接前的旧值）")
        XCTAssertEqual(landed.name, "书桌上的 Mac", "名称缺省回填桌面端自报名")
        XCTAssertEqual(landed.id, unnamed.id)
        XCTAssertEqual(landed.host, unnamed.host)
        XCTAssertEqual(landed.port, unnamed.port)
        XCTAssertEqual(landed.token, unnamed.token)
        XCTAssertEqual(landed.preferredWorkspacePath, "/w")
        XCTAssertNil(landed.relay)

        let named = ServerConfig(
            id: "s2", name: "我的电脑", host: "127.0.0.1", port: 3000, useTLS: false, token: "t")
        let landedNamed = AppSession.connectedLandingServer(named, desktopName: "别名", now: now)
        XCTAssertEqual(landedNamed.name, "我的电脑", "已有名称不被桌面端自报名覆盖")
        XCTAssertEqual(landedNamed.lastConnectedAt, now, "首次连接（旧值为空）也要带上本次时间")
        XCTAssertEqual(unnamed.lastConnectedAt, stale, "值类型：入参不被改动")
    }

    /// 接线守卫：finishConnected 必须 `mode = .connected(updated)`（落点服务器），注册表写入的也是
    /// 同一份；`relayReconnected` 的 `mode = .connected(server)` 是传输层内部重连复位、不在此列。
    func testConnectedModeHoldsLandingServer() throws {
        let source = try String(
            contentsOf: URL(fileURLWithPath: #filePath)
                .deletingLastPathComponent()
                .deletingLastPathComponent()
                .appendingPathComponent("ZhupiMobileApp/Sources/Services/Remote/AppSession.swift"),
            encoding: .utf8)
        guard let finish = source.range(of: "private func finishConnected(server: ServerConfig, info: ServerRemoteInfo) async {"),
              let helper = source.range(of: "static func connectedLandingServer(") else {
            return XCTFail("finishConnected / connectedLandingServer 锚点缺失")
        }
        let body = String(source[finish.lowerBound..<helper.lowerBound])
        XCTAssertTrue(body.contains("let updated = Self.connectedLandingServer(server, desktopName: info.name)"),
                      "finishConnected 未经落点服务器构造")
        XCTAssertTrue(body.contains("mode = .connected(updated)"), "mode 必须持有落点服务器（不是连接前的 server）")
        XCTAssertFalse(body.contains("mode = .connected(server)"), "mode 回退成连接前的旧对象")
        XCTAssertTrue(body.contains("ServerRegistry.upsert(updated)"), "注册表写入的须是同一份落点服务器")
    }

    /// 接线守卫（NWPathMonitor 本体在模拟器上无法独立断网实测——切宿主网络会波及并行工作线）：
    /// 监视器必须在 AppSession 初始化里启动、只认 `.satisfied`、回调跳回 MainActor、
    /// 判定走 [AppSession.networkRestoredTriggersReconnect]。
    func testNetworkPathMonitorWiredIntoAppSession() throws {
        let source = try String(
            contentsOf: URL(fileURLWithPath: #filePath)
                .deletingLastPathComponent()
                .deletingLastPathComponent()
                .appendingPathComponent("ZhupiMobileApp/Sources/Services/Remote/AppSession.swift"),
            encoding: .utf8)
        XCTAssertTrue(source.contains("import Network"), "缺 Network 框架导入")
        XCTAssertTrue(source.contains("private let networkPathMonitor = NWPathMonitor()"), "缺路径监视器")
        XCTAssertTrue(source.contains("networkPathMonitor.start(queue:"), "监视器未启动")
        XCTAssertTrue(source.contains("guard path.status == .satisfied else { return }"), "必须只认 .satisfied 边沿")
        XCTAssertTrue(source.contains("Task { @MainActor [weak self] in"), "回调必须跳回 MainActor 再碰会话状态")
        XCTAssertTrue(source.contains("_ = await self?.reconnectAfterNetworkRestored()"), "回调未走统一判定入口")
        // 初始化尾部启动（凭据加载之后；早于任何连接动作也无副作用——mode 非 .disconnected 即不动）
        let initRange = source.range(of: "LaunchProbe.mark(\"session.keychain.end\")")
        XCTAssertNotNil(initRange, "init 收尾锚点缺失")
        if let initRange {
            let tail = source[initRange.upperBound...].prefix(600)
            XCTAssertTrue(tail.contains("startNetworkPathMonitor()"), "监视器必须在 AppSession.init 尾部启动")
        }
        // 自动重连启动必须记时刻（节流基准）与 Android 同构
        XCTAssertTrue(source.contains("lastAutoReconnectStartedAt = Date()"), "自动重连启动未记节流基准")
    }

    // MARK: 同步协议要求的 actor witness 隔离守卫（2026-12-20 走查 dk 轮启动即崩根因）

    /// `ConversationStore / TaskStore / FileStore` 的 `observe*()` 是**同步**协议要求；actor 以
    /// `@preconcurrency` 实现时该 witness 不经 actor 执行器、直接在调用方（MainActor 视图）
    /// 线程跑——构建闭包里直接登记 continuation = 在主线程改 actor 状态，与 actor 执行器上
    /// 正在迭代同一张表的 `yield*` 构成数据竞争（IPS 实证：`doesNotRecognizeSelector` on
    /// `__CocoaDictionary.Iterator`，`yieldConversationsReplaced`）。四处 witness 必须
    /// `nonisolated`，登记一律经 `Task { await self.register… }` 跳回 actor。
    func testSyncObserveWitnessesOnActorStoresAreNonisolated() throws {
        let root = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .appendingPathComponent("ZhupiMobileApp/Sources/Stores/Remote")
        let cases = [
            ("RemoteConversationStore.swift", "func observeConversations() -> AsyncStream<ConversationEvent>"),
            ("RemoteConversationStore+AttachmentsAndModels.swift",
             "func observeModelSelection() -> AsyncStream<ModelSelectionInfo?>"),
            ("RemoteTaskStore.swift", "func observeTasks() -> AsyncStream<[TaskRecord]>"),
            ("RemoteFileStore.swift", "func observeFileTreeChanges() -> AsyncStream<Void>"),
        ]
        for (file, signature) in cases {
            let text = try String(contentsOf: root.appendingPathComponent(file), encoding: .utf8)
            let marker = "nonisolated " + signature
            XCTAssertTrue(text.contains(marker), "\(file)：`\(signature)` 必须声明 nonisolated（同步协议要求的 witness 不受 actor 执行器保护）")
            let range = try XCTUnwrap(text.range(of: marker), file)
            // 构建闭包起止：从签名到下一个顶层 `    func `/`    private func` 声明
            let tail = String(text[range.upperBound...])
            let bodyEnd = try XCTUnwrap(
                tail.range(of: "\n    (private )?func ", options: .regularExpression),
                "\(file)：找不到 witness 之后的下一个声明")
            // 空白归一：登记调用折行与否不影响判定
            let body = String(tail[..<bodyEnd.lowerBound])
                .split(whereSeparator: \.isWhitespace).joined(separator: " ")
            XCTAssertTrue(
                body.contains("Task { await self.register"),
                "\(file)：continuation 登记必须经 Task 跳回 actor，不得在 nonisolated 构建闭包内直接改 actor 状态")
            XCTAssertNil(
                body.range(of: #"[A-Za-z]*ontinuations\[key\] = "#, options: .regularExpression),
                "\(file)：nonisolated 构建闭包内不得直接写 continuations（数据竞争）")
        }
    }

    // MARK: 2026-10-08 报障修复回归

    func testParseInteractionUpstreamExitPlanModeIsPlanApproval() {
        // 上游 ExitPlanMode 挂起交互：kind="userInput"，plan_approval 只在
        // payload.schema.interaction，计划正文在 payload.input.plan
        // 【实证·上游仓 product-projection.ts:3117-3134 + interaction-broker.ts:286
        // + zcodeTaskServiceAdapter.ts:4944-4947】——此前按 kind 直判，审批卡永不渲染。
        // AskUserQuestion（同为 userInput、schema 无 interaction 键）不得误判。
        let json = JSONValue.object([
            "interactionId": .string("i-1"),
            "kind": .string("userInput"),
            "payload": .object([
                "kind": .string("userInput"),
                "prompt": .string("Review this implementation plan."),
                "toolName": .string("ExitPlanMode"),
                "schema": .object(["interaction": .string("plan_approval"), "toolName": .string("ExitPlanMode")]),
                "input": .object(["plan": .string("1. do x\n2. do y")]),
            ]),
        ])
        guard let parsed = RemoteConversationStore.parseInteraction(json) else {
            return XCTFail("解析不应失败")
        }
        XCTAssertEqual(parsed.kind, "plan_approval")
        XCTAssertTrue(parsed.isPlanApproval)
        XCTAssertEqual(parsed.planText, "1. do x\n2. do y")
        XCTAssertEqual(parsed.title, "Review this implementation plan.")

        let question = JSONValue.object([
            "interactionId": .string("i-2"),
            "kind": .string("userInput"),
            "payload": .object([
                "kind": .string("userInput"),
                "toolName": .string("AskUserQuestion"),
                "schema": .object(["toolName": .string("AskUserQuestion")]),
            ]),
        ])
        guard let parsedQuestion = RemoteConversationStore.parseInteraction(question) else {
            return XCTFail("提问解析不应失败")
        }
        XCTAssertEqual(parsedQuestion.kind, "userInput")
        XCTAssertFalse(parsedQuestion.isPlanApproval)
    }

    func testEditUserQueryAcceptsV42Fields() {
        let schema = CommandSchemas.payloadSchema(for: "editUserQuery")!
        let valid = JSONValue.object([
            "target": .object(["rowId": .int(1), "entityId": .string("e-1")]),
            "newText": .string("/goal resume"),
            "replacementKind": .string("resumeGoal"),
            "contextAttachmentCount": .int(0),
            "workspaceMode": .string("preserve"),
        ])
        let result = PValidator.validate(valid, schema: schema)
        XCTAssertTrue(result.isValid)
        XCTAssertTrue(result.warnings.isEmpty)
    }

    // MARK: Batch 2A 回归门（P10/P13）

    func testDiscardSharedContextRequiresStrictContextId() {
        let schema = CommandSchemas.payloadSchema(for: "discardSharedContext")!
        let valid = PValidator.validate(.object(["contextId": .string("ctx-1")]), schema: schema)
        XCTAssertTrue(valid.isValid)
        XCTAssertEqual(valid.value?["contextId"]?.stringValue, "ctx-1")

        let empty = PValidator.validate(.object([:]), schema: schema)
        XCTAssertFalse(empty.isValid, "缺失必填 contextId 必须拦截")

        let extra = PValidator.validate(
            .object(["contextId": .string("ctx-1"), "unknown": .bool(true)]),
            schema: schema)
        XCTAssertFalse(extra.isValid, "discardSharedContext 为 .strict()，未知键必须报错")
    }

    @MainActor
    func testWorkspaceConfigSubscriptionIdAndStreamKey() {
        let nested: JSONValue = .object(["ack": .object(["subscriptionId": .string("sub-nested")])])
        XCTAssertEqual(ZCodeServerConnection.extractSubscriptionId(from: nested), "sub-nested")
        let flat: JSONValue = .object(["subscriptionId": .string("sub-flat")])
        XCTAssertEqual(ZCodeServerConnection.extractSubscriptionId(from: flat), "sub-flat")

        XCTAssertEqual(
            ZCodeServerConnection.workspaceStreamKey(path: "/repo", identity: "remote:ssh:h:22:u:/repo"),
            "remote:ssh:h:22:u:/repo")
        XCTAssertEqual(
            ZCodeServerConnection.workspaceStreamKey(path: "/repo", identity: nil),
            "/repo")
    }
}
