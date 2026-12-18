import XCTest
@testable import ZCodeMobile

// MARK: - 旧快照丢弃判定（2026-11-24 与 Android 同步）
//
// 用户报障「移动端落后桌面端，消息被覆盖，新的消息不见只有旧的」：会话快照帧此前没有
// 任何时序校验——迟到的 resync/重放快照会按旧内容覆盖 rows 并把水位写回旧值；水位回退后
// 新增量又被当重复帧丢掉 → 界面停在旧内容上再也不动。
// 判据只信**确凿的旧证据**，宁放勿误杀（误杀会丢恢复帧，比回退更糟）。

final class StaleSnapshotGuardTests: XCTestCase {

    private func drop(
        toSeq: Int,
        rev: Int? = nil,
        watermarkSeq: Int? = nil,
        epoch: String? = "e1",
        snapEpoch: String? = "e1",
        knownRev: Int? = nil
    ) -> Bool {
        RemoteConversationStore.shouldDropStaleSnapshot(
            frameToSeq: toSeq,
            frameRevision: rev,
            watermarkSeq: watermarkSeq,
            watermarkEpoch: epoch,
            snapshotEpoch: snapEpoch,
            knownRevision: knownRev)
    }

    func testSnapshotOlderThanWatermarkIsDropped() {
        XCTAssertTrue(drop(toSeq: 2, watermarkSeq: 7), "toSeq 严格落后水位 → 旧帧")
    }

    func testSnapshotAtOrAheadOfWatermarkIsApplied() {
        XCTAssertFalse(drop(toSeq: 7, watermarkSeq: 7), "toSeq 等于水位 → 合法（空闲 resync/换订快照）")
        XCTAssertFalse(drop(toSeq: 8, watermarkSeq: 7), "水位之后 → 新帧")
        XCTAssertFalse(drop(toSeq: 1, watermarkSeq: nil), "首次快照（无水位）→ 应用")
    }

    func testEpochChangeAlwaysWins() {
        XCTAssertFalse(
            drop(toSeq: 1, watermarkSeq: 99, epoch: "e2", snapEpoch: "e1"),
            "纪元换代（重启/fork 重编号 rowId）→ 一律认新")
    }

    func testZeroSeqSentinelIsNotTreatedAsStale() {
        XCTAssertFalse(drop(toSeq: 0, watermarkSeq: 12), "toSeq=0 是部分桌面的快照哨兵 → 不按 seq 判")
    }

    func testLowerRevisionIsDropped() {
        XCTAssertTrue(drop(toSeq: 0, rev: 8, watermarkSeq: 12, knownRev: 10), "revision 更小 → 旧状态")
        XCTAssertFalse(drop(toSeq: 0, rev: 10, watermarkSeq: 12, knownRev: 10), "revision 相等 → 应用")
        XCTAssertFalse(drop(toSeq: 0, rev: 11, watermarkSeq: 12, knownRev: 10), "revision 更大 → 应用")
    }

    func testUnknownRevisionFallsBackToSeqRuleOnly() {
        XCTAssertFalse(drop(toSeq: 0, rev: nil, watermarkSeq: 12, knownRev: nil), "无 revision 证据 → 不误杀")
        XCTAssertTrue(drop(toSeq: 5, rev: nil, watermarkSeq: 12, knownRev: nil), "仍有 seq 证据 → 丢")
    }

    func testNewerSeqIsNeverDroppedByLowerRevision() {
        // 回归（2026-11-25）：快照顶层 revision 与 state.updated patch.revision 未必同源，
        // 曾把 revision 当独立判据 → 一个 toSeq 更新的合法快照被单独判死，连带丢掉
        // 它携带的 pendingInteractions（用户报「iOS 端审批没看到」）。seq 有值就只信 seq。
        XCTAssertFalse(
            drop(toSeq: 9, rev: 1, watermarkSeq: 8, knownRev: 99),
            "toSeq 已前进 → 不得因 revision 更小而丢")
        XCTAssertTrue(
            drop(toSeq: 0, rev: 1, watermarkSeq: 8, knownRev: 99),
            "哨兵帧才用 revision 兜底")
    }

    // MARK: Batch 1 同步引擎与协议 P0 回归门（M1/M2/M3/M4/P1）

    /// M4：512 KiB 分块 % 3 == 2 每块尾带 '='；逐块独立解码不得像整串 joined 那样被 Foundation 截断。
    func testDecodeAttachmentChunksPreservesMultiChunkWithMidPadding() {
        let chunkSize = 512 * 1024 // 524,288 % 3 == 2 → 块 0 base64 尾带 "="
        let tailSize = 80 * 1024
        let original = Data((0..<(chunkSize + tailSize)).map { UInt8($0 % 251) })
        let b64Chunk0 = original.subdata(in: 0..<chunkSize).base64EncodedString()
        let b64Chunk1 = original.subdata(in: chunkSize..<(chunkSize + tailSize)).base64EncodedString()
        XCTAssertTrue(b64Chunk0.hasSuffix("="), "512 KiB 块必须带 '=' padding")

        let decoded = RemoteConversationStore.decodeAttachmentChunks([b64Chunk0, b64Chunk1])
        XCTAssertEqual(decoded?.count, original.count, "多块附件解码必须保留全长，不得在首块 '=' 处静默截断")
        XCTAssertEqual(decoded, original)
    }

