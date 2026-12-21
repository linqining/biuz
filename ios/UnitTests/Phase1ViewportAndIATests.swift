import XCTest
@testable import ZCodeMobile

final class Phase1ViewportAndIATests: XCTestCase {

    // MARK: - U-11 HumanErrorTranslator Classification & Sanitization

    func testHumanErrorTranslatorClassifiesCASWatermarkAsResyncAndRetry() {
        let raw = "RPCError: CAS commands require baseRevision and baseLogEpoch (session sess_01JXYZ8899AABBCC)"
        let translated = HumanErrorTranslator.translate(raw, reasonCode: "client.staleRevision")

        XCTAssertEqual(translated.recovery, .resyncAndRetry)
        XCTAssertFalse(translated.summary.contains("baseRevision"), "面向普通用户的摘要不得裸露协议字段名")
        XCTAssertFalse(translated.summary.contains("sess_01JXYZ"), "面向普通用户的摘要不得裸露原始 sessionId")
        XCTAssertTrue(translated.technicalDetail.contains("client.staleRevision"), "技术详情必须完整保留 reasonCode")
        XCTAssertTrue(translated.technicalDetail.contains("baseRevision"), "技术详情必须完整保留服务端原文供排障")
        XCTAssertTrue(translated.hasDistinctDetail)
    }

    func testHumanErrorTranslatorClassifiesTimeoutAndDisconnectSeparately() {
        let timeoutTranslated = HumanErrorTranslator.translate(
            "TimeoutCancellationException: call zcode-agent.readSession timed out after 15000ms")
        XCTAssertEqual(timeoutTranslated.recovery, .retry)
        XCTAssertTrue(timeoutTranslated.technicalDetail.contains("15000ms"))

        let disconnectTranslated = HumanErrorTranslator.translate(
            "WebSocket connection closed unexpectedly (EPIPE broken pipe)")
        XCTAssertEqual(disconnectTranslated.recovery, .reconnect)
        XCTAssertTrue(disconnectTranslated.technicalDetail.contains("EPIPE"))
    }

    func testHumanErrorTranslatorSanitizesFallbackPathsAndUUIDs() {
        let raw = "RPCError(name: BadInput): Custom desktop validation failed at /Users/alice/work/secret/file.swift for 550e8400-e29b-41d4-a716-446655440000"
        let translated = HumanErrorTranslator.translate(raw)

        XCTAssertEqual(translated.recovery, .retry)
        XCTAssertFalse(translated.summary.contains("/Users/alice"), "回退摘要也必须脱敏本机绝对路径")
        XCTAssertFalse(translated.summary.contains("550e8400-e29b"), "回退摘要也必须剥离裸 UUID")
        XCTAssertTrue(translated.technicalDetail.contains("/Users/alice/work/secret/file.swift"))
    }

    // MARK: - U-08 In-Chat Search Match Indexing Without Filtering Timeline Context

    @MainActor
    func testInChatSearchMatchesWithoutFilteringTimelineContext() {
        let ts = Date(timeIntervalSince1970: 1_700_000_000)
        let messages: [ChatMessage] = [
            ChatMessage(id: "m1", role: .user, text: "请检查登录超时逻辑", status: .done, timestamp: ts),
            ChatMessage(id: "m2", role: .agent, text: "正在读取网络层配置", status: .done, timestamp: ts),
            ChatMessage(
                id: "m3",
                role: .agent,
                text: "",
                status: .done,
                timestamp: ts,
                toolCall: ToolCall(id: "tc1", kind: .search, target: "搜索 timeout 关键字", status: .done, output: "hit 3 files")),
            ChatMessage(id: "m4", role: .agent, text: "定位到登录超时重试参数为 15 秒", status: .done, timestamp: ts),
        ]

        let matched = ChatViewModel.matchedMessageIDs(in: messages, query: "超时")
        XCTAssertEqual(matched, ["m1", "m4"], "应按时间线顺序精确定位匹配行 ID")

        let toolMatched = ChatViewModel.matchedMessageIDs(in: messages, query: "timeout")
        XCTAssertEqual(toolMatched, ["m3"], "工具调用摘要命中也应纳入会话内搜索跳步索引")

        let vm = ChatViewModel(store: EmptyConversationStore(), conversationID: "c-search")
        vm.messages = messages
        vm.searchQuery = "超时"

        XCTAssertEqual(vm.messages.count, 4, "U-08：开启会话内查找不得过滤裁掉非匹配上下文消息")
        XCTAssertEqual(vm.matchedMessageIDs, ["m1", "m4"])
    }

    // MARK: - U-05 Pending Approvals Auto-Expand First, Prewarm Cap <= 2, Auto-Advance

