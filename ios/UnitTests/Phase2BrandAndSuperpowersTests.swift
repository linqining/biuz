import XCTest
@testable import ZCodeMobile

/// Phase 2（品牌灵魂与移动超能力）单测门禁：
/// 覆盖 CronHumanizer (P-14)、PathFormatter (V-11/P-11)、PendingApprovalWakePolicy (P-12)、
/// QuickSealPhrasesBar (P-12)、CodePreviewSettings 默认折行 (U-09)、SealExecutionActivitySnapshot (P-01)
/// 以及 DiffViewModel 分页与过滤 (P-11)。
final class Phase2BrandAndSuperpowersTests: XCTestCase {

    func testCronHumanizerTranslatesCommonSchedules() {
        XCTAssertEqual(CronHumanizer.describe(nil), "--")
        XCTAssertEqual(CronHumanizer.describe(""), "--")
        XCTAssertEqual(CronHumanizer.describe("*/15 * * * *"), String(localized: "每 15 分钟"))
        XCTAssertTrue(CronHumanizer.describe("0 9 * * 1-5").contains("09:00"))
        XCTAssertTrue(CronHumanizer.describe("30 21 * * 0,6").contains("21:30"))
        XCTAssertEqual(CronHumanizer.describe("invalid-cron"), "invalid-cron")
    }

    func testPathFormatterMiddleTruncationAndParentExtraction() {
        let deepPath = "packages/ui/src/components/approvals/PlanCard.tsx"
        let segTruncated = PathFormatter.middleTruncate(deepPath, maxSegments: 3)
        XCTAssertEqual(segTruncated, "packages/…/approvals/PlanCard.tsx")

        let charTruncated = PathFormatter.middleTruncate(deepPath, maxChars: 24)
        XCTAssertLessThanOrEqual(charTruncated.count, 24)
        XCTAssertTrue(charTruncated.hasSuffix("PlanCard.tsx") || charTruncated.hasSuffix("Card.tsx"))
        XCTAssertTrue(charTruncated.contains("…"))

        let split = PathFormatter.parentAndFile("ios/ZCodeMobileApp/Sources/Theme/Theme.swift")
        XCTAssertEqual(split.parent, "Theme")
        XCTAssertEqual(split.file, "Theme.swift")

        let rootFile = PathFormatter.parentAndFile("AGENTS.md")
        XCTAssertNil(rootFile.parent)
        XCTAssertEqual(rootFile.file, "AGENTS.md")
    }

    func testPendingApprovalWakePolicyRules() {
        // 1. 已在「待批」Tab 时不弹唤醒横幅
        XCTAssertFalse(
            PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                pendingCount: 2,
                selectedTab: .approvals,
                activeChatConversationID: nil,
                pendingSessionIDs: ["s1", "s2"]
            )
        )

        // 2. 当前已在唯一有待批的会话内时不重复弹顶部横幅
        XCTAssertFalse(
            PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                pendingCount: 1,
                selectedTab: .chat,
                activeChatConversationID: "s1",
                pendingSessionIDs: ["s1"]
            )
        )

        // 3. 回前台发现其他会话有待批时弹出唤醒横幅
        XCTAssertTrue(
            PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                pendingCount: 2,
                selectedTab: .chat,
                activeChatConversationID: "s1",
                pendingSessionIDs: ["s1", "s2"]
            )
        )

        // 4. 待批数递增时弹出，递减或不变时不弹
        XCTAssertTrue(
            PendingApprovalWakePolicy.shouldPresentOnCountChange(
                previousCount: 1,
                newCount: 3,
                selectedTab: .settings,
                activeChatConversationID: nil,
                pendingSessionIDs: ["s1", "s2"]
            )
        )
        XCTAssertFalse(
            PendingApprovalWakePolicy.shouldPresentOnCountChange(
                previousCount: 3,
                newCount: 2,
                selectedTab: .settings,
                activeChatConversationID: nil,
                pendingSessionIDs: ["s1", "s2"]
            )
        )
    }

    func testQuickSealPhrasesAndDefaultCodeWrap() {
        XCTAssertGreaterThanOrEqual(QuickSealPhrasesBar.defaultPhrases.count, 4)
        let defaults = CodePreviewSettings.Values()
        XCTAssertTrue(defaults.wrapLongLines, "U-09：手机窄屏代码/Diff 默认开启自动换行以消除侧滑手势冲突")
    }

    func testSealExecutionActivitySnapshotAggregation() {
        let rows: [SessionNotificationRowSnapshot] = [
            SessionNotificationRowSnapshot(
                sessionID: "s1", title: "重构审批流", phase: "running", pendingApprovalCount: 1),
            SessionNotificationRowSnapshot(
                sessionID: "s2", title: "补充单测", phase: "completedSuccess", pendingApprovalCount: 2),
        ]
        let snapshot = SessionNotificationTracker.makeExecutionActivitySnapshot(rows)
        XCTAssertTrue(snapshot.isActive)
        XCTAssertEqual(snapshot.runningCount, 1)
        XCTAssertEqual(snapshot.primarySessionTitle, "重构审批流")
        XCTAssertEqual(snapshot.pendingApprovalCount, 3)

        let idleSnapshot = SessionNotificationTracker.makeExecutionActivitySnapshot([
            SessionNotificationRowSnapshot(
                sessionID: "s2", title: "补充单测", phase: "completedSuccess", pendingApprovalCount: 0),
        ])
        XCTAssertFalse(idleSnapshot.isActive)
    }

    @MainActor
    func testDiffViewModelFilterAndLoadMorePagination() async {
        final class PagingStubFileStore: FileStore, @unchecked Sendable {
            var isRemote: Bool { true }
            let allFiles: [DiffFile] = (1...35).map { idx in
                DiffFile(
                    id: "src/module\(idx)/File\(idx).swift",
                    path: "src/module\(idx)/File\(idx).swift",
                    language: "swift",
                    added: idx,
                    removed: 0,
                    lines: []
                )
            }
            func fileTree() async -> [FileNode] { [] }
            func diffFiles() async -> [DiffFile] { Array(allFiles.prefix(20)) }
            func diffFiles(sourceId: String, limit: Int) async -> [DiffFile] {
                Array(allFiles.prefix(limit))
            }
            func hasMoreChanges(sourceId: String) async -> Bool { false }
            func content(of path: String) async -> String { "" }
            func setFileDecision(path: String, approved: Bool?) async -> String? { nil }
            func approveAll() async -> String? { nil }
        }

        let stub = PagingStubFileStore()
        let vm = DiffViewModel()
        await vm.load(store: stub, conversationStore: nil)
        XCTAssertEqual(vm.files.count, 20)
        XCTAssertEqual(vm.fetchLimit, 20)

        await vm.loadMore(store: stub)
        XCTAssertEqual(vm.fetchLimit, 40)
        XCTAssertEqual(vm.files.count, 35)

        vm.filterQuery = "file35"
        XCTAssertEqual(vm.filteredFiles.map(\.path), ["src/module35/File35.swift"])
    }
}
