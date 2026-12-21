import XCTest

/// ZCode Mobile · 第 1 轮全屏视觉走查（XCUITest 截图审计）
///
/// 覆盖演示模式与连接替身两种状态下的全部页面/关键状态，每步 XCTAttachment 截图，
/// 并对关键 frame 做回归断言（内容底边不越 Tab bar 顶边、键盘弹起后输入框仍可见、
/// 底部动作栏与 Tab bar 不互相遮挡）。截图经 xcresulttool 导出后逐张人工复核。
/// 本文件只做编译级自检，由统一门禁脚本在模拟器上执行。
final class LayoutAuditTests: XCTestCase {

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
        stub.stop()
    }

    // MARK: - 基础设施

    private func element(_ application: XCUIApplication, _ identifier: String) -> XCUIElement {
        application.descendants(matching: .any)[identifier].firstMatch
    }

    @discardableResult
    private func wait(_ item: XCUIElement, timeout: TimeInterval, _ message: String) -> Bool {
        XCTAssertTrue(item.waitForExistence(timeout: timeout), message)
        return item.exists
    }

    /// 多候选锚点轮询：任一出现即返回其 identifier（走查里页面落点随模式/错误类别分叉时用）
    private func firstExisting(_ identifiers: [String], timeout: TimeInterval) -> String? {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            for identifier in identifiers where element(app, identifier).exists {
                return identifier
            }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return nil
    }

    /// 截图附件（keepAlways，导出后逐张复核）
    private func snap(_ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// frame 断言：元素底边不越过 Tab bar 顶边（Tab bar 以 04-tab-chat 按钮 minY-12 近似容器顶边）
    private func assertAboveTabBar(_ item: XCUIElement, tabButton: XCUIElement, _ message: String) {
        guard item.exists, tabButton.exists else {
            XCTFail("frame 断言前置失败：元素或 TabBar 不在场")
            return
        }
        let tabBarTop = tabButton.frame.minY - 12
        XCTAssertLessThanOrEqual(item.frame.maxY, tabBarTop + 2,
                                 "\(message)（内容底 \(item.frame.maxY) > TabBar 顶 \(tabBarTop)）")
    }

    /// frame 断言：元素完整落在键盘上方（可见、未被键盘遮挡）
    private func assertAboveKeyboard(_ item: XCUIElement, keyboard: XCUIElement, _ message: String) {
        guard item.exists, keyboard.exists else {
            XCTFail("frame 断言前置失败：输入框或键盘不在场")
            return
        }
        XCTAssertLessThanOrEqual(item.frame.maxY, keyboard.frame.minY + 2,
                                 "\(message)（输入框底 \(item.frame.maxY) > 键盘顶 \(keyboard.frame.minY)）")
    }

    /// frame 断言：元素完整在屏幕内
    private func assertOnScreen(_ item: XCUIElement, _ message: String) {
        guard item.exists else {
            XCTFail("frame 断言前置失败：\(message)")
            return
        }
        let screen = app.frame
        XCTAssertTrue(screen.contains(item.frame), message + "（frame=\(item.frame)）")
    }

    /// 演示模式冷启动（无服务器配置）
    @discardableResult
    private func launchDemo() -> XCUIApplication {
        // -ZCodeDemoData：E2E 演示开关（对齐修复后 Mock 仅测试用例允许装配）；
        // -ZCodeDevMode：开发者模式（connectStub 经 l1-btn-manual 手动链路依赖）
        app.launchArguments = ["-ZCodeE2EResetState", "-ZCodeDemoData", "-ZCodeDevMode", "-AppleLanguages", "(zh-Hans)"]
        app.launch()
        wait(element(app, "04-row-c1"), timeout: 10, "演示会话列表应加载")
        return app
    }

    /// 连接替身直达已连接态（手动输入 stub 地址令牌）；内部自行冷启动。
    /// 2026-12 全量评审后 IA：未配对根页 = 连接引导页（ConnectHomeView，**无 Tab 栏**），
    /// 开发者模式下「手动输入地址连接」直达 L1 手动连接页，连上后根页整体切三 Tab。
    /// （旧口径「demo 态三 Tab → 设置页添加服务器」随 demo 三 Tab 撤除已不可达。）
    private func connectStub(_ application: XCUIApplication) {
        application.launchArguments = walkArguments()
        application.launch()
        let manual = element(application, "l1-btn-manual")
        wait(manual, timeout: 15, "未配对根页应有手动输入入口（开发者模式）")
        manual.tap()
        let host = element(application, "l1-field-host")
        wait(host, timeout: 8, "应进入手动连接页")
        host.tap()
        host.typeText("http://127.0.0.1:\(stub.port)")
        let token = element(application, "l1-field-token")
        // 先点眼睛把 SecureField 切为明文 TextField：避免 iOS「保存密码？」系统弹窗
        // 盖住后续页面（走查实测该弹窗会挡住设置页并吞掉全部滑动手势）
        element(application, "l1-act-eye").tap()
        token.tap()
        token.typeText(stub.pairingToken)
        // 兜底：万一仍弹出系统保存提示，关掉（双语按钮兼容）
        dismissPasswordAlertIfPresent(timeout: 3)
        // 收起键盘后提交（键盘态下提交按钮可能被遮挡——这正是走查点之一）
        application.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.06)).tap()
        let submit = element(application, "l1-submit-connect")
        wait(submit, timeout: 4, "应有表单提交按钮")
        submitConnect(application)
        XCTAssertTrue(waitUntil(timeout: 25) {
            self.stub.lastAcceptedPairingToken == self.stub.pairingToken
                && self.stub.websocketUpgrades >= 1
        }, "替身应接受令牌并完成 WS 升级")
    }

    /// 提交手动连接表单：默认点表单主按钮；键盘工具条在场且压住主按钮中心时改点工具条的
    /// 同义「连接」（l1-keyboard-connect）。小屏（SE 级 667pt）实证：顶栏点击收不起键盘，
    /// 键盘工具条是独立键盘窗口、浮在主按钮之上——主按钮中心点落进工具条被吞，整轮五
    /// 用例在「替身应接受令牌」处全红（2026-12-20 小屏首跑）。
    private func submitConnect(_ application: XCUIApplication) {
        let submit = element(application, "l1-submit-connect")
        let keyboardConnect = element(application, "l1-keyboard-connect")
        if submit.exists, keyboardConnect.exists,
           keyboardConnect.frame.minY <= submit.frame.midY {
            keyboardConnect.tap()
        } else {
            submit.tap()
        }
    }

    /// 替身连接后落定到已连接态主界面（三 Tab 根页在树）。connectStub 返回时只保证 WS
    /// 升级完成——连接流程可能仍挂在页面上（test07/08 同口径）：先等提交钮收起，
    /// 仍不见目标 Tab 则冷启动走已保存服务器自动重连。
    private func reachConnectedTabs(tabIdentifier: String) {
        waitDisappear(element(app, "l1-submit-connect"), timeout: 25,
                      "连接成功后应自动收起连接流程")
        if !element(app, tabIdentifier).waitForExistence(timeout: 8) {
            app.terminate()
            app.launchArguments = relaunchArguments()
            app.launch()
        }
        wait(element(app, tabIdentifier), timeout: 15, "已连接态 Tab 栏应出现")
    }

    // MARK: 走查环境参数（同一批走查用例跑多轮：语言 / 外观 / 机型）
    //
    // 经 `TEST_RUNNER_` 前缀环境变量下发（xcodebuild 透传给测试进程，进 runner 后去前缀）：
    //   WALK_LANG   界面语言，默认 zh-Hans；第 3 轮英文 = en
    //   WALK_STYLE  外观覆盖，默认不设；第 4 轮深色 = Dark。经 `-ZCodeAppearance dark`
    //               下发（AppSettings 默认浅色 + preferredColorScheme 强制，系统级
    //               `-AppleInterfaceStyle` 对本 App 无效——2026-12-20 首轮「深色」整轮浅色实证）
    //   WALK_TAG    截图/层级附件名前缀，默认不加；用于区分各轮产物
    // 第 5 轮小屏不靠参数：同一批用例换 iPhone SE 模拟器跑，产物靠 WALK_TAG 区分。

    private var walkEnvironment: [String: String] { ProcessInfo.processInfo.environment }

    private var walkLanguage: String { walkEnvironment["WALK_LANG"] ?? "zh-Hans" }

    private var walkStyle: String? { walkEnvironment["WALK_STYLE"] }

    /// 外观启动参数段：`-ZCodeAppearance <rawValue>`（AppearanceOverride 同词面）
    private var walkStyleArguments: [String] {
        guard let style = walkStyle else { return [] }
        return ["-ZCodeAppearance", style.lowercased()]
    }

    private var walkTag: String { walkEnvironment["WALK_TAG"] ?? "" }

    /// 已连接走查的冷启参数：清态 + 演示开关 + 开发者模式（connectStub 经 l1-btn-manual 手动链路）
    private func walkArguments() -> [String] {
        ["-ZCodeE2EResetState", "-ZCodeDemoData", "-ZCodeDevMode",
         "-AppleLanguages", "(\(walkLanguage))"] + walkStyleArguments
    }

    /// 保状态冷启（已配对服务器自动重连）；OAuth 源指回替身，不碰真实云端
    private func relaunchArguments(developerMode: Bool = false, reset: Bool = false) -> [String] {
        var args: [String] = []
        if reset { args.append("-ZCodeE2EResetState") }
        if developerMode { args.append("-ZCodeDevMode") }
        args += ["-AppleLanguages", "(\(walkLanguage))",
                 "-ZCodeOAuthZaiOrigin", "http://127.0.0.1:\(stub.port)",
                 "-ZCodeOAuthTokenOrigin", "http://127.0.0.1:\(stub.port)"]
        return args + walkStyleArguments
    }

    private func waitUntil(timeout: TimeInterval, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.05)
        }
        return condition()
    }

    // MARK: - UI 走查（2026-12-19 十轮走查轮）
    //
    // 替代 test01–06：demo 三 Tab 已随 IA 重构撤除（`-ZCodeDemoData` 不再被消费），那批
    // 「演示态」用例在 HEAD 全部不可达。走查口径 = 现行 IA（未配对根页 ConnectHomeView /
    // 已连接三 Tab）；每个落点「截图 + 层级文本 + 布局体检」三件套，导出后逐张目检。

    /// 走查快照：截图附件 + 层级文本附件 + 布局体检（`[lint]` 行进测试日志）
    private func audit(_ name: String, settle: TimeInterval = 0.8) {
        if settle > 0 { Thread.sleep(forTimeInterval: settle) }
        // WALK_TAG 前缀：同一批走查跑多轮（英文/深色/小屏）时产物按轮分目录，不互相覆盖
        let name = walkTag.isEmpty ? name : "\(walkTag)-\(name)"
        snap(name)
        let hierarchy = app.debugDescription
        let text = XCTAttachment(string: hierarchy)
        text.name = "hierarchy-\(name)"
        text.lifetime = .keepAlways
        add(text)
        lint(name, hierarchy: hierarchy)
    }

    /// 布局体检（目检的补充而非替代——XCUI 的帧对祖先裁切失明，见 AGENTS §6 2026-12-19 条）：
    /// ① 小命中区：在屏的 Button 任一边 < 44pt；② 横向出屏：在屏的 StaticText / Button
    /// 帧越过屏幕左右边（横向滚动条里露一半的芯片属预期，逐条人工判读）。
    private func lint(_ name: String, hierarchy: String) {
        let screen = app.frame
        let regex = try! NSRegularExpression(
            pattern: #"(\w+), 0x[0-9a-f]+, \{\{(-?[\d.]+), (-?[\d.]+)\}, \{(-?[\d.]+), (-?[\d.]+)\}\}(.*)"#)
        let identRegex = try! NSRegularExpression(pattern: #"identifier: '([^']*)'"#)
        let labelRegex = try! NSRegularExpression(pattern: #"label: '([^']*)'"#)
        func capture(_ r: NSRegularExpression, _ text: String) -> String {
            guard let m = r.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
                  let range = Range(m.range(at: 1), in: text) else { return "" }
            return String(text[range])
        }
        var small: [String] = []
        var clipped: [String] = []
        for rawLine in hierarchy.split(separator: "\n") {
            let line = String(rawLine)
            guard let m = regex.firstMatch(in: line, range: NSRange(line.startIndex..., in: line)) else { continue }
            func group(_ index: Int) -> String {
                guard let range = Range(m.range(at: index), in: line) else { return "" }
                return String(line[range])
            }
            let type = group(1)
            let x = Double(group(2)) ?? 0, y = Double(group(3)) ?? 0
            let w = Double(group(4)) ?? 0, h = Double(group(5)) ?? 0
            let rest = group(6)
            guard w > 0, h > 0 else { continue }
            // 「在屏」：与可视区相交（上方让出系统/导航栏，下方让出 Home 指示条）
            guard x < screen.maxX, x + w > screen.minX, y < screen.maxY - 34, y + h > screen.minY + 50
            else { continue }
            let identifier = capture(identRegex, rest)
            let label = capture(labelRegex, rest)
            let desc = "\(type) id=\(identifier.isEmpty ? "-" : identifier) label=\(label.isEmpty ? "-" : label)"
                + " {\(Int(x)),\(Int(y)),\(Int(w)),\(Int(h))}"
            if type == "Button", h < 44 || w < 44 { small.append(desc) }
            if type == "StaticText" || type == "Button",
               x < screen.minX - 0.5 || x + w > screen.maxX + 0.5 {
                clipped.append(desc)
            }
        }
        print("[lint] \(name) smallButton=\(small.count) clippedX=\(clipped.count)")
        for item in small.prefix(16) { print("[lint]   small: \(item)") }
        for item in clipped.prefix(10) { print("[lint]   clippedX: \(item)") }
    }

    /// 点顶栏空白处收起菜单 / 弹层（菜单开着时再点触发器会开合互打，§5-14③）
    private func dismissPopup() {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.085)).tap()
        Thread.sleep(forTimeInterval: 0.6)
    }

    /// 列表滚到底：上滑直到层级文本连续两次不变（滚动条值与帧都在文本里，停稳即不变）
    @discardableResult
    private func scrollToEnd(maxSwipes: Int = 10) -> Bool {
        var last = ""
        for _ in 0..<maxSwipes {
            dragVertically(from: 0.72, to: 0.24)
            Thread.sleep(forTimeInterval: 0.9)
            let signature = app.debugDescription
            if signature == last { return true }
            last = signature
        }
        return false
    }

    /// 列表滚回顶（下拉到顶即可，不判停）
    private func scrollToTop(swipes: Int = 6) {
        for _ in 0..<swipes {
            dragVertically(from: 0.28, to: 0.78)
            Thread.sleep(forTimeInterval: 0.45)
        }
    }

    private func dragVertically(from: CGFloat, to: CGFloat) {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: from))
            .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: to)))
    }

    /// 返回上一页：优先系统返回键，其次边缘右滑（sheet 场景由调用方自行关闭）
    private func goBack() {
        let back = app.navigationBars.buttons.firstMatch
        if back.waitForExistence(timeout: 2), back.isHittable {
            back.tap()
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.5))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)))
        }
        Thread.sleep(forTimeInterval: 0.7)
    }

    // MARK: W01 三 Tab 根页

    func testW01_threeTabRoots() throws {
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "04-tab-chat")
        wait(element(app, "04-row-sess-e2e-1"), timeout: 15, "替身会话行应渲染")
        audit("w01-01-chat-list-top")
        scrollToEnd()
        audit("w01-02-chat-list-bottom")
        scrollToTop()

        for (identifier, name) in [("04-view-menu", "view-menu"), ("04-switcher-workspace", "workspace-switcher")] {
            let trigger = element(app, identifier)
            guard trigger.waitForExistence(timeout: 4), trigger.isHittable else { continue }
            trigger.tap()
            audit("w01-03-\(name)")
            dismissPopup()
        }

        element(app, "04-act-new").tap()
        wait(element(app, "03-input-title"), timeout: 8, "新建会话表单应出现")
        audit("w01-04-new-conversation-sheet")
        let cancel = element(app, "03-act-cancel")
        if cancel.exists { cancel.tap() } else { dismissPopup() }
        Thread.sleep(forTimeInterval: 0.6)

        element(app, "09-tab-approvals").tap()
        wait(element(app, "09-approvals-row-sess-e2e-1"), timeout: 15, "待批行应渲染")
        audit("w01-05-approvals-top")
        let approvalRow = element(app, "09-approvals-row-sess-e2e-1")
        if approvalRow.isHittable {
            approvalRow.tap()
            _ = element(app, "09-approvals-card-sess-e2e-1").waitForExistence(timeout: 8)
            audit("w01-06-approvals-expanded")
        }

        element(app, "12-tab-me").tap()
        wait(element(app, "12-usercard"), timeout: 10, "设置页应加载")
        audit("w01-07-settings-top")
        scrollToEnd()
        audit("w01-08-settings-bottom")
        let tabChat = element(app, "04-tab-chat")
        assertAboveTabBar(element(app, "12-brand-name"), tabButton: tabChat,
                          "滚动到底后品牌名行不得被 TabBar 遮挡")
    }

    // MARK: W02 会话页（历史 / 工具卡 / 审批卡 / 输入区 / 菜单 / 面板）

    private func openStubChat() {
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "04-tab-chat")
        element(app, "04-tab-chat").tap()
        let row = element(app, "04-row-sess-e2e-1")
        wait(row, timeout: 15, "替身会话行应渲染")
        for _ in 0..<3 where !element(app, "05-composer-input").exists {
            row.tap()
            _ = element(app, "05-composer-input").waitForExistence(timeout: 5)
        }
        wait(element(app, "05-composer-input"), timeout: 8, "会话页应推入")
        wait(element(app, "05-toolcard-head-bash"), timeout: 15, "替身历史行应渲染")
    }

    private func openMoreMenu() {
        element(app, "05-act-more").tap()
        _ = element(app, "05-menu-changes").waitForExistence(timeout: 4)
    }

    func testW02_chatPage() throws {
        openStubChat()
        audit("w02-01-chat-bottom")

        dragVertically(from: 0.3, to: 0.85)
        dragVertically(from: 0.3, to: 0.85)
        dragVertically(from: 0.3, to: 0.85)
        audit("w02-02-chat-history-top")

        let toolHead = element(app, "05-toolcard-head-bash")
        if toolHead.exists, toolHead.isHittable {
            toolHead.tap()
            audit("w02-03-toolcard-expanded")
            if toolHead.exists, toolHead.isHittable { toolHead.tap() }
        }

        openMoreMenu()
        audit("w02-04-more-menu")
        dismissPopup()

        for (identifier, name) in [("05-chip-mode", "mode"), ("05-chip-delivery", "delivery"),
                                   ("05-chip-model", "model"), ("05-chip-thought", "thought")] {
            let chip = element(app, identifier)
            guard chip.waitForExistence(timeout: 4), chip.isHittable else { continue }
            chip.tap()
            audit("w02-05-chip-\(name)")
            if identifier == "05-chip-model" {
                // 模型面板是全屏选择器：有返回键先返回，再兜底收弹层
                if app.navigationBars.buttons.firstMatch.waitForExistence(timeout: 2) { goBack() }
            }
            dismissPopup()
        }

        element(app, "05-attach-button").tap()
        _ = element(app, "05-attach-sheet").waitForExistence(timeout: 4)
        audit("w02-06-attach-sheet")
        if element(app, "05-attach-sheet-cancel").exists {
            element(app, "05-attach-sheet-cancel").tap()
        } else {
            dismissPopup()
        }
        Thread.sleep(forTimeInterval: 0.6)

        let changesItem = element(app, "05-menu-changes")
        for (menuIdentifier, name, closeIdentifier) in [
            ("05-menu-changes", "changes", "05-changes-close"),
            ("05-menu-files", "files", "05-files-close"),
            ("05-menu-task-output", "task-output", "07-act-done"),
        ] {
            // 菜单开弹判定用「菜单项出现」为证据（§5-14③）：上一张 sheet 收起后菜单触发器
            // 可能仍在过渡态，有界重开；三轮都开不出就跳过该项并如实打点
            var opened = false
            for _ in 0..<3 where !opened {
                if !changesItem.exists { element(app, "05-act-more").tap() }
                opened = changesItem.waitForExistence(timeout: 3)
            }
            guard opened else {
                print("[walk] skip (菜单未弹出): \(name)")
                continue
            }
            let item = element(app, menuIdentifier)
            guard item.waitForExistence(timeout: 3) else {
                print("[walk] skip (菜单项缺席): \(name)")
                dismissPopup()
                continue
            }
            item.tap()
            Thread.sleep(forTimeInterval: 1.2)
            audit("w02-07-\(name)")
            let close = element(app, closeIdentifier)
            if close.waitForExistence(timeout: 5) {
                close.tap()
            } else {
                print("[walk] sheet 无关闭钮，下拉兜底: \(name)")
                goBack()
                dismissPopup()
            }
            Thread.sleep(forTimeInterval: 0.7)
        }

        for kind in ["goal", "plan", "workflow", "works", "subagents"] {
            let chip = element(app, "05-panel-chip-\(kind)")
            guard chip.waitForExistence(timeout: 3), chip.isHittable else { continue }
            chip.tap()
            audit("w02-09-panel-\(kind)")
            let collapse = element(app, "05-panel-act-collapse-\(kind)")
            if collapse.waitForExistence(timeout: 3) { collapse.tap() } else { chip.tap() }
            Thread.sleep(forTimeInterval: 0.5)
        }

        let todoCapsule = element(app, "05-todo-capsule")
        if todoCapsule.exists, todoCapsule.isHittable {
            todoCapsule.tap()
            _ = element(app, "05-todo-sheet").waitForExistence(timeout: 4)
            audit("w02-10-todo-sheet")
            dismissPopup()
        }

        // 交互态补充（2026-12-20）：输入「/」斜杠菜单 + 消息长按上下文菜单。
        // 开不出只跳过并打点，不判失败（菜单材质 / 系统预览态随系统版本变）
        let composer = element(app, "05-composer-input")
        if composer.waitForExistence(timeout: 4) {
            composer.tap()
            composer.typeText("/")
            if element(app, "05-slash-menu").waitForExistence(timeout: 4) {
                audit("w02-11-slash-menu")
            } else {
                print("[walk] skip (斜杠菜单未弹出)")
            }
            composer.typeText(XCUIKeyboardKey.delete.rawValue)
            if element(app, "05-slash-menu").exists { dismissPopup() }
            Thread.sleep(forTimeInterval: 0.5)
        }

        let assistantLine = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "替身助手")).firstMatch
        if assistantLine.exists {
            assistantLine.press(forDuration: 1.1)
            if element(app, "05-msg-act-quote").waitForExistence(timeout: 5)
                || element(app, "05-msg-act-copy").waitForExistence(timeout: 1) {
                audit("w02-12-message-menu")
            } else {
                print("[walk] skip (消息长按菜单未弹出)")
            }
            dismissPopup()
            Thread.sleep(forTimeInterval: 0.5)
        }
    }

    // MARK: W03 设置二级页遍历（运行期枚举根页全部导航行，逐个进页体检）

    /// 回到设置根页（最多 4 次尝试）：先收全屏流程页（令牌更新走 ConnectFlowView
    /// fullScreenCover，出口是 l1-act-close 而非导航返回键——首轮实证卡死在此）、
    /// 键盘/弹层，再走返回键。判据 = 底栏「设置」可命中（push 态底栏隐藏，
    /// 可命中 ⇔ 在根页）。
    private func ensureSettingsRoot() -> Bool {
        for _ in 0..<4 {
            if element(app, "12-tab-me").isHittable { return true }
            let flowClose = element(app, "l1-act-close")
            if flowClose.exists {
                flowClose.tap()
                Thread.sleep(forTimeInterval: 0.6)
                continue
            }
            if app.keyboards.firstMatch.exists {
                app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap()
                Thread.sleep(forTimeInterval: 0.4)
            }
            goBack()
            if !element(app, "12-tab-me").isHittable { dismissPopup() }
        }
        return element(app, "12-tab-me").isHittable
    }

    /// 把设置根页某行滚到可点位置：先回顶再单向向下翻——回页后滚动位置保留在半途时
    /// 目标行可能在视口上方，单向上滑永远找不到（首轮实证：后 14 行全被跳过）。
    /// 下界取底栏顶：行压在底栏之下时帧仍在屏内却不可命中。
    private func revealSettingsRow(_ row: XCUIElement) -> Bool {
        scrollToTop(swipes: 8)
        scrollToReveal(row, maxSwipes: 12, bottomLimit: element(app, "12-tab-me").frame.minY - 8)
        return row.isHittable
    }

    /// 枚举设置根页全部导航行并逐个进页体检（开发者/普通模式共用——行集合随模式不同）。
    /// `page` 已在设置根页时调用。
    private func walkSettingsPages(tag: String) {
        wait(element(app, "12-usercard"), timeout: 10, "设置页应加载")

        // 带破坏性后果的行不点（只截根页）
        let forbidden = ["删除", "重置", "清空", "登出", "退出登录", "解绑", "注销"]
        var order: [String] = []
        var seen = Set<String>()
        for _ in 0..<12 {
            for prefix in ["12-row-", "l4-row-"] {
                let rows = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix))
                    .allElementsBoundByIndex
                for row in rows where row.isHittable {
                    let identifier = row.identifier
                    guard !seen.contains(identifier),
                          !forbidden.contains(where: { row.label.contains($0) }) else { continue }
                    seen.insert(identifier)
                    order.append(identifier)
                }
            }
            dragVertically(from: 0.72, to: 0.3)
            Thread.sleep(forTimeInterval: 0.8)
        }
        scrollToTop()
        print("[walk] \(tag) settings rows: \(order.count) → \(order.joined(separator: " "))")

        for identifier in order {
            guard ensureSettingsRoot() else {
                print("[walk] abort: 回不到设置根页（停在 \(identifier) 之前）")
                break
            }
            let row = element(app, identifier)
            guard revealSettingsRow(row) else {
                print("[walk] skip (不可命中): \(identifier)")
                continue
            }
            row.tap()
            Thread.sleep(forTimeInterval: 1.0)
            audit("\(tag)-\(identifier)", settle: 0.4)
            goBack()
            _ = ensureSettingsRoot()
        }

        // 连接存活门（2026-12-20 走查第 3 轮 D10b）：上面的逐页进出包含「访问令牌 / 添加
        // 服务器」两张 cover 并点 ✕ 关闭——已连接态关闭不得 teardown 当前连接（此前
        // mode 仍报已连接而 socket 已断：其后技能/MCP/插件/记忆页齐落「未连接桌面端」、
        // 读写面齐报 RPCError）。以能力页「连接桌面端」CTA 不出现为证（语言无关）。
        guard ensureSettingsRoot() else {
            return XCTFail("\(tag) 走查后回不到设置根页")
        }
        let memoryRow = element(app, "12-row-memory")
        guard revealSettingsRow(memoryRow) else {
            return XCTFail("\(tag) 记忆行不可命中，连接存活门无法取证")
        }
        memoryRow.tap()
        let connectCTA = element(app, "12-capability-act-connect")
        _ = connectCTA.waitForExistence(timeout: 3)
        XCTAssertFalse(connectCTA.exists,
                       "\(tag) 走查后连接已断：关闭「访问令牌 / 添加服务器」cover 把当前连接 teardown 了（D10b 回归）")
        audit("\(tag)-postwalk-memory", settle: 0.4)
        goBack()
    }

    func testW03_settingsPages() throws {
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "12-tab-me")
        element(app, "12-tab-me").tap()
        walkSettingsPages(tag: "w03")
    }

    // MARK: W04 普通模式（非开发者）走查
    //
    // 走查基建连替身依赖开发者模式的手动输入链路（l1-btn-manual），而普通用户看不到
    // 开发者面（设置页「服务器 / 访问令牌」行与全部技术文案均 dev-gate）。口径：开发者
    // 模式连一次把配对落盘 → 不带 -ZCodeE2EResetState / -ZCodeDevMode 冷启自动重连，
    // 此后所见即普通用户所见。

    private func relaunchNormalMode() {
        app.terminate()
        app.launchArguments = relaunchArguments()
        app.launch()
        wait(element(app, "04-tab-chat"), timeout: 30, "冷启自动重连后应落三 Tab")
    }

    func testW04_normalModeRoots() throws {
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "04-tab-chat")
        wait(element(app, "04-row-sess-e2e-1"), timeout: 15, "替身会话行应渲染")
        relaunchNormalMode()
        wait(element(app, "04-row-sess-e2e-1"), timeout: 15, "替身会话行应渲染")
        audit("w04-01-list-top")

        element(app, "12-tab-me").tap()
        walkSettingsPages(tag: "w04")
        scrollToTop()
        audit("w04-02-settings-top")
        scrollToEnd()
        audit("w04-03-settings-bottom")
        assertAboveTabBar(element(app, "12-brand-name"), tabButton: element(app, "04-tab-chat"),
                          "普通模式滚动到底后品牌名行不得被 TabBar 遮挡")
        scrollToTop()
    }

    // MARK: W05 连接 / 登录 / 失败 / 重连门页（第 2 轮走查）
    //
    // 未配对根页（ConnectHomeView）两种模式 + 帮助页 + 扫码页 + 登录页 + 手动页 +
    // 连接中/失败页 + 重连门页。相机权限由运行前 `simctl privacy <udid> grant camera` 预授权。

    private func launchUnpaired(developerMode: Bool) {
        app.terminate()
        app.launchArguments = relaunchArguments(developerMode: developerMode, reset: true)
        app.launch()
        wait(element(app, "l1-btn-scan"), timeout: 15, "未配对根页应出现扫码主钮")
    }

    func testW05_connectLoginGatePages() throws {
        // ① 普通模式：根页 / 帮助页 / 扫码页 / 登录页 / 手动页
        launchUnpaired(developerMode: false)
        audit("w05-01-home-normal")

        element(app, "l1-row-help").tap()
        Thread.sleep(forTimeInterval: 0.8)
        audit("w05-02-help-normal")
        goBack()

        element(app, "l1-btn-scan").tap()
        Thread.sleep(forTimeInterval: 1.5)
        audit("w05-03-scan")
        let scanClose = element(app, "l1-s-act-close")
        if scanClose.waitForExistence(timeout: 5) { scanClose.tap() } else { dismissPopup() }
        Thread.sleep(forTimeInterval: 0.6)

        let login = element(app, "l1-btn-login")
        if login.waitForExistence(timeout: 4) {
            login.tap()
            _ = element(app, "o1-brand-name").waitForExistence(timeout: 8)
            audit("w05-04-login")
            // O1 首页步的退出点是「暂不登录」（o1-login-close）——2026-11-25 UIUX 审查 E2
            // 起首页不再渲染顶栏 ✕（o1-act-close 只在授权中/交换/失败步）；全屏 cover
            // 无下滑手势，此前 else 分支 dismissPopup() 关不掉，后续 tap 全被 cover 吞
            let skipLogin = element(app, "o1-login-close")
            let loginClose = element(app, "o1-act-close")
            if skipLogin.waitForExistence(timeout: 3) { skipLogin.tap() }
            else if loginClose.exists { loginClose.tap() }
            else { dismissPopup() }
            wait(element(app, "l1-btn-manual"), timeout: 6, "关闭登录页后应回到未配对根页")
            Thread.sleep(forTimeInterval: 0.6)
        }

        element(app, "l1-btn-manual").tap()
        let hostField = element(app, "l1-field-host")
        wait(hostField, timeout: 8, "应进入手动连接页")
        hostField.tap()
        hostField.typeText("http://127.0.0.1:\(stub.port)")
        // 眼睛切明文：绕开系统「保存密码？」弹窗（connectStub 同口径）
        element(app, "l1-act-eye").tap()
        let tokenField = element(app, "l1-field-token")
        tokenField.tap()
        tokenField.typeText("wrong-token-for-failure")
        audit("w05-05-manual-filled-normal")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.06)).tap()
        let submit = element(app, "l1-submit-connect")
        if submit.waitForExistence(timeout: 4) {
            submitConnect(app)
            // 连接中页抓在途态（不等待落定）
            audit("w05-06-connecting", settle: 0.1)
            // 令牌被拒（401）在普通模式的落点是连接门页（13-connection-gate：电脑名 + 人话
            // 失败行 + 重连 / 重扫），不是 L3 错误码页（l3-* 是协议不兼容 / 中继鉴权 /
            // 空工作区等分叉）。此前候选表只有 l3-*——历轮均静默落 else 分支，失败态门页
            // 从未被截图走查（2026-12-20 小屏验证轮对账发现）；现在门页也作为落定证据
            let failed = firstExisting(
                ["l3-err-code", "l3-btn-retry", "l3-btn-rescan", "l3-btn-delete", "13-connection-gate"],
                timeout: 20)
            if failed != nil {
                audit("w05-07-connect-failed")
            } else {
                print("[walk] 连接失败页 20s 内未出现（落点：其它）")
            }
        }

        // ② 开发者模式：根页 / 帮助页 / 手动页
        launchUnpaired(developerMode: true)
        audit("w05-08-home-dev")
        element(app, "l1-row-help").tap()
        Thread.sleep(forTimeInterval: 0.8)
        audit("w05-09-help-dev")
        goBack()
        element(app, "l1-btn-manual").tap()
        _ = element(app, "l1-field-host").waitForExistence(timeout: 8)
        audit("w05-10-manual-dev")

        // ③ 重连门页：正常配对落盘 → 停替身（桌面不可达）→ 保状态冷启
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "04-tab-chat")
        stub.stop()
        app.terminate()
        app.launchArguments = relaunchArguments()
        app.launch()
        // 门页主钮随错误类别分叉（重连 / 重新扫码更新令牌 / 登录）；容器标识
        // 「13-connection-gate」不再覆盖子元素 identifier（2026-12-20 修），按钮锚点可查
        let gateButton = firstExisting(["13-gate-reconnect", "13-gate-rescan", "13-gate-login"], timeout: 40)
        if gateButton != nil {
            audit("w05-11-gate")
            let offline = element(app, "13-gate-offline")
            if offline.exists {
                offline.tap()
                Thread.sleep(forTimeInterval: 1.0)
                audit("w05-12-gate-offline-browse")
            }
        } else {
            print("[walk] 重连门页 40s 内未出现（落点：\(element(app, "04-tab-chat").exists ? "三 Tab" : "其它")）")
            audit("w05-11-gate-missing")
        }
    }

    // MARK: - W06 活体掉线门页（F-2 回归门，2026-12-21）

    /// 连接成功后**活体掉线**（停替身 → WS 被关）→ 自动重连耗尽 → 门页必须带「上次连接」行。
    /// W05 的门页走的是冷启连接失败路径（服务器从注册表重读，时间正确），测不到这条：活体掉线
    /// 读到的是 mode 持有的服务器，此前是连接前的旧对象 → 首次连接后掉线整行缺失、否则显示的是
    /// 上上次的连接时间（Android 终版包掉线实证发现，双端同构；Android 回归门 =
    /// `AppSessionAssemblyTest.assembly_bootstrapConnect_dropKeepsSnapshot_failureTeardowns`）。
    func testW06_liveDropGateShowsLastConnected() throws {
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "04-tab-chat")
        stub.stop()
        // 掉线 → 「连接已断开 · 正在重连… n/6」循环（退避合计 34s + 每次尝试自身的失败退避）→ 耗尽才出该行
        let gateButton = firstExisting(["13-gate-reconnect"], timeout: 150)
        XCTAssertNotNil(gateButton, "活体掉线 → 自动重连耗尽后应落重连门页（前置）")
        snap("w06-01-live-drop-gate")
        XCTAssertTrue(
            element(app, "13-gate-last-connected").waitForExistence(timeout: 10),
            "活体掉线门页应带「上次连接」行——mode 持有的须是连接成功的落点服务器")
    }

    // MARK: W07 会话页渲染组件全量走查
    //
    // 「主会话界面的每个渲染组件都要检查」：逐个打开替身会话（Markdown 样张 / 工具卡 +
    // 审批卡 / 六类行投影 / 计划卡 / 思考折叠 / 选区引用 / 计划预览 / 提问卡），从消息区
    // 顶部起逐屏下滑截图直到停稳——每种语言 / 外观 / 机型组合下每个组件都有全分辨率产物。

    /// 切回会话 Tab（四 Tab 同挂 ZStack：别的 Tab 在前时列表行仍在树里）
    private func ensureChatTab() {
        let tab = element(app, "04-tab-chat")
        let search = element(app, "04-search")
        for _ in 0..<3 {
            if search.exists, search.isHittable { return }
            if tab.exists { tab.tap() }
            Thread.sleep(forTimeInterval: 0.8)
        }
    }

    /// 行整行落在列表可视区内：顶边在页头之下、底边在 Tab 栏之上。
    /// 离屏已物化的行会报 exists / isHittable = true 但帧是陈旧的——只查 isHittable 会对着
    /// Tab 栏位置合成点击（SE 首跑实证：点「渲染样张」行打到了「待批」Tab，整轮跑偏）。
    private func isOnScreenAbove(_ item: XCUIElement, limit: CGFloat) -> Bool {
        guard item.exists else { return false }
        let frame = item.frame
        let screen = app.frame
        return screen.contains(CGPoint(x: frame.midX, y: frame.midY))
            && frame.minY > 120 && frame.maxY <= limit
    }

    /// 列表里找到并打开指定替身会话；行不可命中（未入索引 / 滚不到）只跳过并打点
    private func openStubSession(_ sessionId: String) -> Bool {
        ensureChatTab()
        let row = element(app, "04-row-\(sessionId)")
        let tabBarTop = element(app, "04-tab-chat").frame.minY - 8
        scrollToTop(swipes: 4)
        for _ in 0..<10 {
            if row.exists, row.isHittable, isOnScreenAbove(row, limit: tabBarTop) { break }
            // 起点取列表中下部：屏幕上部是搜索栏与待批提醒区，从那里起滑会被当成点击
            dragVertically(from: 0.6, to: 0.3)
            Thread.sleep(forTimeInterval: 0.8)
        }
        guard row.exists, row.isHittable, isOnScreenAbove(row, limit: tabBarTop) else {
            print("[walk] skip (会话行不可命中): \(sessionId)")
            return false
        }
        for _ in 0..<3 where !element(app, "05-composer-input").exists {
            guard isOnScreenAbove(row, limit: tabBarTop) else { break }
            row.tap()
            _ = element(app, "05-composer-input").waitForExistence(timeout: 6)
        }
        return wait(element(app, "05-composer-input"), timeout: 8, "会话页应推入：\(sessionId)")
    }

    /// 消息区从顶部起逐屏截图：先下拉回顶（层级停稳即到顶），再每次手指上滑约半屏
    /// （= 内容向下翻页；起点取消息区下部——屏幕中心起滑会被常驻审批卡吞手势，§5-14④），
    /// 层级连续两次不变即到底。
    private func auditConversationTopToBottom(tag: String, maxSteps: Int = 12) {
        /// 小于 20×20 的帧（`{{x, y}, {w, h}}`）——脉动小件不参与签名
        let tinyFrame = try! NSRegularExpression(
            pattern: #"\{\{-?[\d.]+, -?[\d.]+\}, \{([\d.]+), ([\d.]+)\}\}"#)
        /// 层级签名：剔除滚动条数值等每帧必变的行，否则「到底」永远判不出来
        func signature() -> String {
            // 元素地址必须剔除：每次 debugDescription 都重建代理树，`0x…` 地址逐次全换
            // （r21 导出层级逐行 diff：300 行里 279 行只差地址）——不剔除则相邻签名永不相等，
            // 「到底」永远判不出来，每会话恒跑满 12 步（27 分钟/轮）。这才是元凶，
            // 亚像素回弹与脉动头像只是叠加项
            let stripped = app.debugDescription.replacing(#/0x[0-9a-f]+/#, with: "0x")
            // 坐标四舍五入取整：到底后的回弹让相邻两次查询差亚像素（572.0↔572.3）
            let normalized = stripped.replacing(#/(\d+)\.(\d+)/#) { match in
                let fraction = Double(match.2) ?? 0
                let base = Int(match.1) ?? 0
                return "\(base + (fraction >= 5 ? 1 : 0))"
            }
            return normalized
                .split(separator: "\n")
                .filter { line in
                    let text = String(line)
                    if text.contains("滚动条") || text.contains("scroll bar")
                        || text.contains("ScrollBar") || text.contains("value:") { return false }
                    // 剔除脉动小件：助手头像的「朱砂心跳」在 15↔16pt 间往复（r19 层级逐行 diff
                    // 定案：`{{66,386},{15,15}}` ↔ `{{65,385},{16,16}}` 是相邻两帧唯一的差），
                    // 采样相位随机 → 相邻签名永不相等 → 每会话恒跑满 12 步（27 分钟/轮）
                    if let match = tinyFrame.firstMatch(
                        in: text, range: NSRange(text.startIndex..., in: text)),
                       let widthRange = Range(match.range(at: 1), in: text),
                       let heightRange = Range(match.range(at: 2), in: text),
                       let width = Double(text[widthRange]), let height = Double(text[heightRange]),
                       width < 20, height < 20 {
                        return false
                    }
                    return true
                }
                .joined(separator: "\n")
        }
        /// 停稳签名：回弹 / 减速未停时相邻两帧仍差几个点——连采两帧一致才算停稳
        func settledSignature() -> String {
            var current = signature()
            for _ in 0..<3 {
                Thread.sleep(forTimeInterval: 1.2)
                let again = signature()
                if again == current { return current }
                current = again
            }
            return current
        }
        audit("\(tag)-00-open", settle: 1.5)
        var topSignature = ""
        for _ in 0..<14 {
            dragVertically(from: 0.3, to: 0.85)
            Thread.sleep(forTimeInterval: 0.8)
            let current = settledSignature()
            if current == topSignature { break }
            topSignature = current
        }
        audit("\(tag)-01-top", settle: 0.6)
        var previous = ""
        for step in 2...maxSteps {
            dragVertically(from: 0.78, to: 0.28)
            Thread.sleep(forTimeInterval: 1.0)
            let current = settledSignature()
            if current == previous { break }
            audit(String(format: "%@-%02d", tag, step), settle: 0)
            previous = current
        }
    }

    func testW07_renderComponents() throws {
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "04-tab-chat")
        element(app, "04-tab-chat").tap()
        wait(element(app, "04-row-sess-e2e-1"), timeout: 15, "替身会话行应渲染")
        let sessions = [
            ("sess-e2e-render", "render"), ("sess-e2e-1", "tools"), ("sess-e2e-3", "rows"),
            ("sess-e2e-plan", "plan"), ("sess-e2e-think", "think"), ("sess-e2e-usel", "select"),
            ("sess-e2e-exitplan", "exitplan"), ("sess-e2e-ask", "ask"),
        ]
        for (sessionId, short) in sessions {
            guard openStubSession(sessionId) else { continue }
            auditConversationTopToBottom(tag: "w07-\(short)")
            goBack()
            _ = element(app, "04-tab-chat").waitForExistence(timeout: 6)
        }
    }

    // MARK: - 连接替身：会话列表 / 连接态聊天（输入区可用）/ 新建会话 Sheet

    func test07_stubConnectedReadOnlyChat() throws {
        connectStub(app)
        // 连接成功后连接流程自动收起（按钮从可访问性树消失）
        waitDisappear(element(app, "l1-submit-connect"), timeout: 25,
                      "连接成功后应自动收起连接流程")
        // 冷启动重连进主界面（与回归 e2e 同口径，简化：直接等待列表出现替身行或空态）
        if !element(app, "04-row-sess-e2e-1").waitForExistence(timeout: 10) {
            // 冷启动兜底：重新启动 App（已保存服务器自动重连）
            app.terminate()
            app.launchArguments = ["-ZCodeOAuthZaiOrigin", "http://127.0.0.1:\(stub.port)",
                                   "-ZCodeOAuthTokenOrigin", "http://127.0.0.1:\(stub.port)"]
            app.launch()
            _ = element(app, "04-row-sess-e2e-1").waitForExistence(timeout: 15)
                || element(app, "04-empty").waitForExistence(timeout: 6)
        }
        let tabChat = element(app, "04-tab-chat")
        snap("22-stub-chat-list")

        // 替身快照会话详情：历史行 + 工具卡 + 输入区（v3 纠偏：连接态 composer 可用）。
        // connectStub 结束时 UI 停在设置 Tab（门禁第 2 轮实证：步骤截图 22 为设置页）——
        // 四 Tab 同挂 ZStack，行元素跨 Tab 在树（row.exists 为真）但不可命中，必须先切回会话 Tab；
        // tap 带推入效果重试（转场动画期可能落空）
        tabChat.tap()
        wait(element(app, "04-search"), timeout: 8, "应切回会话列表页")
        let row = element(app, "04-row-sess-e2e-1")
        if row.exists {
            var pushed = false
            for _ in 0..<3 where !pushed {
                row.tap()
                pushed = element(app, "05-composer-input").waitForExistence(timeout: 5)
            }
            XCTAssertTrue(pushed, "点击替身会话行应推入会话详情（连接态输入区可用）")
            wait(element(app, "05-toolcard-head-bash"), timeout: 15, "替身历史工具卡应渲染")
            snap("23-stub-chat-readonly")
            assertOnScreen(element(app, "05-composer-input"), "消息输入框应完整在屏内")
            // 替身 sessions-index 快照携 phase=running：连接态 composer 呈「停止」键而非
            // 「发送」键——二者居其一且完整在屏内（2026-12-19 sessions-index 订阅重入根修后
            // 快照真正抵达 Store，运行态才如实上屏；此前订阅被重入.dispose 掐掉、快照丢弃）
            let stopKey = element(app, "05-composer-stop")
            if stopKey.waitForExistence(timeout: 2) {
                assertOnScreen(stopKey, "停止键应完整在屏内")
            } else {
                assertOnScreen(element(app, "05-composer-send"), "发送键应完整在屏内")
            }
            app.navigationBars.buttons.firstMatch.tap()
        }

        // 新建会话 Sheet（完整表单）→ 空标题创建 draft 会话后自动推入聊天详情
        tabChat.tap()
        wait(element(app, "04-act-new"), timeout: 8, "会话页应有新建入口")
        element(app, "04-act-new").tap()
        wait(element(app, "03-input-title"), timeout: 6, "首条任务输入框应出现（连接态完整表单）")
        snap("24-stub-new-conversation-sheet")
        assertOnScreen(element(app, "03-submit-start"), "开始任务按钮应在屏内")
        element(app, "03-submit-start").tap()
        wait(element(app, "05-composer-input"), timeout: 15, "创建会话后应进入聊天详情（输入区可用）")
        snap("23b-stub-empty-chat-readonly")
        assertOnScreen(element(app, "05-composer-input"), "消息输入框应完整在屏内")
        app.navigationBars.buttons.firstMatch.tap()
    }

    // MARK: - 连接替身：设置服务器分区（已连接态）

    func test08_stubSettingsServerSections() throws {
        connectStub(app)
        if !element(app, "12-tab-me").waitForExistence(timeout: 8) {
            app.terminate()
            app.launchArguments = ["-ZCodeOAuthZaiOrigin", "http://127.0.0.1:\(stub.port)",
                                   "-ZCodeOAuthTokenOrigin", "http://127.0.0.1:\(stub.port)"]
            app.launch()
            _ = element(app, "04-row-sess-e2e-1").waitForExistence(timeout: 15)
                || element(app, "04-empty").waitForExistence(timeout: 6)
        }
        element(app, "12-tab-me").tap()
        let serverRow = element(app, "l4-row-server")
        wait(serverRow, timeout: 12, "已连接后设置页应有服务器行")
        waitLabelContains(serverRow, "已连接", 15)
        let brandRow = element(app, "12-brand-name")
        dismissPasswordAlertIfPresent(timeout: 1)
        let tabChat = element(app, "04-tab-chat")
        scrollToReveal(brandRow, bottomLimit: tabChat.frame.minY - 12)
        snap("25-stub-settings-root")
        assertAboveTabBar(brandRow, tabButton: tabChat,
                          "滚动到底后品牌名行不得被 TabBar 遮挡")
        app.swipeDown()
        app.swipeDown()

        // 服务器详情（L5）
        serverRow.tap()
        wait(element(app, "l5-row-token-update"), timeout: 8, "服务器详情应有更新令牌行")
        snap("26-stub-server-detail")
        app.navigationBars.buttons.firstMatch.tap()

        // 账户分区（未登录，连接态）
        element(app, "l4-row-account").tap()
        wait(element(app, "l4-b-card-login"), timeout: 8, "账户页应显示未登录卡")
        snap("27-stub-settings-account")
    }

    // MARK: - 连接替身：决议卡动作钮不得被限高裁切
    //
    // 2026-12-19 用户报障「待批的框固定高度遮住了」（截图：待批 tab 里「拒绝 / 批准执行」
    // 被会话卡底边裁掉一半，批不了 = 卡住）。成因：待批收件箱给每张决议卡套了 240pt
    // 定高内部滚动（竖向 ScrollView 嵌在外层竖向列表里，iOS 上内层拖不动 → 超出部分
    // 不可达）；Phase 2 快捷朱批短语条 + 反馈输入行让审批卡远超 240pt。两个用例分别钉住
    // 待批收件箱（test09）与会话页底部栈（test10，通知点按落地页）。

    /// 替身 permission 决议卡（含反馈输入行 = 最高形态）的批准/拒绝钮：完整落在宿主
    /// 容器内（未被限高裁切）且可命中
    private func assertDecisionActionsNotClipped(container: XCUIElement, shotName: String) {
        let approve = element(app, "05-act-approve")
        let reject = element(app, "05-act-reject")
        wait(approve, timeout: 12, "替身 permission 决议卡应渲染出批准钮")
        wait(reject, timeout: 4, "替身 permission 决议卡应渲染出拒绝钮")
        Thread.sleep(forTimeInterval: 0.8) // 展开转场动画落定
        snap(shotName)
        let card = element(app, "05-approval-card")
        let composer = element(app, "05-composer-input")
        // 量值入日志：容器/卡/双钮/composer 的 frame（限高裁决依据，排障可读）
        print("[clip-audit] screen=\(app.frame) container=\(container.frame) card=\(card.frame) "
              + "approve=\(approve.frame) reject=\(reject.frame) composer=\(composer.exists ? String(describing: composer.frame) : "nil")")
        // frame 断言只能钉「钮在容器内」——祖先限高/裁切**不改变 XCUI frame**：被容器
        // 底边裁掉一半的钮 frame 依旧完整、isHittable 依旧为真（2026-12-19 修复前包实证：
        // 本断言全绿而截图里钮只剩一条边）。真正的可见性由像素采样钉住。
        XCTAssertLessThanOrEqual(
            approve.frame.maxY, container.frame.maxY + 1,
            "批准钮不得越过容器底边（钮底 \(approve.frame.maxY) > 容器底 \(container.frame.maxY)）")
        XCTAssertEqual(approve.frame.maxY, reject.frame.maxY, accuracy: 1,
                       "拒绝/批准钮应同行同高（同一可见带）")
        XCTAssertTrue(approve.isHittable, "批准钮应可命中")
        XCTAssertTrue(reject.isHittable, "拒绝钮应可命中")
        XCTAssertTrue(
            isSealFillVisibleNearBottom(of: approve),
            "批准钮底边应像素级可见（朱磦实底）——被限高容器裁掉时此处是页面/卡片底色")
    }

    /// 元素底边附近是否「像素级可见」：截图像素采样，期望朱磦实底（#D2402E）。
    /// 行序在运行时自校准——位图缓冲的上下方向不做人为假设：按钮中部左右两点（避开居中
    /// 白字）恰在一种行序下为朱磦；两种行序都不是 = 按钮中部本就不可见，直接判不可见。
    /// 随后在已校准行序下采样「底边上方 8pt、左侧 1/5」——祖先裁切最先吃掉这一带。
    private func isSealFillVisibleNearBottom(of item: XCUIElement) -> Bool {
        guard item.exists else { return false }
        let frame = item.frame
        let screen = app.frame
        guard let cg = app.screenshot().image.cgImage else { return false }
        let w = cg.width, h = cg.height
        guard w > 0, h > 0, screen.width > 0, screen.height > 0,
              let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                  space: CGColorSpaceCreateDeviceRGB(),
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return false }
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        guard let raw = ctx.data else { return false }
        let pixels = UnsafeBufferPointer(start: raw.assumingMemoryBound(to: UInt8.self), count: w * h * 4)
        func color(x: CGFloat, y: CGFloat, mirrored: Bool) -> (CGFloat, CGFloat, CGFloat) {
            let px = min(w - 1, max(0, Int(((x - screen.minX) * CGFloat(w) / screen.width).rounded(.down))))
            var py = Int(((y - screen.minY) * CGFloat(h) / screen.height).rounded(.down))
            if mirrored { py = h - 1 - py }
            py = min(h - 1, max(0, py))
            let offset = (py * w + px) * 4
            return (CGFloat(pixels[offset]) / 255, CGFloat(pixels[offset + 1]) / 255,
                    CGFloat(pixels[offset + 2]) / 255)
        }
        func isSeal(_ c: (CGFloat, CGFloat, CGFloat)) -> Bool { c.0 > 0.6 && c.1 < 0.5 && c.0 - c.1 > 0.25 }
        let midY = frame.midY
        let leftX = frame.minX + frame.width * 0.2
        let rightX = frame.minX + frame.width * 0.8
        let upright = isSeal(color(x: leftX, y: midY, mirrored: false))
            && isSeal(color(x: rightX, y: midY, mirrored: false))
        let mirrored = isSeal(color(x: leftX, y: midY, mirrored: true))
            && isSeal(color(x: rightX, y: midY, mirrored: true))
        let mid = color(x: leftX, y: midY, mirrored: false)
        print("[clip-audit] pixel frame=\(frame) mid rgb=\(mid) upright=\(upright) mirrored=\(mirrored)")
        guard upright || mirrored else { return false }
        let bottom = color(x: leftX, y: frame.maxY - 8, mirrored: mirrored)
        print("[clip-audit] pixel bottom-strip rgb=\(bottom)")
        return isSeal(bottom)
    }

    func test09_stubApprovalsInboxDecisionActionsNotClipped() throws {
        stub.permissionFreeText = true
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "09-tab-approvals")
        element(app, "09-tab-approvals").tap()
        let card = element(app, "09-approvals-card-sess-e2e-1")
        // 默认展开首条待批会话（PendingApprovalsCoordinator）
        wait(card, timeout: 15, "待批收件箱应展开替身待批会话卡")
        assertDecisionActionsNotClipped(container: card, shotName: "28-stub-approvals-inbox-card")
        assertOnScreen(element(app, "05-act-approve"), "批准钮应完整在屏内")
    }

    func test10_stubChatPendingApprovalActionsNotClipped() throws {
        stub.permissionFreeText = true
        connectStub(app)
        reachConnectedTabs(tabIdentifier: "04-tab-chat")
        element(app, "04-tab-chat").tap()
        let row = element(app, "04-row-sess-e2e-1")
        wait(row, timeout: 8, "会话列表应有替身会话行")
        var pushed = false
        for _ in 0..<3 where !pushed {
            row.tap()
            pushed = element(app, "05-approval-card").waitForExistence(timeout: 5)
        }
        XCTAssertTrue(pushed, "点击替身会话行应推入会话详情并出现待批卡")
        wait(element(app, "05-composer-input"), timeout: 8, "会话页应显示输入区")
        assertDecisionActionsNotClipped(
            container: element(app, "05-approval-stack"), shotName: "29-stub-chat-pending-approval")
        assertOnScreen(element(app, "05-composer-input"), "composer 应完整在屏内（未被底部栈挤掉）")
    }

    private func waitLabelContains(_ item: XCUIElement, _ text: String, _ timeout: TimeInterval) {
        let expectation = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "label CONTAINS %@", text), object: item)
        XCTAssertEqual(XCTWaiter().wait(for: [expectation], timeout: timeout), .completed,
                       "标签应包含 \(text)")
    }

    /// 等待元素从可访问性树消失
    @discardableResult
    private func waitDisappear(_ item: XCUIElement, timeout: TimeInterval, _ message: String) -> Bool {
        let expectation = XCTNSPredicateExpectation(
            predicate: NSPredicate(format: "exists == false"), object: item)
        let result = XCTWaiter().wait(for: [expectation], timeout: timeout)
        XCTAssertTrue(result == .completed, message)
        return result == .completed
    }

    /// 关掉 iOS「保存密码？」自动填充弹窗（系统级弹出、盖在 App 上，
    /// 双语按钮兼容；不处理会吞掉后续全部手势与断言）
    @discardableResult
    private func dismissPasswordAlertIfPresent(timeout: TimeInterval = 2) -> Bool {
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for label in ["以后", "稍后", "Not Now", "Don’t Save", "Later"] {
            let button = springboard.buttons[label]
            if button.waitForExistence(timeout: timeout) {
                button.tap()
                return true
            }
        }
        return false
    }

    /// 有界轮询键盘收起（收起动画期间 keyboards 仍在树，不能一次 waitForExistence 判定）
    private func waitKeyboardDismiss(timeout: TimeInterval) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if !app.keyboards.firstMatch.exists { return true }
            Thread.sleep(forTimeInterval: 0.1)
        }
        return !app.keyboards.firstMatch.exists
    }

    /// 循环上滑直到元素**整行**露出：顶边在屏内且底边不越过 bottomLimit（nil = 屏幕底；
    /// 断言「不得被 TabBar 遮挡」的调用方传 TabBar 顶边），最多 maxSwipes 次。
    /// - 每次上滑后等 1s 让减速停稳再量帧：0.3s 时列表还在滑，量到的是中途帧
    ///   （2026-12-19 test08 实证：品牌行停在 TabBar 底下 ~40pt 处被判遮挡，其实是没滚到底）。
    /// - 连续两次帧不变 = 已到底，提前收手。
    /// 不用 isHittable 判定（被遮挡/屏外元素可能误报 true）。
    private func scrollToReveal(_ item: XCUIElement, maxSwipes: Int = 6, bottomLimit: CGFloat? = nil) {
        let screen = app.frame
        let limit = bottomLimit ?? screen.maxY
        var lastFrame = CGRect.null
        for _ in 0..<maxSwipes {
            if item.exists {
                let frame = item.frame
                if screen.contains(CGPoint(x: frame.midX, y: frame.minY)), frame.maxY <= limit + 2 {
                    break
                }
            }
            app.swipeUp()
            Thread.sleep(forTimeInterval: 1.0)
            if item.exists, item.frame == lastFrame { break }
            lastFrame = item.exists ? item.frame : .null
        }
    }
}
