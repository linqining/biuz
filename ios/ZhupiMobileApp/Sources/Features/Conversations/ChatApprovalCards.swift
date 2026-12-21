import SwiftUI

// MARK: - 权限审批 optionId 推导（A-3；两处权限 UI 共用：
// 会话内 ApprovalInteractionCard 与任务页 ApprovalSheetView）
//
// web 四族词表 allowOnce/allowAlways/rejectOnce/rejectAlways（bundle 归一化函数
// dQ 实证：小写包含 allow|approve → allow 族、reject|deny → reject 族、含 always
// 升 Always 档，否则 custom）。应答 answer={optionId}——优先回传服务端原生
// optionId（web 调用点 {optionId: t.optionId}，按钮即选项）；options 空时按
// 拼规范 id：(approved ? "allow" : "reject") + (always ? "Always" : "Once")。

enum PermissionFamily {
    case allowOnce, allowAlways, rejectOnce, rejectAlways, custom
}

struct PermissionOptionMatrix: Equatable {
    let allowOnce: RemoteInteractionOption?
    let allowAlways: RemoteInteractionOption?
    let rejectOnce: RemoteInteractionOption?
    let rejectAlways: RemoteInteractionOption?
    /// 全非四族 options（单选即决形态：chips 即选项，点选即发原生 id）
    let customOptions: [RemoteInteractionOption]

    init(options: [RemoteInteractionOption]) {
        var once = RemoteInteractionOption?.none
        var always = RemoteInteractionOption?.none
        var rOnce = RemoteInteractionOption?.none
        var rAlways = RemoteInteractionOption?.none
        var custom: [RemoteInteractionOption] = []
        for option in options {
            switch Self.family(of: option) {
            case .allowOnce:
                if once == nil {
                    once = option
                } else if once?.id != option.id {
                    // U6：同族异 id（如 allowSession 与 allowOnce/allowAlways 并存）不静默吞弃，转入 customOptions 直选
                    custom.append(option)
                }
            case .allowAlways:
                if always == nil {
                    always = option
                } else if always?.id != option.id {
                    custom.append(option)
                }
            case .rejectOnce:
                if rOnce == nil {
                    rOnce = option
                } else if rOnce?.id != option.id {
                    custom.append(option)
                }
            case .rejectAlways:
                if rAlways == nil {
                    rAlways = option
                } else if rAlways?.id != option.id {
                    custom.append(option)
                }
            case .custom:
                custom.append(option)
            }
        }
        // CLI 下发单个 "deny" 时，始终允许档的拒绝方向同样映射到 "deny"（与 Android P2 对齐）
        if rAlways == nil, let rOnce, rOnce.kind == "deny" || rOnce.id.lowercased() == "deny" {
            rAlways = rOnce
        }
        allowOnce = once
        allowAlways = always
        rejectOnce = rOnce
        rejectAlways = rAlways
        customOptions = custom
    }

    /// 优先按上游规范 `option.kind` 归桶，缺省回退 `family(of: id)`；
    /// 识别 `allowSession` 为 `.allowAlways` 候选（与 `allowAlways` 共存时后者进 `customOptions` 保留不丢失）。
    static func family(of option: RemoteInteractionOption) -> PermissionFamily {
        switch option.kind {
        case "allowOnce": return .allowOnce
        case "allowAlways": return .allowAlways
        case "deny": return .rejectOnce
        case "custom": return .custom
        default: return family(of: option.id)
        }
    }

    /// web dQ 同款归一（子串判定，兼容 always allow / allowSession 等变体写法）
    static func family(of id: String) -> PermissionFamily {
        let normalized = id.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let isAllow = normalized.contains("allow") || normalized.contains("approve")
        let isReject = normalized.contains("reject") || normalized.contains("deny")
        let isAlways = normalized.contains("always") || normalized.contains("session")
        if isAllow && isAlways { return .allowAlways }
        if isAllow { return .allowOnce }
        if isReject && isAlways { return .rejectAlways }
        if isReject { return .rejectOnce }
        return .custom
    }

    /// 无任一四族命中（服务端 options 全为自定义档）
    var isAllCustom: Bool {
        allowOnce == nil && allowAlways == nil && rejectOnce == nil && rejectAlways == nil
    }

    /// 档位可见性：仅本次 ⇔ allowOnce/rejectOnce 任一在场；始终允许
    /// ⇔ allowAlways/rejectAlways 任一在场。无四族时两档恒可见（规则 2 默认形态，
    /// 该形态下方向钮恒可用、optionId 走拼接）。
    var showsOnceChip: Bool { isAllCustom || allowOnce != nil || rejectOnce != nil }
    var showsAlwaysChip: Bool { isAllCustom || allowAlways != nil || rejectAlways != nil }

    /// 方向钮可用性（混合态核心）：选中档对应方向的四族项不在场则禁用
    /// （拼出即词表外 optionId，必被服务端拒）
    func canDecide(approved: Bool, always: Bool) -> Bool {
        guard !isAllCustom else { return true }
        if approved { return always ? allowAlways != nil : allowOnce != nil }
        return always ? rejectAlways != nil : rejectOnce != nil
    }

    /// 应答 optionId：优先服务端原生 id；无四族（options 空）拼规范 id；
    /// 组合无效（该方向四族缺席）返回 nil——调用方不出手
    func optionId(approved: Bool, always: Bool) -> String? {
        let matched = approved
            ? (always ? allowAlways : allowOnce)
            : (always ? rejectAlways : rejectOnce)
        if let matched { return matched.id }
        guard isAllCustom else { return nil }
        return (approved ? "allow" : "reject") + (always ? "Always" : "Once")
    }

    /// 默认档：首个两方向齐全的档；无齐全档选首个可见档
    func defaultScopeAlways() -> Bool {
        if canDecide(approved: true, always: false), canDecide(approved: false, always: false) {
            return false
        }
        if canDecide(approved: true, always: true), canDecide(approved: false, always: true) {
            return true
        }
        return !showsOnceChip && showsAlwaysChip
    }
}

// MARK: - 连接态审批卡（pendingInteractions.permission 投影：命令/路径/影响结构化排版）
//
// 会话页底部栈的限高滚动在 ChatView 的 safeAreaInset 内联实现（限高取屏高 46%，足以
// 容纳最高形态审批卡；多卡/小屏溢出时内部可滚）。待批收件箱不套限高——卡片在外层滚动
// 列表里按自然高度展开（2026-12-19「待批的框固定高度遮住了」根修，见 PendingApprovalsView
// 注释）。

/// V-12：待批收件箱内嵌态去二重外框修饰器（embedded=true 时剥离内层重复卡片框，消除四层框套框）
struct DecisionCardContainerModifier: ViewModifier {
    var embedded: Bool

    func body(content: Content) -> some View {
        if embedded {
            content
                .padding(.vertical, T.sp1)
        } else {
            content
                .padding(T.sp3)
                .background(T.bgCard)
                .clipShape(RoundedRectangle(cornerRadius: T.rM))
                .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
        }
    }
}

/// P-12：单手快捷朱批短语胶囊条（审批反馈框与聊天输入栏复用）
struct QuickSealPhrasesBar: View {
    static let defaultPhrases: [String] = [
        String(localized: "继续"),
        String(localized: "先给方案别改代码"),
        String(localized: "补上单测并验证"),
        String(localized: "只改当前文件"),
    ]

    var identifierPrefix: String = "05-quick-phrase"
    let onSelect: (String) -> Void

    var body: some View {
        // 溢出侧渐隐（r22 SE 英文实拍：第二枚「Propose a plan first without changing co…」硬切在
        // 卡缘、无「可横滑」提示——§5-30⑥ D30 同语义；掩码不叠色，宿主底色随意）
        EdgeFadedHorizontalStrip {
            HStack(spacing: T.sp2) {
                ForEach(Array(Self.defaultPhrases.enumerated()), id: \.offset) { idx, phrase in
                    Button {
                        UISelectionFeedbackGenerator().selectionChanged()
                        onSelect(phrase)
                    } label: {
                        Text(phrase)
                            .font(T.font(12, .medium))
                            .foregroundColor(T.text2)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 5)
                            .background(T.bgElevated)
                            .clipShape(Capsule())
                            .overlay(Capsule().stroke(T.border, lineWidth: 1))
                            .frame(minHeight: 36)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("\(identifierPrefix)-\(idx)")
                }
            }
        }
    }
}

