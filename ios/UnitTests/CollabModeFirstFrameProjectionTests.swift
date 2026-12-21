import XCTest
@testable import ZhupiMobile

/// 走查 D32 回归门（2026-12-20）：首帧协作模式胶囊取**桌面投影**而非陈旧持久值。
///
/// 持久值（ComposerModeStore）只是「上次已知桌面真值」；桌面侧改过而快照事件尚未流经 observe
/// 时，`load()` 首屏必须同取桌面投影定案（ChatViewModel.refreshCollaborationModeProjection）。
/// E2E 层（testD32_collabModeChipFirstFrameUsesDesktopProjection）只能看到「最终可见胶囊正确」
/// ——替身快照到达早于胶囊可查询，撤掉修复同样通过（2026-12-20 负向实测）；真正区分修复
/// 在与否的是本层：store 已有投影、observe 流不吐任何事件，纯靠 load 的同取把持久旧值翻过来。
@MainActor
final class CollabModeFirstFrameProjectionTests: XCTestCase {

    /// 投影在 store、事件流静默的连接态桩：VM 唯一能拿到桌面真值的途径 = load 首屏同取。
    private final class ProjectingStore: ConversationStore, @unchecked Sendable {
        let projectedMode: String?
        init(projectedMode: String?) { self.projectedMode = projectedMode }
        var isReadOnly: Bool { true }
        func conversations() async -> [Conversation] { [] }
        func observeConversations() -> AsyncStream<ConversationEvent> { AsyncStream { $0.finish() } }
        func messages(in conversationID: String) async -> [ChatMessage] { [] }
        func send(_ text: String, in conversationID: String) async -> Bool { false }
        func answerQuestion(_ reply: String, in conversationID: String, questionID: String) async {}
        func switchCollaborationMode(_ conversationID: String, mode: String) async -> JSONValue? { nil }
        func createConversation(title: String, directory: String, executor: ExecutorKind,
                                modelSelection: NewSessionModelSelection?) async -> Conversation {
            Conversation(id: "", title: title, summary: "", directory: directory, updatedAt: Date())
        }
        func setPinned(_ pinned: Bool, conversationID: String) async {}
        func setArchived(_ archived: Bool, conversationID: String) async {}
        func markRead(conversationID: String) async {}
        func sendWithAttachments(_ text: String, attachments: [OutgoingAttachment], requestedDelivery: String?,
                                 modelSelection: NewSessionModelSelection?,
                                 in conversationID: String) async -> Bool { false }
        func sendRejectionText(in conversationID: String) async -> String? { nil }
        func sessionCollaborationMode(in conversationID: String) async -> String? { projectedMode }
    }

    override func tearDown() {
        UserDefaults.standard.removeObject(forKey: "chat.collabMode.sess-d32-unit")
        UserDefaults.standard.removeObject(forKey: "chat.collabMode.default.v1")
        super.tearDown()
    }

    /// 持久旧值 plan + 桌面投影 build + 事件流静默 → load 后胶囊值必须是 build。
    func testLoadOverwritesStalePersistedModeWithDesktopProjection() async {
        UserDefaults.standard.set("plan", forKey: "chat.collabMode.sess-d32-unit")
        UserDefaults.standard.set("plan", forKey: "chat.collabMode.default.v1")
        let vm = ChatViewModel(store: ProjectingStore(projectedMode: "build"), conversationID: "sess-d32-unit")
        XCTAssertEqual(vm.collaborationMode, "plan", "前置：VM 初值取持久值（陈旧）")
        await vm.load()
        XCTAssertEqual(vm.collaborationMode, "build",
                       "load 首屏应同取桌面投影定案，不得停在陈旧持久值")
    }

    /// 词表外的投影值（旧桌面/未知枚举）不得污染本机值——投影缺席时保持持久值。
    func testLoadKeepsPersistedModeWhenProjectionAbsent() async {
        UserDefaults.standard.set("edit", forKey: "chat.collabMode.sess-d32-unit")
        UserDefaults.standard.set("edit", forKey: "chat.collabMode.default.v1")
        let vm = ChatViewModel(store: ProjectingStore(projectedMode: nil), conversationID: "sess-d32-unit")
        await vm.load()
        XCTAssertEqual(vm.collaborationMode, "edit", "桌面未投影时保持本机已知值")
    }
}
