import SwiftUI
import UIKit

// MARK: - 状态胶囊：22px 高、11px/600、999 圆角、6px 状态点

enum PillKind {
    case run, wait, done, err, tag
    var fg: Color {
        switch self {
        case .run: return T.blue
        case .wait: return T.orange
        case .done: return T.accentText
        case .err: return T.red
        case .tag: return T.text2
        }
    }
    var bg: Color {
        switch self {
        case .run: return T.blueDim
        case .wait: return T.orangeDim
        case .done: return T.accentDim
        case .err: return T.redDim
        case .tag: return T.bgInput
        }
    }
}

struct StatusPill: View {
    let text: String
    let kind: PillKind
    var compact: Bool = false

    var body: some View {
        HStack(spacing: 4) {
            Circle().fill(kind.fg).frame(width: 6, height: 6)
            Text(text)
                .font(T.font(11, .semibold))
                .foregroundColor(kind.fg)
                .lineLimit(1)
        }
        .padding(.horizontal, compact ? 7 : 9)
        .padding(.vertical, compact ? 2 : 3)
        .frame(minHeight: compact ? 18 : 22)
        // 状态胶囊不参与压缩：挤在窄行里会被截成「Awaiting a…」（2026-12-21 SE 英文
        // 计划审批卡头实拍）——状态词被截比换行更伤，按理想宽占位让标题让位
        .fixedSize()
        .background(kind.bg)
        .clipShape(Capsule())
    }
}

extension TaskStatus {
    var pillKind: PillKind {
        switch self {
        case .running: return .run
        case .waiting: return .wait
        case .done: return .done
        case .failed: return .err
        }
    }
    var label: String {
        switch self {
        case .running: return String(localized: "运行中")
        case .waiting: return String(localized: "待操作")
        case .done: return String(localized: "已完成")
        case .failed: return String(localized: "失败")
        }
    }
}

// MARK: - 数字徽章（Tab 三色徽章，16px，前景 --badge-fg）

struct TabBadge: View {
    let count: Int
    let color: Color

    var body: some View {
        Text("\(count)")
            .font(T.font(10, .bold))
            .foregroundColor(T.badgeFg)
            .padding(.horizontal, 4)
            .frame(minWidth: 16, minHeight: 16)
            .background(color)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(T.bgCard, lineWidth: 1.5))
    }
}

// MARK: - 按钮

struct PrimaryButton: View {
    // G-007：LocalizedStringKey 使字面量标题走 Localizable 查表（调用点全为字面量，已核对）
    let title: LocalizedStringKey
    var identifier: String = ""
    /// 品牌入口主 CTA 用朱磦（2026-11-25 用户「按钮配色不对」：连接页扫码钮为墨黑，
    /// 与主印/登录主钮不成对）。规则：**入口页**主 CTA=seal/onSeal；**流程内**主按钮
    /// 保持墨 accent（印色只给入口与落笔语义，design-spec §2）
    var sealStyle = false
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(T.font(15, .semibold))
                .foregroundColor(sealStyle ? T.onSeal : T.onAccent)
                .frame(maxWidth: .infinity, minHeight: 48)
                .background(sealStyle ? T.seal : T.accent)
                .clipShape(RoundedRectangle(cornerRadius: T.rM))
        }
        .buttonStyle(PressableButtonStyle(ctaHaptic: true))
        .accessibilityIdentifier(identifier)
    }
}

/// 文字链接类动作：min-height 44 热区（padding 外扩法）
struct TextActionButton: View {
    let title: LocalizedStringKey
    var tint: Color = T.accentText
    var action: () -> Void
    var identifier: String = ""

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(T.font(13, .medium))
                .foregroundColor(tint)
                .frame(maxWidth: .infinity, minHeight: 44)
        }
        .accessibilityIdentifier(identifier)
    }
}

/// 按压实动效（对齐 brand/seal/motion-spec 与 Android Motion.kt）：
/// 90ms 按下 / 140ms 回弹，scale 0.96 压实、无透明度闪烁、cubic-bezier(0.22, 0.68, 0.32, 1)；
/// 遵循系统减弱动态效果；仅主 CTA 开启按下轻击触觉。
struct PressableButtonStyle: ButtonStyle {
    var ctaHaptic: Bool = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.96 : 1)
            .animation(
                reduceMotion
                    ? nil
                    : .timingCurve(0.22, 0.68, 0.32, 1, duration: configuration.isPressed ? 0.09 : 0.14),
                value: configuration.isPressed
            )
            .onChange(of: configuration.isPressed) { _, pressed in
                if pressed && ctaHaptic {
                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                }
            }
    }
}

// MARK: - spinner（1s 线性旋转）

struct SpinnerView: View {
    // 2026-11-25 UIUX 审查（用户「这个转圈还是绿色的，是之前版本的设计语言」）：
    // 默认色由旧版绿 #46bf72 改中性钤灰（T.text3）——转圈是「进行中」不是「成功」，
    // 绿色属旧设计语言；品牌场合（连接中卡）显式传 T.seal
    var color: Color = T.text3
    var size: CGFloat = 18
    @State private var rotating = false