struct ApprovalInteractionCard: View {
    // 2026-11-25 待批 tab 批2：协议化（InteractionDeciding）——会话页与待批页共用本卡；
    // 观察依赖经 @Observable 属性读取照常生效（卡内无 binding，@Bindable 已不需要）
    var viewModel: any InteractionDeciding
    let interaction: RemotePendingInteraction
    /// U-01：卡内输入框焦点变化回调（聚焦时宿主自动隐藏底部 ComposerBar 与 QueueBar，保住审批动作钮）
    var onInputFocusChange: ((Bool) -> Void)? = nil
    /// V-12：内嵌于待批收件箱折卡时剥离内层重复外框
    var embedded: Bool = false

    /// 授权范围两档（A-3：原 task 档在 wire 四族值域无对应，删除；
    /// 服务端携带等效自定义 id 时经 customOptions 直选呈现，不进两步矩阵）
    enum AuthScope: String, CaseIterable, Identifiable {
        case once, always
        var id: String { rawValue }
        var label: String {
            switch self {
            case .once: return String(localized: "仅本次")
            case .always: return String(localized: "始终允许")
            }
        }
        var identifier: String {
            switch self {
            case .once: return "05-choice-once"
            case .always: return "05-choice-always"
            }
        }
    }

    private var matrix: PermissionOptionMatrix {
        PermissionOptionMatrix(options: interaction.options)
    }

    @State private var scope: AuthScope = .once
    @State private var deciding = false
    // P2-7B「稍后处理」进行中（批准/拒绝同步 disabled，deciding 机制同款）
    @State private var snoozing = false
    // 旧桌面端无 snooze 命令（viewModel 依回执宽容判定）→ 按钮降级纯关闭
    @State private var snoozeUnsupported = false
    // A-3/U-5：决议失败如实回显（回执拒绝/未送达），按钮恢复可点、卡片不撤
    @State private var decisionError: String?
    // G21（2026-11-25）：拒绝反馈原文（freeText=true 才显示输入行；仅拒绝时携带）
    @State private var feedbackText = ""
    @FocusState private var feedbackFocused: Bool
    @Environment(AppSettingsModel.self) private var appSettings

    /// G21 / U6：反馈行在场判定（web PermissionDialog.tsx:631 hasFeedbackInput 同构——
    /// request.freeText === true 或存在工作流 refine 选项时展示）
    private var showsFeedbackInput: Bool {
        let hasRefine = matrix.customOptions.contains { $0.id.lowercased() == "refine" }
        return hasRefine
            || (interaction.permissionFreeText && (matrix.canDecide(approved: false, always: scope == .always) || !interaction.options.isEmpty))
    }

    /// 判定自定义选项是否属于批准语义（refine / deny / reject 不盖批准朱印）
    private static func isApprovalOption(_ option: RemoteInteractionOption) -> Bool {
        if option.kind == "deny" { return false }
        let normalized = option.id.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if normalized == "refine" || normalized.contains("reject") || normalized.contains("deny") || normalized == "cancel" {
            return false
        }
        return true
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(spacing: T.sp2) {
                Image(systemName: "shield.lefthalf.filled")
                    .font(.system(size: 13))
                    .foregroundColor(T.orange)
                let isRejectedStamp = viewModel.stampHolds[interaction.id]?.approved == false
                Text("关键操作待批准")
                    .font(T.fontSerif(15, .semibold))
                    .foregroundColor(isRejectedStamp ? T.text2 : T.text)
                    .strikethrough(isRejectedStamp, color: T.text2)
                Spacer()
                StatusPill(text: String(localized: "待审批"), kind: .wait, compact: true)
            }
            if let title = interaction.title, !title.isEmpty {
                structureRow(icon: "wrench.and.screwdriver", label: String(localized: "类型"), value: title)
            }
            if let command = interaction.command, !command.isEmpty {
                // 长命令横向滚动，溢出侧渐隐（同 QuickSealPhrasesBar，r22 渲染走查清查）
                EdgeFadedHorizontalStrip {
                    Text(command)
                        .font(T.mono(12))
                        .foregroundColor(T.text)
                        .padding(T.sp2)
                        .frame(minWidth: 0, alignment: .leading)
                        .background(T.bgCode)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                }
                .accessibilityIdentifier("05-approval-cmd")
            }
            if let path = interaction.path, !path.isEmpty {
                structureRow(icon: "folder", label: String(localized: "路径"), value: path)
            }
            if let impact = interaction.impact, !impact.isEmpty {
                HStack(spacing: T.sp1) {
                    Image(systemName: "info.circle")
                        .font(.system(size: 11))
                        .foregroundColor(T.orange)
                    Text(impact)
                        .font(T.font(12))
                        .foregroundColor(T.text2)
                }
            }
            if matrix.isAllCustom, !matrix.customOptions.isEmpty {
                // options 全为非四族 id → chips 即选项，
                // 单选即决（自带方向语义，点选即发原生 optionId），批准/拒绝两钮整组隐藏
                if showsFeedbackInput {
                    QuickSealPhrasesBar(identifierPrefix: "05-approval-phrase") { phrase in
                        let cur = feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
                        feedbackText = cur.isEmpty ? phrase : "\(cur)；\(phrase)"
                    }
                    TextField(
                        String(localized: "告诉模型接下来应该怎么做..."),
                        text: $feedbackText,
                        axis: .vertical)
                        .focused($feedbackFocused)
                        .font(T.font(13))
                        .lineLimit(1...3)
                        .padding(T.sp2)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                        .accessibilityIdentifier("05-approval-feedback")
                }
                FlowChips(items: matrix.customOptions.map(\.label), identifierPrefix: "05-choice") { label in
                    if let option = matrix.customOptions.first(where: { $0.label == label }) {
                        let isRefine = option.id.lowercased() == "refine"
                        let trimmed = feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
                        if isRefine, trimmed.isEmpty {
                            decisionError = String(localized: "请先输入调整意见再提交")
                            return
                        }
                        decideWith(
                            optionId: option.id,
                            approved: Self.isApprovalOption(option),
                            feedback: trimmed.isEmpty ? nil : trimmed)
                    }
                }
            } else {
                // 授权范围两档 chips（answer={optionId} 拼接依据；热区 ≥44pt）。
                // 可见性按四族命中推导（规则 3）；服务端自定义档追加直选 chip
                HStack(spacing: T.sp2) {
                    if matrix.showsOnceChip {
                        scopeChip(.once)
                    }
                    if matrix.showsAlwaysChip {
                        scopeChip(.always)
                    }
                    ForEach(matrix.customOptions) { option in
                        directChip(option)
                    }
                    Spacer()
                }
                // G21：拒绝反馈输入行（web PermissionDialog.tsx:1193-1232 同构——独立
                // 可选项行，placeholder「告诉模型接下来应该怎么做...」；trim 非空才携带）
                if showsFeedbackInput {
                    QuickSealPhrasesBar(identifierPrefix: "05-approval-phrase") { phrase in
                        let cur = feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
                        feedbackText = cur.isEmpty ? phrase : "\(cur)；\(phrase)"
                    }
                    TextField(
                        String(localized: "告诉模型接下来应该怎么做..."),
                        text: $feedbackText,
                        axis: .vertical)
                        .focused($feedbackFocused)
                        .font(T.font(13))
                        .lineLimit(1...3)
                        .padding(T.sp2)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                        .accessibilityIdentifier("05-approval-feedback")
                }
                HStack(spacing: 10) {
                    Button {
                        decide(approved: false)
                    } label: {
                        Text("拒绝")
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.text)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .contentShape(RoundedRectangle(cornerRadius: T.rM))
                            .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                    }
                    .disabled(deciding || snoozing
                              || !matrix.canDecide(approved: false, always: scope == .always))
                    .accessibilityIdentifier("05-act-reject")

                    Button {
                        decide(approved: true)
                    } label: {
                        Text("批准执行")
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.onSeal)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(T.seal)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                    .disabled(deciding || snoozing
                              || !matrix.canDecide(approved: true, always: scope == .always))
                    .accessibilityIdentifier("05-act-approve")
                }
            }
            if let decisionError {
                Text(ChatErrorFormatter.displaySummary(decisionError, developerMode: appSettings.effectiveDeveloperMode))
                    .font(T.font(11))
                    .foregroundColor(T.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-approval-decision-error")
            }
            // P4 纠偏：权限请求无自动决议倒计时（CLI 对 permission 发 snooze 是空操作），
            // 绝不提供「稍后处理」或本地隐藏，防止桌面 Agent 永久阻塞且无入口找回。
        }
        .modifier(DecisionCardContainerModifier(embedded: embedded))
        .onChange(of: feedbackFocused) { _, focused in
            onInputFocusChange?(focused)
        }
        .onDisappear {
            if feedbackFocused { onInputFocusChange?(false) }
        }
        // 首帧按服务端 options 组合定默认档（首个两方向齐全的档）
        .onAppear {
            scope = matrix.defaultScopeAlways() ? .always : .once
        }
        // 透明容器：容器可定位（05-approval-card），子元素保留各自 identifier
        // （05-choice-*/05-act-*；否则容器 identifier 会覆盖全部后代，门禁实证）
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-approval-card")
    }

    /// 范围 chip（44pt 胶囊，ApprovalSheetView chips 化后两处同构）
    private func scopeChip(_ item: AuthScope) -> some View {
        Button {
            scope = item
        } label: {
            HStack(spacing: T.sp1) {
                Text(item.label)
                if item == .always {
                    Text("需谨慎")
                        .font(T.font(11, .semibold))
                        .foregroundColor(scope == item ? T.onAccent : T.red)
                }
            }
            .font(T.font(12, .medium))
            .foregroundColor(scope == item ? T.onAccent : T.text2)
            .padding(.horizontal, T.sp2)
            .frame(minHeight: 44)
            .background(scope == item ? T.accent : T.bgInput)
            .clipShape(Capsule())
        }
        .accessibilityIdentifier(item.identifier)
    }

    /// 服务端自定义选项 chip（单选即决：点选即发该原生 optionId；refine 必填反馈且不盖批准印）
    private func directChip(_ option: RemoteInteractionOption) -> some View {
        let isRefine = option.id.lowercased() == "refine"
        let trimmedFeedback = feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
        return Button {
            if isRefine, trimmedFeedback.isEmpty {
                decisionError = String(localized: "请先输入调整意见再提交")
                return
            }
            decideWith(
                optionId: option.id,
                approved: Self.isApprovalOption(option),
                feedback: isRefine ? trimmedFeedback : nil)
        } label: {
            Text(option.label)
                .font(T.font(12, .medium))
                .foregroundColor(T.text2)
                .padding(.horizontal, T.sp2)
                .frame(minHeight: 44)
                .background(T.bgInput)
                .clipShape(Capsule())
        }
        .disabled(deciding || snoozing || (isRefine && trimmedFeedback.isEmpty))
        .accessibilityIdentifier("05-choice-custom-\(option.id)")
    }

    private func structureRow(icon: String, label: String, value: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: T.sp2) {
            Image(systemName: icon)
                .font(.system(size: 11))
                .foregroundColor(T.text3)
                .frame(width: 20)
            Text(label)
                .font(T.font(12))
                .foregroundColor(T.text3)
            Text(value)
                .font(T.mono(11))
                .foregroundColor(T.text2)
                .lineLimit(1)
                .truncationMode(.middle)
            Spacer(minLength: 0)
        }
    }

    /// 两步矩阵决议：按 scope 拼/选 optionId（A-3：answer={optionId}；
    /// G21：拒绝方向携带反馈文本框原文）
    private func decide(approved: Bool) {
        guard let optionId = matrix.optionId(approved: approved, always: scope == .always) else {
            decisionError = String(localized: "该授权范围无对应选项，请切换范围")
            return
        }
        decideWith(
            optionId: optionId, approved: approved,
            feedback: approved ? nil : feedbackText)
    }

    /// 决议下发 + 如实回执（U-5：失败不撤卡、错误行透出 reasonCode；权威成功 →
    /// VM 置盖章停驻，卡面落印 700ms 后随投影/停驻离场）
    private func decideWith(optionId: String, approved: Bool, feedback: String? = nil) {
        deciding = true
        Task {
            if let failure = await viewModel.decide(
                interaction, optionId: optionId, approved: approved, feedback: feedback) {
                decisionError = failure
                UINotificationFeedbackGenerator().notificationOccurred(.error)
            } else {
                decisionError = nil
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            }
            deciding = false
        }
    }

    /// 「稍后处理」（snoozeInteractionAutoResolution；hint 由 viewModel.snoozeFeedback
    /// 通道给出）。旧桌面端无该命令（回执宽容判定）→ 按钮降级纯关闭
    private func snooze() {
        snoozing = true
        Task {
            let failure = await viewModel.snoozeInteraction(interaction)
            snoozing = false
            if failure != nil, viewModel.snoozeUnsupported {
                snoozeUnsupported = true
            }
        }
    }
}

