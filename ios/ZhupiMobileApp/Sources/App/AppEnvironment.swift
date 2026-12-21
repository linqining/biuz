import SwiftUI

/// 开发者模式（连接页开发向入口 gating）：App 内开关持久化于 AppSettings.developerMode
/// （设置页品牌行连点 7 次切换）；`-ZCodeDevMode` 启动参数为开发构建 / E2E 强制开启
/// 通道（手动连接链路用例依赖该参数保持旧断言面）
enum DeveloperMode {
    static let launchArgument = "-ZCodeDevMode"

    static var forcedByLaunchArgument: Bool {
        ProcessInfo.processInfo.arguments.contains(launchArgument)
    }
}

/// 外观启动参数 `-ZCodeAppearance <system|light|dark>`：UI 走查深色轮的入口。
/// AppSettings 默认浅色且 `.preferredColorScheme` 按存档值强制——系统级
/// `-AppleInterfaceStyle Dark` 对本 App 不生效（2026-12-20 走查第 4 轮实证：整轮截图
/// 仍是纸底浅色）。仅内存覆盖、不主动回写存档（保状态冷启不污染用户偏好；其后用户
/// 改任一设置会随整档落盘，与手选「朱批 · 深色」等效）。
enum AppearanceOverride {
    static let launchArgument = "-ZCodeAppearance"

    static func fromLaunchArguments(_ arguments: [String]) -> AppearanceMode? {
        guard let index = arguments.firstIndex(of: launchArgument),
              index + 1 < arguments.count else { return nil }
        return AppearanceMode(rawValue: arguments[index + 1].lowercased())
    }
}

/// 设置模型：UserDefaults 持久化（外观 / 通知 / 模型 / 思考等级 / 语言）
@MainActor
@Observable
final class AppSettingsModel {
    private let store: SettingsStore

    var value: AppSettings {
        didSet {
            guard oldValue != value else { return }
            store.save(value)
        }
    }

    init(store: SettingsStore) {
        self.store = store
        var loaded = store.load()
        if let override = AppearanceOverride.fromLaunchArguments(ProcessInfo.processInfo.arguments) {
            loaded.appearance = override
        }
        self.value = loaded
    }

    func update(_ mutate: (inout AppSettings) -> Void) {
        mutate(&value)
    }

    /// 开发者模式生效判定（设置开关 || 启动参数强制）
    var effectiveDeveloperMode: Bool {
        value.developerMode || DeveloperMode.forcedByLaunchArgument
    }
}

// MARK: - Tab 项定义

struct TabItemModel: Identifiable {
    let tab: AppRouter.Tab
    let title: String
    let icon: String
    let selectedIcon: String
    let identifier: String

    var id: Int { tab.rawValue }
}

extension TabItemModel {
    /// 图标 22px + 标签 10.5px；选择器沿用三段式 id 标注。
    /// 2026-11-25 重设计裁决 R2：会话 / 待批 / 设置 三 tab——「批」是产品的核心手势，
    /// 待批独立成 tab（跨会话审批收件箱）；任务看板与全局文件页撤除。
    static let all: [TabItemModel] = [
        TabItemModel(tab: .chat, title: String(localized: "会话"),
                     icon: "bubble.left.and.text.bubble.right",
                     selectedIcon: "bubble.left.and.text.bubble.right.fill",
                     identifier: "04-tab-chat"),
        TabItemModel(tab: .approvals, title: String(localized: "待批"),
                     icon: "checkmark.seal",
                     selectedIcon: "checkmark.seal.fill",
                     identifier: "09-tab-approvals"),
        TabItemModel(tab: .settings, title: String(localized: "设置"),
                     icon: "gearshape",
                     selectedIcon: "gearshape.fill",
                     identifier: "12-tab-me"),
    ]
}
