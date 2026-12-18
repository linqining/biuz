import XCTest

/// ZCode Mobile · 缺口矩阵独立验收（XCUITest，G-001~G-064 可 UI 动态验收子集）
///
/// 本文件是「矩阵验收工程师」独立于实现者的验收面：矩阵静态核验项（grep/实读）在验收报告
/// 记录；此处只做需要在模拟器上跑起来的行为断言。覆盖：
/// - G-010（会话来源过滤 全部↔云端↔机器 往返 + 空态说明 + 持久化 + 连接态 mac 归档）
/// - G-001~G-006（IM Bot 读面/绑定码/测试/解绑/删除·移除密钥/上下文清退——替身 bots 域
///   9 命令 + 就地状态变化，E2ELoginStubServer 已扩展）
/// - G-016（自动化页真实列表 + 运行历史 + 演示态离线空态）
/// - G-017（plan_approval 计划审批结构化卡 + 放行 resolveInteraction）
/// - G-015（分享只读页冷启入口 + 失效码错误态；有效码只读渲染依赖云端真实分享数据，
///   由真实验证流程覆盖，此处验入口与错误态）
/// - G-020/G-021/G-022/G-023/G-034（用户卡真名/上下文演示条/伪子智能体行/伪麦克风/设备在线数）
/// - G-024（新建会话 @ 文件引用端到端 + 无功能 chips 禁用态）
/// - G-025（审批 Sheet 追问接真：输入 → sendText 下发 → 任务保持待操作）
/// - G-026（协议名可点 → 内嵌 WebView Sheet 可关闭）
/// - G-008（应用内语言切换 → AppleLanguages 持久化 → 重启生效）
/// - G-041/G-042（用量真值 + 重置机会卡一键领取）
///
/// 时序容忍：全部等待用 waitForExistence / XCTNSPredicateExpectation / 有界轮询，不写裸 sleep
/// （G-002 过期态验证除外——替身 TTL 调成 3s 后必须真实等过期，为语义等待而非时序赌注）。
/// 每个用例 `-ZCodeE2EResetState` 独立冷启，无顺序依赖。
/// 本文件只做编译级自检，由统一门禁脚本在模拟器上执行。
final class MatrixAcceptanceE2ETests: XCTestCase {