// MARK: - 插件安装卡（G23：kind="pluginInstall"；web PluginInstallCard.tsx 移动端同构）
//
// 应答形状【实证·上游仓 V4InteractionDialogs.tsx:357-367】：answer 只带
// {optionId: "install"|"skip"}（choice 字面量直接作 optionId）；确认按钮文案按
// request.action("install"|"enable") × request.scope("user"|"workspace") 分叉
// （PluginInstallCard.tsx:68-98）。此卡此前因未知 kind 落 EmptyView 静默丢弃。

struct PluginInstallInteractionCard: View {
    var viewModel: any InteractionDeciding
    let interaction: RemotePendingInteraction
    var embedded: Bool = false

    @State private var deciding = false
    @State private var decisionError: String?

    /// 确认按钮文案四分叉（web PluginInstallCard.tsx:68-98 同表）
    private var confirmLabel: String {
        let enable = interaction.pluginAction == "enable"
        let workspace = interaction.pluginScope == "workspace"
        switch (enable, workspace) {
        case (true, true): return String(localized: "在工作区启用")
        case (true, false): return String(localized: "启用")
        case (false, true): return String(localized: "安装并在工作区启用")
        default: return String(localized: "安装并启用")
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(spacing: T.sp2) {
                Image(systemName: "puzzlepiece.extension.fill")
                    .font(.system(size: 13))
                    .foregroundColor(T.seal)
                let isRejectedStamp = viewModel.stampHolds[interaction.id]?.approved == false
                Text("插件安装请求")
                    .font(T.fontSerif(15, .semibold))
                    .foregroundColor(isRejectedStamp ? T.text2 : T.text)
                    .strikethrough(isRejectedStamp, color: T.text2)
                Spacer()
                StatusPill(text: String(localized: "待审批"), kind: .wait, compact: true)
            }
            if let name = interaction.pluginName, !name.isEmpty {
                Text(name)
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text)
                    .accessibilityIdentifier("05-plugin-name")
            }
            if let desc = interaction.pluginDescription, !desc.isEmpty {
                Text(desc)
                    .font(T.font(12))
                    .foregroundColor(T.text2)
            }
            if let reason = interaction.pluginReason, !reason.isEmpty {
                HStack(alignment: .top, spacing: T.sp1) {
                    Image(systemName: "info.circle")
                        .font(.system(size: 11))
                        .foregroundColor(T.orange)
                    Text(reason)
                        .font(T.font(12))
                        .foregroundColor(T.text2)
                }
            }
            HStack(spacing: 10) {
                Button {
                    respond("skip")
                } label: {
                    Text("跳过")
                        .font(T.font(14, .semibold))
                        .foregroundColor(T.text)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .contentShape(RoundedRectangle(cornerRadius: T.rM))
                        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                }
                .disabled(deciding)
                .accessibilityIdentifier("05-act-plugin-skip")

                Button {
                    respond("install")
                } label: {
                    Text(confirmLabel)
                        .font(T.font(14, .semibold))
                        .foregroundColor(T.onSeal)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(T.seal)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                .disabled(deciding)
                .accessibilityIdentifier("05-act-plugin-install")
            }
            if let decisionError {
                Text(decisionError)
                    .font(T.font(11))
                    .foregroundColor(T.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-plugin-decision-error")
            }
        }
        .modifier(DecisionCardContainerModifier(embedded: embedded))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-plugin-card")
    }

    /// 应答下发（optionId 字面量；U-5 失败错误行同口径）
    private func respond(_ optionId: String) {
        deciding = true
        Task {
            if let failure = await viewModel.decide(
                interaction, optionId: optionId, approved: optionId == "install",
                feedback: nil) {
                decisionError = failure
                UINotificationFeedbackGenerator().notificationOccurred(.error)
            } else {
                decisionError = nil
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            }
            deciding = false
        }
    }
}

// MARK: - 计划审批卡（G-017：plan_approval 结构化渲染——计划文本 + 放行/驳回；
// 与普通命令审批卡互不影响；决议复用 resolveInteraction 桌面代执行）

struct PlanApprovalCard: View {
    // 2026-11-25 待批 tab 批2：协议化（InteractionDeciding）——与 ApprovalInteractionCard 同口径
    var viewModel: any InteractionDeciding
    let interaction: RemotePendingInteraction
    /// U-01：卡内输入框焦点变化回调（聚焦时宿主自动隐藏底部 ComposerBar 与 QueueBar）
    var onInputFocusChange: ((Bool) -> Void)? = nil
    var embedded: Bool = false
    @State private var deciding = false
    @State private var feedbackText = ""
    @FocusState private var feedbackFocused: Bool
    @State private var showFullscreenReview = false
    // A-3/U-5：计划决议失败如实回显（回执拒绝/未送达），卡片不撤、按钮恢复
    @State private var decisionError: String?
    @Environment(AppSettingsModel.self) private var appSettings

