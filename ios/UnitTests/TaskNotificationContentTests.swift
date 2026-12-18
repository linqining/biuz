import XCTest
@testable import ZCodeMobile

/// 通知内容构造纯函数单测（P1-7）：三类映射 / 去重键 / 摘要截断 / running 不投递。
final class TaskNotificationContentTests: XCTestCase {

    func testDoneMappingWithChangeSummary() {
        let content = TaskNotificationContent.make(
            taskID: "task-1", taskTitle: "重构会话持久层",
            status: .done, changeSummary: "文件 3 · +120/-40")
        XCTAssertNotNil(content, "done 状态应产生通知")
        XCTAssertEqual(content?.title, "任务完成")
        XCTAssertTrue(content?.body.contains("重构会话持久层") == true, "正文应带任务标题")
        XCTAssertTrue(content?.body.contains("文件 3 · +120/-40") == true, "正文应带变更规模摘要")
        // G-016②：去重键升级为三元组 (status,taskId,requestId)；requestID 缺省段 "-"
        XCTAssertEqual(content?.dedupKey, "(done,task-1,-)", "去重键应为 (status,taskId,requestId缺省-)")
        XCTAssertEqual(content?.taskID, "task-1")
    }

    func testWaitingMappingPendingApproval() {
        let content = TaskNotificationContent.make(
            taskID: "task-2", taskTitle: "执行数据库迁移",
            status: .waiting, changeSummary: nil)
        XCTAssertNotNil(content, "waiting（待审批）状态应产生通知")
        XCTAssertEqual(content?.title, "等待你的批准")
        XCTAssertTrue(content?.body.contains("待审批") == true)
        XCTAssertEqual(content?.dedupKey, "(waiting,task-2,-)")
    }

    func testFailedMapping() {
        let content = TaskNotificationContent.make(
            taskID: "task-3", taskTitle: "同步镜像仓库",
            status: .failed, changeSummary: "fatal: unable to access …")
        XCTAssertNotNil(content)
        XCTAssertEqual(content?.title, "任务失败")
        XCTAssertTrue(content?.body.contains("执行失败") == true)
        XCTAssertEqual(content?.dedupKey, "(failed,task-3,-)")
    }

    func testRunningProducesNoNotification() {
        let content = TaskNotificationContent.make(
            taskID: "task-4", taskTitle: "进行中任务", status: .running, changeSummary: "…")
        XCTAssertNil(content, "running 状态不产生通知（避免噪声）")
    }

    func testSummaryTruncatedAt80Chars() {
        let long = String(repeating: "长", count: 200)
        let content = TaskNotificationContent.make(
            taskID: "task-5", taskTitle: "长摘要任务", status: .done, changeSummary: long)
        XCTAssertNotNil(content)
        let body = content?.body ?? ""
        XCTAssertTrue(body.hasSuffix("…"), "截断应以省略号收尾")
        // 前缀「长摘要任务 已完成：」共 10 字 + 摘要恰为 80 字 + 省略号 = 91 字
        let prefix = "长摘要任务 已完成："
        let detail = body.dropFirst(prefix.count)
        XCTAssertEqual(detail.count, 81, "摘要应截断为 80 字 + 省略号")
    }

    func testEmptySummaryFallsBackToPrefixBody() {
        let content = TaskNotificationContent.make(
            taskID: "task-6", taskTitle: "无摘要任务", status: .done, changeSummary: "   ")
        XCTAssertEqual(content?.body, "无摘要任务 已完成", "空白摘要应退化为纯前缀正文")
    }

    // MARK: - P-01 常驻会话索引本地通知状态机（SessionNotificationTracker）