    func testPendingApprovalsCoordinatorAutoExpandsFirstAndCapsPrewarmAtTwo() {
        let plan = PendingApprovalsCoordinator.resolveSubscriptionPlan(
            pendingIDs: ["s1", "s2", "s3", "s4"],
            currentExpandedID: nil)
        XCTAssertEqual(plan.expandedID, "s1", "进入待批页默认自动展开第 1 条待批会话")
        XCTAssertEqual(plan.prewarmID, "s2", "后台静默预热仅限第 2 条待批会话")

        let activeSet = Set([plan.expandedID, plan.prewarmID].compactMap { $0 })
        XCTAssertLessThanOrEqual(activeSet.count, PendingApprovalsCoordinator.maxConcurrentSubscriptions)

        // 用户手动收起首条时保持折叠，但保留首条预热
        let collapsedPlan = PendingApprovalsCoordinator.resolveSubscriptionPlan(
            pendingIDs: ["s1", "s2", "s3"],
            currentExpandedID: nil,
            manuallyCollapsedID: "s1")
        XCTAssertNil(collapsedPlan.expandedID)
        XCTAssertEqual(collapsedPlan.prewarmID, "s1")
    }

    func testPendingApprovalsCoordinatorAdvancesToNextRemainingAfterStamp() {
        // 批完第 1 条 → 自动流转到原顺序中的下一条 s2
        let nextFromFirst = PendingApprovalsCoordinator.nextExpandedIDAfterStamp(
            completedID: "s1",
            orderedIDsBefore: ["s1", "s2", "s3"],
            remainingIDs: ["s2", "s3"])
        XCTAssertEqual(nextFromFirst, "s2")

        // 批完中间第 2 条 → 流转到 s3（而非跳回 s1 打断阅读顺序）
        let nextFromMiddle = PendingApprovalsCoordinator.nextExpandedIDAfterStamp(
            completedID: "s2",
            orderedIDsBefore: ["s1", "s2", "s3"],
            remainingIDs: ["s1", "s3"])
        XCTAssertEqual(nextFromMiddle, "s3")

        // 批完末尾第 3 条 → 回绕处理剩余的 s1
        let nextFromTail = PendingApprovalsCoordinator.nextExpandedIDAfterStamp(
            completedID: "s3",
            orderedIDsBefore: ["s1", "s3"],
            remainingIDs: ["s1"])
        XCTAssertEqual(nextFromTail, "s1")

        // 全部批完 → nil
        let allDone = PendingApprovalsCoordinator.nextExpandedIDAfterStamp(
            completedID: "s1",
            orderedIDsBefore: ["s1"],
            remainingIDs: [])
        XCTAssertNil(allDone)
    }

    // MARK: - U-06 Countdown Formatting & U-10 Saved Scroll Position Decision

    func testPendingQuestionCountdownCalculationAndFormatting() {
        let now = Date(timeIntervalSince1970: 1_700_000_000)
        let active = RemotePendingInteraction(
            id: "i-1",
            kind: "userInput",
            title: "选择部署环境",
            autoResolutionState: "hiddenGrace",
            autoResolutionDeadline: now.addingTimeInterval(85))
        XCTAssertEqual(active.remainingCountdownSeconds(at: now), 85)
        XCTAssertEqual(RemotePendingInteraction.formatCountdownMMSS(85), "01:25")

        let snoozed = RemotePendingInteraction(
            id: "i-2",
            kind: "userInput",
            title: "选择部署环境",
            autoResolutionState: "snoozed",
            autoResolutionDeadline: now.addingTimeInterval(85),
            autoResolutionSnoozedAt: now)
        XCTAssertNil(snoozed.remainingCountdownSeconds(at: now), "已暂停倒计时的提问卡不再读秒")
    }

    func testReturnToSavedPositionSkipsTailMessages() {
        let ids = ["m1", "m2", "m3", "m4", "m5"]
        XCTAssertTrue(
            ChatScrollMemory.shouldOfferReturnToSavedPosition(savedMessageId: "m2", messageIDs: ids),
            "历史非底部消息应提示「回到上次位置 ↑」")
        XCTAssertFalse(
            ChatScrollMemory.shouldOfferReturnToSavedPosition(savedMessageId: "m5", messageIDs: ids),
            "上次本来就在末尾最新消息时不弹冗余胶囊")
        XCTAssertFalse(
            ChatScrollMemory.shouldOfferReturnToSavedPosition(savedMessageId: "missing", messageIDs: ids))
    }

    // MARK: - P-09 DesktopSettingsPage Mobile Curation & Developer Mode Gate