    private var trimmedFeedback: String {
        feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var hasFeedback: Bool {
        !trimmedFeedback.isEmpty
    }

    /// 紧凑高度屏（iPhone SE 级）：决议栈限高装不下「标题行 + 全部决议控件」
    static var isCompactHeight: Bool {
        UIScreen.main.bounds.height < 700
    }

    /// U-02 纯函数：主按钮决议路由。当用户输入非空修改意见时，主按钮自动切为修订路径
    /// （`action: "decline"` + `feedback: trimmed`，由 `buildPlanApprovalAnswer` 封装为带意见修订载荷），
    /// 绝不静默传 `nil` 吞掉用户已填文字。
    static func resolvePrimaryDecision(feedbackText: String) -> (action: String, approved: Bool, feedback: String?) {
        let trimmed = feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            return (action: "accept", approved: true, feedback: nil)
        }
        return (action: "decline", approved: false, feedback: trimmed)
    }

    /// 卡头两种排布：宽屏 / 中文单行（图标 + 标题 + 全屏审阅 + 状态胶囊）；单行装不下时折成
    /// 两行（标题独占首行，全屏审阅与状态胶囊落第二行）。r20 给「全屏审阅」标签与胶囊都加
    /// fixedSize 修截断之后，SE 英文态标题只剩 ~45pt 宽、逐音节断词（r22 实拍「Plan / awaiti /
    /// ng / confir / matio / n」）——两个不压缩件把可压缩的标题挤没了；装不下要换排布，
    /// 不能靠继续挤压。
    @ViewBuilder private func cardHeader(isRejectedStamp: Bool) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: T.sp2) {
                headerIcon
                headerTitle(isRejectedStamp: isRejectedStamp)
                    .lineLimit(1)
                    .fixedSize(horizontal: true, vertical: false)
                Spacer(minLength: 4)
                fullscreenReviewButton
                headerPill
            }
            VStack(alignment: .leading, spacing: T.sp1) {
                HStack(spacing: T.sp2) {
                    headerIcon
                    headerTitle(isRejectedStamp: isRejectedStamp)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                HStack(spacing: T.sp2) {
                    fullscreenReviewButton
                    Spacer(minLength: 4)
                    headerPill
                }
            }
        }
    }

    private var headerIcon: some View {
        Image(systemName: "list.clipboard")
            .font(.system(size: 13))
            .foregroundColor(T.blue)
    }

    private func headerTitle(isRejectedStamp: Bool) -> some View {
        Text("计划待确认")
            .font(T.fontSerif(15, .semibold))
            .foregroundColor(isRejectedStamp ? T.text2 : T.text)
            .strikethrough(isRejectedStamp, color: T.text2)
    }

    private var headerPill: some View {
        StatusPill(text: String(localized: "待审批"), kind: .wait, compact: true)
    }

    @ViewBuilder private var fullscreenReviewButton: some View {
        if let plan = interaction.planText, !plan.isEmpty {
            Button {
                showFullscreenReview = true
            } label: {
                HStack(spacing: 4) {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.system(size: 11, weight: .semibold))
                    Text("全屏审阅")
                        .font(T.font(12, .semibold))
                }
                .foregroundColor(T.text2)
                .padding(.horizontal, T.sp2)
                .frame(minWidth: 44, minHeight: 44)
                // 标签单行不折：SE 英文态此前折成「Full / Review」两行（2026-12-21 渲染走查）
                .lineLimit(1)
                .fixedSize()
                .contentShape(Rectangle())
            }
            .accessibilityIdentifier("05-act-plan-fullscreen")
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            cardHeader(isRejectedStamp: viewModel.stampHolds[interaction.id]?.approved == false)
            // 副标题行（计划首句）只在非紧凑高度屏显示：小屏（SE 667pt）上决议栈限高
            // max(220, 屏高 46%) = 307pt，多这一行「放行计划」下半就被栈限高裁掉
            //（2026-12-21 渲染走查 SE 实拍）——标题在全屏审阅 sheet 里仍完整可见
            if !Self.isCompactHeight, let title = interaction.title, !title.isEmpty {
                Text(title)
                    .font(T.font(13))
                    .foregroundColor(T.text2)
                    .lineLimit(2)
            }
            if let plan = interaction.planText, !plan.isEmpty {
                // 短计划直接 Text 自适应高度（ScrollView 恒撑满 maxHeight 上限，
                // 内容少时卡内出现大片空白——UI/UX 验收 P1 2026-10-07 实证：三行
                // 计划下方 ~160pt 空白）；超长文本才进滚动容器（上限 220）
                Group {
                    if plan.count > 240 {
                        ScrollView {
                            MarkdownMessageBody(text: plan, streaming: false)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .frame(maxHeight: 220)
                    } else {
                        MarkdownMessageBody(text: plan, streaming: false)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .padding(T.sp2)
                .background(T.bgCode)
                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                .accessibilityIdentifier("05-plan-body")
            }
            QuickSealPhrasesBar(identifierPrefix: "05-plan-phrase") { phrase in
                let cur = feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
                feedbackText = cur.isEmpty ? phrase : "\(cur)；\(phrase)"
            }
            TextField(String(localized: "修改意见或拒绝理由（可选）"), text: $feedbackText, axis: .vertical)
                .focused($feedbackFocused)
                .lineLimit(1...4)
                .textFieldStyle(.plain)
                .font(T.font(13))
                .foregroundColor(T.text)
                .padding(.horizontal, T.sp2)
                .padding(.vertical, 8)
                .background(T.bgInput)
                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                .accessibilityIdentifier("05-plan-feedback")
            HStack(spacing: 10) {
                Button {
                    decideReject()
                } label: {
                    Text("驳回计划")
                        .font(T.font(14, .semibold))
                        .foregroundColor(T.text)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .contentShape(RoundedRectangle(cornerRadius: T.rM))
                        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                }
                .disabled(deciding)
                .accessibilityIdentifier("05-act-plan-reject")

                Button {
                    decidePrimary()
                } label: {
                    Text(hasFeedback ? LocalizedStringKey("按修改意见重拟") : LocalizedStringKey("放行计划"))
                        .font(T.font(14, .semibold))
                        .foregroundColor(T.onSeal)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(T.seal)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                .disabled(deciding)
                .accessibilityIdentifier("05-act-plan-approve")
            }
            if let decisionError {
                Text(ChatErrorFormatter.displaySummary(decisionError, developerMode: appSettings.effectiveDeveloperMode))
                    .font(T.font(11))
                    .foregroundColor(T.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-plan-decision-error")
            }
        }
        .modifier(DecisionCardContainerModifier(embedded: embedded))
        .onChange(of: feedbackFocused) { _, focused in
            onInputFocusChange?(focused)
        }
        .onDisappear {
            if feedbackFocused { onInputFocusChange?(false) }
        }
        .sheet(isPresented: $showFullscreenReview) {
            PlanFullscreenReviewSheet(
                title: interaction.title,
                planText: interaction.planText ?? "",
                feedbackText: $feedbackText,
                deciding: deciding,
                decisionError: decisionError,
                hasFeedback: hasFeedback,
                onReject: { decideReject() },
                onPrimary: { decidePrimary() },
                onClose: { showFullscreenReview = false }
            )
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-plan-card")
    }

    private func decideReject() {
        runDecision(action: "decline", feedback: hasFeedback ? trimmedFeedback : nil)
    }

    private func decidePrimary() {
        let resolved = Self.resolvePrimaryDecision(feedbackText: feedbackText)
        runDecision(action: resolved.action, feedback: resolved.feedback)
    }

    private func runDecision(action: String, feedback: String?) {
        deciding = true
        Task {
            if let failure = await viewModel.decidePlan(
                interaction,
                action: action,
                feedback: feedback) {
                decisionError = failure
                UINotificationFeedbackGenerator().notificationOccurred(.error)
            } else {
                decisionError = nil
                showFullscreenReview = false
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            }
            deciding = false
        }
    }
}

/// U-02：计划全屏审阅 Sheet（完整阅读长 Markdown 计划书 + 底部吸底多行批注与决议按钮）
private struct PlanFullscreenReviewSheet: View {
    let title: String?
    let planText: String
    @Binding var feedbackText: String
    let deciding: Bool
    let decisionError: String?
    let hasFeedback: Bool
    let onReject: () -> Void
    let onPrimary: () -> Void
    let onClose: () -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: T.sp3) {
                    if let title, !title.isEmpty {
                        Text(title)
                            .font(T.font(17, .bold))
                            .foregroundColor(T.text)
                    }
                    MarkdownMessageBody(text: planText, streaming: false)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(T.sp4)
            }
            .background(T.bg)
            .navigationTitle("计划审阅")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        onClose()
                    } label: {
                        Text("完成")
                            .font(T.font(15, .semibold))
                            .foregroundColor(T.text)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .accessibilityIdentifier("05-plan-review-close")
                }
            }
            .safeAreaInset(edge: .bottom) {
                VStack(alignment: .leading, spacing: T.sp2) {
                    QuickSealPhrasesBar(identifierPrefix: "05-plan-phrase") { phrase in
                let cur = feedbackText.trimmingCharacters(in: .whitespacesAndNewlines)
                feedbackText = cur.isEmpty ? phrase : "\(cur)；\(phrase)"
            }
            TextField(String(localized: "修改意见或拒绝理由（可选）"), text: $feedbackText, axis: .vertical)
                        .lineLimit(1...4)
                        .textFieldStyle(.plain)
                        .font(T.font(13))
                        .foregroundColor(T.text)
                        .padding(.horizontal, T.sp3)
                        .padding(.vertical, 10)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                        .accessibilityIdentifier("05-plan-review-feedback")
                    if let decisionError {
                        Text(decisionError)
                            .font(T.font(11))
                            .foregroundColor(T.red)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    HStack(spacing: 10) {
                        Button(action: onReject) {
                            Text("驳回计划")
                                .font(T.font(14, .semibold))
                                .foregroundColor(T.text)
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .contentShape(RoundedRectangle(cornerRadius: T.rM))
                                .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                        }
                        .disabled(deciding)
                        .accessibilityIdentifier("05-plan-review-reject")

                        Button(action: onPrimary) {
                            Text(hasFeedback ? LocalizedStringKey("按修改意见重拟") : LocalizedStringKey("放行计划"))
                                .font(T.font(14, .semibold))
                                .foregroundColor(T.onSeal)
                                .frame(maxWidth: .infinity, minHeight: 48)
                                .background(T.seal)
                                .clipShape(RoundedRectangle(cornerRadius: T.rM))
                        }
                        .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                        .disabled(deciding)
                        .accessibilityIdentifier("05-plan-review-approve")
                    }
                }
                .padding(.horizontal, T.sp4)
                .padding(.top, T.sp3)
                .padding(.bottom, T.sp2)
                .background(
                    Rectangle()
                        .fill(.ultraThinMaterial)
                        .overlay(Rectangle().fill(T.tabbarBg))
                        .overlay(alignment: .top) { Divider().overlay(T.border) }
                        .ignoresSafeArea(edges: .bottom)
                )
            }
        }
    }
}

