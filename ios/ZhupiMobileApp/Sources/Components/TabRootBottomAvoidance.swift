import SwiftUI
import UIKit

extension EnvironmentValues {
    /// 底栏（连接横幅 + ZCodeTabBar）作为安全区的高度——RootView 在 safeAreaInset 内容上
    /// 实测写入；Tab 根页 ScrollView 经 `tabRootBottomAvoidance()` 消费。模态呈现的设置页
    /// （无底栏）读到的是继承值，故那一路不挂该修饰器。
    @Entry var bottomBarInsetHeight: CGFloat = 0
}

/// Tab 根页 ScrollView 的底栏避让补丁。
///
/// 背景（2026-12-19 UI 走查第 1 轮层级实测，iOS 27.2）：RootView 把底栏挂在
/// `.safeAreaInset(edge: .bottom)` 上，会话 Tab 的 List（UICollectionView）正常收到
/// 89pt 底部 inset（末行停在底栏之上）；但**作为 NavigationStack 根视图的 ScrollView**
/// （设置页 / 待批页）只收到设备安全区 34pt——滚到底时内容底边停在 y=840，末两行
/// （数据来源说明 + 品牌名）被底栏盖住。两页结构相同，同一处失效。
///
/// 修法不写死补多少：读滚动视图**实际生效**的 `contentInsets.bottom`，与「本应生效」的
/// `bottomBarInsetHeight` 对账，只补差额——
///   - 底栏 inset 未作用（实测 34 = 设备安全区）→ 补 55；
///   - 底栏 inset 已作用（89 = 34 + 55，或系统版本不同而祖先 inset 正常传递）→ 补 0，不会双重避让。
/// 对账先扣掉设备自身安全区（Home 指示条），否则会把 34 误读成底栏贡献。
/// `ScrollGeometry` 为 iOS 18+ API：iOS 17 维持祖先 inset 原状。
struct TabRootBottomAvoidance: ViewModifier {
    var enabled = true
    @Environment(\.bottomBarInsetHeight) private var barInsetHeight
    @State private var extraInset: CGFloat = 0
    /// 已补多少的同步账本：对账闭包可能取到上一次 body 的捕获值，经引用类型读当前值，
    /// 保证「补多少就扣多少」——否则补 55 → 量到 89 → 判定已作用 → 撤补 → 回 34，来回抖动。
    @State private var ledger = InsetLedger()
    /// 最近一次量到的 contentInsets.bottom（环境值变化时拿它重算对账）
    @State private var effectiveInset: CGFloat = 0

    /// 对账：只补「本应生效 − 实际生效」的差额
    private func reconcile(_ effective: CGFloat) {
        let baseInset = effective - ledger.applied
        let appliedByBar = baseInset - WindowSafeAreaInsets.bottom
        let target = max(0, barInsetHeight - appliedByBar)
        guard abs(target - ledger.applied) > 0.5 else { return }
        ledger.applied = target
        extraInset = target
    }

    func body(content: Content) -> some View {
        if !enabled {
            content
        } else if #available(iOS 18.0, *) {
            content
                .contentMargins(.bottom, extraInset, for: .scrollContent)
                .onScrollGeometryChange(for: CGFloat.self) { geometry in
                    geometry.contentInsets.bottom
                } action: { _, effective in
                    effectiveInset = effective
                    reconcile(effective)
                }
                // 底栏高度晚于滚动视图首次几何求值到达（三 Tab 常驻，根页 ScrollView 与底栏
                // 同帧建出；RootView 的 GeometryReader 写入晚一拍），而上面的 action 只在
                // contentInsets.bottom **变化**时重跑——小屏设备安全区为 0、contentInsets
                // 恒 0，此后永不重算，避让补丁落空：末三行（数据来源 / 品牌名）被底栏盖住
                // 且不可再滚（2026-12-20 SE 普通模式实证；大屏因 contentInsets 随设备安全区
                // 变化而侥幸重算，开发者模式因键盘升降 inset 而侥幸重算）。环境值变化时用
                // 最近量到的 inset 重算，与到达时序解耦。
                .onChange(of: barInsetHeight) { _, _ in
                    reconcile(effectiveInset)
                }
        } else {
            content
        }
    }
}

final class InsetLedger {
    var applied: CGFloat = 0
}

extension View {
    func tabRootBottomAvoidance(enabled: Bool = true) -> some View {
        modifier(TabRootBottomAvoidance(enabled: enabled))
    }
}

@MainActor
enum WindowSafeAreaInsets {
    /// 当前 key window 的设备底部安全区（Home 指示条）；无 key window 时按 0
    static var bottom: CGFloat {
        for scene in UIApplication.shared.connectedScenes {
            guard let windowScene = scene as? UIWindowScene else { continue }
            if let window = windowScene.windows.first(where: \.isKeyWindow) {
                return window.safeAreaInsets.bottom
            }
        }
        return 0
    }
}