    func testDesktopSettingsFiltersDesktopOnlyKeysAndGatesProxyByDeveloperMode() {
        let rawPayload: JSONValue = .object([
            "closeToTrayOnWindows": .bool(true),
            "desktopZoomLevel": .int(100),
            "desktopChromiumHardwareAccelerationEnabled": .bool(true),
            "terminalFontFamily": .string("JetBrains Mono"),
            "httpProxyCaCertPath": .string("/etc/ssl/cert.pem"),
            "httpProxy": .string("http://127.0.0.1:7890"),
            "modelIoFullRetentionEnabled": .bool(false),
            "messageStreamShowReasoning": .bool(true),
            "messageStreamShowTodos": .bool(false),
            "keepAwakeWhileRunning": .bool(true),
            "zcodeInteractionBehavior": .string("queue"),
        ])

        let regularEntries = DesktopSettingsPage.parseEntries(rawPayload, developerMode: false)
        XCTAssertEqual(
            regularEntries.map(\.key),
            ["keepAwakeWhileRunning", "zcodeInteractionBehavior"],
            "常规模式仅保留移动端有意义的远程 Agent 行为与保活设置，剔除纯桌面窗口/字体/证书与已去重项")

        let devEntries = DesktopSettingsPage.parseEntries(rawPayload, developerMode: true)
        XCTAssertEqual(
            devEntries.map(\.key),
            ["keepAwakeWhileRunning", "httpProxy", "zcodeInteractionBehavior", "modelIoFullRetentionEnabled"],
            "开发者模式额外开放 HTTP 代理与模型 IO 存储保留项，仍不混入纯桌面窗口/字体/证书项")
    }

    // MARK: - §5-18 Localizable.xcstrings JSON Validity & Phase 1 Key Coverage

    func testLocalizableCatalogValidAndContainsPhase1Keys() throws {
        let testsDir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        let catalogURL = testsDir
            .deletingLastPathComponent()
            .appendingPathComponent("ZCodeMobileApp/Resources/Localizable.xcstrings")
        let data = try Data(contentsOf: catalogURL)
        let root = try XCTUnwrap(
            JSONSerialization.jsonObject(with: data) as? [String: Any],
            "Localizable.xcstrings 必须是合法 JSON 对象")
        let strings = try XCTUnwrap(root["strings"] as? [String: Any])

        let requiredKeys = [
            "同步并重试",
            "重新连接",
            "会话进度已更新，需同步最新状态后重试",
            "桌面端响应超时，请稍后重试",
            "与桌面端连接已中断，请检查网络或重新连接",
            "收起详情",
            "详情",
            "会话内查找",
            "关闭会话内查找",
            "有待批事项 · 点击展开批阅",
            "已创建派生会话「%@」",
            "立即打开 →",
            "回到上次位置",
            "白板",
            "已保存工作流",
            "%@ 后自动提交",
            "已暂停自动提交倒计时",
            "统一搜索",
            "提交图谱",
            "提交（%lld）",
            "%lld 个文件已暂存可提交",
            "引用到对话 (@)",
            "设备连接",
            "扫描电脑端二维码配对",
        ]

        for key in requiredKeys {
            let entry = try XCTUnwrap(strings[key] as? [String: Any], "缺少本地化键: \(key)")
            let localizations = try XCTUnwrap(entry["localizations"] as? [String: Any], "缺少 localizations: \(key)")
            let en = try XCTUnwrap(localizations["en"] as? [String: Any], "缺少 en 翻译条目: \(key)")
            // 英文复数走 xcstrings 复数变体（`variations.plural.one/other`，2026-12-20 英文
            // 轮 E12）：计数的键 en 不再有 stringUnit——两种形态都校验译文非空
            let values: [String]
            if let unit = en["stringUnit"] as? [String: Any] {
                values = [try XCTUnwrap(unit["value"] as? String, "缺少英文译文 value: \(key)")]
            } else {
                let variations = try XCTUnwrap(en["variations"] as? [String: Any], "缺少 stringUnit: \(key)")
                let plural = try XCTUnwrap(variations["plural"] as? [String: Any], "缺少 stringUnit: \(key)")
                XCTAssertNotNil(plural["other"], "英文复数变体必须有 other 形态: \(key)")
                values = try plural.values.map { form in
                    let unit = try XCTUnwrap(form as? [String: Any], "英文复数变体形状异常: \(key)")
                    return try XCTUnwrap(unit["stringUnit"] as? [String: Any], "英文复数变体缺 stringUnit: \(key)")
                }.map { try XCTUnwrap($0["value"] as? String, "缺少英文译文 value: \(key)") }
            }
            for value in values {
                XCTAssertFalse(value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, "英文译文不得为空: \(key)")
            }
        }
    }
}