// MARK: - workspace hook 信任审核卡（web 对齐 2026-10-06：pendingInteractions
// payload.kind='workspaceHookReview' 的专属卡——应答走 respondWorkspaceHookReview
//（trust_selected+reviewItemIds，web 实证唯一 action），与权限审批卡是姊妹 kind。
// 闭包驱动（ChatView 经 ChatViewModel / ApprovalSheetView 直连 conversationStore
// 两路复用同一 UI）；写面（信任/撤销）均带确认弹层，失败经 error 行如实透出）

struct WorkspaceHookReviewCard: View {
    let interaction: RemotePendingInteraction
    /// 信任所选（入参=reviewItemIds；返回失败文案，nil=成功/已受理）
    let onTrust: ([String]) async -> String?
    /// 重新请求审核（返回失败文案，nil=成功/已受理）
    let onRequest: () async -> String?
    /// 撤销已信任项（入参=reviewItemIds；UI 侧确认弹层后由本卡调用）
    let onRevoke: (([String]) async -> String?)?
    var embedded: Bool = false

    @State private var selectedIds: Set<String> = []
    @State private var deciding = false
    @State private var requesting = false
    @State private var decisionError: String?
    @State private var showTrustConfirm = false
    @State private var pendingRevokeItem: WorkspaceHookReviewItem?

    private var items: [WorkspaceHookReviewItem] { interaction.hookReviewItems }
    private var selectedItems: [WorkspaceHookReviewItem] {
        items.filter { selectedIds.contains($0.id) }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            header
            summaryRow
            if items.isEmpty {
                emptyHint
            } else {
                ForEach(items) { item in
                    itemRow(item)
                }
                trustActionButton
            }
            if let decisionError {
                Text(decisionError)
                    .font(T.font(11))
                    .foregroundColor(T.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-hook-decision-error")
            }
        }
        .modifier(DecisionCardContainerModifier(embedded: embedded))
        .onAppear {
            preselectPendingItems()
        }
        // 审核项随快照/补拉晚于首帧到达时补一次默认全选（onAppear 已过）
        .onChange(of: interaction.hookReviewItems) {
            preselectPendingItems()
        }
        // 信任确认（写桌面信任账本——放行 hook 在桌面执行；.alert 承载，confirmationDialog
        // 本 OS 渲染成锚定 popover——P2ExtrasViews.swift:65 同款先例）
        .alert(
            String(localized: "信任所选 \(selectedItems.count) 个 hook 项？"),
            isPresented: $showTrustConfirm) {
            Button("信任") {
                Task { await trustSelected() }
            }
            .accessibilityIdentifier("05-hook-confirm-trust")
            Button("取消", role: .cancel) {}
        } message: {
            Text("桌面端将按信任账本放行所选 hook 的执行。")
        }
        // 撤销确认（可逆性未知——从严 destructive）
        .alert(
            pendingRevokeItem.map { item in
                item.title.map { String(localized: "撤销「\($0)」的信任？") } ?? String(localized: "撤销该 hook 项的信任？")
            } ?? "",
            isPresented: Binding(
                get: { pendingRevokeItem != nil },
                set: { if !$0 { pendingRevokeItem = nil } })) {
            Button("撤销信任", role: .destructive) {
                if let item = pendingRevokeItem {
                    Task { await revoke(item) }
                }
                pendingRevokeItem = nil
            }
            .accessibilityIdentifier("05-hook-confirm-revoke")
            Button("取消", role: .cancel) { pendingRevokeItem = nil }
        } message: {
            Text("桌面端将不再放行该 hook，下次触发会重新进入审核。")
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-hook-card")
    }

    private var header: some View {
        HStack(spacing: T.sp2) {
            Image(systemName: "curlybraces.square")
                .font(.system(size: 13))
                .foregroundColor(T.orange)
            Text("工作区 Hook 待信任")
                .font(T.fontSerif(15, .semibold))
                .foregroundColor(T.text)
            Spacer()
            StatusPill(text: String(localized: "待信任"), kind: .wait, compact: true)
        }
    }

    /// 默认全选待信任项（审核项本就是待信任集——web 逐项信任按钮的批量等价）；
    /// 已信任项不预选（撤销语义独立）。仅在无手选时执行，不覆盖用户取消。
    private func preselectPendingItems() {
        guard selectedIds.isEmpty else { return }
        let pending = items.filter { !$0.isTrusted }.map(\.id)
        guard !pending.isEmpty else { return }
        selectedIds = Set(pending)
    }

    @ViewBuilder
    private var summaryRow: some View {
        if let summary = interaction.impact ?? interaction.title, !summary.isEmpty {
            Text(summary)
                .font(T.font(12))
                .foregroundColor(T.text2)
                .lineLimit(3)
                .accessibilityIdentifier("05-hook-summary")
        }
    }

    /// 审核项未随交互到达（元素 schema 未取证/桌面未携）——诚实空态 + 重发请求入口，
    /// 不虚构条目（U-5 同口径：无数据不假成功）
    private var emptyHint: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            Text("审核项尚未同步到移动端")
                .font(T.font(12))
                .foregroundColor(T.text3)
            requestButton
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(T.sp2)
        .background(T.bgCode)
        .clipShape(RoundedRectangle(cornerRadius: T.rS))
    }

