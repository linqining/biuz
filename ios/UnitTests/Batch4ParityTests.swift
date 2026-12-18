import XCTest
@testable import ZCodeMobile

final class Batch4ParityTests: XCTestCase {

    private func makeMessage(
        id: String,
        role: MessageRole = .agent,
        text: String = "",
        status: MessageStatus = .done,
        toolCall: ToolCall? = nil,
        thinking: ThinkingContent? = nil,
        rowKind: String? = nil,
        turnIndex: Int = -1,
        turnWork: TurnWorkStatus? = nil,
        turnChanges: TurnFileChanges? = nil
    ) -> ChatMessage {
        ChatMessage(
            id: id,
            role: role,
            text: text,
            status: status,
            timestamp: Date(timeIntervalSince1970: 1_700_000_000),
            toolCall: toolCall,
            thinking: thinking,
            rowKind: rowKind,
            turnIndex: turnIndex,
            turnWork: turnWork,
            turnChanges: turnChanges
        )
    }

    func testParseTurnFileChangesHandlesNestedAndDirectFormats() {
        let nested: [String: JSONValue] = [
            "kind": .string("turnHeader"),
            "rowId": .int(11),
            "entityId": .string("ent-hdr-11"),
            "fileChanges": .object([
                "files": .int(2),
                "additions": .int(15),
                "deletions": .int(3),
                "discontinuous": .bool(true),
            ]),
        ]
        let parsed = RemoteConversationStore.parseTurnFileChanges(nested, rowId: 11)
        XCTAssertEqual(
            parsed,
            TurnFileChanges(
                files: 2,
                additions: 15,
                deletions: 3,
                reverted: false,
                discontinuous: true,
                targetRowId: 11,
                targetEntityId: "ent-hdr-11"
            )
        )

        let reverted = RemoteConversationStore.parseTurnFileChanges([
            "files": .int(1),
            "additions": .int(4),
            "deletions": .int(1),
            "state": .string("reverted"),
        ])
        XCTAssertEqual(reverted?.reverted, true)
        XCTAssertEqual(reverted?.files, 1)

        XCTAssertNil(RemoteConversationStore.parseTurnFileChanges([
            "files": .int(0),
            "additions": .int(0),
            "deletions": .int(0),
        ]))
    }

    func testTurnGroupingFoldsCompletedTurnButKeepsLooseOrderIntact() {
        let toolRead = ToolCall(id: "t1", kind: .read, target: "README.md", status: .done)
        let toolBash = ToolCall(id: "t2", kind: .bash, target: "swift test", status: .done)
        let completedWork = TurnWorkStatus(state: .completed, durationMs: 12_000, startedAt: 1000)

        let turnMessages = [
            makeMessage(id: "row-1", role: .user, text: "Inspect repo", rowKind: "userInput", turnIndex: 0, turnWork: completedWork),
            makeMessage(id: "row-2", role: .agent, thinking: ThinkingContent(text: "plan", state: .done), turnIndex: 0, turnWork: completedWork),
            makeMessage(id: "row-3", role: .agent, toolCall: toolRead, turnIndex: 0, turnWork: completedWork),
            makeMessage(id: "row-4", role: .agent, toolCall: toolBash, turnIndex: 0, turnWork: completedWork),
            makeMessage(
                id: "row-5",
                role: .agent,
                text: "All done",
                rowKind: "assistantText",
                turnIndex: 0,
                turnWork: completedWork,
                turnChanges: TurnFileChanges(files: 1, additions: 5, deletions: 2, targetRowId: 1, targetEntityId: "hdr-1")
            ),
            makeMessage(id: "echo-1", role: .user, text: "Follow-up", turnIndex: -1),
        ]

        let units = TurnGrouping.group(turnMessages)
        XCTAssertEqual(units.count, 2)

        let first = units[0]
        XCTAssertEqual(first.key, "turn-0")
        XCTAssertFalse(first.isLoose)
        XCTAssertTrue(first.hasFoldableWork)
        XCTAssertEqual(first.userMessages.map(\.id), ["row-1"])
        XCTAssertEqual(first.tailAssistantText?.id, "row-5")
        XCTAssertEqual(first.tailTurnChanges?.files, 1)
        XCTAssertEqual(first.summary.exploreCount, 1)
        XCTAssertEqual(first.summary.commandCount, 1)
        XCTAssertEqual(first.summary.reasoningCount, 1)

        let loose = units[1]
        XCTAssertEqual(loose.key, TurnGrouping.looseKey)
        XCTAssertTrue(loose.isLoose)
        XCTAssertFalse(loose.hasFoldableWork)
        XCTAssertEqual(loose.allItems.map(\.id), ["echo-1"])
    }

