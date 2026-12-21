import XCTest
@testable import ZhupiMobile

// MARK: - 后台工作面板投影单测（v1.25「运行中的参考价值更大」回归门）
//
// 上游证据【实证·上游仓 snapshot.ts backgroundWorkSummarySchema】：status 四态闭集
// running|resultPending|failed|cancelled、startedAt/endedAt/blocked；运行中派生口径
// = status === "running"（snapshot.ts:136 注释逐字）。UI 口径：运行中置顶、历史折叠。

final class BackgroundWorkPanelTests: XCTestCase {

    private func work(status: String?, startedAt: Date? = nil, endedAt: Date? = nil,
                      blocked: Bool = false) -> BackgroundWorkSummary {
        BackgroundWorkSummary(
            workId: "w-\(status)-\(UUID().uuidString)", title: "t", kind: "bash",
            rawStatus: status, cancellable: false, resumable: false,
            runId: nil, sessionId: nil,
            startedAt: startedAt, endedAt: endedAt, blocked: blocked)
    }

    func testRunningDerivedFromAuthoritativeStatus() {
        XCTAssertTrue(work(status: "running").isRunning)
        XCTAssertFalse(work(status: "resultPending").isRunning)
        XCTAssertFalse(work(status: "failed").isRunning)
        XCTAssertFalse(work(status: "cancelled").isRunning)
        // 旧桌面宽容词不误判为运行中
        XCTAssertFalse(work(status: "completed").isRunning)
        XCTAssertFalse(work(status: nil).isRunning)
    }

    func testStatusTextCoversAuthoritativeVocabulary() {
        // 权威四态闭集【实证·上游仓】
        XCTAssertEqual(work(status: "running").statusText, String(localized: "运行中"))
        XCTAssertEqual(work(status: "resultPending").statusText, String(localized: "待投递"))
        XCTAssertEqual(work(status: "failed").statusText, String(localized: "失败"))
        XCTAssertEqual(work(status: "cancelled").statusText, String(localized: "已取消"))
        // 宽容词 + 未知原词回退原文（不猜测）
        XCTAssertEqual(work(status: "stopped").statusText, String(localized: "已停止"))
        XCTAssertEqual(work(status: "weird-state").statusText, "weird-state")
        XCTAssertEqual(work(status: nil).statusText, "")
    }

    func testBlockedDefaultsFalseAndParsesExplicit() {
        XCTAssertFalse(work(status: "running").blocked)
        XCTAssertTrue(work(status: "running", blocked: true).blocked)
        XCTAssertFalse(work(status: "running").parked)
        var parkedWork = work(status: "running")
        parkedWork.parked = true
        XCTAssertTrue(parkedWork.parked)
    }

    func testAttachmentUploadLimitIsTen() {
        XCTAssertEqual(AttachmentUploadService.maxItems, 10)
    }

    func testEmptyStoreReturnsEmptyBackgroundWorks() async {
        let store = EmptyConversationStore()
        let works = await store.backgroundWorks(in: "c1")
        XCTAssertTrue(works.isEmpty, "未连接空实现不得返回任何后台工作假数据")
    }

    func testBackgroundWorksGroupRunningFirst() {
        let ended = work(status: "resultPending", startedAt: Date(timeIntervalSince1970: 100), endedAt: Date(timeIntervalSince1970: 200))
        let live = work(status: "running", startedAt: Date(timeIntervalSince1970: 150))
        let failed = work(status: "failed", startedAt: Date(timeIntervalSince1970: 120), endedAt: Date(timeIntervalSince1970: 180))
        let items = [ended, live, failed]
        let running = items.filter(\.isRunning)
        let historical = items.filter { !$0.isRunning }
        XCTAssertEqual(running.map(\.workId), [live.workId])
        XCTAssertEqual(historical.count, 2)
        XCTAssertNotNil(running.first?.startedAt)
    }
}