    var body: some View {
        Circle()
            .stroke(color.opacity(0.28), lineWidth: 2)
            .overlay(
                Circle()
                    .trim(from: 0, to: 0.3)
                    .stroke(color, style: StrokeStyle(lineWidth: 2, lineCap: .round))
                    .rotationEffect(.degrees(rotating ? 360 : 0))
            )
            .frame(width: size, height: size)
            .onAppear {
                withAnimation(.linear(duration: 1).repeatForever(autoreverses: false)) {
                    rotating = true
                }
            }
    }
}

/// V-08：流式输出光标（2×15pt 朱砂竖向落笔游标，告别终端荧光绿块）
struct BlinkingCursor: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var visible = true

    var body: some View {
        RoundedRectangle(cornerRadius: 1)
            .fill(T.seal)
            .frame(width: 2, height: 15)
            .opacity(reduceMotion ? 1 : (visible ? 1 : 0.18))
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.easeInOut(duration: 0.5).repeatForever(autoreverses: true)) {
                    visible = false
                }
            }
    }
}

typealias StreamingCursorView = BlinkingCursor

// MARK: - 空态 / 加载态（一律不用骨架屏）

struct EmptyStateView: View {
    let icon: String
    let title: String
    let detail: String
    var cta: String? = nil
    var ctaAction: () -> Void = {}
    var ctaIdentifier: String = ""

    var body: some View {
        VStack(spacing: T.sp2) {
            Image(systemName: icon)
                .font(.system(size: 24))
                .foregroundColor(T.text3)
                .frame(width: 56, height: 56)
                .background(T.bgInput)
                .clipShape(Circle())
            Text(title)
                .font(T.fontSerif(16, .semibold))
                .foregroundColor(T.text)
            Text(detail)
                .font(T.font(12))
                .foregroundColor(T.text3)
                .multilineTextAlignment(.center)
            if let cta {
                Button(action: ctaAction) {
                    Text(cta)
                        .font(T.font(13, .semibold))
                        .foregroundColor(T.onAccent)
                        .padding(.horizontal, T.sp4)
                        .frame(minHeight: 44)
                        .background(T.accent)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .padding(.top, T.sp1)
                .accessibilityIdentifier(ctaIdentifier)
            }
        }
        .padding(T.sp6)
        .frame(maxWidth: .infinity)
    }
}

struct CenterLoadingView: View {
    let text: LocalizedStringKey
    var identifier: String = "loading-center"
    /// 最小高度（默认 240 供卡内嵌用；全屏态传 nil 让容器决定——用户 2026-11-29
    /// 「正在同步会话改成全屏」：240 会把纸底压成中间一条，上下露出系统白）
    var minHeight: CGFloat? = 240

    var body: some View {
        VStack(spacing: T.sp3) {
            SpinnerView(size: 28)
            Text(text)
                .font(T.font(12))
                .foregroundColor(T.text3)
        }
        .frame(maxWidth: .infinity, maxHeight: minHeight == nil ? .infinity : nil)
        .frame(minHeight: minHeight)
        .accessibilityIdentifier(identifier)
    }
}

// MARK: - 分段控件（容器 bg-input 12px，段高 ≥44）

struct ZSegmentedPicker<Item: Hashable>: View {
    let items: [Item]
    let label: (Item) -> String
    @Binding var selection: Item
    var identifierPrefix: String = "seg"

    var body: some View {
        HStack(spacing: 4) {
            ForEach(items, id: \.self) { item in
                Button {
                    withAnimation(.easeOut(duration: 0.18)) { selection = item }
                } label: {
                    Text(label(item))
                        .font(T.font(13, selection == item ? .semibold : .regular))
                        .foregroundColor(selection == item ? T.text : T.text2)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background {
                            if selection == item {
                                RoundedRectangle(cornerRadius: T.rS)
                                    .fill(T.bgElevated)
                                    
                            }
                        }
                }
                .accessibilityIdentifier("\(identifierPrefix)-\(label(item).lowercased())")
            }
        }
        .padding(4)
        .background(T.bgInput)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
    }
}

// MARK: - 搜索框（44px、16px 字号防缩放）

struct SearchField: View {
    @Binding var text: String
    var placeholder: String = String(localized: "搜索")
    var identifier: String = "search"