    func testActivitySummaryModelRespectsCompletedCountAndAvatarDismissed() {
        let proj = SubagentProjectionState(
            revision: 1,
            childSessionIds: ["c1", "c2"],
            running: [
                SubagentRuntimeSummary(childSessionId: "c1", subagentType: "Explore", title: "Scan", status: "running", parked: true)
            ],
            endedTotal: 2,
            ended: [
                SubagentRuntimeSummary(childSessionId: "c2", subagentType: "Reviewer", title: "Audit", status: "success", endedAt: 500)
            ]
        )
        let model = ActivitySummaryModel.build(
            backgroundWorks: [
                BackgroundWorkSummary(workId: "w-fail", title: "build", kind: "bash", rawStatus: "failed", cancellable: false, resumable: false, runId: nil, sessionId: nil)
            ],
            workflowRuns: [],
            subagentProjection: proj,
            dismissed: ActivitySummaryDismissed(at: 1000, workIds: [], subagentIds: ["c2"], workflowRunIds: []),
            avatarDismissed: ActivitySummaryDismissed(at: 1000, workIds: [], subagentIds: ["c2"], workflowRunIds: []),
            completedActivityCount: 4
        )
        XCTAssertTrue(model.visible)
        XCTAssertTrue(model.isRunningAny)
        XCTAssertEqual(model.count, 1)
        XCTAssertEqual(model.failedCount, 1)
        XCTAssertEqual(model.avatarSubagents.map(\.childSessionId), ["c1"])
        XCTAssertEqual(model.avatarSubagents.first?.parked, true)
    }

    func testCleanDisplayTitleUnwrapsPluginAndSchemeLinks() {
        XCTAssertEqual(
            Conversation.cleanDisplayTitle("[@plugin-creator](plugin://plugin-creator@official) 帮我建一个"),
            "@plugin-creator 帮我建一个"
        )
        XCTAssertEqual(
            Conversation.cleanDisplayTitle("[@plugin-creator](plugin://plugin..."),
            "@plugin-creator"
        )
        XCTAssertEqual(
            Conversation.cleanDisplayTitle("[docs\\[v2\\]](https://example.com/a) review"),
            "docs[v2] review"
        )
        XCTAssertEqual(
            Conversation.cleanDisplayTitle("普通标题不变"),
            "普通标题不变"
        )
    }

    @MainActor
    func testListProjectionCacheMatchesByStoreIdentityAndInvalidatesOnSwitch() async {
        let cache = ListProjectionCache.shared
        cache.clear()
        let storeA = EmptyConversationStore()
        let storeB = EmptyConversationStore()
        let sample = [
            Conversation(
                id: "conv-1",
                title: "测试会话",
                summary: "",
                directory: "/tmp/p",
                updatedAt: Date()
            )
        ]

        cache.record(sample, for: ObjectIdentifier(storeA))
        XCTAssertTrue(cache.matches(storeID: ObjectIdentifier(storeA)))
        XCTAssertFalse(cache.matches(storeID: ObjectIdentifier(storeB)))
        XCTAssertFalse(cache.isStale(maxAge: 45))
        XCTAssertEqual(cache.conversations.map(\.id), ["conv-1"])

        let emptyCached = await storeA.cachedMessages(in: "conv-1")
        XCTAssertTrue(emptyCached.isEmpty)

        cache.clear()
        XCTAssertFalse(cache.matches(storeID: ObjectIdentifier(storeA)))
        XCTAssertTrue(cache.isEmpty)
    }
}