    private var requestButton: some View {
        Button {
            Task { await requestReview() }
        } label: {
            HStack(spacing: 5) {
                if requesting {
                    SpinnerView(size: 11)
                } else {
                    Image(systemName: "arrow.clockwise")
                        .font(.system(size: 11))
                }
                Text(requesting ? String(localized: "请求中…") : String(localized: "重新请求审核"))
                    .font(T.font(12, .medium))
            }
            .foregroundColor(T.accentText)
            .padding(.horizontal, T.sp3)
            .frame(minHeight: 32)
            .background(T.accentDim)
            .clipShape(Capsule())
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .disabled(requesting || deciding)
        .accessibilityIdentifier("05-hook-act-request")
    }

    /// 单项行：选择圈（待信任项）+ 标题/说明 + 状态胶囊；已信任项呈撤销入口（U-07 热区 ≥44pt）
    private func itemRow(_ item: WorkspaceHookReviewItem) -> some View {
        HStack(alignment: .center, spacing: T.sp2) {
            if item.isTrusted {
                Image(systemName: "checkmark.seal.fill")
                    .font(.system(size: 14))
                    .foregroundColor(T.accentText)
                    .frame(width: 32, height: 32)
            } else {
                Button {
                    if selectedIds.contains(item.id) {
                        selectedIds.remove(item.id)
                    } else {
                        selectedIds.insert(item.id)
                    }
                } label: {
                    Image(systemName: selectedIds.contains(item.id)
                          ? "checkmark.circle.fill" : "circle")
                        .font(.system(size: 16))
                        .foregroundColor(selectedIds.contains(item.id) ? T.accentText : T.text3)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(deciding)
                .accessibilityIdentifier("05-hook-select-\(item.id)")
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(item.title ?? item.id)
                    .font(T.font(13, .medium))
                    .foregroundColor(T.text)
                    .lineLimit(1)
                if let detail = item.detail, !detail.isEmpty {
                    Text(detail)
                        .font(T.mono(11))
                        .foregroundColor(T.text3)
                        .lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            if let trustState = item.trustState, !trustState.isEmpty {
                Text(trustState == "trusted_persistent" ? String(localized: "已信任") : trustState)
                    .font(T.font(11))
                    .foregroundColor(item.isTrusted ? T.accentText : T.text3)
            }
            if item.isTrusted, onRevoke != nil {
                Button {
                    pendingRevokeItem = item
                } label: {
                    Text("撤销")
                        .font(T.font(12, .medium))
                        .foregroundColor(T.red)
                        .padding(.horizontal, T.sp2)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(deciding)
                .accessibilityIdentifier("05-hook-revoke-\(item.id)")
            }
        }
        .padding(.horizontal, T.sp2)
        .padding(.vertical, 4)
        .background(T.bgCode.opacity(0.5))
        .clipShape(RoundedRectangle(cornerRadius: T.rS))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-hook-item-\(item.id)")
    }

    /// 信任所选（主按钮；无待信任项时整组不渲染——空态由 emptyHint 承载）
    @ViewBuilder
    private var trustActionButton: some View {
        let pendingItems = items.filter { !$0.isTrusted }
        if !pendingItems.isEmpty {
            HStack(spacing: T.sp2) {
                Button {
                    showTrustConfirm = true
                } label: {
                    Text(deciding ? String(localized: "信任中…") : String(localized: "信任所选（\(selectedItems.count)）"))
                        .font(T.font(14, .semibold))
                        .foregroundColor(selectedItems.isEmpty ? T.text3 : T.onSeal)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(selectedItems.isEmpty ? T.bgInput : T.seal)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .buttonStyle(PressableButtonStyle(ctaHaptic: !selectedItems.isEmpty))
                .disabled(deciding || selectedItems.isEmpty)
                .accessibilityIdentifier("05-hook-act-trust")
                requestButton
            }
        }
    }

    private func trustSelected() async {
        guard !selectedItems.isEmpty else { return }
        deciding = true
        let ids = selectedItems.map(\.id)
        if let failure = await onTrust(ids) {
            decisionError = failure
            UINotificationFeedbackGenerator().notificationOccurred(.error)
        } else {
            decisionError = nil
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            // 卡片撤下依赖桌面 pendingInteractions 回流；失败态卡片保留可重试
        }
        deciding = false
    }

    private func requestReview() async {
        requesting = true
        if let failure = await onRequest() {
            decisionError = failure
            UINotificationFeedbackGenerator().notificationOccurred(.error)
        } else {
            decisionError = nil
        }
        requesting = false
    }

    private func revoke(_ item: WorkspaceHookReviewItem) async {
        guard let onRevoke else { return }
        deciding = true
        if let failure = await onRevoke([item.id]) {
            decisionError = failure
            UINotificationFeedbackGenerator().notificationOccurred(.error)
        } else {
            decisionError = nil
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        }
        deciding = false
    }
}


// MARK: - 连接态提问卡（userInput / AskUserQuestion / MCP elicitation）

/// 上游 v4 交互面：单题可选即决；多题（AskUserQuestion / elicitation form）逐题选择 +
/// 自由输入，提交 `{action:"accept", content:{answers, answer_N, answer}}`。
/// 移动端不落草稿（上游 answerDrafts 为 renderer 本地草稿，非协议事实）。
struct UserInputInteractionCard: View {
    // 2026-11-25 待批 tab 批2：协议化（InteractionDeciding）——与 ApprovalInteractionCard 同口径
    var viewModel: any InteractionDeciding
    let interaction: RemotePendingInteraction
    /// U-01：卡内输入框焦点变化回调（聚焦时宿主自动隐藏底部 ComposerBar 与 QueueBar）
    var onInputFocusChange: ((Bool) -> Void)? = nil
    var embedded: Bool = false

    /// qid → 已选 option value（多选集合；单选只保留一个）
    @State private var selections: [String: Set<String>] = [:]
    /// qid → 自由输入
    @State private var texts: [String: String] = [:]
    /// 单题（无 questions）选项
    @State private var simpleSelection: String?
    @State private var simpleText = ""
    @FocusState private var inputFocused: Bool
    @Environment(AppSettingsModel.self) private var appSettings
    @State private var submitting = false
    @State private var snoozing = false
    @State private var snoozeUnsupported = false
    @State private var autoSnoozeSent = false
    @State private var errorText: String?
    @State private var showCancelConfirm = false
    /// G22 多题向导索引（questions.count>1 时逐题呈现；selections/texts 按 qid 键
    /// 天然保留——上游「drafts 引用不重置，回退不清已答」同语义，ElicitationDialog
    /// .ts:353-373【实证·上游仓】；hasPrevious = index>0 :686）
    @State private var questionIndex = 0

    /// U-03 纯函数：判断当前用户是否已选或已填至少 1 题草稿（右上角 ✕ 取消前需二次确认防误触）
    static func hasAnyDraftAnswer(
        selections: [String: Set<String>],
        texts: [String: String],
        simpleSelection: String? = nil,
        simpleText: String = ""
    ) -> Bool {
        if selections.values.contains(where: { !$0.isEmpty }) { return true }
        if texts.values.contains(where: { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) { return true }
        if simpleSelection != nil { return true }
        return !simpleText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// U-03 纯函数：跳过当前题——清空本题选择与输入；非末题推进下一题，末题停留原位（绝不直接裸交整卷）。
    static func applySkipCurrentQuestion(
        index: Int,
        questions: [RemoteInteractionQuestion],
        selections: inout [String: Set<String>],
        texts: inout [String: String]
    ) -> Int {
        guard !questions.isEmpty else { return 0 }
        let clamped = min(max(0, index), questions.count - 1)
        let qid = questions[clamped].id
        selections.removeValue(forKey: qid)
        texts.removeValue(forKey: qid)
        if clamped < questions.count - 1 {
            return clamped + 1
        }
        return clamped
    }

    private var prompt: String {
        interaction.title?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
            ? interaction.title!
            : String(localized: "Agent 提问")
    }

    private func requestCancel() {
        if Self.hasAnyDraftAnswer(
            selections: selections,
            texts: texts,
            simpleSelection: simpleSelection,
            simpleText: simpleText
        ) {
            showCancelConfirm = true
        } else {
            skip()
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(spacing: T.sp2) {
                Image(systemName: "questionmark.bubble.fill")
                    .font(.system(size: 13))
                    .foregroundColor(T.blue)
                let isRejectedStamp = viewModel.stampHolds[interaction.id]?.approved == false
                Text(String(localized: "待回答"))
                    .font(T.fontSerif(15, .semibold))
                    .foregroundColor(isRejectedStamp ? T.text2 : T.text)
                    .strikethrough(isRejectedStamp, color: T.text2)
                Spacer()
                StatusPill(text: String(localized: "提问"), kind: .wait, compact: true)
                Button {
                    requestCancel()
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundColor(T.text3)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .disabled(submitting)
                .accessibilityIdentifier("05-userinput-cancel")
            }
            // U-06：提问卡头部精确读秒倒计时条（⏱ mm:ss 后自动提交 + [暂停]，触控热区 ≥44×36pt）
            if interaction.autoResolutionDeadline != nil,
               interaction.autoResolutionState != "snoozed",
               !autoSnoozeSent,
               !snoozeUnsupported {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    if let remaining = interaction.remainingCountdownSeconds(at: context.date) {
                        HStack(spacing: T.sp2) {
                            Image(systemName: "timer")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundColor(T.orange)
                            Text(String(localized: "\(RemotePendingInteraction.formatCountdownMMSS(remaining)) 后自动提交"))
                                .font(T.mono(12, .semibold))
                                .monospacedDigit()
                                .foregroundColor(T.text)
                            Spacer(minLength: 4)
                            Button {
                                snooze()
                            } label: {
                                Text(snoozing ? String(localized: "暂停中…") : String(localized: "暂停"))
                                    .font(T.font(12, .semibold))
                                    .foregroundColor(T.accentText)
                                    .padding(.horizontal, T.sp3)
                                    .frame(minHeight: 32)
                                    .background(T.bgElevated)
                                    .clipShape(Capsule())
                                    .overlay(Capsule().stroke(T.borderStrong, lineWidth: 1))
                                    .frame(minWidth: 52, minHeight: 44)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .disabled(snoozing || submitting)
                            .accessibilityIdentifier("05-userinput-act-later")
                        }
                        .padding(.horizontal, T.sp3)
                        .padding(.vertical, 2)
                        .background(T.orangeDim)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                        .accessibilityElement(children: .contain)
                        .accessibilityIdentifier("05-userinput-countdown-bar")
                    }
                }
            }
            if interaction.questions.isEmpty {
                simpleQuestion
            } else if interaction.questions.count > 1 {
                // G22 多题向导（web ElicitationDialog 逐题同构——一次一题 + 上一步/
                // 下一步；已答 selections/texts 按 qid 键跨题保留）
                let questions = interaction.questions
                let index = min(questionIndex, questions.count - 1)
                questionBlock(questions[index])
                Text(String(localized: "第 \(index + 1)/\(questions.count) 题"))
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .accessibilityIdentifier("05-userinput-progress")
                HStack(spacing: T.sp2) {
                    // G22「上一题」按钮（hasPrevious = index>0——上游 :686 同判）
                    if index > 0 {
                        Button(String(localized: "上一题")) {
                            snoozeAutoResolutionOnInteract()
                            questionIndex = index - 1
                        }
                        .font(T.font(13, .medium))
                        .foregroundColor(T.text2)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("05-userinput-previous")
                    }
                    Spacer()
                    Button(String(localized: "跳过此题")) {
                        snoozeAutoResolutionOnInteract()
                        questionIndex = Self.applySkipCurrentQuestion(
                            index: index,
                            questions: questions,
                            selections: &selections,
                            texts: &texts)
                    }
                        .font(T.font(13, .medium))
                        .foregroundColor(T.text3)
                        .frame(minHeight: 44)
                        .disabled(submitting)
                        .accessibilityIdentifier("05-userinput-skip")
                    Button {
                        if index < questions.count - 1 {
                            snoozeAutoResolutionOnInteract()
                            questionIndex = index + 1
                        } else {
                            submitQuestions()
                        }
                    } label: {
                        let isSubmit = index >= questions.count - 1
                        Text(isSubmit
                             ? String(localized: "提交回答")
                             : String(localized: "下一题"))
                            .font(T.font(14, .semibold))
                            .foregroundColor(isSubmit ? T.onSeal : T.onAccent)
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .background(isSubmit ? T.seal : T.accent)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .buttonStyle(PressableButtonStyle(ctaHaptic: index >= questions.count - 1))
                    .disabled(submitting)
                    .accessibilityIdentifier(index < questions.count - 1
                                             ? "05-userinput-next" : "05-userinput-submit")
                }
            } else {
                // 单题 questions：全量平铺（原形态）
                ForEach(interaction.questions) { question in
                    questionBlock(question)
                }
                HStack(spacing: T.sp2) {
                    Button(String(localized: "跳过")) { requestCancel() }
                        .font(T.font(13, .medium))
                        .foregroundColor(T.text3)
                        .frame(minHeight: 44)
                        .disabled(submitting)
                        .accessibilityIdentifier("05-userinput-skip")
                    Spacer()
                    Button {
                        submitQuestions()
                    } label: {
                        Text(String(localized: "提交回答"))
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.onSeal)
                            .frame(maxWidth: .infinity, minHeight: 46)
                            .background(T.seal)
                            .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    }
                    .buttonStyle(PressableButtonStyle(ctaHaptic: true))
                    .disabled(submitting)
                    .accessibilityIdentifier("05-userinput-submit")
                }
            }
            if let errorText {
                Text(ChatErrorFormatter.displaySummary(errorText, developerMode: appSettings.effectiveDeveloperMode))
                    .font(T.font(11))
                    .foregroundColor(T.red)
                    .accessibilityIdentifier("05-userinput-error")
            }
        }
        .modifier(DecisionCardContainerModifier(embedded: embedded))
        .onChange(of: inputFocused) { _, focused in
            onInputFocusChange?(focused)
        }
        .onDisappear {
            if inputFocused { onInputFocusChange?(false) }
        }
        .confirmationDialog(
            String(localized: "放弃已填写的回答并取消提问？"),
            isPresented: $showCancelConfirm,
            titleVisibility: .visible
        ) {
            Button("放弃并取消", role: .destructive) {
                skip()
            }
            .accessibilityIdentifier("05-userinput-confirm-cancel")
            Button("继续填写", role: .cancel) {}
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-userinput-card")
    }

    private var simpleQuestion: some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            Text(prompt)
                .font(T.font(14, .medium))
                .foregroundColor(T.text)
            if !interaction.options.isEmpty {
                if interaction.options.contains(where: { $0.description?.isEmpty == false }) {
                    VStack(alignment: .leading, spacing: T.sp1) {
                        ForEach(interaction.options) { option in
                            Button {
                                simpleSelection = option.id
                                submitSimple(optionId: option.id, freeText: nil)
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(option.label)
                                        .font(T.font(12, .medium))
                                        .foregroundColor(T.text)
                                    if let desc = option.description, !desc.isEmpty {
                                        Text(desc)
                                            .font(T.font(11))
                                            .foregroundColor(T.text3)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.horizontal, T.sp2)
                                .padding(.vertical, 8)
                                .background(T.bgInput)
                                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("05-userinput-option-\(option.label)")
                        }
                    }
                } else {
                    FlowChips(
                        items: interaction.options.map(\.label),
                        identifierPrefix: "05-userinput-option") { label in
                            guard let option = interaction.options.first(where: { $0.label == label }) else { return }
                            simpleSelection = option.id
                            submitSimple(optionId: option.id, freeText: nil)
                        }
                }
            }
            if interaction.freeTextEnabled || interaction.options.isEmpty {
                HStack(spacing: T.sp2) {
                    Group {
                        if interaction.sensitive {
                            SecureField(String(localized: "请输入（敏感内容）"), text: $simpleText)
                                .focused($inputFocused)
                        } else {
                            TextField(String(localized: "输入回答"), text: $simpleText)
                                .focused($inputFocused)
                        }
                    }
                    .textFieldStyle(.plain)
                    .font(T.font(13))
                    .padding(.horizontal, T.sp3)
                    .frame(minHeight: 44)
                    .background(T.bgElevated)
                    .clipShape(RoundedRectangle(cornerRadius: T.rM))
                    .accessibilityIdentifier("05-userinput-text")
                    Button(String(localized: "提交")) {
                        let text = simpleText.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !text.isEmpty else { return }
                        submitSimple(optionId: nil, freeText: text)
                    }
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.accentText)
                    .frame(minWidth: 52, minHeight: 44)
                    .disabled(submitting)
                    .accessibilityIdentifier("05-userinput-submit")
                }
            }
        }
    }

    private func questionBlock(_ question: RemoteInteractionQuestion) -> some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            if let header = question.header, !header.isEmpty {
                Text(header.uppercased())
                    .font(T.font(10, .semibold))
                    .foregroundColor(T.text3)
            }
            Text(question.question)
                .font(T.font(13, .medium))
                .foregroundColor(T.text)
            if !question.options.isEmpty {
                if question.options.contains(where: { $0.description?.isEmpty == false }) {
                    VStack(alignment: .leading, spacing: T.sp1) {
                        ForEach(question.options) { option in
                            let isChosen = selections[question.id]?.contains(option.id) == true
                            Button {
                                toggle(question: question, value: option.id)
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text((isChosen ? "✓ " : "") + option.label)
                                        .font(T.font(12, .medium))
                                        .foregroundColor(isChosen ? T.onAccent : T.text)
                                    if let desc = option.description, !desc.isEmpty {
                                        Text(desc)
                                            .font(T.font(11))
                                            .foregroundColor(isChosen ? T.onAccent.opacity(0.85) : T.text3)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(.horizontal, T.sp2)
                                .padding(.vertical, 8)
                                .background(isChosen ? T.accent : T.bgInput)
                                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("05-userinput-option-\(option.label)")
                        }
                    }
                } else {
                    FlowChips(
                        items: question.options.map { option in
                            (selections[question.id]?.contains(option.id) == true ? "✓ " : "") + option.label
                        },
                        identifierPrefix: "05-userinput-option") { label in
                            let clean = label.hasPrefix("✓ ") ? String(label.dropFirst(2)) : label
                            guard let option = question.options.first(where: { $0.label == clean }) else { return }
                            toggle(question: question, value: option.id)
                        }
                }
            }
            if question.options.isEmpty || interaction.freeTextEnabled {
                Group {
                    if interaction.sensitive {
                        SecureField(String(localized: "补充回答（敏感内容，可选）"), text: binding(for: question.id))
                            .focused($inputFocused)
                    } else {
                        TextField(String(localized: "补充回答（可选）"), text: binding(for: question.id))
                            .focused($inputFocused)
                    }
                }
                .textFieldStyle(.plain)
                .font(T.font(13))
                .padding(.horizontal, T.sp3)
                .frame(minHeight: 44)
                .background(T.bgElevated)
                .clipShape(RoundedRectangle(cornerRadius: T.rM))
                .accessibilityIdentifier("05-userinput-text-\(question.id)")
            }
        }
    }

    private func binding(for questionID: String) -> Binding<String> {
        let isMulti = interaction.questions.first(where: { $0.id == questionID })?.multiSelect ?? false
        return Binding(
            get: { texts[questionID] ?? "" },
            set: {
                if !$0.isEmpty { snoozeAutoResolutionOnInteract() }
                if !isMulti, !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    // U6：单选题输入自定义文本时清空已选预设项
                    selections[questionID] = []
                }
                texts[questionID] = $0
            })
    }

    private func toggle(question: RemoteInteractionQuestion, value: String) {
        snoozeAutoResolutionOnInteract()
        var current = selections[question.id] ?? []
        if question.multiSelect {
            if current.contains(value) { current.remove(value) } else { current.insert(value) }
        } else {
            current = current.contains(value) ? [] : [value]
            if !current.isEmpty {
                // U6：单选题选择预设项时清空自定义文本
                texts[question.id] = ""
            }
        }
        selections[question.id] = current
    }

    /// 对齐 Web ElicitationDialog：用户开始交互（点选/输入/翻题）时静默暂停 5 分钟自动提交定时器
    private func snoozeAutoResolutionOnInteract() {
        guard !autoSnoozeSent,
              !snoozeUnsupported,
              let state = interaction.autoResolutionState,
              state != "snoozed" else { return }
        autoSnoozeSent = true
        Task {
            let failure = await viewModel.snoozeInteraction(interaction)
            await MainActor.run {
                if failure != nil, viewModel.snoozeUnsupported {
                    snoozeUnsupported = true
                }
            }
        }
    }

    private func submitQuestions() {
        var answers: [String: JSONValue] = [:]
        var content: [String: JSONValue] = [:]
        for (index, question) in interaction.questions.enumerated() {
            let text = (texts[question.id] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            var values: [String]
            if !question.multiSelect, !text.isEmpty {
                // U6：单选题自定义文本优先（与选项互斥），避免 values[0] 丢弃用户输入
                values = [text]
            } else {
                values = Array(selections[question.id] ?? []).sorted()
                if !text.isEmpty { values.append(text) }
            }
            guard !values.isEmpty else { continue }
            answers[question.question] = .string(values.joined(separator: ", "))
            content["answer_\(index)"] = question.multiSelect
                ? .array(values.map { .string($0) })
                : .string(values[0])
        }
        content["answers"] = .object(answers)
        if interaction.questions.count == 1, let only = content["answer_0"] {
            content["answer"] = only
        }
        let answer = JSONValue.object([
            "action": .string("accept"),
            "content": .object(content),
        ])
        submit(answer)
    }

    private func submitSimple(optionId: String?, freeText: String?) {
        var answer: [String: JSONValue] = [:]
        if let optionId { answer["optionId"] = .string(optionId) }
        if let freeText { answer["freeText"] = .string(freeText) }
        guard !answer.isEmpty else { return }
        submit(.object(answer))
    }

    private func skip() {
        submit(.object(["action": .string("cancel")]))
    }

    private func submit(_ answer: JSONValue) {
        guard !submitting else { return }
        submitting = true
        errorText = nil
        Task {
            let failure = await viewModel.resolveUserInput(interaction, answer: answer)
            await MainActor.run {
                submitting = false
                errorText = failure
            }
        }
    }

    private func snooze() {
        snoozing = true
        Task {
            let failure = await viewModel.snoozeInteraction(interaction)
            await MainActor.run {
                snoozing = false
                if failure != nil, viewModel.snoozeUnsupported {
                    snoozeUnsupported = true
                }
            }
        }
    }
}