    /// M1：全部缓存会话均处于活跃订阅时，touchLRU 必须有界退出，不得陷入无限循环。
    func testTouchLRUWithAllSubscribedDoesNotHang() async {
        let store = await RemoteConversationStore(
            connection: ZCodeServerConnection(),
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        let ids = (0..<20).map { "sess-\($0)" }
        await store.markSubscribedForTest(ids)
        for id in ids {
            await store.touchLRU(id)
        }
        await store.touchLRU("sess-unsub")
    }

    /// M2 + M3：半开区间 (fromSeq, toSeq] 校验能抓住单序号断档；forceFullResync 权威快照不受旧水位误杀。
    func testDeltaSingleSeqGapRejectedAndFullResyncSnapshotAccepted() async {
        let store = await RemoteConversationStore(
            connection: ZCodeServerConnection(),
            workspace: ServerWorkspaceInfo(path: "/tmp/ws", label: nil, workspaceIdentity: nil))
        await store.applyConversationFrameForTest("sess-gap", frame: V4TopicFrame(
            topic: "conversation/sess-gap", subscriptionId: "", fromSeq: 0, toSeq: 10,
            sentAt: nil,
            snapshot: .object([
                "sessionId": .string("sess-gap"),
                "logEpoch": .string("epoch-1"),
                "seq": .int(10),
                "revision": .int(5),
                "rows": .array([
                    .object(["rowId": .int(1), "kind": .string("userInput"), "text": .string("old")])
                ]),
            ]),
            deltas: []))
        let wmAfterSnap = await store.watermarkSeqForTest("sess-gap")
        XCTAssertEqual(wmAfterSnap, 10)

        // M3：跳过了 seq=11 的单序号断档帧 (11, 12]（旧实现 fromSeq > lastSeq + 1 会漏放）
        await store.applyConversationFrameForTest("sess-gap", frame: V4TopicFrame(
            topic: "conversation/sess-gap", subscriptionId: "", fromSeq: 11, toSeq: 12,
            sentAt: nil, snapshot: nil,
            deltas: [
                .object([
                    "op": .string("row.appended"),
                    "row": .object(["rowId": .int(2), "kind": .string("assistantText"), "text": .string("skipped-11")]),
                ])
            ]))
        let wmAfterGap = await store.watermarkSeqForTest("sess-gap")
        XCTAssertEqual(wmAfterGap, 10, "单序号断档帧不得推进水位")
        let msgsAfterGap = await store.currentMessagesForTest("sess-gap")
        XCTAssertEqual(msgsAfterGap.count, 1, "断档帧不得污染行表")

        // M2：标记 fullResyncPending 后，同水位权威快照必须放行并整表替换
        await store.markFullResyncPendingForTest("sess-gap")
        await store.applyConversationFrameForTest("sess-gap", frame: V4TopicFrame(
            topic: "conversation/sess-gap", subscriptionId: "", fromSeq: 0, toSeq: 10,
            sentAt: nil,
            snapshot: .object([
                "sessionId": .string("sess-gap"),
                "logEpoch": .string("epoch-1"),
                "seq": .int(10),
                "revision": .int(5),
                "rows": .array([
                    .object(["rowId": .int(1), "kind": .string("userInput"), "text": .string("old")]),
                    .object(["rowId": .int(2), "kind": .string("assistantText"), "text": .string("recovered")]),
                ]),
            ]),
            deltas: []))
        let msgsAfterResync = await store.currentMessagesForTest("sess-gap")
        XCTAssertEqual(msgsAfterResync.count, 2, "forceFullResync 权威快照必须应用")
    }

    /// P1：ExitPlanMode 计划审批载荷必须携带上游 broker 识别的 content.answer="approve" / 修改意见。
    @MainActor
    func testPlanApprovalAnswerMatchesUpstreamBrokerContract() {
        let approved = ChatViewModel.buildPlanApprovalAnswer(action: "accept")
        XCTAssertEqual(approved["action"]?.stringValue, "accept")
        let approvedContent = approved["content"]?.objectValue
        XCTAssertEqual(approvedContent?["answer"]?.stringValue, "approve")
        XCTAssertEqual(approvedContent?["answer_0"]?.stringValue, "approve")
        XCTAssertEqual(
            approvedContent?["answers"]?.objectValue?["Review this implementation plan."]?.stringValue,
            "approve")

        // 带修改意见驳回：通过 action="accept" + content.answer=反馈 传递（上游 broker decline 会丢弃 freeText）
        let rejectedWithFeedback = ChatViewModel.buildPlanApprovalAnswer(
            action: "decline", feedback: "  先补单元测试  ")
        XCTAssertEqual(rejectedWithFeedback["action"]?.stringValue, "accept")
        XCTAssertEqual(rejectedWithFeedback["content"]?.objectValue?["answer"]?.stringValue, "先补单元测试")

        // 纯驳回无意见：action="decline"，不带 content
        let plainDecline = ChatViewModel.buildPlanApprovalAnswer(action: "decline", feedback: "   ")
        XCTAssertEqual(plainDecline["action"]?.stringValue, "decline")
        XCTAssertNil(plainDecline["content"])
    }
}
