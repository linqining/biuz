import XCTest
@testable import ZhupiMobile

// MARK: - G18 prompt 历史单测（2026-11-26；PromptHistoryStore.swift——Android
// PromptHistoryStore.kt 移植同语义：cap 50 / 连续重复不入账 / 空白不入账 /
// JSON 数组存储最新在尾）。UserDefaults.standard 保存-恢复口径（Batch5RedesignTests
// ModelPickerRecents 同规，避免污染宿主宿真值）。
final class PromptHistoryStoreTests: XCTestCase {

    private func withCleanStore(_ body: () -> Void) {
        let saved = UserDefaults.standard.data(forKey: PromptHistoryStore.storageKey)
        UserDefaults.standard.removeObject(forKey: PromptHistoryStore.storageKey)
        defer {
            if let saved {
                UserDefaults.standard.set(saved, forKey: PromptHistoryStore.storageKey)
            } else {
                UserDefaults.standard.removeObject(forKey: PromptHistoryStore.storageKey)
            }
        }
        body()
    }

    func testRecordAndLoadRoundtripNewestAtTail() {
        withCleanStore {
            PromptHistoryStore.record("第一条", defaults: .standard)
            PromptHistoryStore.record("第二条", defaults: .standard)
            XCTAssertEqual(PromptHistoryStore.load(defaults: .standard), ["第一条", "第二条"])
        }
    }

    func testBlankNotRecorded() {
        withCleanStore {
            PromptHistoryStore.record("   ", defaults: .standard)
            PromptHistoryStore.record("\n\t", defaults: .standard)
            XCTAssertTrue(PromptHistoryStore.load(defaults: .standard).isEmpty)
        }
    }

    func testConsecutiveDuplicateNotRecorded() {
        withCleanStore {
            PromptHistoryStore.record("部署", defaults: .standard)
            PromptHistoryStore.record("部署", defaults: .standard)
            PromptHistoryStore.record("检查", defaults: .standard)
            PromptHistoryStore.record("部署", defaults: .standard)
            // 连续重复去重（web 口径）；非连续同文可再入账
            XCTAssertEqual(PromptHistoryStore.load(defaults: .standard), ["部署", "检查", "部署"])
        }
    }

    func testCapFiftyEvictsOldest() {
        withCleanStore {
            for i in 1...55 {
                PromptHistoryStore.record("prompt-\(i)", defaults: .standard)
            }
            let history = PromptHistoryStore.load(defaults: .standard)
            XCTAssertEqual(history.count, PromptHistoryStore.cap)
            XCTAssertEqual(history.first, "prompt-6")
            XCTAssertEqual(history.last, "prompt-55")
        }
    }
}