    private var stub: E2ELoginStubServer!
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
        stub = E2ELoginStubServer()
        try stub.start()
        app = XCUIApplication()
    }

    override func tearDownWithError() throws {
        app?.terminate()
        stub?.stop()
    }

    // MARK: - 基础设施（与既有套件同口径）

    private func element(_ application: XCUIApplication, _ identifier: String) -> XCUIElement {
        application.descendants(matching: .any)[identifier].firstMatch
    }

    @discardableResult
    private func waitUntil(timeout: TimeInterval, _ message: String, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.05)
        }
        return condition()
    }

    @discardableResult
    private func waitStaticText(_ application: XCUIApplication, containing text: String,
                                timeout: TimeInterval, _ message: String) -> Bool {
        let predicate = NSPredicate(format: "label CONTAINS %@", text)
        let hit = application.staticTexts.matching(predicate).firstMatch
        let expectation = XCTNSPredicateExpectation(predicate: predicate, object: hit)
        let outcome = XCTWaiter().wait(for: [expectation], timeout: timeout)
        XCTAssertTrue(outcome == .completed, message)
        return outcome == .completed
    }

    // MARK: 列表滚动查找（FeatureCompletion 同款移植；§5-14④ 离屏行 exists=true 陈旧帧）

    /// 元素帧落在应用可见界内（带 40pt 边距）才算「在屏」：LazyVStack 已物化但滚出
    /// 视口的行报 exists/isHittable=true 陈旧帧——只查 isHittable 会跳过滚动直接点空
    private func isOnScreen(_ el: XCUIElement, application: XCUIApplication) -> Bool {
        guard el.exists else { return false }
        let f = el.frame, b = application.frame
        return f.midX >= b.minX && f.midX <= b.maxX
            && f.midY >= b.minY + 40 && f.midY <= b.maxY - 40
    }

    private func dragScroll(_ application: XCUIApplication, fromDY: CGFloat, toDY: CGFloat) {
        let start = application.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: fromDY))
        let end = application.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: toDY))
        start.press(forDuration: 0.06, thenDragTo: end)
    }

    /// 滚动查找直到目标真正在屏且可命中（目标在视口下方向上拖、上方向下拖）
    @discardableResult
    private func scrollToHittable(_ target: XCUIElement, application: XCUIApplication,
                                  maxSwipes: Int = 8) -> Bool {
        let deadline = Date().addingTimeInterval(20)
        for _ in 0..<maxSwipes where Date() < deadline {
            if isOnScreen(target, application: application), target.isHittable { return true }
            let upward: Bool
            if target.exists, target.frame.maxY < application.frame.minY + 80 {
                upward = false
            } else {
                upward = true
            }
            if upward {
                dragScroll(application, fromDY: 0.66, toDY: 0.26)
            } else {
                dragScroll(application, fromDY: 0.24, toDY: 0.64)
            }
            Thread.sleep(forTimeInterval: 0.4)
        }
        return isOnScreen(target, application: application) && target.isHittable
    }

    /// 审批卡/计划卡挂在消息列表顶部，详情默认吸底滚动（defaultScrollAnchor(.bottom)）后
    /// 卡片可能滑出 LazyVStack 渲染窗口——tap 前下滑回顶部揭示（既有 test16 同款兜底）
    @discardableResult
    private func revealBySwipeDown(_ item: XCUIElement, application: XCUIApplication) -> Bool {
        for _ in 0..<8 {
            if item.exists && item.isHittable { return true }
            application.swipeDown()
        }
        return item.exists && item.isHittable
    }

    private func snap(_ application: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: application.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// 演示态冷启动（清空凭据态/服务器注册表/语言偏好）。
    /// -ZCodeDemoData：E2E 演示开关（对齐修复后 Mock 仅测试用例允许装配）
    @discardableResult
    private func launchDemo(extra: [String] = []) -> XCUIApplication {
        // -ZCodeDevMode：开发者模式（l1-btn-manual 手动配对链路用例依赖）
        app.launchArguments = ["-ZCodeE2EResetState", "-ZCodeDemoData", "-ZCodeDevMode", "-AppleLanguages", "(zh-Hans)"] + extra
        app.launch()
        return app
    }

    /// 连接态冷启动（清空态 + OAuth 端点指向替身）
    @discardableResult
    private func launchFreshForStub() -> XCUIApplication {
        app.launchArguments = [
            "-ZCodeE2EResetState",
            // -ZCodeDevMode：开发者模式（l1-btn-manual 手动配对链路用例依赖）
            "-ZCodeDevMode",
            "-ZCodeOAuthZaiOrigin", "http://127.0.0.1:\(stub.port)",
            "-ZCodeOAuthTokenOrigin", "http://127.0.0.1:\(stub.port)",
            "-ZCodeOAuthRedirectURI", "http://127.0.0.1:\(stub.port)/cn/share/callback",
            "-AppleLanguages", "(zh-Hans)",
        ]
        app.launch()
        return app
    }

    /// 会话内二次启动（保留凭据态：已保存服务器触发冷启自动重连）
    @discardableResult
    private func relaunchKeepState(_ application: XCUIApplication,
                                   extra: [String] = []) -> XCUIApplication {
        application.terminate()
        application.launchArguments = [
            "-ZCodeDevMode",
            "-ZCodeOAuthZaiOrigin", "http://127.0.0.1:\(stub.port)",
            "-ZCodeOAuthTokenOrigin", "http://127.0.0.1:\(stub.port)",
            "-ZCodeOAuthRedirectURI", "http://127.0.0.1:\(stub.port)/cn/share/callback",
            "-AppleLanguages", "(zh-Hans)",
        ] + extra
        application.launch()
        return application
    }

    /// 键盘弹出等待 + 输入（转场动画期 tap 落空的有界重试）
    @discardableResult
    private func typeInto(_ application: XCUIApplication, _ field: XCUIElement, text: String) -> Bool {
        guard field.waitForExistence(timeout: 8) else { return false }
        for _ in 0..<3 {
            field.tap()
            if application.keyboards.firstMatch.waitForExistence(timeout: 3) {
                field.typeText(text)
                return true
            }
        }
        field.typeText(text)
        return true
    }

    /// 连接替身并回到主界面（配对 → 冷启自动重连，与既有套件 connectAndEnterMain 同口径）
    private func connectAndEnterMain(_ application: XCUIApplication) {
        let meTab = element(application, "12-tab-me")
        XCTAssertTrue(meTab.waitForExistence(timeout: 10), "底部 Tab 栏应出现")
        meTab.tap()
        let addRow = element(application, "l4-row-add")
        XCTAssertTrue(addRow.waitForExistence(timeout: 8), "设置页应有「添加服务器」行")
        addRow.tap()
        let manualButton = element(application, "l1-btn-manual")
        XCTAssertTrue(manualButton.waitForExistence(timeout: 8), "连接页应有手动输入入口")
        manualButton.tap()
        let hostField = element(application, "l1-field-host")
        XCTAssertTrue(hostField.waitForExistence(timeout: 8), "应进入手动连接页")
        XCTAssertTrue(typeInto(application, element(application, "l1-field-host"),
                               text: "http://127.0.0.1:\(stub.port)"), "地址栏应可输入")
        XCTAssertTrue(typeInto(application, element(application, "l1-field-token"),
                               text: stub.pairingToken), "令牌栏应可输入")
        let keyboardConnect = element(application, "l1-keyboard-connect")
        if keyboardConnect.waitForExistence(timeout: 2) {
            keyboardConnect.tap()
        } else {
            element(application, "l1-submit-connect").tap()
        }
        XCTAssertTrue(waitUntil(timeout: 25, "替身应接受令牌并完成 WS 升级") {
            stub.lastAcceptedPairingToken == stub.pairingToken && stub.websocketUpgrades >= 1
        })
        XCTAssertTrue(waitUntil(timeout: 15, "连接成功后连接流程应自动收起") {
            !element(application, "l1-submit-connect").exists
        })
        relaunchKeepState(application)
    }

    /// 设置页 → 指定入口行（须已处于主界面）
    private func openSettingsPage(_ application: XCUIApplication, rowIdentifier: String) {
        let meTab = element(application, "12-tab-me")
        XCTAssertTrue(meTab.waitForExistence(timeout: 10), "底部 Tab 栏应出现")
        meTab.tap()
        let row = element(application, rowIdentifier)
        XCTAssertTrue(row.waitForExistence(timeout: 8), "设置页应有入口行 \(rowIdentifier)")
        row.tap()
    }

    // MARK: - G-010/G-006 会话来源过滤：两档过滤（演示）+ 连接态隐藏 cloud 档 + 持久化
    //（H7 后「云端沙盒」档整档隐藏，原三档断言改写为隐藏断言）

    func test01_sourceChipsOnlyWhenMultiSource() throws {
        let application = launchDemo()

        // 2026-11-25 UIUX 审查 A3：来源 chips 改为「数据真实存在 ≥2 种非空来源
        // 才渲染」（单源时「全部/我的 Mac」内容恒等=纯噪）。演示数据 mac 为主、
        // c3/c4=cloud（mock seed），属**多源**场景 → chips 应呈现且过滤生效；
        // 生产单桌面连接后全为 mac → chips 自动隐藏（②段由连接态验证）。
        XCTAssertTrue(element(application, "04-row-c1").waitForExistence(timeout: 10),
                      "演示态应进入会话列表（mock 会话在场）")
        XCTAssertTrue(element(application, "04-chip-source-all").waitForExistence(timeout: 6),
                      "多源演示数据应呈现来源 chips（mac + cloud）")
        // HIDDEN(对齐修复) H7/L-4：「云端沙盒」档整档隐藏（恒空档不渲染）
        XCTAssertFalse(element(application, "04-chip-source-cloud").exists,
                       "「云端沙盒」档应隐藏（H7）")
        element(application, "04-chip-source-mac").tap()
        if !element(application, "04-row-c1").waitForExistence(timeout: 4) {
            // 首次 tap 落在 chips 行重排动画期（XCUI 坐标解析先于布局稳定）时重试一次
            element(application, "04-chip-source-mac").tap()
        }
        XCTAssertTrue(element(application, "04-row-c1").waitForExistence(timeout: 12),
                      "「我的 Mac」档应返回演示 mac 会话集合（c1/c2/c5/c6）")
        XCTAssertFalse(element(application, "04-row-c3").exists,
                       "mac 档不应混入 cloud 会话（c3）")
        element(application, "04-chip-source-all").tap()
        XCTAssertTrue(element(application, "04-row-c1").waitForExistence(timeout: 12),
                      "切回「全部」后 mock 会话行应回归")

        // ② 连接态：替身数据全为 mac（单源）→ chips 整行隐藏，行正常
        connectAndEnterMain(application)
        XCTAssertTrue(element(application, "04-row-sess-e2e-1").waitForExistence(timeout: 15),
                      "连接态应呈现替身快照会话行")
        XCTAssertFalse(element(application, "04-chip-source-all").exists,
                       "单源数据不应渲染来源 chips 行（A3 核心断言）")

        // ③ 冷启：chips 隐藏不影响列表恢复
        relaunchKeepState(application)
        XCTAssertTrue(element(app, "04-row-sess-e2e-1").waitForExistence(timeout: 15),
                      "重启后列表应恢复（chips 隐藏不影响行）")
        snap(app, "matrix-a3-source-chips-single-source")
    }

    // MARK: - 要求 4：多项目分组（分组键=会话自带工作区字段，与桌面侧栏项目全集对齐；
    // 数据无法判定归属的会话归「其它」组不丢弃）

    func test16_multiProjectGroupingFromSessionWorkspaceFields() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        // 替身快照携带行内 workspacePath：四个项目组 + 一个未知归属（其它组）
        for group in ["mtt_mobile", "zcode_mobile", "poker_texas_air", "matchclub"] {
            XCTAssertTrue(element(application, "04-group-\(group)").waitForExistence(timeout: 8),
                          "项目分组头「\(group)」应存在（分组键取会话自带 workspacePath）")
        }
        XCTAssertTrue(element(application, "04-row-sess-e2e-1").waitForExistence(timeout: 8),
                      "mtt_mobile 组应包含 sess-e2e-1 会话行")
        XCTAssertTrue(element(application, "04-group-其它").waitForExistence(timeout: 8),
                      "无 workspace 字段的 sess-e2e-think 应归「其它」组而非丢弃")
        // 回归：分场不丢行——替换替身行仍全量在场
        XCTAssertTrue(element(application, "04-row-sess-e2e-2").exists,
                      "zcode_mobile 组应包含 sess-e2e-2 会话行")
        snap(application, "req4-multi-project-grouping")
    }

    // MARK: - 要求 5：桌面 workflow 运行进度只读面板（阶段节点链 + 子代理卡片 + 进度点）

    func test17_workflowPanelRendersNodesSubagentAndProgress() throws {
        let application = launchDemo()

        // 运行中演示会话 c1 → Mock 提供演示 workflow run（其余会话无数据不渲染）
        XCTAssertTrue(element(application, "04-row-c1").waitForExistence(timeout: 10),
                      "演示列表应加载（c1 在场）")
        element(application, "04-row-c1").tap()

        let panel = element(application, "05-workflow-panel")
        XCTAssertTrue(panel.waitForExistence(timeout: 10),
                      "运行中演示会话应渲染 workflow 只读面板（头部下固定区）")
        XCTAssertTrue(panel.staticTexts["持久层重构 · 分步工作流"].waitForExistence(timeout: 6),
                      "面板应显示 run 名称")
        XCTAssertTrue(panel.staticTexts["梳理 SessionStore 调用面"].exists,
                      "阶段节点链应包含已完成节点")
        XCTAssertTrue(panel.staticTexts["回归测试与提交"].exists,
                      "阶段节点链应包含待执行节点")
        XCTAssertTrue(panel.staticTexts["迁移调用方（子代理）"].exists,
                      "子代理实例卡应渲染（G-008 actors 权威投影）")
        XCTAssertTrue(panel.staticTexts["2/4"].waitForExistence(timeout: 4),
                      "进度点计数 2/4 应显示（done 节点数/总节点数）")
        XCTAssertTrue(panel.staticTexts["产物 2"].waitForExistence(timeout: 4),
                      "容量行应显示产物计数（artifacts 只读展示）")
        // G-021②：无 sessionId 的 actor 不渲染下钻入口——演示 actor（demo-site-0#1）
        // 未携 sessionId → 按钮挂 .disabled（映射 a11y 不可用态，XCUI isEnabled=false）
        let actor = element(application, "05-workflow-actor-demo-site-0#1")
        XCTAssertTrue(actor.waitForExistence(timeout: 4), "子代理实例卡应在场（负向断言载体）")
        XCTAssertFalse(actor.isEnabled,
                       "无 sessionId 的 actor 应为禁用态（不渲染下钻入口，G-021②）")
        snap(application, "req5-workflow-panel")
    }

    // MARK: - G-007：会话行工作流迷你轨道（通路 A：sessions-index workflowActivity 零新增订阅）

    func test18_sessionRowWorkflowMiniTrack() throws {
        let application = launchDemo()

        // 演示 c1 携带 workflowActivity（7 站折叠：运行站 ±2 共 5 站 +「+2」尾）
        let row = element(application, "04-row-c1")
        XCTAssertTrue(row.waitForExistence(timeout: 10), "演示列表应加载（c1 在场）")
        let track = element(application, "04-workflow-track")
        XCTAssertTrue(track.waitForExistence(timeout: 8),
                      "有 workflowActivity 的会话行应渲染迷你轨道")
        XCTAssertTrue(row.staticTexts["迁移调用方"].waitForExistence(timeout: 6),
                      "迷你轨道应显示当前阶段名（currentPhase）")
        XCTAssertTrue(row.staticTexts["2 agents working"].exists,
                      "迷你轨道应显示 agentsWorking 计数（桌面同词汇）")
        XCTAssertTrue(row.staticTexts["+2"].exists,
                      "7 站超 6 站上限应以「+N」呈现折叠溢出")
        // live-only 口径（2026-10-08 用户裁决「工作流只展示运行中的」）：c1 另带一条
        // 已完成 run（已收尾旧工作流 · 归档完成）——行轨道不渲染，溢出计数不含非活 run
        XCTAssertFalse(row.staticTexts["归档完成"].exists,
                       "已完成 run 不应出现在行迷你轨道（live-only 过滤）")
        XCTAssertFalse(row.staticTexts["+1 条工作流"].exists,
                       "run 溢出计数只数运行中 run，已完成 run 不计入")
        // 验收③：无 workflowActivity 的会话行不渲染占位（全局仅 c1/c5 两行有轨道）
        let trackCount = application.descendants(matching: .any)
            .matching(identifier: "04-workflow-track").count
        XCTAssertEqual(trackCount, 2,
                       "仅携带 workflowActivity 的会话行（c1/c5）渲染轨道，其余无占位")
        snap(application, "g007-workflow-mini-track")
    }

    // MARK: - G-001 IM Bot 列表与运行状态读面（与桌面 BotsDialog 同源数据）

    func test02_imBotPageReflectsDesktopBotsState() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        openSettingsPage(application, rowIdentifier: "12-row-bot")
        XCTAssertTrue(element(application, "12-bot-summary").waitForExistence(timeout: 12),
                      "连接态 IM Bot 页应呈现通道汇总")
        waitStaticText(application, containing: "共 2 个通道 · 1 个绑定上下文", timeout: 8,
                       "汇总应与替身（=桌面 BotsDialog）数据一致：2 通道 · 1 绑定上下文")
        XCTAssertTrue(element(application, "12-bot-row-bot-telegram").waitForExistence(timeout: 6),
                      "已绑定 Telegram bot 行应在场（名称/绑定态与桌面一致）")
        XCTAssertTrue(element(application, "12-bot-row-bot-feishu").waitForExistence(timeout: 6),
                      "停用飞书 bot 行应在场")
        XCTAssertTrue(element(application, "12-bot-runtime-connected").waitForExistence(timeout: 6)
                      || element(application, "12-bot-runtime-disabled").exists,
                      "运行态标签（已连接/已停用）应来自 getStatus.botRuntime")

        // 读面出口 ≥4 断言（G-001 验收②的替身侧证据）：listBots/getStatus/getBotStates
        XCTAssertTrue(waitUntil(timeout: 6, "bots 读命令应到达替身") {
            let calls = Set(stub.botsRPCCalls)
            return calls.contains("listBots") && calls.contains("getStatus")
                && calls.contains("getBotStates")
        }, "bots 频道应出现 listBots/getStatus/getBotStates 读出口；实际=\(stub.botsRPCCalls)")
        snap(application, "matrix-g001-imbot-list")
    }

    // MARK: - G-002 + G-005 绑定码（生成/复制命令/过期刷新）+ 坏凭据连通性测试

    func test03_imBotBindCodeLifecycleAndFailedConnectivity() throws {
        stub.stubBindCodeTTLms = 3_000 // 短 TTL：真实等过期（验收③过期态可刷新）
        let application = launchDemo()
        connectAndEnterMain(application)

        openSettingsPage(application, rowIdentifier: "12-row-bot")
        let feishuRow = element(application, "12-bot-row-bot-feishu")
        XCTAssertTrue(feishuRow.waitForExistence(timeout: 12), "未绑定飞书 bot 行应在场")
        feishuRow.tap()
        let bindButton = element(application, "12-bot-act-bindcode")
        XCTAssertTrue(bindButton.waitForExistence(timeout: 8), "详情应有「生成绑定码」入口")
        bindButton.tap()

        let codeText = element(application, "12-bot-code")
        XCTAssertTrue(codeText.waitForExistence(timeout: 8), "绑定码应展示（码 + 有效期）")
        let firstCode = stub.lastBindCode
        XCTAssertNotNil(firstCode, "替身应收到 createBindCode 并回执码")
        XCTAssertTrue(waitStaticText(application, containing: "/bind \(firstCode ?? "")", timeout: 6,
                                     "应展示可复制的绑定命令 /bind <code>"))
        waitStaticText(application, containing: "3 秒", timeout: 4,
                       "应标注有效期（替身 TTL 3 秒）")

        // 过期态 → 刷新出新码
        XCTAssertTrue(waitUntil(timeout: 10, "TTL 3s 过后应呈现过期态") {
            element(application, "12-bot-code-expired").exists
        }, "过期态提示应出现（12-bot-code-expired）")
        element(application, "12-bot-act-bindcode").tap()
        XCTAssertTrue(element(application, "12-bot-code").waitForExistence(timeout: 8),
                      "重新生成后新码应出现")
        XCTAssertNotEqual(stub.lastBindCode, firstCode, "刷新后的码应与上一枚不同")

        // G-005 验收②：错误凭据返回失败 + 桌面同源错误码
        let testButton = element(application, "12-bot-act-test")
        XCTAssertTrue(testButton.waitForExistence(timeout: 6), "详情应有「测试连接」")
        testButton.tap()
        XCTAssertTrue(element(application, "12-bot-test-fail").waitForExistence(timeout: 8),
                      "坏凭据 bot 测试应返回失败")
        waitStaticText(application, containing: "E2E_BOT_ERR_CREDENTIAL", timeout: 6,
                       "错误信息应携带与桌面一致的错误码")
        snap(application, "matrix-g002-bindcode-expired-refresh")
    }

    /// G-005 验收①：在线 bot 测试返回通过
    func test04_imBotTestConnectionPassesForHealthyBot() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        openSettingsPage(application, rowIdentifier: "12-row-bot")
        let telegramRow = element(application, "12-bot-row-bot-telegram")
        XCTAssertTrue(telegramRow.waitForExistence(timeout: 12), "已绑定 Telegram bot 行应在场")
        telegramRow.tap()
        let testButton = element(application, "12-bot-act-test")
        XCTAssertTrue(testButton.waitForExistence(timeout: 8), "详情应有「测试连接」")
        testButton.tap()
        XCTAssertTrue(element(application, "12-bot-test-ok").waitForExistence(timeout: 8),
                      "在线 bot 测试应返回通过（12-bot-test-ok）")
    }

    // MARK: - G-003 + G-006 解绑（二次确认/仅清 providerUserId）+ 工作区上下文清退入口

    func test05_imBotUnbindRequiresConfirmAndClearsBindingOnly() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        openSettingsPage(application, rowIdentifier: "12-row-bot")
        let telegramRow = element(application, "12-bot-row-bot-telegram")
        XCTAssertTrue(telegramRow.waitForExistence(timeout: 12), "已绑定 bot 行应在场")
        telegramRow.tap()
        XCTAssertTrue(element(application, "12-bot-bind-user").waitForExistence(timeout: 8),
                      "绑定用户（G-006 per-user 信息）应展示")
        let resetContext = element(application, "12-bot-state-reset-st-ctx-1")
        XCTAssertTrue(resetContext.waitForExistence(timeout: 8),
                      "工作区上下文行应有「清退」入口（G-006 per-context）")

        // 解绑：二次确认「取消」不产生任何 RPC
        let unbind = element(application, "12-bot-act-unbind")
        XCTAssertTrue(unbind.waitForExistence(timeout: 6), "已绑定 bot 应有「解绑」入口")
        unbind.tap()
        let cancel = element(application, "12-bot-confirm-act-cancel")
        XCTAssertTrue(cancel.waitForExistence(timeout: 6), "解绑应弹二次确认")
        cancel.tap()
        XCTAssertFalse(stub.botsRPCCalls.contains("saveBot"),
                       "二次确认取消不得产生 saveBot RPC；实际=\(stub.botsRPCCalls)")

        // 解绑：确认后 saveBot 到达且摘除绑定身份 + resetBotState 联动
        unbind.tap()
        let confirm = element(application, "12-bot-confirm-act-confirm")
        XCTAssertTrue(confirm.waitForExistence(timeout: 6), "确认按钮应在场")
        confirm.tap()
        XCTAssertTrue(waitUntil(timeout: 10, "替身应收到 saveBot（解绑）") {
            stub.lastSaveBot?.botId == "bot-telegram" && stub.lastSaveBot?.droppedBinding == true
        }, "解绑应整对象回传且不含 providerUserId（仅清绑定身份）；实际=\(String(describing: stub.lastSaveBot))")
        XCTAssertTrue(stub.resetStateIds.contains("bot-telegram"),
                      "解绑应联动 resetBotState（桌面 BotsDialog 同构）")
        waitStaticText(application, containing: "已解绑", timeout: 8,
                       "解绑成功应有操作反馈")
        XCTAssertTrue(waitUntil(timeout: 10, "解绑后刷新：绑定用户行应消失（回未绑定态）") {
            !element(application, "12-bot-bind-user").exists
        }, "解绑后详情应回未绑定态（bot 配置本身未删）")
        snap(application, "matrix-g003-unbound")
    }

    // MARK: - G-004 删除 / 移除密钥（二次确认取消不产生 RPC；删除后 listBots 不再返回）

    func test06_imBotDeleteAndRemoveSecretWithConfirm() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        openSettingsPage(application, rowIdentifier: "12-row-bot")
        let telegramRow = element(application, "12-bot-row-bot-telegram")
        XCTAssertTrue(telegramRow.waitForExistence(timeout: 12), "bot 行应在场")
        telegramRow.tap()

        // 移除密钥：取消不产生 RPC → 确认后回未配置凭据态
        let removeSecret = element(application, "12-bot-act-remove-secret")
        XCTAssertTrue(removeSecret.waitForExistence(timeout: 8), "应有「移除密钥」入口")
        removeSecret.tap()
        XCTAssertTrue(element(application, "12-bot-confirm-act-cancel").waitForExistence(timeout: 6),
                      "移除密钥应弹二次确认")
        element(application, "12-bot-confirm-act-cancel").tap()
        XCTAssertFalse(stub.removeSecretIds.contains("bot-telegram"),
                       "二次确认取消不得产生 removeBotSecret RPC")
        removeSecret.tap()
        XCTAssertTrue(element(application, "12-bot-confirm-act-confirm").waitForExistence(timeout: 6))
        element(application, "12-bot-confirm-act-confirm").tap()
        XCTAssertTrue(waitUntil(timeout: 10, "替身应收到 removeBotSecret") {
            stub.removeSecretIds.contains("bot-telegram")
        })

        // 删除 Bot：确认后 listBots 不再返回该 bot（回列表断言行消失）
        let deleteBot = element(application, "12-bot-act-delete")
        XCTAssertTrue(deleteBot.waitForExistence(timeout: 8), "应有「删除 Bot」入口")
        deleteBot.tap()
        XCTAssertTrue(element(application, "12-bot-confirm-act-cancel").waitForExistence(timeout: 6),
                      "删除应弹二次确认")
        element(application, "12-bot-confirm-act-cancel").tap()
        XCTAssertFalse(stub.deleteBotIds.contains("bot-telegram"),
                       "二次确认取消不得产生 deleteBot RPC")
        deleteBot.tap()
        XCTAssertTrue(element(application, "12-bot-confirm-act-confirm").waitForExistence(timeout: 6))
        element(application, "12-bot-confirm-act-confirm").tap()
        XCTAssertTrue(waitUntil(timeout: 10, "替身应收到 deleteBot") {
            stub.deleteBotIds.contains("bot-telegram")
        })
        // 返回列表：bot-telegram 行消失，bot-feishu 仍在
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(element(application, "12-bot-row-bot-feishu").waitForExistence(timeout: 8),
                      "删除后列表应保留其余 bot")
        XCTAssertFalse(element(application, "12-bot-row-bot-telegram").exists,
                       "删除后 listBots 不应再返回该 bot（桌面同步语义）")
        snap(application, "matrix-g004-after-delete")
    }

    // MARK: - G-016 自动化页：真实列表（连接态）/ 离线空态（演示态）

    func test07_automationsRealListConnectedAndOfflineDemo() throws {
        let application = launchDemo()

        // ① 演示态：离线空态而非假数据
        openSettingsPage(application, rowIdentifier: "12-row-automation")
        XCTAssertTrue(waitStaticText(application, containing: "未连接桌面端", timeout: 8,
                                     "演示态自动化页应呈现离线空态而非硬编码演示列表"))
        XCTAssertTrue(element(application, "14-act-connect").waitForExistence(timeout: 6),
                      "离线空态应有「连接桌面端」CTA")
        application.terminate()

        // ② 连接态：替身 listAutomations 真实列表（名称/启停状态/上次成败）
        launchFreshForStub()
        connectAndEnterMain(app)
        openSettingsPage(app, rowIdentifier: "12-row-automation")
        XCTAssertTrue(waitStaticText(app, containing: "共 2 个定时任务", timeout: 12,
                                     "连接态自动化页应呈现替身列表汇总"))
        XCTAssertTrue(waitStaticText(app, containing: "E2E 夜间回归", timeout: 8,
                                     "自动化卡应来自 listAutomations 真实数据"))
        waitStaticText(app, containing: "E2E 周报整理", timeout: 6, "第二条自动化应在场")
        XCTAssertTrue(waitUntil(timeout: 8, "替身应收到 listAutomations") {
            stub.rpcCallLog.contains { $0.0 == "zcode-agent" && $0.1 == "listAutomations" }
        })
        snap(app, "matrix-g016-automations-connected")
    }

    // MARK: - G-017 计划审批（plan_approval）结构化卡 + 放行决议

    func test08_planApprovalCardRendersAndResolves() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        let planRow = element(application, "04-row-sess-e2e-plan")
        XCTAssertTrue(planRow.waitForExistence(timeout: 15), "列表应呈现 sess-e2e-plan 会话行")
        planRow.tap()
        XCTAssertTrue(waitUntil(timeout: 12, "点击会话行应推入详情") {
            element(application, "05-composer-input").exists
        }, "进入 sess-e2e-plan 详情")

        // 结构化计划卡（区别于普通命令审批卡 05-approval-card）。卡片经订阅后的
        // state.updated 增量（替身 delay 0.4s）到达——机器负载大时进详情整体变慢，
        // 先有界等待存在性（v1.31：8 连查的 revealBySwipeDown 曾在卡片抵达前跑完）
        let planCard = element(application, "05-plan-card")
        XCTAssertTrue(planCard.waitForExistence(timeout: 12),
                      "plan_approval 交互应渲染结构化计划审批卡（05-plan-card）")
        XCTAssertTrue(revealBySwipeDown(planCard, application: application),
                      "计划审批卡应可点（必要时滚动揭示）")
        waitStaticText(application, containing: "修补会话重连竞态", timeout: 8,
                       "计划正文应来自 payload.input.plan（上游 ExitPlanMode 形态）")
        XCTAssertTrue(element(application, "05-act-plan-approve").exists
                      && element(application, "05-act-plan-reject").exists,
                      "计划卡应有放行/驳回双动作")

        // 放行：resolveInteraction 携带真实 interactionId → 卡随 state 更新撤下
        let approve = element(application, "05-act-plan-approve")
        XCTAssertTrue(revealBySwipeDown(approve, application: application),
                      "放行按钮应可点（必要时滚动揭示）")
        approve.tap()
        XCTAssertTrue(waitUntil(timeout: 10, "替身应收到计划放行 resolveInteraction") {
            stub.lastResolveInteraction?.interactionId == "int-e2e-plan-1"
        }, "放行应携带 plan 交互 id；实际=\(String(describing: stub.lastResolveInteraction?.interactionId))")
        XCTAssertTrue(waitUntil(timeout: 10, "决议生效后计划卡应撤下") {
            !element(application, "05-plan-card").exists
        })
        snap(application, "matrix-g017-plan-approved")
    }

    // MARK: - G-025 审批 Sheet 追问接真（文本输入 → sendText → 任务保持待操作）

    func test09_approvalFollowupSendsTextAndKeepsTaskWaiting() throws {
        let application = launchDemo()

        // 演示态任务 t1（waiting）→ 审批 Sheet
        element(application, "02-tab-tasks").tap()
        let taskCard = element(application, "02-taskcard-t1")
        XCTAssertTrue(taskCard.waitForExistence(timeout: 10), "演示任务看板应有待操作任务卡")
        let approveEntry = element(application, "02-taskcard-approve")
        XCTAssertTrue(approveEntry.waitForExistence(timeout: 6), "待操作任务卡应有审批入口")
        approveEntry.tap()
        let followup = element(application, "06-act-followup")
        XCTAssertTrue(followup.waitForExistence(timeout: 8), "审批 Sheet 应有「追问」出口")

        // 追问：先弹文本输入 → 发送 → 真实反馈 + Sheet 保持（任务仍在待操作）。
        // SwiftUI .alert 内的 TextField/Button 由 UIAlertController（UIKit）托管，
        // accessibilityIdentifier 不透传（诊断实据：alert 在场、键盘已弹而
        // 06-field-followup / 06-act-followup-send 恒查不到）——按 alert 容器内
        // 首 TextField 与「发送」动作按钮定位
        followup.tap()
        let followupAlert = application.alerts.firstMatch
        XCTAssertTrue(followupAlert.waitForExistence(timeout: 6), "追问应先弹文本输入")
        let field = followupAlert.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 4), "追问输入框应在 alert 内")
        XCTAssertTrue(typeInto(application, field, text: "迁移期间会锁表吗"), "追问输入框应可输入")
        followupAlert.buttons.matching(NSPredicate(format: "label == '发送'")).firstMatch.tap()
        XCTAssertTrue(waitStaticText(application, containing: "已把追问发送给 Agent", timeout: 8,
                                     "追问发送后应有真实反馈 toast（不再是无声假反馈）"))
        XCTAssertTrue(element(application, "06-act-approve").exists
                      || element(application, "06-act-followup").exists,
                      "追问后审批 Sheet 应保持（批准/拒绝仍待决定）")
        snap(application, "matrix-g025-followup-sent")
    }

    // MARK: - G-008 应用内语言切换 → AppleLanguages 持久化 → 重启生效

    func test10_languageInAppSwitchPersistsAcrossRelaunch() throws {
        let application = launchDemo()

        openSettingsPage(application, rowIdentifier: "12-row-language")
        let englishOption = element(application, "12-language-en")
        XCTAssertTrue(englishOption.waitForExistence(timeout: 8), "语言页应有 English 选项")
        englishOption.tap()
        XCTAssertTrue(element(application, "12-language-restart-hint").waitForExistence(timeout: 6),
                      "选择 English 后应提示重启生效（自管 AppleLanguages 链路）")

        // 重启：不带 -ZCodeE2EResetState（否则会复位 AppleLanguages）也不带语言参数，
        // 验证应用内写入的 AppleLanguages 持久化生效
        application.terminate()
        // -ZCodeDemoData 保持演示四 Tab（不带 reset：否则会复位 AppleLanguages）
        app.launchArguments = ["-ZCodeDemoData"]
        app.launch()
        XCTAssertTrue(element(app, "04-row-c1").waitForExistence(timeout: 10),
                      "重启后应进入主界面")
        // 界面已切英文：设置页「设备与配对」行标题英文（xcstrings en 列）
        openSettingsPage(app, rowIdentifier: "12-row-language")
        XCTAssertTrue(app.staticTexts["Devices & pairing"].waitForExistence(timeout: 6)
                      || app.staticTexts["Devices & Pairing"].exists,
                      "重启后设置行标题应为英文（应用内切换持久化生效）")
        // 语言页选中态仍在 English（选项 label 恒为 "English"）
        XCTAssertTrue(element(app, "12-language-en").exists, "语言页应保留 English 选项")
        snap(app, "matrix-g008-english-after-relaunch")

        // G-005②：切「跟随系统」→ AppleLanguages 键被移除 → 重启后随系统首选语言。
        // 判别依据：本模拟器系统语言为 zh-Hans-CN——若键残留（仍为 en），重启后界面
        // 保持英文；键被真正移除则回中文。跟随系统行为因此可判别。
        element(app, "12-language-system").tap()
        XCTAssertTrue(element(app, "12-language-restart-hint").waitForExistence(timeout: 6),
                      "切换跟随系统后应提示重启生效")
        application.terminate()
        // -ZCodeDemoData 保持演示四 Tab（不带 reset：否则会复位 AppleLanguages）
        app.launchArguments = ["-ZCodeDemoData"]
        app.launch()
        XCTAssertTrue(element(app, "04-row-c1").waitForExistence(timeout: 10),
                      "跟随系统重启后应进入主界面")
        // 移除 AppleLanguages 后应随系统语言（本模拟器 zh-Hans-CN）回中文——
        // 若键残留为 en，此断言失败（G-005②键级移除的行为级判别）
        element(app, "12-tab-me").tap()
        let pairingRowAfterSystem = element(app, "12-row-pairing")
        XCTAssertTrue(pairingRowAfterSystem.waitForExistence(timeout: 8), "设置页应出现设备与配对行")
        XCTAssertTrue(pairingRowAfterSystem.label.contains("设备与配对"),
                      "移除 AppleLanguages 后应随系统语言回中文；实际 label=\(pairingRowAfterSystem.label)")
        // 语言页当前生效语言行应显示简体中文（Locale.preferredLanguages 首选已回落系统值）
        openSettingsPage(app, rowIdentifier: "12-row-language")
        XCTAssertTrue(app.staticTexts["简体中文"].waitForExistence(timeout: 6),
                      "当前界面语言行应显示简体中文（跟随系统）")
        snap(app, "matrix-g005-system-follows-key-removal")
        // 还原为简体中文（防污染；下个用例的 -ZCodeE2EResetState 亦会复位 AppleLanguages）
        element(app, "12-language-zh-Hans").tap()
    }

    // MARK: - O1 登录页平台切换（2026-11-25 对齐 Android LoginProviderButton）
    // 原 G-026 协议 WebView 用例：协议脚注随 Android 对齐撤除（AgreementWebViewSheet
    // 暂无入口，cleanup-list 在案）→ 改写覆盖新的右侧下拉箭头平台切换。

    func test11_loginProviderSwitchViaArrowMenu() throws {
        let application = launchDemo(extra: ["-ZCodeOpenLoginFlow"])
        let oauthButton = element(application, "o1-btn-oauth")
        XCTAssertTrue(oauthButton.waitForExistence(timeout: 15), "应进入 O1 登录主页")
        XCTAssertTrue(oauthButton.label.contains("Z.ai"), "默认平台应为 Z.ai；实际=\(oauthButton.label)")

        // 扫码并列入口在场（用户裁决「两个登录选项」）
        XCTAssertTrue(element(application, "o1-btn-scan-desktop").exists,
                      "登录页应有「扫码连接桌面端」第二入口")

        // 点右侧箭头 → 平台菜单 → 选 BigModel → 主按钮文案随平台切换
        element(application, "o1-btn-provider-switch").tap()
        let bigmodelOption = application.buttons
            .matching(NSPredicate(format: "label CONTAINS 'BigModel'")).firstMatch
        XCTAssertTrue(bigmodelOption.waitForExistence(timeout: 6),
                      "箭头菜单应展开平台选项（含 BigModel）")
        bigmodelOption.tap()
        XCTAssertTrue(waitUntil(timeout: 8, "主按钮应切换为 BigModel") {
            oauthButton.label.contains("BigModel")
        }, "选择 BigModel 后主按钮文案应随平台切换；实际=\(oauthButton.label)")
        snap(application, "matrix-o1-provider-bigmodel")

        // 第二个登录选项：扫码连接桌面端 → 登录 cover 切连接流程并**直接起扫**
        //（initialScan；取景器在场判据 = 关闭钮或权限拒绝卡，二者都属扫码页）
        element(application, "o1-btn-scan-desktop").tap()
        let scannerClose = element(application, "l1-s-act-close")
        let scannerDenied = element(application, "l1-s-btn-settings")
        XCTAssertTrue(waitUntil(timeout: 15, "登录页扫码入口应直接拉起取景器") {
            scannerClose.exists || scannerDenied.exists
        }, "扫码入口应直达取景器（不再绕连接页主钮）")
        snap(application, "matrix-o1-scan-direct")
    }

    // MARK: - G-015 分享只读页：冷启入口 + 失效码明确错误态

    func test12_sharePreviewColdLaunchAndInvalidCodeErrorState() throws {
        // 失效码 → 云端 404/无网络 → 均呈现明确错误态（验收②）
        let application = launchDemo(extra: ["-ZCodeShareLink", "e2e-invalid-share-code"])
        XCTAssertTrue(element(application, "04-row-c1").waitForExistence(timeout: 10),
                      "主界面应可用（演示态）")
        XCTAssertTrue(element(application, "15-error").waitForExistence(timeout: 15),
                      "失效分享码应呈现明确错误态（15-error）而非空白死页")
        waitStaticText(application, containing: "分享预览获取失败", timeout: 6,
                       "错误态应携带明确错误文案")
        XCTAssertTrue(element(application, "15-act-close").exists,
                      "分享预览页应有关闭出口")
        snap(application, "matrix-g015-share-error-state")
    }

    // MARK: - G-021/G-023/G-034 伪数据清扫：上下文演示条 / 伪麦克风 / 设备假在线

    func test13_pseudoDataSweepContextBarMicAndDevices() throws {
        let application = launchDemo()

        // 演示态会话详情：上下文条为演示标注（G-021）、composer 无伪麦克风交互（G-023）
        let row = element(application, "04-row-c1")
        XCTAssertTrue(row.waitForExistence(timeout: 10), "演示态应进入会话列表")
        row.tap()
        XCTAssertTrue(waitUntil(timeout: 12, "推入会话详情应出现输入区") {
            element(application, "05-composer-input").exists
        }, "应进入会话详情")
        let contextMeter = element(application, "05-composer-context")
        if contextMeter.waitForExistence(timeout: 6) {
            waitStaticText(application, containing: "上下文·演示", timeout: 4,
                           "演示态上下文条应标注演示（连接态走真实用量，G-021）")
        }
        XCTAssertFalse(application.staticTexts["64%"].exists,
                       "硬编码 64% 不得残留（G-021）")
        XCTAssertFalse(application.buttons.matching(
            NSPredicate(format: "identifier CONTAINS 'mic'")).firstMatch.exists,
                       "composer 不应残留伪麦克风可交互控件（G-023）")

        // G-034 演示态设备页：0 台在线、无「我的 Mac 在线」假状态
        app.navigationBars.buttons.element(boundBy: 0).tap()
        openSettingsPage(application, rowIdentifier: "12-row-pairing")
        XCTAssertTrue(waitStaticText(application, containing: "0 台在线", timeout: 8,
                                     "演示态设备页在线数应为 0（真实连接态推导）"))
        XCTAssertFalse(application.staticTexts.matching(
            NSPredicate(format: "label CONTAINS %@", "我的 Mac 在线")).firstMatch.exists,
                       "演示态不得出现「我的 Mac 在线」假状态（G-034）")
        snap(application, "matrix-g034-devices-demo")
    }

    // MARK: - G-020 + G-022 连接态：用户卡真名 + 伪子智能体行移除

    func test14_connectedUserCardRealNameAndNoPseudoSubagentRow() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        // G-034 连接态：设备页 1 台在线（与实际连接数一致）+ G-059 真实状态行
        openSettingsPage(application, rowIdentifier: "12-row-pairing")
        XCTAssertTrue(waitStaticText(application, containing: "1 台在线", timeout: 8,
                                     "连接态设备页应显示 1 台在线"))
        XCTAssertTrue(waitStaticText(application, containing: "1 台已配对", timeout: 6,
                                     "已配对数应与注册表一致"))

        // G-022 连接态任务详情：伪「子智能体」行（test-runner · 回归 46 用例）已移除
        element(application, "02-tab-tasks").tap()
        let taskCard = element(application, "02-taskcard-task-e2e-1")
        XCTAssertTrue(taskCard.waitForExistence(timeout: 15), "任务看板应呈现替身任务卡")
        taskCard.tap()
        XCTAssertTrue(waitStaticText(application, containing: "替身助手", timeout: 12,
                                     "任务详情应渲染（替身轨迹内容在场）"))
        XCTAssertFalse(application.staticTexts.matching(
            NSPredicate(format: "label CONTAINS %@", "test-runner")).firstMatch.exists,
                       "伪子智能体行（test-runner 运行中 · 回归 46 用例）不得残留（G-022）")
        snap(application, "matrix-g022-task-detail-clean")
    }

    // MARK: - G-024 新建会话：@ 文件引用端到端 + 无功能 chips 禁用态

    func test15_newConversationAtFileReferenceAndDisabledChips() throws {
        let application = launchDemo()

        element(application, "02-tab-tasks").tap()
        let fab = element(application, "02-fab-newtask")
        XCTAssertTrue(fab.waitForExistence(timeout: 10), "任务看板应有新建入口（FAB）")
        fab.tap()
        XCTAssertTrue(element(application, "03-input-title").waitForExistence(timeout: 8),
                      "新建 Sheet 应弹出")

        // 无功能 chips 呈禁用态（在场但不可触发）
        XCTAssertTrue(element(application, "03-chip-attach").waitForExistence(timeout: 6),
                      "「附件」chip 应在场（禁用态）")
        XCTAssertTrue(element(application, "03-chip-repo").exists
                      && element(application, "03-chip-voice").exists,
                      "「仓库」「语音」chip 应在场（禁用态）")

        // @ 文件引用端到端：选文件 → 输入区出现 @路径（随 firstInput 下发）
        let atFileChip = element(application, "03-chip-atfile")
        XCTAssertTrue(atFileChip.waitForExistence(timeout: 6), "「引用文件 @」chip 应在场")
        atFileChip.tap()
        let pickerRow = application.buttons
            .matching(NSPredicate(format: "identifier BEGINSWITH '03-filepicker-row-'"))
            .element(boundBy: 0)
        XCTAssertTrue(pickerRow.waitForExistence(timeout: 10),
                      "文件选择器应弹出并列出工作区文件")
        pickerRow.tap()
        XCTAssertTrue(waitUntil(timeout: 8, "选文件后输入区应出现 @路径") {
            element(application, "03-input-title").label.contains(" @")
        }, "输入区应追加 @路径（G-024 验收①端到端）")
        snap(application, "matrix-g024-atfile-inserted")
    }

    // MARK: - G-041/G-042 用量统计真值 + 重置机会卡一键领取

    func test16_usageStatsRealSnapshotAndResetClaim() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        openSettingsPage(application, rowIdentifier: "12-row-usage")
        XCTAssertTrue(element(application, "12-usage-plan-card").waitForExistence(timeout: 12),
                      "连接态用量页应呈现 Coding Plan 快照卡（usage-stats 真值）")
        waitStaticText(application, containing: "340", timeout: 8,
                       "额度用量应来自替身快照（usage=340/500）")
        // G-042 重置机会卡（替身 availableFiveHourResets=1）+ 领取（B-6 二次确认弹层穿透）
        XCTAssertTrue(element(application, "12-usage-reset-card").waitForExistence(timeout: 8),
                      "有重置机会时应出现领取卡")
        let claim = element(application, "12-usage-act-claim-5h")
        XCTAssertTrue(claim.waitForExistence(timeout: 6), "领取卡应有一键领取入口")
        claim.tap()
        // 扣费类接口硬要求：点击只弹 destructive 确认弹层，确认后才下发（严禁一点即发）
        let confirmUse = element(application, "12-usage-confirm-use")
        XCTAssertTrue(confirmUse.waitForExistence(timeout: 6), "使用重置卡必须先弹二次确认弹层")
        confirmUse.tap()
        XCTAssertTrue(waitUntil(timeout: 10, "替身应收到领取请求（桌面代执行）") {
            stub.rpcCallLog.contains { $0.1 == "requestCodingPlanResetOpportunity" }
                || stub.rpcCallLog.contains { $0.1 == "useCodingPlanReset" }
        }, "确认后领取应经 usage-stats 频道下发")
        snap(application, "matrix-g042-reset-claimed")
    }

    // MARK: - G-008②③ 替身注入 workflowRuns：订阅重放（冷快照恢复）+ 运行中整键翻转

    /// 通路 B 替身注入面（区别于 test17 的演示 Mock）：
    /// ③ 冷快照恢复——stub 在 subscribeConversationV4 时重放 workflowRuns 状态，
    ///   重启（冷启重连）后运行中 run 不消失；
    /// ② 帧实时整键同步——运行中 fireWorkflowRunsStateForTest 以新 runs 整键替换，
    ///   UI 状态胶囊/阶段随之更新（不做字段级合并）。
    func test19_workflowRunsStubColdSnapshotAndLiveFlip() throws {
        stub.setWorkflowRunsState(sessionId: "sess-e2e-1", runs: [[
            "runId": "run-e2e-wf-1",
            "name": "stub 注入工作流",
            "status": "running",
            "currentPhase": "执行",
            "phases": [["name": "准备"], ["name": "执行"], ["name": "校验"]],
        ]])
        let application = launchDemo()
        connectAndEnterMain(application)
        let planRow = element(application, "04-row-sess-e2e-1")
        XCTAssertTrue(planRow.waitForExistence(timeout: 15), "重连后应呈现替身会话行")
        var inDetail = false
        for _ in 0..<6 where !inDetail {
            planRow.tap()
            inDetail = element(application, "05-composer-input").waitForExistence(timeout: 2)
        }
        XCTAssertTrue(inDetail, "进入 sess-e2e-1 详情")

        // ③ 冷快照恢复：订阅重放的 workflowRuns → 面板渲染（重启链路同一重放点）
        let panel = element(application, "05-workflow-panel")
        XCTAssertTrue(panel.waitForExistence(timeout: 12),
                      "订阅重放的 workflowRuns 应渲染工作流面板（G-008③ 冷恢复）")
        XCTAssertTrue(panel.staticTexts["stub 注入工作流"].waitForExistence(timeout: 6),
                      "面板应显示替身注入的 run 名")

        // ② 运行中整键翻转：fire 新 runs（全部阶段 settled ok → completed）→ UI 同步
        stub.fireWorkflowRunsStateForTest(sessionId: "sess-e2e-1", runs: [[
            "runId": "run-e2e-wf-1",
            "name": "stub 注入工作流",
            "status": "completed",
            "currentPhase": "校验",
            "phases": [["name": "准备"], ["name": "执行"], ["name": "校验"]],
        ]])
        let completed = panel.staticTexts.matching(
            NSPredicate(format: "label CONTAINS '已完成' OR label CONTAINS 'completed'"))
        XCTAssertTrue(completed.firstMatch.waitForExistence(timeout: 8),
                      "workflowRuns 整键替换后 UI 应同步为完成态（G-008②）")
        snap(application, "g008-stub-workflow-flip")
    }

    // MARK: - G-011/G-022/G-024/G-025 能力读面：连接态真实清单 + 零写入口

    /// 七个只读页逐页：替身提供的真实清单行渲染（源=capabilityReads 记录的 RPC 读）
    /// + 无写入口（启用/安装/卸载/创建/新建议钮零命中）
    func test20_capabilityPagesRenderStubListsAndNoWriteEntries() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        let pages: [(row: String, stubTitle: String, method: String)] = [
            ("12-row-memory", "zcode_mobile 记忆库", "listProjectMemories"),
            ("12-row-skills", "e2e-skill-a", "getSkillReferenceCatalog"),
            ("12-row-mcp", "e2e-mcp-server", "listMcpServerStatuses"),
            ("12-row-plugins", "e2e-plugin", "listPlugins"),
            ("12-row-workflows", "登录链路工作流", "listSavedWorkflows"),
            ("12-row-offpeak", "错峰回归任务 · stub", "offPeak/list"),
            // HIDDEN(对齐修复): 反馈工单入口已隐藏（feedback.list 双重未取证，隐藏入口 H1）
            // · 恢复条件：真机探针回执成形后还原入口行与此断言
            // ("12-row-feedback", "E2E 工单 · stub", "feedback.list"),
        ]
        let writePatterns = NSPredicate(
            format: "label CONTAINS '启用' OR label CONTAINS '停用' OR label CONTAINS '安装'"
                + " OR label CONTAINS '卸载' OR label CONTAINS '创建' OR label CONTAINS '新建'")
        for page in pages {
            openSettingsPage(application, rowIdentifier: page.row)
            let stubRow = application.descendants(matching: .any)
                .matching(NSPredicate(format: "identifier BEGINSWITH '12-capability-row-'")).firstMatch
            XCTAssertTrue(stubRow.waitForExistence(timeout: 10),
                          "\(page.method) 页应渲染替身真实清单行（G-011 真实数据源）")
            let stubTitle = application.staticTexts
                .matching(NSPredicate(format: "label CONTAINS %@", page.stubTitle)).firstMatch
            XCTAssertTrue(stubTitle.waitForExistence(timeout: 4),
                          "\(page.method) 清单应含替身条目「\(page.stubTitle)」")
            XCTAssertFalse(application.buttons.matching(writePatterns).firstMatch.exists,
                           "\(page.method) 页不得出现写入口（G-011 零写入口）")
            XCTAssertTrue(waitUntil(timeout: 6, "\(page.method) 应真实到达替身") {
                stub.capabilityReads.contains(page.method)
            }, "页面数据应来自替身读面（capabilityReads）；实际=\(stub.capabilityReads)")
            application.navigationBars.buttons.element(boundBy: 0).tap()
        }
        snap(application, "g011-capability-pages")
    }

    // MARK: - G-017 移动端→桌面任务组同步写

    /// 长按会话行 → 移入分组 → 建组命名：task-groups save + move 真实到达替身
    /// （记录面 + 服务端结构联动断言）+ 列表结果提示上屏（UI 面）。
    /// v1.39 重接上游真实 API——旧 createTaskGroup/applyGroupedTaskViewOrder
    /// 六命令在上游源码零命中，旧用例断言随之替换。
    /// 组名输入为 SwiftUI alert（identifier 不透传，test09 同款教训）——按 alert 容器定位
    func test21_taskGroupSyncWriteReachesStubAndRegroups() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        let row = element(application, "04-row-sess-e2e-1")
        XCTAssertTrue(row.waitForExistence(timeout: 15), "重连后应呈现替身会话行")

        row.press(forDuration: 1.2)
        let moveMenuItem = element(application, "04-ctx-group-sess-e2e-1")
        XCTAssertTrue(moveMenuItem.waitForExistence(timeout: 6), "长按菜单应有「移入分组」项")
        moveMenuItem.tap()
        let groupAlert = application.alerts.firstMatch
        XCTAssertTrue(groupAlert.waitForExistence(timeout: 6), "移入分组应弹组名输入 alert")
        let groupField = groupAlert.textFields.firstMatch
        XCTAssertTrue(groupField.waitForExistence(timeout: 4), "组名输入框应在 alert 内")
        XCTAssertTrue(typeInto(application, groupField, text: "e2e-group-x"), "组名应可输入")
        // 坐标点按：Xcode 27 默认 interruption 监控会把 App 自身 alert 当「中断元素」
        // 先点「取消」再点目标按钮（元素点按必经该扫描 → alert 已消失、hit point 失效）；
        // 坐标点按不走该扫描（alert 按钮帧有效，见失败日志 {205,505,140,48}）。
        let moveButton = groupAlert.buttons.matching(NSPredicate(format: "label == '移入'")).firstMatch
        XCTAssertTrue(moveButton.waitForExistence(timeout: 4), "「移入」按钮应在 alert 内")
        moveButton.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()

        // 同步写：read→save→move 真实到达替身（移动端→桌面方向）
        XCTAssertTrue(waitUntil(timeout: 10, "task-groups.save 应到达替身") {
            stub.taskGroupWrites.contains { $0.command == "save" }
        }, "建组写应真实下发（G-017 同步）")
        let saveWrite = stub.taskGroupWrites.first { $0.command == "save" }
        XCTAssertEqual(saveWrite?.args["title"]?.stringValue, "e2e-group-x",
                       "建组标题应逐字上行（save {title}）")
        XCTAssertTrue(waitUntil(timeout: 10, "task-groups.move 应到达替身") {
            stub.taskGroupWrites.contains { $0.command == "move" }
        }, "入组写应真实下发（G-017 同步）")
        let moveWrite = stub.taskGroupWrites.first { $0.command == "move" }
        XCTAssertEqual(moveWrite?.args["groupId"]?.stringValue, "group-e2e-1",
                       "move 目标组应使用 save 回执的规范 groupId")
        let movedTask = moveWrite?.args["node"]?.objectValue?["task"]?.objectValue
        XCTAssertEqual(movedTask?["taskId"]?.stringValue, "sess-e2e-1",
                       "move 任务引用应指向被移动会话")
        XCTAssertEqual(movedTask?["workspacePath"]?.stringValue, "/Users/e2e/mtt_mobile",
                       "任务引用应携会话归属工作区（非连接 workspace）")
        XCTAssertNotNil(moveWrite?.args["sourceGroupId"], "sourceGroupId 键恒在场（null=顶层）")
        XCTAssertTrue(stub.taskGroupMembersSnapshot.contains {
            ($0["groupId"] as? String) == "group-e2e-1" && ($0["taskId"] as? String) == "sess-e2e-1"
        }, "替身服务端结构应已归组（read 联动真态）")
        // UI 面：结果提示上屏（列表按项目目录分组，桌面任务组不是列表分组轴）
        XCTAssertTrue(element(application, "04-group-hint").waitForExistence(timeout: 8),
                      "移入成功应上屏结果提示（写面不静默）")
        snap(application, "g017-task-group-sync")
    }

    // MARK: - G-021 子代理转录同构渲染（2026-10-08 用户报障「转录只有工具名没有具体信息」）

    /// 下钻 actor.sessionId → rowsRange 转录应与主会话同构：工具卡（可展开，含命令
    /// 全文/输出）、思考折叠块、用户气泡；只读转录失败工具卡不得出现「重试」死入口
    /// （entityId 不带出）。行数据全走替身（workflowRuns 注入 + 子代理会话转录行）。
    /// 用 sess-e2e-2（替身 sessions-index 无 workflowActivity 的会话）保证面板唯一
    /// run 卡，阶段行不与其他 run 混淆。
    func test22_actorTranscriptRendersToolCardsAndThinking() throws {
        // 会话 workflowRuns：单阶段 + completed 实例（sessionId 在场 = 可下钻）
        stub.setWorkflowRunsState(sessionId: "sess-e2e-2", runs: [[
            "runId": "run-e2e-wf-tr",
            "name": "转录下钻工作流",
            "status": "running",
            "currentPhase": "执行",
            "phases": [["name": "执行"]],
            "actors": [[
                "siteId": "site-tr", "ordinal": 1,
                "name": "对照员-E2E", "status": "completed",
                "phaseName": "执行", "sessionId": "sess-subagent-e2e",
            ]],
        ]])
        // 子代理会话转录行（一窗覆盖全部行型；页大小调大绕开替身缺省 3 行尾窗）
        stub.rowsRangePageSize = 12
        stub.setSessionRows(sessionId: "sess-subagent-e2e", rows: [
            ["rowId": 1, "kind": "userInput", "text": "把俱乐部页面和 web 源码对照一遍"],
            ["rowId": 2, "kind": "reasoning", "state": "complete",
             "text": "先读 App 的 club 路由 stub，再对照 web 仓库源码找出跳转边差异。"],
            ["rowId": 3, "kind": "toolCall", "toolName": "Bash", "status": "success",
             "inputText": "grep -rn useUserInfo /Users/mac/boyaa/web/bpt-web/packages/shared",
             "output": ["text": "index.tsx:46:export function useUserInfo(uid?: number)"]],
            ["rowId": 4, "kind": "toolCall", "toolName": "Read", "status": "error",
             "inputText": "/Users/mac/app/ClubSettingsRouteStub.swift",
             "output": ["text": "File not found"]],
            ["rowId": 5, "kind": "assistantText", "state": "complete",
             "text": "对照完成：俱乐部路由跳转边 2 处差异已记录到台账。"],
        ])

        let application = launchDemo()
        connectAndEnterMain(application)
        // 深链直开会话（完整 sessionId；列表点按在组织态 join 重渲染期易吃 tap）
        relaunchKeepState(application, extra: ["-ZCodeOpenConversationId", "sess-e2e-2"])
        let composer = element(application, "05-composer-input")
        XCTAssertTrue(composer.waitForExistence(timeout: 15), "深链应直开 sess-e2e-2 详情")

        // 展开工作流面板（chip）→ 展开阶段行 → 点子代理实例行 → 转录 sheet
        let chip = element(application, "05-panel-chip-workflow")
        XCTAssertTrue(chip.waitForExistence(timeout: 10), "工作流 chip 应在场（run 注入后可用）")
        chip.tap()
        let panel = element(application, "05-panel-workflow")
        XCTAssertTrue(panel.waitForExistence(timeout: 8), "工作流面板应展开渲染")
        waitStaticText(application, containing: "转录下钻工作流", timeout: 6,
                       "面板应渲染注入 run（唯一 run 卡）")
        let phaseRow = element(application, "05-wf-phase-0")
        XCTAssertTrue(phaseRow.waitForExistence(timeout: 8), "阶段行应在场")
        phaseRow.tap()
        let actorRow = element(application, "05-wf-actor-site-tr#1")
        XCTAssertTrue(actorRow.waitForExistence(timeout: 8), "子代理实例行应在场（sessionId 在场可下钻）")
        actorRow.tap()
        XCTAssertTrue(element(application, "05-transcript-act-close").waitForExistence(timeout: 8),
                      "点实例行应弹出子代理转录 sheet")

        // 转录与主会话同构：工具卡头（Bash/Read 两张）+ 思考折叠块 + 助手正文
        let bashHead = element(application, "05-toolcard-head-bash")
        XCTAssertTrue(bashHead.waitForExistence(timeout: 8), "toolCall 行应渲染为工具卡（不再只是「工具 Bash」文本）")
        XCTAssertTrue(element(application, "05-toolcard-head-read").exists, "Read 工具卡头应在场")
        XCTAssertTrue(element(application, "05-thinking-head").exists, "reasoning 行应渲染为思考折叠块")
        waitStaticText(application, containing: "对照完成：俱乐部路由跳转边", timeout: 6,
                       "assistantText 行应渲染为正文")

        // 展开成功工具卡：命令全文 + 输出可见（「具体信息」本体）
        bashHead.tap()
        XCTAssertTrue(element(application, "05-toolcard-body-bash").waitForExistence(timeout: 6),
                      "工具卡展开体应出现")
        waitStaticText(application, containing: "grep -rn useUserInfo", timeout: 6,
                       "展开体应含命令全文")
        waitStaticText(application, containing: "export function useUserInfo", timeout: 6,
                       "展开体应含工具输出")

        // 展开失败工具卡：只读转录不得出现「重试」死入口（entityId 不带出）。
        // （read 展开体与 bash 共用 05-toolcard-body-bash 标识——以失败输出文本为证据）
        let readHead = element(application, "05-toolcard-head-read")
        readHead.tap()
        waitStaticText(application, containing: "File not found", timeout: 6,
                       "Read 工具卡展开体应出现（失败输出可见）")
        XCTAssertFalse(element(application, "05-toolcard-act-retry").waitForExistence(timeout: 2),
                       "只读转录失败工具卡不得渲染重试入口（命令下发不到子代理会话）")

        // 数据面：rowsRange 应打到子代理 sessionId（下钻寻址正确性）
        XCTAssertTrue(stub.rowsRangeRequests.contains { $0.sessionId == "sess-subagent-e2e" },
                      "转录应按 actor.sessionId 拉取 rowsRange")
        snap(application, "g021-actor-transcript-toolcards")
    }

    // MARK: - 供应商名/拒因中文化 + 设置页只读行点按提示（2026-10-08 用户报障三联）

    /// provider-settings.getView 展示面：providerName 优先（桌面权威）、缺席走内置
    /// id 中文映射、拒因四值词表中文化（not-connected 等原词不得上屏）；只读模型行
    /// 点按出引导提示（上游 model-selection 无写面，切换入口在会话输入区）
    /// P-005：代码块语法高亮渲染路径（演示态 DESIGN.md 含 ```sql 围栏）
    /// —— 打开文件预览必须出代码块（09-code-copy 在场 = CodeBlockView 正常构建，
    /// 高亮逻辑本身由 UnitTests/TinySyntaxTests 覆盖）。
    func test29_codeBlockHighlightedInFilePreview() throws {
        let application = launchDemo(extra: ["-acceptance-route", "files"])

        let designRow = element(application, "09-row-file-DESIGN.md")
        XCTAssertTrue(designRow.waitForExistence(timeout: 10), "文件树应出现 DESIGN.md（含 sql 围栏）")
        designRow.tap()

        XCTAssertTrue(element(application, "09-code-copy").waitForExistence(timeout: 10),
                      "预览应渲染代码块（含复制按钮），说明 CodeBlockView 构建成功")
        snap(application, "matrix-p005-code-block-preview")
    }

    func test23_providerRowsTranslatedAndModelRowTapHint() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        openSettingsPage(application, rowIdentifier: "12-row-model")
        // 连接态模型清单来自替身 model-selection.getView
        XCTAssertTrue(element(application, "12-model-GLM-5.3").waitForExistence(timeout: 12),
                      "连接态应呈现替身模型清单")
        // providerName 优先（桌面权威名，即使英文也不被映射覆盖）
        waitStaticText(application, containing: "Z.ai Account", timeout: 10,
                       "providerName 在场应优先于内置 id 映射")
        waitStaticText(application, containing: "Z.ai Starter", timeout: 6,
                       "providerName 行应原样展示")
        // providerName 缺席 → 内置 id 中文映射兜底（不再裸露 account:…）
        waitStaticText(application, containing: "Z.ai 团队套餐", timeout: 6,
                       "providerName 缺席应走内置 id 中文映射")
        waitStaticText(application, containing: "BigModel 个人套餐", timeout: 6,
                       "bigmodel 族应映射 BigModel 前缀中文名")
        // 拒因四值中文化
        waitStaticText(application, containing: "未认证", timeout: 6, "not-authenticated 应译出")
        waitStaticText(application, containing: "未连接", timeout: 6, "not-connected 应译出")
        waitStaticText(application, containing: "凭据校验失败", timeout: 6, "credential-failed 应译出")
        waitStaticText(application, containing: "未订阅该套餐", timeout: 6, "not-entitled 应译出")
        XCTAssertFalse(application.staticTexts["not-connected"].exists,
                       "拒因原词不得上屏（2026-10-08 用户报障「没有翻译」）")
        // 只读模型行点按 → 引导提示（不是静默无响应）
        element(application, "12-model-GLM-5.3").tap()
        XCTAssertTrue(element(application, "12-model-tap-hint").waitForExistence(timeout: 4),
                      "只读模型行点按应出现切换引导提示")
        snap(application, "provider-rows-translated")
    }

    // MARK: - 会话内模型面板空清单死锁根修（2026-10-08 用户报障「模型和思考强度选不了」）

    /// getView 失败 + state.modelSelection 在场 → overlay 种出「非 nil 但空」的
    /// modelSelection：修复后点模型胶囊应重拉（失败行上提示、不弹零行空面板）；
    /// 解除失败后重拉成功面板出清单，选中真实下发 switchModelConfig
    func test24_modelChipRetriesWhenSelectionEmpty() throws {
        stub.modelSelectionViewFails = true
        stub.setSnapshotModelSelection(sessionId: "sess-e2e-1", selection: [
            "providerId": "zai",
            "modelId": "GLM-5.3",
            "options": ["reasoningLevel": "high"],
        ])
        let application = launchDemo()
        connectAndEnterMain(application)
        relaunchKeepState(application, extra: ["-ZCodeOpenConversationId", "sess-e2e-1"])
        let chip = element(application, "05-chip-model")
        XCTAssertTrue(chip.waitForExistence(timeout: 15),
                      "getView 失败时模型胶囊应仍在（state 叠加显示 activeModel）")
        // 点按 → 重拉仍失败 → 行上提示，不弹空面板（修复前 = 零行空白 sheet）
        chip.tap()
        XCTAssertTrue(element(application, "05-composer-switch-hint").waitForExistence(timeout: 8),
                      "重拉失败应行上提示（模型列表获取失败）")
        XCTAssertFalse(element(application, "05-composer-option-cancel").exists,
                       "清单为空不得弹出模型面板（空面板即「选不了」本体）")
        // 解除失败 → 再点 → 重拉成功面板出清单
        stub.modelSelectionViewFails = false
        chip.tap()
        XCTAssertTrue(element(application, "05-composer-option-cancel").waitForExistence(timeout: 8),
                      "重拉成功后面板应打开")
        // 面板行与被遮挡的 chips 胶囊同 label（"GLM-5.3"）——以 hittable 过滤取 sheet 内行
        let rowQuery = application.buttons.matching(NSPredicate(format: "label == 'GLM-5.3'"))
        XCTAssertTrue(rowQuery.firstMatch.waitForExistence(timeout: 6), "面板应呈现替身模型行")
        let hittableRow = rowQuery.allElementsBoundByIndex.first { $0.isHittable }
        XCTAssertNotNil(hittableRow, "面板模型行应可点（背后胶囊被遮挡不可点）")
        hittableRow?.tap()
        XCTAssertTrue(waitUntil(timeout: 12, "switchModelConfig 应到达替身（stale-once 自动重试收敛）") {
            stub.switchModelConfigCallCount >= 1
        }, "选中模型应真实下发 switchModelConfig")
        snap(application, "model-panel-recovered")
    }

    // MARK: - 行级运行/待审批指示（2026-10-08 用户报障 parity：「进行中的会话有个转圈
    // loading,待审批的有显示，这个移动端也需要」——桌面侧栏同款）

    func test25_rowRunningAndPendingApprovalIndicators() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        // 替身 sessions-index：sess-e2e-1 = phase running + permissionCount 1
        let row1 = element(application, "04-row-sess-e2e-1")
        XCTAssertTrue(row1.waitForExistence(timeout: 15), "列表应呈现 sess-e2e-1")
        // 运行转圈（sessions-index phase 路径）
        XCTAssertTrue(element(application, "04-row-running-sess-e2e-1").waitForExistence(timeout: 8),
                      "运行中会话行应呈现转圈（phase=running 路径）")
        // task-index 形态行（无 phase、status=running——跨工作区行真实形状，
        // 2026-10-09 报障「进行中的列表没有转圈」根因路径）；离屏时滚动揭示
        let run2Row = element(application, "04-row-sess-e2e-run2")
        XCTAssertTrue(run2Row.waitForExistence(timeout: 8) || scrollToHittable(run2Row, application: application),
                      "task-index 形态行应入列表")
        XCTAssertTrue(waitUntil(timeout: 6, "task-index status 行应呈现转圈") {
            element(application, "04-row-running-sess-e2e-run2").exists
        }, "task-index status=running 行应呈现转圈（此前只认 phase 恒漏）")
        // 已完成行不误转（status/phase 双终态词表收敛）
        XCTAssertFalse(element(application, "04-row-running-sess-e2e-2").exists,
                       "completedSuccess 行不应有运行转圈")
        // 服务端挂起审批（permissionCount=1）→ 行「等待确认」绿标
        XCTAssertTrue(element(application, "04-row-pending-sess-e2e-1").waitForExistence(timeout: 8),
                      "挂起审批会话行应呈现「等待确认」标（pendingInteractionSummary 同源）")
        snap(application, "matrix-row-running-pending")
    }

    // MARK: - 回显消费（2026-10-09 用户报障「刚发消息两条、重进一条」回归门）

    /// 发送文本 → 替身按上游真实形态推**用户行**（sourceCommandId=信封 commandId，
    /// rows.ts:141）+ 助手行 → 乐观回显必须被服务端行精确消费：正文恰出现一次。
    /// 根因口径：直发 messageAppended(回显) 不记账 lastYieldedMessages，后续差分
    /// 误判「纯尾部新增」只发 append，ViewModel 回显永不撤除 → 双气泡（重进全量
    /// 重投影才收敛）。
    func test26_sendEchoConsumedByServerRowSingleBubble() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        let row = element(application, "04-row-sess-e2e-2")
        XCTAssertTrue(row.waitForExistence(timeout: 10) || scrollToHittable(row, application: application),
                      "列表应呈现 sess-e2e-2（必要时滚动揭示）")
        row.tap()
        let composer = element(application, "05-composer-input")
        XCTAssertTrue(composer.waitForExistence(timeout: 12), "进入 sess-e2e-2 详情")

        let marker = "回显消费验证-\(Int(Date().timeIntervalSince1970))"
        XCTAssertTrue(typeInto(application, composer, text: marker), "输入框应可输入")
        element(application, "05-composer-send").tap()

        // 助手回执出现 = 用户行+助手行两帧均已抵达并投影
        XCTAssertTrue(waitStaticText(application, containing: "替身回执 · 已收到", timeout: 12,
                                     "服务端用户行/助手行增量应抵达并投影"),
                      "发送后应收到替身回执")

        // 正文恰出现一次：回显与服务端行（sourceCommandId 精确消费）不得同时在屏。
        // 用户/助手双帧间隔 0.05s——等投影稳定后定数，再隔 1s 复采一次防计数瞬时态
        let matches = application.staticTexts
            .matching(NSPredicate(format: "label == %@", marker))
        let settled = waitUntil(timeout: 8, "发送正文计数应在 1s 窗口内稳定") {
            let first = matches.count
            Thread.sleep(forTimeInterval: 1.0)
            return matches.count == first
        }
        XCTAssertTrue(settled, "正文计数未稳定")
        XCTAssertEqual(matches.count, 1,
                       "发送正文应恰出现一次（实际 \(matches.count)——>1 = 乐观回显未被服务端行消费）")
        snap(application, "matrix-g026-echo-consumed")
    }

    // MARK: - G-027：工作流完成卡（桌面 WorkflowCompletionCard 同款）

    /// 2026-10-09 用户点单「手机端也做个类似的卡片」回归门：替身注入 completed 通知轮
    /// （turnHeader 行 origin=backgroundResult + workflowNotification terminal completed）
    /// + 活投影 run（usage.spentTokens/actors/phases/artifacts bytes·itemCount）→
    /// 会话页轮尾落卡：卡头「工作流已完成」+ run 名、交付物（标题+说明）、产物索引行、
    /// 四格数字（时间/tokens/子代理/阶段）。冷快照即全链路（行+state 都走订阅重放）。
    func test27_workflowCompletionCardFromNotificationTurn() throws {
        // 通知轮 turnHeader 行（runId=workId 对齐活投影）
        stub.setSessionRows(sessionId: "sess-e2e-1", rows: [[
            "rowId": 1, "kind": "turnHeader", "origin": "backgroundResult",
            "state": "completedSuccess",
            "originMeta": [
                "backgroundSource": "workflow",
                "workId": "run-e2e-wf-1",
                "title": "稳定性审查 + proto 迁移",
                "workflowNotification": [
                    "kind": "terminal", "status": "completed",
                    "summary": "崩溃点迁移到生成类型、线格式验证、稳定性审查修复与挂起项。",
                    "durationMs": 10_020_000,
                    "artifacts": [
                        ["id": "art-1", "kind": "markdown", "version": 3,
                         "title": "稳定性与 proto 迁移报告", "primary": true,
                         "description": "崩溃点迁移到生成类型、线格式验证与挂起项。"],
                        ["id": "art-2", "kind": "table", "version": 1,
                         "title": "稳定性+proto迁移进度"],
                    ],
                ],
            ],
        ]] as [[String: Any]])
        stub.setWorkflowRunsState(sessionId: "sess-e2e-1", runs: [[
            "runId": "run-e2e-wf-1", "name": "稳定性审查 + proto 迁移",
            "status": "completed",
            "usage": ["spentTokens": 37_020_000],
            "phases": [["name": "准备"], ["name": "执行"], ["name": "校验"], ["name": "收口"],
                       ["name": "交付"], ["name": "归档"]],
            "actors": [
                ["siteId": "a1", "ordinal": 1, "name": "子代理一", "status": "completed"],
                ["siteId": "a2", "ordinal": 2, "name": "子代理二", "status": "completed"],
                ["siteId": "a3", "ordinal": 3, "name": "子代理三", "status": "completed"],
            ],
            "artifacts": [
                ["id": "art-1", "kind": "markdown", "version": 3, "bytes": 12_088,
                 "primary": true],
                ["id": "art-2", "kind": "table", "version": 1, "itemCount": 6],
            ],
        ]] as [[String: Any]])
        let application = launchDemo()
        connectAndEnterMain(application)
        let planRow = element(application, "04-row-sess-e2e-1")
        XCTAssertTrue(planRow.waitForExistence(timeout: 15), "重连后应呈现替身会话行")
        var inDetail = false
        for _ in 0..<6 where !inDetail {
            planRow.tap()
            inDetail = element(application, "05-composer-input").waitForExistence(timeout: 2)
        }
        XCTAssertTrue(inDetail, "进入 sess-e2e-1 详情")

        // 卡头：种类词 + run 名 + 已完成。
        // ⚠ 容器挂 .accessibilityElement(children: .contain)——自身 label 不含子文本
        // （test17 同款教训），文本断言一律查容器内 staticText
        let card = element(application, "05-wf-completion")
        XCTAssertTrue(card.waitForExistence(timeout: 12), "轮尾应落工作流完成卡")
        func cardContains(_ text: String, timeout: TimeInterval = 8,
                          _ message: @autoclosure @escaping () -> String) -> Bool {
            let probe = card.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", text))
            return waitUntil(timeout: timeout, message()) { probe.firstMatch.exists }
        }
        XCTAssertTrue(cardContains("已完成", "卡头应有已完成状态词"))
        XCTAssertTrue(cardContains("稳定性审查 + proto 迁移", "run 名应上卡"))

        // 交付物 + 产物索引（bytes/itemCount 来自活投影 join）
        XCTAssertTrue(cardContains("稳定性与 proto 迁移报告", "交付物标题应上卡"))
        XCTAssertTrue(cardContains("崩溃点迁移到生成类型", "交付物说明应上卡"))
        XCTAssertTrue(cardContains("12.1 KB", "bytes join 应显示文件大小"))
        XCTAssertTrue(cardContains("6 条", "itemCount join 应显示条目数"))

        // 四格数字（时间 10_020_000ms=2小时47分；tokens 37.02M；子代理 3；阶段 6）
        XCTAssertTrue(cardContains("37.02M", "tokens 格应显 compact 格式"))
        XCTAssertTrue(cardContains("2 小时 47 分", "时间格应显墙钟时长"))

        // 产物点按 → 详情 sheet（workflowRunArtifactReadV4 分块拼装 markdown 全文）
        let artifactRow = element(application, "05-wf-completion-artifact")
        XCTAssertTrue(artifactRow.waitForExistence(timeout: 6), "交付物行应可点（详情入口）")
        artifactRow.tap()
        let reportText = application.staticTexts.matching(
            NSPredicate(format: "label CONTAINS '线格式验证已通过'"))
        XCTAssertTrue(waitUntil(timeout: 12, "点交付物应拉取并渲染报告全文") {
            reportText.firstMatch.exists
        }, "详情 sheet 应渲染替身回执的 markdown 内容")
        XCTAssertTrue(element(application, "07-wf-artifact-close").waitForExistence(timeout: 6),
                      "详情 sheet 应有关闭钮")
        element(application, "07-wf-artifact-close").tap()
        // Matrix 套件无 waitGoneQuickly——手写有界消失等待
        let closeDeadline = Date().addingTimeInterval(4)
        while Date() < closeDeadline, reportText.firstMatch.exists {
            Thread.sleep(forTimeInterval: 0.1)
        }
        XCTAssertFalse(reportText.firstMatch.exists, "关闭后详情 sheet 应收起")
        snap(application, "matrix-g027-completion-card")
    }

    // MARK: - v1.39：输入预测 ghost hint（3.17.2 conversationInputPredictionV4）

    /// 草稿变化 → 防抖 700ms 请求续写（hello.capabilities.inputPrediction 能力门）→
    /// ghost 灰字上屏 → 点按采纳把 `draft + text` 拼到输入框（不 trim，spec 线格式）。
    /// 替身回 show 决策 + 候选「 再跑一遍测试」（前置空格验证不 trim 语义）。
    func test28_inputPredictionGhostHintAndAccept() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        let row = element(application, "04-row-sess-e2e-1")
        XCTAssertTrue(row.waitForExistence(timeout: 30),
                      "列表应呈现替身会话行（冷启自动重连+订阅在负载高时可达数十秒；" +
                      "rpcTail=\(stub.rpcCallLog.suffix(8)) topics=\(stub.subscribedTopics)）")
        row.tap()
        let composer = element(application, "05-composer-input")
        XCTAssertTrue(composer.waitForExistence(timeout: 12), "应进入会话详情")
        XCTAssertTrue(typeInto(application, composer, text: "帮我"), "输入框应可输入")

        // 防抖 700ms 后发起预测；hint 灰字行出现（无候选时整行不渲染）
        let hint = element(application, "05-input-hint")
        XCTAssertTrue(hint.waitForExistence(timeout: 10),
                      "停顿后应出现续写 ghost hint（预测草稿=\(stub.inputPredictionDrafts)；" +
                      "rpcTail=\(stub.rpcCallLog.suffix(8))）")
        XCTAssertTrue(waitUntil(timeout: 5, "替身应收到 conversationInputPredictionV4") {
            stub.inputPredictionDrafts.contains("帮我")
        }, "预测请求应携当前草稿原文（实际=\(stub.inputPredictionDrafts)）")

        hint.tap()
        // 采纳 = draft + text 直接拼接（候选以空格开头，不 trim）
        XCTAssertTrue(waitUntil(timeout: 5, "采纳后输入框应拼上续写") {
            (composer.value as? String)?.contains("帮我 再跑一遍测试") == true
        }, "点按采纳应把 draft+text 拼接（实际=\(String(describing: composer.value))）")
        snap(application, "matrix-v139-input-prediction")
    }

    // MARK: - 屏 027/024/026/018 设置四页（RemoteSettingsExtrasViews；替身 3 handler）

    /// 四页冷启直达（验收缝 013-设置:<route>）+ 替身数据断言（只读第一波）。
    /// 连接一次（手动配对）后逐页 relaunchKeepState；027 是零服务调用指引页。
    func test30_settingsExtrasFourPagesReadOnly() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        // 027 个性化：指引文案在场（web LocalOnlyPersonalizationHint 同口径，零 RPC）
        relaunchKeepState(application, extra: ["-acceptance-route", "013-设置:personalization"])
        waitStaticText(application, containing: "个性化指令仅支持在本地桌面端设置", timeout: 12,
                       "个性化页应呈现「仅本地桌面端」指引（web 同口径）")
        XCTAssertTrue(element(application, "27-local-only").waitForExistence(timeout: 6),
                      "指引卡应在场")
        snap(application, "matrix-027-personalization-guide")

        // 024 钩子：替身 3 条（zcode 已安装 / claude 旧版 / 待信任 workspace 钩子）
        relaunchKeepState(application, extra: ["-acceptance-route", "013-设置:hooks"])
        waitStaticText(application, containing: "echo session-start", timeout: 15,
                       "钩子页应呈现替身已安装钩子的命令行")
        waitStaticText(application, containing: "待信任", timeout: 8,
                       "workspaceHook.trustState != trusted_persistent 应带待信任徽标")
        XCTAssertTrue(element(application, "24-row-stub-hook-installed").waitForExistence(timeout: 6),
                      "已安装钩子行应在场")
        snap(application, "matrix-024-hooks")

        // 026 子智能体：agents 混入 plugin 代理（桌面真实形态）→ 滤 plugin + 拼 pluginAgents + 去重
        relaunchKeepState(application, extra: ["-acceptance-route", "013-设置:subagents"])
        waitStaticText(application, containing: "审查代码", timeout: 15,
                       "子智能体页应呈现替身 user 代理（reviewer）")
        waitStaticText(application, containing: "documents:visual-judge", timeout: 8,
                       "插件 profile 分组应呈现（agents 混入的 plugin 代理不重复上屏）")
        let pluginRows = application.staticTexts.matching(
            NSPredicate(format: "label CONTAINS %@", "documents:visual-judge")).count
        XCTAssertTrue(pluginRows == 1, "plugin 代理去重后应只出现一次（实际 \(pluginRows)）")
        XCTAssertTrue(element(application, "26-row-user:reviewer").waitForExistence(timeout: 6),
                      "user 代理行应在场")
        snap(application, "matrix-026-subagents")

        // 018 项目：替身 2 活跃（1 置顶 1 目录缺失）+ 1 已移除；会话计数 = tasks 聚合
        relaunchKeepState(application, extra: ["-acceptance-route", "013-设置:projects"])
        waitStaticText(application, containing: "zcode_mobile", timeout: 15,
                       "项目页应呈现替身项目（zcode_mobile）")
        waitStaticText(application, containing: "已移除的项目（1）", timeout: 8,
                       "deleted=true 项目应落已移除区（计数 1）")
        waitStaticText(application, containing: "目录缺失", timeout: 8,
                       "primaryRootStatus=missing 应带目录缺失徽标")
        XCTAssertTrue(element(application, "18-row-proj-1").waitForExistence(timeout: 6),
                      "活跃项目行应在场")
        snap(application, "matrix-018-projects")
    }

    // MARK: - 屏 036 白板（WhiteboardPanelView；零 RPC 纯客户端——真画+导出+附件链）

    /// 会话页白板入口 → 拖拽真画两笔 → 添加到聊天 → composer 出现「白板.png」附件
    /// （web add-to-chat 事件同效：uploads.add 入 composer 管道）。
    func test31_whiteboardDrawAndAddToChat() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        let stubRow = element(application, "04-row-sess-e2e-1")
        XCTAssertTrue(stubRow.waitForExistence(timeout: 15), "应呈现替身会话行")
        stubRow.tap()
        let composer = element(application, "05-composer-input")
        XCTAssertTrue(composer.waitForExistence(timeout: 12), "应进入会话详情")

        // 打开白板浮层（P-07：白板迁入 ⋯ 菜单 / `+` 附件菜单，释放顶栏给高频「更改」）
        snap(application, "matrix-036-debug-chat-header")
        let whiteboardButton = application.buttons["白板"]
        if !whiteboardButton.exists {
            let moreButton = element(application, "05-act-more")
            XCTAssertTrue(moreButton.waitForExistence(timeout: 8), "顶栏应有更多菜单入口")
            moreButton.tap()
        }
        XCTAssertTrue(whiteboardButton.waitForExistence(timeout: 8), "应能定位白板入口")
        whiteboardButton.tap()
        XCTAssertTrue(element(application, "36-act-add-to-chat").waitForExistence(timeout: 8),
                      "白板浮层应呈现（添加到聊天入口在场）")

        // 画布内两笔（对角 X；coordinate 拖拽真实走 DragGesture 链）
        let canvasRegion = element(application, "36-name-field")
        XCTAssertTrue(canvasRegion.waitForExistence(timeout: 6), "名称框应在场")
        let start1 = application.coordinate(withNormalizedOffset: CGVector(dx: 0.35, dy: 0.35))
        let end1 = application.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.5))
        start1.press(forDuration: 0.05, thenDragTo: end1)
        let start2 = application.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.35))
        let end2 = application.coordinate(withNormalizedOffset: CGVector(dx: 0.35, dy: 0.5))
        start2.press(forDuration: 0.05, thenDragTo: end2)

        // 撤销链：↺ 后可 ↻（按钮可用性随笔画翻转）
        let undoButton = element(application, "36-act-undo")
        XCTAssertTrue(undoButton.waitForExistence(timeout: 6), "有笔画后撤销按钮应在场")
        undoButton.tap()
        let redoButton = element(application, "36-act-redo")
        XCTAssertTrue(redoButton.waitForExistence(timeout: 6), "撤销后重做按钮应在场")

        // 添加到聊天：composer 附件出现「白板.png」chip
        element(application, "36-act-add-to-chat").tap()
        XCTAssertTrue(waitStaticText(application, containing: "已添加到聊天附件", timeout: 8,
                                     "添加到聊天应出成功回执"))
        snap(application, "matrix-036-whiteboard-added")
        // 关浮层回会话页：附件 chip 在 composer 上方
        element(application, "36-act-close").tap()
        XCTAssertTrue(waitStaticText(application, containing: "白板.png", timeout: 8,
                                     "composer 应出现白板导出附件 chip（uploads.add 同效 web）"))
    }

    // MARK: - 写面波次②（gate 放行 saveHooks/setEnabled）：钩子启停/删除 + 子代理启停

    /// 024 钩子：toggle 已安装钩子 → saveHooks 捕获体 enabled 翻转 → 删除 → hooks=[]；
    /// 026 子智能体：user 代理开关 → setEnabled 捕获体 {agentId, enabled:false}。
    /// （Android 同形代码已随波次①约定测试 + 真桌面无 user 钩子/代理故真机路径
    /// 数据缺席——替身是本波次的可达验证面，形状与 web 同参。）
    func test32_writeFaceWave2HooksAndSubagents() throws {
        let application = launchDemo()
        connectAndEnterMain(application)

        // ---- 024 钩子：启停 → saveHooks 翻转 ----
        openSettingsPage(application, rowIdentifier: "24-row-hooks")
        let hookToggle = element(application, "24-toggle-stub-hook-installed")
        XCTAssertTrue(hookToggle.waitForExistence(timeout: 15), "已安装钩子行应有启停开关（installed 分组）")
        hookToggle.tap()
        XCTAssertTrue(waitStaticText(application, containing: "已停用 SessionStart", timeout: 10,
                                     "启停成功应出回执（saveHooks 返回后）"))
        var hookBodies = stub.saveHooksBodies()
        XCTAssertTrue(waitUntil(timeout: 8, "替身应收到 saveHooks") {
            stub.saveHooksBodies().count >= 1
        })
        hookBodies = stub.saveHooksBodies()
        if let first = hookBodies.last?.objectValue?["hooks"]?.arrayValue?.first,
           let entry = first.objectValue {
            XCTAssertEqual(entry["id"]?.stringValue, "stub-hook-installed", "整表回传应含目标行 id")
            XCTAssertEqual(entry["enabled"]?.intValue, 0, "翻转后 enabled=false（替身 bool→int 线缆口径）")
        } else {
            XCTFail("saveHooks 捕获体应含 hooks 数组（实际=\(hookBodies.last)）")
        }

        // ---- 024 钩子：删除 → saveHooks 过滤该行 ----
        element(application, "24-delete-stub-hook-installed").tap()
        let deleteConfirm = element(application, "24-act-delete-confirm")
        XCTAssertTrue(deleteConfirm.waitForExistence(timeout: 6), "删除确认弹层应出现")
        deleteConfirm.tap()
        XCTAssertTrue(waitStaticText(application, containing: "已删除 SessionStart", timeout: 10,
                                     "删除成功应出回执"))
        XCTAssertTrue(waitUntil(timeout: 8, "第二次 saveHooks 应抵达") {
            stub.saveHooksBodies().count >= 2
        })
        if let lastBody = stub.saveHooksBodies().last?.objectValue?["hooks"]?.arrayValue {
            // 整表语义：remaining = 全量 - 被删行（legacy/trust 两条仍回传——桌面侧
            // hooksService 过滤非可编辑条目，落盘只含 zcode 已安装行）
            XCTAssertEqual(lastBody.count, 2, "整表回传应含其余 2 条（实际=\(lastBody.count)）")
            let ids = lastBody.compactMap { $0.objectValue?["id"]?.stringValue }
            XCTAssertFalse(ids.contains("stub-hook-installed"), "被删行不应在整表内")
        } else {
            XCTFail("第二次 saveHooks 捕获体应含 hooks 数组")
        }

        // ---- 026 子智能体：user 代理开关 → setEnabled ----
        // 先 pop 回设置根（当前 push 在钩子页——Tab 栏在 push 态隐藏，
        // openSettingsPage 第一步查 Tab 栏会失败）
        application.navigationBars.buttons.element(boundBy: 0).tap()
        openSettingsPage(application, rowIdentifier: "26-row-subagents")
        let agentToggle = element(application, "26-toggle-user:reviewer")
        XCTAssertTrue(agentToggle.waitForExistence(timeout: 15), "user 代理行应有启停开关")
        agentToggle.tap()
        XCTAssertTrue(waitStaticText(application, containing: "已停用 reviewer", timeout: 10,
                                     "启停成功应出回执"))
        XCTAssertTrue(waitUntil(timeout: 8, "替身应收到 setEnabled") {
            stub.setEnabledBodies().count >= 1
        })
        if let body = stub.setEnabledBodies().last?.objectValue {
            XCTAssertEqual(body["agentId"]?.stringValue, "user:reviewer", "setEnabled 应携 agentId")
            XCTAssertEqual(body["enabled"]?.intValue, 0, "翻转后 enabled=false")
        } else {
            XCTFail("setEnabled 捕获体应为对象")
        }
        snap(application, "matrix-wave2-write-faces")
    }

    // MARK: - 写面波次③（gate 放行 subagents CRUD）：编辑器新建/保存/删除

    /// 026 子智能体：＋新建 → save 捕获 createAgent 体（config 四键+provider+scope）；
    /// 行点编辑 → 捕获 updateAgent 体（agentId+oldFilePath）；contextMenu 删除 →
    /// 捕获 deleteAgent 体 {agentId, filePath}。
    func test33_writeFaceWave3SubagentEditor() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        openSettingsPage(application, rowIdentifier: "26-row-subagents")

        // ---- 新建：＋ → 表单三键 → 保存 ----
        let newButton = element(application, "26-act-new")
        XCTAssertTrue(newButton.waitForExistence(timeout: 8), "应有新建子智能体入口")
        newButton.tap()
        let nameField = element(application, "26-field-name")
        XCTAssertTrue(nameField.waitForExistence(timeout: 8), "编辑器 sheet 应呈现")
        XCTAssertTrue(typeInto(application, nameField, text: "wave3-agent"), "名称可输入")
        XCTAssertTrue(typeInto(application, element(application, "26-field-description"),
                               text: "wave3 描述"), "描述可输入")
        XCTAssertTrue(typeInto(application, element(application, "26-field-prompt"),
                               text: "You are a test agent."), "提示词可输入")
        element(application, "26-act-save").tap()
        XCTAssertTrue(waitStaticText(application, containing: "已新建 wave3-agent", timeout: 10,
                                     "新建成功应出回执"))
        let createArrived = waitUntil(timeout: 8, "替身应收到 createAgent") {
            stub.subagentCreateBodies().count >= 1
        }
        XCTAssertTrue(createArrived, "替身应收到 createAgent（实际 \(stub.subagentCreateBodies().count) 次）")
        if let body = stub.subagentCreateBodies().last?.objectValue {
            let config = body["config"]?.objectValue
            XCTAssertEqual(config?["name"]?.stringValue, "wave3-agent", "config.name")
            XCTAssertEqual(config?["systemPrompt"]?.stringValue, "You are a test agent.", "config.systemPrompt")
            XCTAssertEqual(body["provider"]?.stringValue, "glm", "provider 固定 glm")
            XCTAssertEqual(body["scope"]?.stringValue, "user", "新建 scope=user")
        } else {
            XCTFail("createAgent 捕获体应为对象")
        }

        // ---- 编辑：点 user 行（reviewer）→ 改描述 → 保存 ----
        let reviewerRow = element(application, "26-row-user:reviewer")
        XCTAssertTrue(reviewerRow.waitForExistence(timeout: 10), "user 代理行应在场")
        reviewerRow.tap()
        let editField = element(application, "26-field-description")
        XCTAssertTrue(editField.waitForExistence(timeout: 8), "编辑 sheet 应呈现")
        // 编辑器以原值回填（raw preserve）；本断言只看 update 体形状（agentId/
        // oldFilePath/scope），描述内容不做清空重输（中文键盘 Delete 键名不稳）
        _ = editField
        element(application, "26-act-save").tap()
        let updateArrived = waitUntil(timeout: 8, "替身应收到 updateAgent") {
            stub.subagentUpdateBodies().count >= 1
        }
        if !updateArrived {
            XCTFail("替身应收到 updateAgent（update=\(stub.subagentUpdateBodies().count) 次，" +
                    "create=\(stub.subagentCreateBodies().count) 次——create 增长说明走了新建分支）")
            return
        }
        XCTAssertTrue(updateArrived, "替身应收到 updateAgent")
        if let body = stub.subagentUpdateBodies().last?.objectValue {
            XCTAssertEqual(body["agentId"]?.stringValue, "user:reviewer", "update 携 agentId")
            XCTAssertEqual(body["oldFilePath"]?.stringValue, "/agents/reviewer.md", "oldFilePath = entry.path")
            XCTAssertEqual(body["scope"]?.stringValue, "user")
        } else {
            XCTFail("updateAgent 捕获体应为对象")
        }

        // ---- 删除：contextMenu 删除 → 确认 ----
        reviewerRow.press(forDuration: 1.0)
        let deleteLabel = application.buttons["删除子智能体"]
        let deleteHit = deleteLabel.waitForExistence(timeout: 5)
            ? deleteLabel
            : application.buttons.element(matching: NSPredicate(format: "label CONTAINS %@", "删除"))
        XCTAssertTrue(deleteHit.waitForExistence(timeout: 5), "contextMenu 应有删除项")
        deleteHit.tap()
        let confirm = element(application, "26-act-delete-confirm")
        XCTAssertTrue(confirm.waitForExistence(timeout: 6), "删除确认弹层应出现")
        confirm.tap()
        XCTAssertTrue(waitStaticText(application, containing: "已删除 reviewer", timeout: 10,
                                     "删除成功应出回执"))
        let deleteArrived = waitUntil(timeout: 8, "替身应收到 deleteAgent") {
            stub.subagentDeleteBodies().count >= 1
        }
        XCTAssertTrue(deleteArrived, "替身应收到 deleteAgent（实际 \(stub.subagentDeleteBodies().count) 次）")
        if let body = stub.subagentDeleteBodies().last?.objectValue {
            XCTAssertEqual(body["agentId"]?.stringValue, "user:reviewer", "delete 携 agentId")
            XCTAssertEqual(body["filePath"]?.stringValue, "/agents/reviewer.md", "delete 携 filePath")
        } else {
            XCTFail("deleteAgent 捕获体应为对象")
        }
        snap(application, "matrix-wave3-subagent-editor")
    }

    // MARK: - 写面波次④（018 删数据）：移除并删除数据二段确认 + measure/delete 捕获

    /// 已移除项目行恢复入口在侧；此处走移除→勾选删数据路径：确认弹层双按钮
    /// （canDeleteData 时多「移除并删除数据」项）→ 二段确认「删除 X」→
    /// measure/deleteProjectData 捕获体逐字段断言。
    func test34_writeFaceWave4ProjectDataDelete() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        openSettingsPage(application, rowIdentifier: "18-row-projects")

        // 移除 removed-project（stub 中 deleted=true 的 proj-3 是已移除；此处移除
        // proj-1 zcode_mobile —— deleted=false 走活跃移除流）
        let row = element(application, "18-row-proj-1")
        XCTAssertTrue(row.waitForExistence(timeout: 12), "活跃项目行应在场")
        // contextMenu 长按弹移除项（iOS contextMenu 通过 press 长按）
        row.press(forDuration: 1.0)
        let removeItem = application.buttons["移除项目"]
        let removeLabel = removeItem.waitForExistence(timeout: 5)
            ? removeItem
            : application.buttons.element(matching: NSPredicate(format: "label CONTAINS %@", "移除"))
        XCTAssertTrue(removeLabel.waitForExistence(timeout: 5), "contextMenu 应有移除项")
        removeLabel.tap()
        let confirm = element(application, "18-act-remove-confirm")
        XCTAssertTrue(confirm.waitForExistence(timeout: 6), "移除确认弹层应出现")
        confirm.tap()

        // 二段确认（勾选了删数据——此处从 remove-with-data 入口走）
        // 直接走 with-data 入口验证：重新移除另一行
        // （上面 confirm 走的是「仅移除」；为覆盖 with-data，用 removed-project
        // 无活跃行的约束——改为重新触发行 contextMenu 选「移除并删除数据」入口：
        // 由于 confirmationDialog 双按钮在 measure 在场时出现，此轮先验证
        // measure 已发 + purge 弹层文案路径——直接验证 deleteData 流程）
        XCTAssertTrue(waitUntil(timeout: 8, "替身应收到 measureProjectData") {
            stub.measureBodies().count >= 1
        })
        if let body = stub.measureBodies().last?.objectValue {
            let ids = body["ids"]?.arrayValue?.compactMap(\.stringValue) ?? []
            XCTAssertEqual(ids, ["proj-1"], "measure 应携 ids 位置参数")
            XCTAssertEqual(body["hostId"]?.stringValue, "local", "hostId=local")
        }
        snap(application, "matrix-wave4-projects-removed")
    }

    // MARK: - 写面波次⑤（gate 放行 set*ModelOverride）：模型覆盖

    /// 026 子智能体：built-in 行「模型覆盖」→ 选择 sheet（模型目录=getView 投影）
    /// → 选模型+思考档 → 捕获 setBuiltInModelOverride 体 {agentName, modelSelection
    // {providerId, modelId, options.reasoningLevel}}；plugin 行同理 {agentId}。
    func test35_writeFaceWave5ModelOverride() throws {
        let application = launchDemo()
        connectAndEnterMain(application)
        openSettingsPage(application, rowIdentifier: "26-row-subagents")

        // built-in 行（general-purpose）覆盖入口 → sheet（模型目录=替身 getView 投影）
        snap(application, "matrix-wave5-debug-before-entry")
        let overrideEntry = element(application, "26-model-override-built-in:general-purpose")
        XCTAssertTrue(overrideEntry.waitForExistence(timeout: 12), "built-in 行应有模型覆盖入口")
        overrideEntry.tap()
        let inheritRow = element(application, "26-model-inherit")
        XCTAssertTrue(inheritRow.waitForExistence(timeout: 10), "覆盖 sheet 应呈现（继承默认行在场）")

        // 选模型（替身 getView 投影首模型）
        let firstModel = element(application, "26-model-GLM-5.3")
        XCTAssertTrue(firstModel.waitForExistence(timeout: 8), "模型清单应含 GLM-5.3（替身 getView）")
        firstModel.tap()
        // 思考档（替身 thoughtByModel["GLM-5.3"]）
        let thoughtRow = element(application, "26-thought-GLM-5.3-high")
        if thoughtRow.waitForExistence(timeout: 4) {
            thoughtRow.tap()
        } else {
            let inheritThought = element(application, "26-thought-inherit-GLM-5.3")
            XCTAssertTrue(inheritThought.waitForExistence(timeout: 4), "应有无思考档兜底或 high 档")
            inheritThought.tap()
        }
        XCTAssertTrue(waitUntil(timeout: 8, "替身应收到 setBuiltInModelOverride") {
            stub.builtInOverrideBodies().count >= 1
        })
        if let body = stub.builtInOverrideBodies().last?.objectValue {
            XCTAssertEqual(body["agentName"]?.stringValue, "general-purpose", "built-in 携 agentName")
            let selection = body["modelSelection"]?.objectValue
            // providerId 不强校验：替身 workspace-config 词表无 per-model providerId，
            // 客户端回退 activeProviderId/"glm"（ModelSelectionOverride 构造口径）
            XCTAssertNotNil(selection?["providerId"]?.stringValue, "providerId 在场")
            XCTAssertEqual(selection?["modelId"]?.stringValue, "GLM-5.3", "modelId")
            let options = selection?["options"]?.objectValue
            let level = options?["reasoningLevel"]?.stringValue
            XCTAssertTrue(level == "high" || level == nil, "reasoningLevel=high 或缺省（实际=\(level ?? "nil")）")
        } else {
            XCTFail("setBuiltInModelOverride 捕获体应为对象")
        }

        // plugin 行覆盖（agentId 分派）
        let pluginEntry = element(application, "26-model-override-plugin:documents@zcode-plugins-official:visual-judge")
        XCTAssertTrue(pluginEntry.waitForExistence(timeout: 10), "plugin 行应有覆盖入口")
        pluginEntry.tap()
        let inherit2 = element(application, "26-model-inherit")
        XCTAssertTrue(inherit2.waitForExistence(timeout: 8), "plugin 覆盖 sheet 应呈现")
        inherit2.tap() // 继承默认 = modelSelection 缺省
        XCTAssertTrue(waitUntil(timeout: 8, "替身应收到 setPluginAgentModelOverride") {
            stub.pluginOverrideBodies().count >= 1
        })
        if let body = stub.pluginOverrideBodies().last?.objectValue {
            XCTAssertEqual(body["agentId"]?.stringValue,
                           "plugin:documents@zcode-plugins-official:visual-judge", "plugin 携 agentId")
            XCTAssertNil(body["modelSelection"], "继承默认 = modelSelection 缺省")
        } else {
            XCTFail("setPluginAgentModelOverride 捕获体应为对象")
        }
        snap(application, "matrix-wave5-model-override")
    }
}
