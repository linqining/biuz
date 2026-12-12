import XCTest
@testable import ZCodeMobile

// MARK: - composer 触发候选面单测（2026-11-26，web promptInputTriggers 四触发对位）
//
// 覆盖：① ChatViewModel.parseComposerTrigger（/ $ # @ 触发解析纯函数）
//       ② RemoteConversationStore.filterSkillsForMentionPanel（enabled + glm 源
//         + 同名 scope 折叠——web skillsMentionProvider.ts:22-38 同规）
//       ③ ComposerBar.pluginMentionMarkdown（[@名称](plugin://id) 载体转义）

final class ComposerTriggerTests: XCTestCase {

    // MARK: ① 触发解析

    func testParseComposerTriggerSymbolsAndQueries() {
        // 三触发符 + @ + 裸触发符（空 query = 呈现全量候选）
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("/")?.symbol, "/")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("/")?.query, "")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("$")?.symbol, "$")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("#")?.symbol, "#")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("@")?.symbol, "@")
        // token 字符集（字母数字 `.` `_` `-`），大小写归一
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("/go")?.query, "go")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("$Code-Review")?.query, "code-review")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("#sess_09c6b03")?.query, "sess_09c6b03")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("/a.b_c-d1")?.query, "a.b_c-d1")
        // 含空格 = 进入参数段，退出候选
        XCTAssertNil(ChatViewModel.parseComposerTrigger("/go now"))
        XCTAssertNil(ChatViewModel.parseComposerTrigger("$sk "))
        // 其它符号不触发
        XCTAssertNil(ChatViewModel.parseComposerTrigger("!cmd"))
        XCTAssertNil(ChatViewModel.parseComposerTrigger(""))
        // 路径斜杠不触发（触发符前必须是行首或空白）
        XCTAssertNil(ChatViewModel.parseComposerTrigger("a/b"))
        XCTAssertNil(ChatViewModel.parseComposerTrigger("src/main.swift"))
        // 尾随空白 = 已选完，菜单收起
        XCTAssertNil(ChatViewModel.parseComposerTrigger("/goal "))
    }

    /// 触发符可在**文本任意位置**（2026-11-28 用户「slash command 在 web 是文本中任何
    /// 地方都可以，app 只有会话一开始才生效」）。
    ///
    /// web ACTIVE_TRIGGER_RE 只看光标前那个 token 的首字符；移动端此前 `draft.first`
    /// 锚定，句中永不触发。本组锁住新语义，并覆盖「路径斜杠误触发」的反例。
    func testParseComposerTriggerWorksMidText() {
        // 空白后的触发符
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("看下 /plan")?.symbol, "/")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("看下 /plan")?.query, "plan")
        // 触发符在句中但后面还有字（同一 token）→ 不是候选段，不触发
        XCTAssertNil(ChatViewModel.parseComposerTrigger("先做 A 再做 /goal 新目标"))
        // 句中触发符且它是最后一个 token → 触发
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("先做 A 再做 /goal")?.query, "goal")
        // 换行后的触发符（多行草稿）
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("第一行\n$code-review")?.symbol, "$")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("第一行\n$code-review")?.query, "code-review")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("abc\n#sess_09c6")?.query, "sess_09c6")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("正文 @file")?.symbol, "@")
        // 取「最后一个」token（用户正在输入的那段）
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("/go /pl")?.query, "pl")
        XCTAssertEqual(ChatViewModel.parseComposerTrigger("/go /plan")?.query, "plan")
        // 句中但尾随空格 → 已选完，不触发
        XCTAssertNil(ChatViewModel.parseComposerTrigger("看下 /plan 然后"))
        // 句中触发符后是非法字符 → 不触发
        XCTAssertNil(ChatViewModel.parseComposerTrigger("比值 a/b 与 c/d"))
    }

    // MARK: ①b 工作中时长格式（2026-11-28 用户「web 底下有工作中和时间」）

    /// web ConversationComposer 的「工作中 {时长}」档位：<60s 用秒，<60min 用分秒，
    /// 其余用时分秒（用户截图第三条即 `工作中 1 时 47 分 2 秒`）。
    func testFormatWorkingDurationTiers() {
        XCTAssertEqual(ComposerBar.formatWorkingDuration(0), "0 秒")
        XCTAssertEqual(ComposerBar.formatWorkingDuration(59), "59 秒")
        XCTAssertEqual(ComposerBar.formatWorkingDuration(60), "1 分 0 秒")
        XCTAssertEqual(ComposerBar.formatWorkingDuration(3599), "59 分 59 秒")
        XCTAssertEqual(ComposerBar.formatWorkingDuration(3600), "1 时 0 分 0 秒")
        // 用户截图实例：1 时 47 分 2 秒 = 6422s
        XCTAssertEqual(ComposerBar.formatWorkingDuration(6422), "1 时 47 分 2 秒")
        // 负数/异常值不外泄
        XCTAssertEqual(ComposerBar.formatWorkingDuration(-5), "0 秒")
    }

    // MARK: ② 技能过滤（同名折叠 workspace>plugin>user + glm 源 + enabled）

    func testSkillFilterKeepsEnabledGlmSourcesAndFoldsDuplicatesByScope() {
        let skills = [
            SkillInfo(id: "glm:workspace:/a", name: "review", description: "工作区版",
                      path: "/a/SKILL.md", scope: "workspace", enabled: true, pluginName: nil),
            SkillInfo(id: "glm:user:/u", name: "review", description: "用户版",
                      path: "/u/SKILL.md", scope: "user", enabled: true, pluginName: nil),
            // 同名折叠：workspace(0) < plugin(1) < user(2)——workspace 优先保留
            SkillInfo(id: "x:other:/b", name: "other", description: "非 glm 源",
                      path: "/opt/x/SKILL.md", scope: "workspace", enabled: true, pluginName: nil),
            // 路径形态 glm 源（id 无 glm: 前缀也放行）
            SkillInfo(id: "path-only:/c", name: "pathskill", description: "路径命中",
                      path: "/home/u/.zcode/skills/pathskill/SKILL.md", scope: "user", enabled: true, pluginName: nil),
            // 插件缓存路径 + plugin scope 直放
            SkillInfo(id: "cache:/d", name: "cacheskill", description: "插件缓存",
                      path: "/root/.zcode/cli/plugins/cache/z/SKILL.md", scope: "user", enabled: true, pluginName: nil),
            SkillInfo(id: "p:/e", name: "plugskill", description: "插件 scope",
                      path: "/anywhere/SKILL.md", scope: "plugin", enabled: true, pluginName: "seal"),
            // disabled 不出现
            SkillInfo(id: "glm:workspace:/f", name: "disabled", description: "关停",
                      path: "/f/SKILL.md", scope: "workspace", enabled: false, pluginName: nil),
        ]
        let filtered = RemoteConversationStore.filterSkillsForMentionPanel(skills)
        XCTAssertEqual(filtered.map(\.name), ["review", "pathskill", "cacheskill", "plugskill"])
        XCTAssertEqual(filtered.first?.description, "工作区版")
    }

    // MARK: ③ 插件提及载体

    func testPluginMentionMarkdownEscapesLabel() {
        XCTAssertEqual(
            ComposerBar.pluginMentionMarkdown("朱批工具", pluginId: "seal@official"),
            "[@朱批工具](plugin://seal@official)")
        XCTAssertEqual(
            ComposerBar.pluginMentionMarkdown("wei [rd]\\name", pluginId: "w@o"),
            "[@wei \\[rd\\]\\\\name](plugin://w@o)")
    }
}