    var body: some View {
        HStack(spacing: T.sp2) {
            Image(systemName: "magnifyingglass")
                .font(.system(size: 14))
                .foregroundColor(T.text3)
            TextField(placeholder, text: $text)
                .font(T.font(16))
                .foregroundColor(T.text)
                .autocorrectionDisabled()
                .accessibilityIdentifier(identifier + "-input")
            if !text.isEmpty {
                Button {
                    text = ""
                } label: {
                    Image(systemName: "xmark.circle.fill")
                        .font(.system(size: 14))
                        .foregroundColor(T.text3)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
            }
        }
        .padding(.horizontal, T.sp3)
        .padding(.vertical, 4)
        .frame(minHeight: 44)
        .background(T.bgInput)
        .clipShape(Capsule())
        // 容器声明为「包含子元素」：否则整行被合成为单一可访问性元素，
        // 内部输入框的 identifier（<id>-input）不暴露，e2e 无法定位输入（门禁第 1 轮实证）
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }
}

// MARK: - 卡片容器

struct CardBackground: ViewModifier {
    var padding: CGFloat = 14

    func body(content: Content) -> some View {
        content
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(T.bgCard)
            .clipShape(RoundedRectangle(cornerRadius: T.rM))
            .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
    }
}

extension View {
    func card(padding: CGFloat = 14) -> some View {
        modifier(CardBackground(padding: padding))
    }
}

// MARK: - 头像（朱批品牌主印，废除白字抠 Z）

struct AgentAvatar: View {
    var size: CGFloat = 40

    var body: some View {
        Group {
            if UIImage(named: "ZhupiSeal") != nil {
                Image("ZhupiSeal")
                    .resizable()
                    .interpolation(.high)
                    .scaledToFit()
            } else {
                Image(systemName: "seal.fill")
                    .font(.system(size: size * 0.54, weight: .semibold))
                    .foregroundColor(T.seal)
                    .frame(width: size, height: size)
                    .background(T.bgInput)
                    .clipShape(RoundedRectangle(cornerRadius: size * 0.28))
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

// MARK: - 进度细条

struct ThinProgressBar: View {
    let progress: Double
    var height: CGFloat = 3
    var tint: Color = T.blue

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule().fill(T.bgInput)
                Capsule().fill(tint).frame(width: proxy.size.width * min(max(progress, 0), 1))
            }
        }
        .frame(height: height)
    }
}

// MARK: - V-10 品牌签名：5s lub-dub 朱砂双搏心跳在线点

struct HeartbeatOnlineDot: View {
    var isOnline: Bool = true
    var size: CGFloat = 6
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var haloScale: CGFloat = 1.0
    @State private var haloOpacity: Double = 0.0

    var body: some View {
        ZStack {
            if isOnline && !reduceMotion {
                Circle()
                    .stroke(T.seal.opacity(0.45), lineWidth: 1.2)
                    .frame(width: size, height: size)
                    .scaleEffect(haloScale)
                    .opacity(haloOpacity)
            }
            Circle()
                .fill(isOnline ? T.seal : T.text3)
                .frame(width: size, height: size)
        }
        .frame(width: size, height: size)
        .task(id: isOnline && !reduceMotion) {
            guard isOnline && !reduceMotion else {
                haloScale = 1.0
                haloOpacity = 0.0
                return
            }
            // 5s 周期：0..0.65s 双搏 lub-dub，随后静息 4.35s（低功耗且不阻塞 XCUITest 空闲检测）
            while !Task.isCancelled {
                haloScale = 1.0
                haloOpacity = 0.68
                withAnimation(.easeOut(duration: 0.18)) {
                    haloScale = 2.15
                    haloOpacity = 0.0
                }
                try? await Task.sleep(nanoseconds: 250_000_000)
                if Task.isCancelled { break }
                haloScale = 1.0
                haloOpacity = 0.55
                withAnimation(.easeOut(duration: 0.24)) {
                    haloScale = 2.35
                    haloOpacity = 0.0
                }
                try? await Task.sleep(nanoseconds: 4_750_000_000)
            }
        }
        .accessibilityHidden(true)
    }
}

// MARK: - U-09 代码与 Diff 一键「自动换行」切换胶囊

struct CodeWrapTogglePill: View {
    var identifier: String = "code-wrap-toggle"
    var compact: Bool = false

    var body: some View {
        let values = CodePreviewSettingsState.shared.values
        let wrapped = values.wrapLongLines
        Button {
            var next = CodePreviewSettings.read()
            next.wrapLongLines.toggle()
            CodePreviewSettings.write(next)
            UISelectionFeedbackGenerator().selectionChanged()
        } label: {
            HStack(spacing: 4) {
                Image(systemName: wrapped ? "text.line.first.and.arrowtriangle.forward" : "arrow.left.and.right.text.vertical")
                    .font(.system(size: 11, weight: .semibold))
                Text("自动换行")
                    .font(T.font(11, .semibold))
            }
            .foregroundColor(wrapped ? T.text : T.text2)
            .padding(.horizontal, compact ? 8 : 10)
            .padding(.vertical, compact ? 4 : 6)
            .background(wrapped ? T.bgElevated : T.bgInput)
            .clipShape(Capsule())
            .overlay(
                Capsule()
                    .stroke(wrapped ? T.borderStrong : T.border, lineWidth: 1)
            )
            .frame(minHeight: compact ? 32 : 36)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(identifier)
    }
}