    func testColdStartInitialSnapshotBuildsBaselineWithoutFiringHistoricalNotifications() {
        var tracker = SessionNotificationTracker()
        let initialEvents = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-done", title: "历史已完成", phase: "completedSuccess",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: "历史结果"),
            SessionNotificationRowSnapshot(
                sessionID: "s-wait", title: "历史待批", phase: "running",
                pendingApprovalCount: 2, pendingInteractionID: "req-old", detailSummary: "Bash"),
            SessionNotificationRowSnapshot(
                sessionID: "s-fail", title: "历史失败", phase: "completedError",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: "exit 1"),
            SessionNotificationRowSnapshot(
                sessionID: "s-run", title: "冷启已在跑", phase: "running",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: nil),
        ], isInitialSnapshot: true)

        XCTAssertTrue(initialEvents.isEmpty, "冷启首帧快照仅建立基线，不得轰炸历史待批或完成通知")

        // 历史已待批会话重复收到 pendingApprovalCount > 0 不应误触发
        let repeatWait = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-wait", title: "历史待批", phase: "running",
                pendingApprovalCount: 2, pendingInteractionID: "req-old", detailSummary: "Bash"),
        ], isInitialSnapshot: false)
        XCTAssertTrue(repeatWait.isEmpty, "基线已处于待批态的会话不应重复触发 .waiting")

        // 冷启时已在运行中的会话后续进入完成态，应正常触发 .done
        let completedAfterColdStart = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-run", title: "冷启已在跑", phase: "completedSuccess",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: "全部测试通过"),
        ], isInitialSnapshot: false)
        XCTAssertEqual(completedAfterColdStart, [
            SessionNotificationEvent(
                sessionID: "s-run",
                title: "冷启已在跑",
                status: .done,
                summary: "全部测试通过",
                requestID: nil)
        ])
    }

    func testPendingApprovalZeroToPositiveFiresWaitingAndResetRearms() {
        var tracker = SessionNotificationTracker()
        _ = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-1", title: "迁移数据库", phase: "running",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: nil),
        ], isInitialSnapshot: true)

        // 0 -> 1：触发 .waiting
        let firstWait = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-1", title: "迁移数据库", phase: "running",
                pendingApprovalCount: 1, pendingInteractionID: "int-1", detailSummary: "Bash"),
        ], isInitialSnapshot: false)
        XCTAssertEqual(firstWait.count, 1)
        XCTAssertEqual(firstWait.first?.status, .waiting)
        XCTAssertEqual(firstWait.first?.requestID, "int-1")

        // 1 -> 0（已批复继续运行）：不发通知但复位待批基线且保留运行跟踪
        let cleared = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-1", title: "迁移数据库", phase: "running",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: nil),
        ], isInitialSnapshot: false)
        XCTAssertTrue(cleared.isEmpty)

        // 再次 0 -> 1：新审批到达重新触发 .waiting
        let secondWait = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-1", title: "迁移数据库", phase: "running",
                pendingApprovalCount: 1, pendingInteractionID: "int-2", detailSummary: "Edit"),
        ], isInitialSnapshot: false)
        XCTAssertEqual(secondWait.count, 1)
        XCTAssertEqual(secondWait.first?.status, .waiting)
        XCTAssertEqual(secondWait.first?.requestID, "int-2")
    }

    func testRunningPhaseTransitionsToDoneAndFailed() {
        var tracker = SessionNotificationTracker()
        _ = tracker.ingest([], isInitialSnapshot: true)

        // 新会话开始运行（prewarming -> running）不发通知
        XCTAssertTrue(tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-fail", title: "构建包体", phase: "prewarming",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: nil),
        ], isInitialSnapshot: false).isEmpty)

        // 运行中转为失败 → 触发 .failed，且后续同终态重放不重复触发
        let failEvents = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-fail", title: "构建包体", phase: "completedError",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: "编译失败"),
        ], isInitialSnapshot: false)
        XCTAssertEqual(failEvents.count, 1)
        XCTAssertEqual(failEvents.first?.status, .failed)
        XCTAssertEqual(failEvents.first?.summary, "编译失败")

        let duplicateFail = tracker.ingest([
            SessionNotificationRowSnapshot(
                sessionID: "s-fail", title: "构建包体", phase: "completedError",
                pendingApprovalCount: 0, pendingInteractionID: nil, detailSummary: "编译失败"),
        ], isInitialSnapshot: false)
        XCTAssertTrue(duplicateFail.isEmpty, "终态重放不得重复触发通知")
    }

    func testAutomatedTestEnvironmentSkipsSystemAuthorizationPrompt() {
        XCTAssertTrue(NotificationService.isAutomatedTestEnvironment(
            arguments: ["App"], environment: ["XCTestConfigurationFilePath": "/tmp/test.xctestconfiguration"]))
        XCTAssertTrue(NotificationService.isAutomatedTestEnvironment(
            arguments: ["App", "-ZCodeDemoData"], environment: [:]))
        XCTAssertTrue(NotificationService.isAutomatedTestEnvironment(
            arguments: ["App", "-ZCodeE2EResetState"], environment: [:]))
        XCTAssertFalse(NotificationService.isAutomatedTestEnvironment(
            arguments: ["App"], environment: [:]))
    }

    // MARK: - U-02 / U-03 / P-05 Phase 0 核心纯函数回归测试

    @MainActor
    func testPlanApprovalPrimaryDecisionNeverDropsNonEmptyFeedback() {
        let empty = PlanApprovalCard.resolvePrimaryDecision(feedbackText: "   \n ")
        XCTAssertEqual(empty.action, "accept")
        XCTAssertTrue(empty.approved)
        XCTAssertNil(empty.feedback)

        let withFeedback = PlanApprovalCard.resolvePrimaryDecision(feedbackText: "  请先拆分为两步并补测试  ")
        XCTAssertEqual(withFeedback.action, "decline")
        XCTAssertFalse(withFeedback.approved)
        XCTAssertEqual(withFeedback.feedback, "请先拆分为两步并补测试")

        let wirePayload = ChatViewModel.buildPlanApprovalAnswer(
            action: withFeedback.action,
            feedback: withFeedback.feedback)
        XCTAssertEqual(wirePayload["action"]?.stringValue, "accept")
        XCTAssertEqual(wirePayload["content"]?.objectValue?["answer"]?.stringValue, "请先拆分为两步并补测试")
    }

    @MainActor
    func testUserInputWizardSkipLastQuestionOnlyClearsWithoutAutoSubmitting() {
        let q1 = RemoteInteractionQuestion(id: "q1", question: "第一题", header: nil, options: [], multiSelect: false)
        let q2 = RemoteInteractionQuestion(id: "q2", question: "第二题", header: nil, options: [], multiSelect: false)
        let questions = [q1, q2]
        var selections: [String: Set<String>] = ["q1": ["optA"], "q2": ["optB"]]
        var texts: [String: String] = ["q1": "备注1", "q2": "备注2"]

        XCTAssertTrue(UserInputInteractionCard.hasAnyDraftAnswer(selections: selections, texts: texts))

        // 第 1 题跳过：清空 q1 并推进到第 2 题（index = 1），保留 q2
        let nextIndex = UserInputInteractionCard.applySkipCurrentQuestion(
            index: 0, questions: questions, selections: &selections, texts: &texts)
        XCTAssertEqual(nextIndex, 1)
        XCTAssertNil(selections["q1"])
        XCTAssertNil(texts["q1"])
        XCTAssertEqual(selections["q2"], ["optB"])

        // 末题跳过：仅清空 q2 并停留在末题（index = 1），不越界、不提交
        let stayIndex = UserInputInteractionCard.applySkipCurrentQuestion(
            index: 1, questions: questions, selections: &selections, texts: &texts)
        XCTAssertEqual(stayIndex, 1)
        XCTAssertNil(selections["q2"])
        XCTAssertNil(texts["q2"])
        XCTAssertFalse(UserInputInteractionCard.hasAnyDraftAnswer(selections: selections, texts: texts))
    }

    func testScanViewDetectsQRCodeFromImageData() throws {
        let expected = "http://192.168.1.42:8765/?token=phase0-test-token"
        let filter = try XCTUnwrap(CIFilter(name: "CIQRCodeGenerator"))
        filter.setValue(Data(expected.utf8), forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        let output = try XCTUnwrap(filter.outputImage)
            .transformed(by: CGAffineTransform(scaleX: 8, y: 8))
        let context = CIContext(options: nil)
        let cgImage = try XCTUnwrap(context.createCGImage(output, from: output.extent))
        let pngData = try XCTUnwrap(UIImage(cgImage: cgImage).pngData())

        let detected = ScanView.detectQRCodeStrings(in: pngData)
        XCTAssertEqual(detected, [expected])
    }
}
