import AVFAudio
import PhotosUI
import Speech
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Composer（工具行 + 44px 胶囊输入行；输入框 16px 防聚焦缩放）
// v3 纠偏：连接态输入区可用（sendText 桌面代执行）；工具行连接态展示桌面端模型
// 只读 chips（model-selection.getView 真实数据，缺数据不渲染），演示态沿用本机设置。

struct ComposerBar: View {
    @Environment(AppSession.self) private var session
    @Environment(AppRouter.self) private var router
    /// 触发面板 @ 文件检索（G38 wave5 注入的 fileStore 环境沿视图树下达）
    @Environment(\.fileStore) private var fileStore
    @Bindable var viewModel: ChatViewModel
    /// 输入焦点（宿主 ChatView 所有：面板展开等场景需跨视图精确失焦——iOS 26
    /// sendAction(resignFirstResponder) 不可靠，FocusState 绑定是唯一稳定通道）
    var inputFocused: FocusState<Bool>.Binding
    /// G15 @ 提及面板唤起（宿主持有 showMentionPicker 状态——面板 sheet 挂宿主根）
    var onMention: () -> Void = {}
    /// P-07 白板面板唤起（由 `+` 附件菜单接力呈现）
    var onOpenWhiteboard: () -> Void = {}
    /// 触发候选面板（/ $ # @）高度上限：默认 176；小屏 + 键盘下由宿主 ChatView 按消息区
    /// 余量收紧（2026-12-20 走查 D24，见 ChatView.reconcileTriggerMenuReserve）
    var triggerMenuMaxHeight: CGFloat = ComposerBar.defaultTriggerMenuMaxHeight
    static let defaultTriggerMenuMaxHeight: CGFloat = 176
    /// U-6 发送失败持久错误行（非 3s 自动消失）：失败时置位 + 草稿已由 viewModel
    /// 回填；清除时机 = 发送成功 / 用户手动编辑 draft / 离开会话（数据安全提示
    /// 必须显式关闭）
    @State private var sendFailure: String?
    @State private var retryingSend = false
    /// U-6：未送达时回填的草稿快照——用户手动编辑（draft 与快照不一致）即清错误行
    @State private var restoredDraftText: String?
    /// P-12：原生本地语音听写控制器（SFSpeechRecognizer + AVAudioEngine，无需远端语音 RPC）
    @State private var dictation = SpeechDictationController()
    /// 触发面板 @ 文件命中（draft "@" query 防抖 searchFiles；250ms web 同窗）
    @State private var triggerFileHits: [FileNode] = []
    /// D30 工具行溢出测量（2026-12-20 走查）：胶囊行内容宽 / 可视宽 / 滚动偏移——英文态
    /// 四枚胶囊已占满 402pt，末尾「@」被裁成一道弧、小屏上整枚不可见且无任何「可横滑」提示。
    @State private var chipsContentWidth: CGFloat = 0
    @State private var chipsVisibleWidth: CGFloat = 0
    @State private var chipsOffsetX: CGFloat = 0
    private static let chipRowSpace = "composer.chipRow"
    /// 渐隐宽度取 16：SE 中文态「…| 🧠 high」整枚可见、仅「@」被裁——24 会把 high 胶囊右端
    /// 也扫进渐隐区（已完整可见的胶囊不该被压暗），16 恰好只盖被裁的那一枚
    private static let chipFadeWidth: CGFloat = 16

    // P1-1 附件三来源（底部 sheet 拍照/照片图库/文件）
    @State private var showAttachmentSource = false
    /// 来源接力（sheet onDismiss 后再呈现相机/图库/文件选择器，避免同视图双呈现竞态）
    @State private var pendingAttachmentSource: AttachmentSource?
    @State private var showPhotoPicker = false
    @State private var showCamera = false
    @State private var showFileImporter = false
    @State private var photoPickerItems: [PhotosPickerItem] = []

    // P2-7 压缩入口（contextMeter 即入口，点击弹确认；进行中不可再点）
    @State private var showCompactConfirm = false
    // P1-2 模式行一次性标注（协作模式无桌面读面，首屏显示本机偏好）
    @State private var modeDisclaimerShown = false

    // 五选择器统一自绘底部面板（用户 2026-10-07：系统 Menu 弹层与 App 设计风格
    // 不符——AttachmentSourceSheet 同款语言、主题令牌自适配系统深浅色）。
    // ComposerSheetKind / ComposerOptionSheet 定义见 ComposerOptionSheet.swift
    @State private var composerSheet: ComposerSheetKind?
    /// 「重新获取」重开标记：面板 onDismiss（关闭完成态）再呈现——面板在场时直接
    /// 置 composerSheet 会撞 present-while-dismissing（NewConversationSheet 同款先例）
    @State private var reopenModelPanelAfterDismiss = false
    /// 二级模型选择器（2026-11-25 批4：替换扁平模型长列表）
    @State private var showModelPicker = false

    var body: some View {
        composerOverlays(
        VStack(spacing: T.sp2) {
            toolbarRow
            // U-11：协作模式切换失败/未知态人话报错横幅（支持详情折叠与一键同步重试）
            if let modeFailure = viewModel.collaborationModeFailureText {
                HumanErrorBanner(
                    rawError: modeFailure,
                    identifier: "05-composer-mode-fail",
                    isRecovering: viewModel.isRecoveringInlineFailure,
                    onRecover: { kind in
                        if kind == .reconnect {
                            Task { await session.reconnect() }
                        } else {
                            Task { await viewModel.recoverFromError(kind: kind) }
                        }
                    },
                    onDismiss: { viewModel.collaborationModeFailureText = nil })
            }
            // U-11：模型/思考切换失败/未知态人话报错横幅
            if let modelFailure = viewModel.modelSwitchFailureText {
                HumanErrorBanner(
                    rawError: modelFailure,
                    identifier: "05-composer-model-fail",
                    isRecovering: viewModel.isRecoveringInlineFailure,
                    onRecover: { kind in
                        if kind == .reconnect {
                            Task { await session.reconnect() }
                        } else {
                            Task { await viewModel.recoverFromError(kind: kind) }
                        }
                    },
                    onDismiss: { viewModel.modelSwitchFailureText = nil })
            }
            // U-6 + U-11：发送失败持久人话错误横幅（草稿保留，提供重试/同步并重试 CTA）
            if let sendFailure {
                HumanErrorBanner(
                    rawError: sendFailure,
                    identifier: "05-composer-send-fail",
                    retryIdentifier: "05-composer-send-retry",
                    isRecovering: retryingSend,
                    onRecover: { kind in
                        Task {
                            if kind == .resyncAndRetry {
                                retryingSend = true
                                defer { retryingSend = false }
                                await viewModel.recoverFromError(kind: .resyncAndRetry, retrySendIfNeeded: false)
                                await sendAndHintDelivery()
                            } else if kind == .reconnect {
                                await session.reconnect()
                            } else {
                                await retrySend()
                            }
                        }
                    })
            } else if viewModel.isCompacting {
                // P2-7 压缩进行中（提示不自动消失，覆盖 3s 清除口径；switchHint 同通道）
                Text(String(localized: "压缩中…"))
                    .font(T.font(11))
                    .foregroundColor(T.orange)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-composer-compact-hint")
            } else if let message = switchHint {
                Text(message)
                    .font(T.font(11))
                    .foregroundColor(T.orange)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-composer-switch-hint")
            }
            // P1-1 待发附件条 + 失败/提示行（无待发不渲染整行——「无排队不渲染」同口径）
            if !viewModel.uploads.isEmpty {
                attachmentStrip
            }
            if let hint = viewModel.uploads.hint {
                Text(hint)
                    .font(T.font(11))
                    .foregroundColor(T.orange)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-attach-hint")
            } else if let failure = viewModel.uploads.firstFailureText {
                Text(failure)
                    .font(T.font(11))
                    .foregroundColor(T.orange)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-attach-fail-hint")
            }
            // 斜杠命令反馈行（/goal /plan /compact 下发结果；3s 自动清除，05-attach-hint 同款）
            if let slashHint = viewModel.slashCommandHint {
                Text(slashHint)
                    .font(T.font(11))
                    .foregroundColor(T.orange)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("05-slash-hint")
            }
            // 精简合并工具栏（Batch 3：模式 · 模型/思考复合胶囊 · @ · 上下文用量收拢为单行）
            // composer 触发候选面（连接态；draft 首符 / $ # @ 触发，见 triggerMenu 注记。
            // web 同构："/" = 桌面 config slashCommands + 内建集；"$" = skills 频道技能；
            // "#" = 会话检索；"@" = 插件 + 文件。选中插入见各分支——尾随空格终止菜单）
            if composerTrigger != nil {
                // D24：候选面板最后测量（layoutPriority(-1)）——竖向空间不足时先让位给
                // 输入行/采纳行/横杆，面板自身在 slashMenu 内按提案收缩、内部滚动
                slashMenu
                    .layoutPriority(-1)
            }
            // 3.17.2 输入预测 ghost hint（灰字续写，点按采纳拼到草稿尾部）。仅连接态 +
            // Host 能力门开启时 store 才返候选；无 hint 不渲染整行（同附件条「无排队不渲染」）
            if viewModel.isReadOnly, let hint = viewModel.inputHint {
                Button {
                    viewModel.acceptInputHint()
                    UISelectionFeedbackGenerator().selectionChanged()
                } label: {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "text.insert")
                            .font(.system(size: 11))
                        Text(hint)
                            .font(T.font(13))
                            .lineLimit(1)
                            .truncationMode(.tail)
                        Spacer(minLength: 0)
                        Text(String(localized: "点按采纳"))
                            .font(T.font(11))
                    }
                    .foregroundColor(T.text2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .accessibilityIdentifier("05-input-hint")
            }
            // P-12：主输入框聚焦且草稿为空、无内嵌待批卡时露出单手快捷朱批短语胶囊
            if inputFocused.wrappedValue,
               viewModel.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
               viewModel.pendingInteractions.isEmpty {
                QuickSealPhrasesBar(identifierPrefix: "05-composer-phrase") { phrase in
                    viewModel.draft = phrase
                }
            }
            inputRow
        }
        .padding(.horizontal, T.sp4)
        .padding(.top, T.sp2)
        .padding(.bottom, T.sp2)
        .background(T.tabbarBg)
        .overlay(alignment: .top) { Divider().overlay(T.border) }
        .onDisappear {
            dictation.stop()
        }

        // U-6：用户手动编辑草稿（与回填快照不一致）即清发送失败行；回填写回本身
        // 不触发（写回后 draft == 快照）。离开会话视图销毁，行随之消失
        .onChange(of: viewModel.draft) { _, newDraft in
            if let restored = restoredDraftText, newDraft != restored {
                sendFailure = nil
                restoredDraftText = nil
            }
            // 3.17.2 输入预测：非空草稿停顿即预测续写；空草稿仅失焦+空闲时预测下一条
            //（「输入框为空、失焦且会话空闲」——聚焦清空〔发送后〕不立即触发）
            if !newDraft.isEmpty || !inputFocused.wrappedValue {
                viewModel.scheduleInputPrediction()
            } else {
                viewModel.invalidateInputHint()
            }
        }
        // 添加附件来源选择：自绘底部 sheet——confirmationDialog 在本
        // OS 版本渲染成锚定 popovers（用户报障 2026-10-07「弹窗都弹到什么地方去了」，
        // P2ExtrasViews.swift:65 同款先例改 .alert），六通道改经
        // pendingAttachmentSource 于 onDismiss 接力呈现/执行（避免 sheet 套 sheet 竞态）
        )
    }

    /// composer 弹层簇（附件来源/选择器面板/模型二级/压缩确认/图库/文件/相机）。
    /// 独立函数拆解 body 表达式复杂度（2026-11-25 批4 编译实证：追加模型选择器后
    /// ComposerBar body 单表达式超时 unable to type-check in reasonable time）。
    @ViewBuilder
    private func composerOverlays(_ base: some View) -> some View {
        base
        .sheet(isPresented: $showAttachmentSource, onDismiss: {
            switch pendingAttachmentSource {
            case .camera: showCamera = true
            case .photos: showPhotoPicker = true
            case .files: showFileImporter = true
            // 2026-11-26 三新通道（Android AttachSourceSheet 对齐）+ P-07 白板通道
            case .clipboard: pasteAttachment()
            case .mentionFiles: presentMentionPickerAfterSheet()
            case .lastInput: cycleLastInputIntoDraft()
            case .whiteboard: presentWhiteboardAfterSheet()
            case nil: break
            }
            pendingAttachmentSource = nil
        }) {
            AttachmentSourceSheet { source in
                pendingAttachmentSource = source
                showAttachmentSource = false
            }
            .presentationDetents([.height(620), .large])
            .presentationDragIndicator(.hidden)
            .presentationBackground(T.bgElevated)
        }
        // 五选择器自绘面板（协作/投递/执行目标/思考；模型已迁二级选择器）：行按钮
        // label=项名——test07 以 app.buttons label 精确匹配「云端沙盒 / E2E-Relay-Mac」、
        // test12 以 label == 'low' 匹配思考档，行内不得混入副文案（聚合 label 失配即门禁红）；
        // identifier 保留 05-chip-mode / 05-chip-delivery / 05-act-target 于触发胶囊
        .sheet(item: $composerSheet, onDismiss: nil) { kind in
            ComposerOptionSheet(
                title: kind.title,
                footer: kind.footer,
                options: composerSheetOptions(kind)) { option in
                composerSheet = nil
                applyComposerSheetPick(kind, option)
            }
            .presentationDetents(composerSheetDetents(kind))
            .presentationDragIndicator(.hidden)
            .presentationBackground(T.bgElevated)
        }
        // 二级模型选择器（2026-11-25 批4）：一级搜索+最近+分组下钻，二级组内单选+
        // 思考分段；「重新获取」重开经 onDismiss 链（present-while-dismissing 同旧先例）
        .sheet(isPresented: $showModelPicker, onDismiss: {
            if reopenModelPanelAfterDismiss {
                reopenModelPanelAfterDismiss = false
                presentModelPicker()
            }
        }) {
            ModelPickerSheet(
                selection: viewModel.modelSelection,
                configuredThoughtLevels: viewModel.thoughtLevels,
                onPick: { rowKey, _, thought in
                    Task {
                        if let message = await viewModel.switchModel(rowKey, thoughtLevel: thought) {
                            showSwitchHint(message)
                        }
                    }
                },
                onReload: {
                    reopenModelPanelAfterDismiss = true
                    Task {
                        if !(await viewModel.retryModelSelection()) {
                            showSwitchHint(String(localized: "模型列表获取失败 · 桌面端未回执，点按重试"))
                        }
                    }
                })
        }
        // P2-7 压缩确认（主键普通按钮非 destructive——压缩不丢数据、
        // 回执失败即无副作用。.alert 承载——confirmationDialog 本 OS
        // 渲染成锚定 popover，P2ExtrasViews.swift:65 同款先例）
        .alert(
            String(localized: "压缩上下文？"), isPresented: $showCompactConfirm) {
            Button(String(localized: "压缩")) {
                Task { await runCompact() }
            }
            .accessibilityIdentifier("05-compact-confirm")
            Button(String(localized: "取消"), role: .cancel) {}
        } message: {
            Text(String(localized: "让桌面端把历史对话压缩为摘要，释放上下文空间。压缩可能持续数十秒，期间请勿下发新指令。"))
        }
        // 图库可选图片+视频（上游 web 同口径；视频受 20MB 通道上限约束，超限在附件上传事务拦截）
        .photosPicker(isPresented: $showPhotoPicker, selection: $photoPickerItems, matching: .any(of: [.images, .videos]))
        // held 态确认（§11.2）：暂停队列下发送被拒 → 清空/保留队列并发送
        .confirmationDialog(
            String(localized: "发送被暂停的队列拦下"),
            isPresented: $viewModel.heldConfirmVisible,
            titleVisibility: .visible) {
            Button(String(localized: "清空队列并发送")) {
                Task { await viewModel.confirmHeldSend(clearQueue: true) }
            }
            Button(String(localized: "保留队列并发送")) {
                Task { await viewModel.confirmHeldSend(clearQueue: false) }
            }
            Button(String(localized: "取消"), role: .cancel) {}
        } message: {
            Text(String(localized: "队列已暂停。发送前需确认如何处理挂起的排队消息（确认后按当前队列快照执行）。"))
        }
        .onChange(of: photoPickerItems) { _, newItems in
            guard !newItems.isEmpty else { return }
            photoPickerItems = []
            Task { await addPhotoPickerItems(newItems) }
        }
        .fileImporter(
            isPresented: $showFileImporter,
            allowedContentTypes: [.item],
            allowsMultipleSelection: true) { result in
            importFiles(result)
        }
        .sheet(isPresented: $showCamera) {
            CameraPicker { image in
                addCameraImage(image)
            }
            .ignoresSafeArea()
        }
    }

    // MARK: P1-2 模式行（协作 Plan/Build + 投递 立即/排队/引导）
    //
    // 胶囊样式照抄 executionTargetMenu（11.5pt medium、bgInput、Capsule、minHeight 44）；
    // identifier 挂 Menu 本体（同 05-act-target 教训：挂 label 会被运行时逐层拼接）。
    // 状态单源在 viewModel——切换成功才落态并持久化，send() 同读该值携
    // requestedDelivery，UI 态与发送参数不两张皮。

    private var modeRow: some View {
        HStack(spacing: T.sp2) {
            collaborationModeMenu
            deliveryModeMenu
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-composer-mode-row")
        .onAppear {
            // 协作模式现接桌面投影（state.config.mode，ChatViewModel.refresh-
            // CollaborationModeProjection 逐事件覆盖）——chip 为桌面真值，不再是
            // 「本机偏好」；仅投递模式仍为纯本机档，一次性如实标注（§4.3）
            guard !modeDisclaimerShown else { return }
            modeDisclaimerShown = true
            showSwitchHint(String(localized: "投递模式为本机偏好 · 桌面端以实际执行为准"))
        }
    }

    /// 协作模式胶囊（4 档【实证 web bundle】：build=改动前询问 / edit=自动编辑 /
    /// plan=先出计划 / yolo=完全访问；switchCollaborationMode CAS）
    private var collaborationModeMenu: some View {
        Button {
            openComposerPanel(.collaboration)
        } label: {
            modePill(
                icon: Self.collaborationIcon(viewModel.collaborationMode),
                text: Self.collaborationLabel(viewModel.collaborationMode))
        }
        .accessibilityIdentifier("05-chip-mode")
    }

    /// 协作模式 5 档文案（web 全集对齐 + 中文翻译，用户裁决 2026-10-06：
    /// build=变更前确认 / edit=自动编辑 / plan=计划模式 / yolo=完全访问；
    /// v3.15.1 新增 guarded=自主模式：有风险时询问）
    static func collaborationLabel(_ mode: String) -> String {
        switch mode {
        case "edit": return String(localized: "自动编辑")
        case "plan": return String(localized: "计划模式")
        case "yolo": return String(localized: "完全访问")
        case "guarded": return String(localized: "自主模式")
        default: return String(localized: "变更前确认")
        }
    }

    static func collaborationDetail(_ mode: String) -> String {
        switch mode {
        case "edit": return String(localized: "自动编辑相关文件，不再逐项确认")
        case "plan": return String(localized: "先出计划，改动需经你确认")
        case "yolo": return String(localized: "自动执行并运行命令，最少确认")
        case "guarded": return String(localized: "在有风险时询问")
        default: return String(localized: "每次文件改动前询问确认")
        }
    }

    static func collaborationIcon(_ mode: String) -> String {
        switch mode {
        case "edit": return "pencil.and.list.clipboard"
        case "plan": return "list.clipboard"
        case "yolo": return "bolt.fill"
        case "guarded": return "shield.lefthalf.filled"
        default: return "hammer"
        }
    }

    /// 投递模式胶囊（立即/排队/引导）。A-2：now 档不下发 setFollowupMode（web 枚举
    /// 仅 queue|guide），仅本地态 + send 恒携 requestedDelivery:"startNow"；
    /// queue/guide 照常 CAS 下发 + requestedDelivery 联动）
    private var deliveryModeMenu: some View {
        Button {
            openComposerPanel(.delivery)
        } label: {
            modePill(
                icon: Self.deliveryIcon(viewModel.deliveryMode),
                text: Self.deliveryLabel(viewModel.deliveryMode))
        }
        .accessibilityIdentifier("05-chip-delivery")
    }

    /// 模式胶囊 label（U-07：视觉 30pt 紧凑胶囊 + 外包 44×44pt 触控热区）
    private func modePill(icon: String, text: String) -> some View {
        HStack(spacing: 4) {
            Image(systemName: icon)
                .font(.system(size: 11))
            Text(text)
                .font(T.font(11, .medium))
                .lineLimit(1)
            Image(systemName: "chevron.down")
                .font(.system(size: 8, weight: .semibold))
                .foregroundColor(T.text3)
        }
        .foregroundColor(T.text2)
        .padding(.horizontal, T.sp2)
        .frame(minHeight: 30)
        .background(T.bgInput)
        .clipShape(Capsule())
        .frame(minWidth: 44, minHeight: 44)
        .contentShape(Rectangle())
    }

    static func deliveryLabel(_ mode: String) -> String {
        switch mode {
        case "queue": return String(localized: "排队")
        case "guide": return String(localized: "引导")
        default: return String(localized: "立即发送")
        }
    }

    static func deliveryIcon(_ mode: String) -> String {
        switch mode {
        case "queue": return "list.number"
        case "guide": return "arrow.triangle.merge"
        default: return "bolt.fill"
        }
    }

    /// 面板选项装配（呈现期取当前态计算 selected；目标行 detail 恒空——
    /// 行按钮聚合 label 必须恰为项名，test07 以 label 精确匹配候选）
    private func composerSheetOptions(_ kind: ComposerSheetKind) -> [ComposerOptionItem] {
        switch kind {
        case .collaboration:
            ComposerModeStore.collaborationModes.map { mode in
                ComposerOptionItem(
                    id: mode,
                    title: Self.collaborationLabel(mode),
                    detail: Self.collaborationDetail(mode),
                    icon: Self.collaborationIcon(mode),
                    selected: viewModel.collaborationMode == mode)
            }
        case .delivery:
            ComposerModeStore.deliveryModes.map { mode in
                ComposerOptionItem(
                    id: mode,
                    title: Self.deliveryLabel(mode),
                    detail: mode == "now"
                        ? String(localized: "本机默认 · 不下发模式命令，消息逐条直接投递")
                        : mode == "queue"
                            ? String(localized: "回合进行中发送将排队，回合结束后自动投递（桌面默认）")
                            : String(localized: "作为引导补充注入当前回合"),
                    icon: Self.deliveryIcon(mode),
                    selected: viewModel.deliveryMode == mode)
            }
        case .thought:
            // 行 title 恒等于档位原文（test12 label == 'low' 精确匹配），detail 恒空
            thoughtSheetOptions()
        }
    }

    /// 模型面板选项已迁二级选择器（ModelPickerSheet，批4）——本函数撤除，
    /// 保留思考档装配（thoughtSheetOptions）。

    /// 思考档面板选项：词表三级回退（workspace-config 词表 → getView 词表 → 静态梯）
    private func thoughtSheetOptions() -> [ComposerOptionItem] {
        let selection = viewModel.modelSelection ?? ModelSelectionInfo()
        let levels: [String]
        if let configured = viewModel.thoughtLevels, !configured.isEmpty {
            levels = configured
        } else if !selection.thoughtLevels.isEmpty {
            levels = selection.thoughtLevels
        } else {
            levels = Self.fallbackThoughtLevels
        }
        return levels.map { level in
            ComposerOptionItem(id: level, title: level, detail: "", icon: "brain",
                               selected: level == selection.activeThoughtLevel)
        }
    }

    private func applyComposerSheetPick(_ kind: ComposerSheetKind, _ option: ComposerOptionItem) {
        switch kind {
        case .collaboration:
            selectCollaborationMode(option.id)
        case .delivery:
            selectDeliveryMode(option.id)
        case .thought:
            Task {
                if let message = await viewModel.switchThoughtLevel(option.payload ?? option.id) {
                    showSwitchHint(message)
                }
            }
        }
    }

    /// 面板档位：全部按行数定高（PresentationDetent.composerOptionFitted）
    ///
    /// 2026-12-20 走查 D23（小屏 375×667）：思考档此前固定 `[.medium, .large]`——medium 只有
    /// 约半屏，四档清单放不下，**当前选中项（high）首现即被取消钮裁掉一半**，不滚动看不到
    /// 自己选的是哪档。统一为与协作/投递同口径的按行数定高；行数多到超屏时系统封顶 + 面板内滚动。
    private func composerSheetDetents(_ kind: ComposerSheetKind) -> Set<PresentationDetent> {
        [.composerOptionFitted(rows: composerSheetOptions(kind).count, hasFooter: kind.footer != nil)]
    }

    private func selectCollaborationMode(_ mode: String) {
        Task {
            if let message = await viewModel.switchCollaborationMode(mode) {
                showSwitchHint(message)
            } else {
                UISelectionFeedbackGenerator().selectionChanged()
            }
        }
    }

    private func selectDeliveryMode(_ mode: String) {
        Task {
            if let message = await viewModel.setDeliveryMode(mode) {
                showSwitchHint(message)
            } else {
                UISelectionFeedbackGenerator().selectionChanged()
                // 投递三档提示：now 档成功=本地默认（桌面会话模式不变）；
                // queue/guide 成功=「本条消息起按「X」投递」
                showSwitchHint(mode == "now"
                    ? String(localized: "已设为本机默认 · 桌面端会话模式不变")
                    : String(localized: "本条消息起按「\(Self.deliveryLabel(mode))」投递"))
            }
        }
    }

    // MARK: P2-7 压缩入口（contextMeter 即入口：用量条是压缩动机，就地可发现）

    /// 压缩确认后的下发与完成判定（完成 hint / 失败 hint 各 3s；
    /// 「压缩中…」由 viewModel.isCompacting 驱动、不自动消失）
    private func runCompact() async {
        let message = await viewModel.compactContext()
        showSwitchHint(message)
    }

    /// 桌面端模型/思考档切换（switchModelConfig 桌面代执行；onDidChange 回流同步 chips。
    /// 原只读口径随命令链路打通升级：模型按套餐分组，思考档独立菜单）
    @State private var switchHint: String?
    @State private var switchHintClear: Task<Void, Never>?

    /// 单行精简工具栏（模式 · 模型/思考复合胶囊 · @ · 上下文；粘贴/历史收进 ＋ 菜单）
    private var toolbarRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: T.sp2) {
                if viewModel.isReadOnly {
                    HStack(spacing: T.sp2) {
                        collaborationModeMenu
                        deliveryModeMenu
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("05-composer-mode-row")
                }

                // 模型/思考胶囊仅连接态渲染（数据源 = 桌面 model-selection 投影）；未连接
                // 不再显示本地假值「GLM-5.3 · 中」（2026-12-21 用户裁决：无 RPC 支撑的
                // 配置面移除，与模型设置页同批）
                if viewModel.isReadOnly {
                    modelThoughtCompositePill(viewModel.modelSelection)
                }

                Button {
                    onMention()
                } label: {
                    Text("@")
                        .font(T.mono(12, .semibold))
                        .foregroundColor(T.text2)
                        .frame(minWidth: 30, minHeight: 30)
                        .background(T.bgInput)
                        .clipShape(Capsule())
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-chip-mention")
                .accessibilityLabel(Text(String(localized: "引用文件")))

                if let usage = viewModel.contextUsage {
                    if viewModel.isReadOnly {
                        Button {
                            showCompactConfirm = true
                        } label: {
                            contextMeter(usage, demo: false)
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(viewModel.isCompacting)
                        .accessibilityIdentifier("05-compact-entry")
                    } else {
                        contextMeter(usage, demo: !viewModel.isReadOnly)
                            .frame(minHeight: 44)
                    }
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier(viewModel.modelSelection != nil ? "05-composer-remote-chips" : "05-composer-tools")
            .background {
                GeometryReader { proxy in
                    Color.clear
                        .onChange(of: proxy.size.width, initial: true) { _, width in
                            chipsContentWidth = width
                        }
                        .onChange(of: proxy.frame(in: .named(Self.chipRowSpace)).minX, initial: true) { _, minX in
                            chipsOffsetX = -minX
                        }
                }
            }
        }
        .coordinateSpace(.named(Self.chipRowSpace))
        .background {
            GeometryReader { proxy in
                Color.clear
                    .onChange(of: proxy.size.width, initial: true) { _, width in
                        chipsVisibleWidth = width
                    }
            }
        }
        // D30：横向溢出时两端渐隐（掩码，不叠色——深浅色主题与纸底同构）——只在一侧确有
        // 被裁内容时出现；内容不溢出（中文大屏四枚 + @ 全可见）时掩码为整块不透明零变化
        .mask {
            HStack(spacing: 0) {
                if chipsFadeLeading {
                    LinearGradient(colors: [.clear, .black], startPoint: .leading, endPoint: .trailing)
                        .frame(width: Self.chipFadeWidth)
                }
                Rectangle().fill(.black)
                if chipsFadeTrailing {
                    LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing)
                        .frame(width: Self.chipFadeWidth)
                }
            }
        }
        .onAppear {
            guard viewModel.isReadOnly, !modeDisclaimerShown else { return }
            modeDisclaimerShown = true
            showSwitchHint(String(localized: "投递模式为本机偏好 · 桌面端以实际执行为准"))
        }
    }

    /// 滚离起点（左侧有被裁内容）→ 起点侧渐隐
    private var chipsFadeLeading: Bool { chipsOffsetX > 1 }
    /// 尚未滚到末尾（右侧有被裁内容）→ 末尾侧渐隐
    private var chipsFadeTrailing: Bool {
        chipsContentWidth > chipsVisibleWidth + 1
            && chipsOffsetX + chipsVisibleWidth < chipsContentWidth - 1
    }

    /// 模型 + 思考复合胶囊（同一胶囊容器承载两个独立可点热区，保持 05-chip-model 与 05-chip-thought）
    @ViewBuilder
    private func modelThoughtCompositePill(_ selection: ModelSelectionInfo?) -> some View {
        // 投影缺席（getView 未回执且 state 无 modelSelection）显示占位符，不借本地偏好名冒充
        let modelText = selection?.activeModel ?? "--"
        let thoughtText: String = {
            guard let selection else { return "--" }
            let modelLevels = selection.activeModel.flatMap { selection.thoughtByModel[$0] } ?? selection.thoughtLevels
            if let active = selection.activeThoughtLevel, !active.isEmpty {
                return active
            } else if !modelLevels.isEmpty {
                return String(localized: "思考")
            } else {
                return "--"
            }
        }()

        HStack(spacing: 0) {
            Button {
                if selection != nil {
                    presentModelPicker()
                } else {
                    Task { await retryThenOpenModelPanel() }
                }
            } label: {
                HStack(spacing: 4) {
                    Text(modelText)
                        .font(T.font(11, .medium))
                        .lineLimit(1)
                        .frame(maxWidth: 136)
                    Image(systemName: "chevron.down")
                        .font(.system(size: 8, weight: .semibold))
                        .foregroundColor(T.text3)
                }
                .foregroundColor(T.text2)
                .padding(.leading, T.sp2)
                .padding(.trailing, 7)
                .frame(minHeight: 30)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("05-chip-model")

            Rectangle()
                .fill(T.border)
                .frame(width: 1, height: 14)

            Button {
                openComposerPanel(.thought)
            } label: {
                HStack(spacing: 3) {
                    Image(systemName: "brain")
                        .font(.system(size: 10))
                    Text(thoughtText)
                        .font(T.font(11, .medium))
                        .lineLimit(1)
                }
                .foregroundColor(T.text2)
                .padding(.leading, 7)
                .padding(.trailing, T.sp2)
                .frame(minHeight: 30)
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("05-chip-thought")
        }
        .background(
            Capsule()
                .fill(T.bgInput)
                .frame(height: 30)
        )
        .accessibilityElement(children: .contain)
    }

    private func openComposerPanel(_ kind: ComposerSheetKind) {
        inputFocused.wrappedValue = false
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            composerSheet = kind
        }
    }

    private func presentModelPicker() {
        inputFocused.wrappedValue = false
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            showModelPicker = true
        }
    }

    /// 思考档静态梯（getView 不携带词表、workspace-config 为空的远端环境兜底）
    private static let fallbackThoughtLevels = ["off", "minimal", "low", "medium", "high", "max"]

    private func showSwitchHint(_ message: String) {
        switchHintClear?.cancel()
        switchHint = message
        switchHintClear = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { switchHint = nil }
        }
    }

    /// 模型兜底 pill：重取 getView，成功开模型面板、失败提示（05-chip-* identifier
    /// 与 remoteChips 同名——两支互斥渲染，同屏不重复）
    /// G16 粘贴附件：剪贴板图片 → jpeg 入待发并立即触发上传；本地文件 URL（`isFileURL`）→
    /// 后台线程读字节入待发并触发上传（避免非文件 https URL 触发主线程同步网络请求）；
    /// 纯文本 / 网页链接 → 追加草稿；无可粘内容如实提示不静默。
    private func pasteAttachment() {
        let board = UIPasteboard.general
        if let image = board.image {
            let data = image.jpegData(compressionQuality: 0.9)
                ?? image.pngData()
            guard let data else {
                viewModel.uploads.setHint(String(localized: "剪贴板图片编码失败，已跳过"))
                return
            }
            if viewModel.uploads.add(name: String(localized: "粘贴图片.jpg"), mediaType: "image/jpeg", data: data) {
                UINotificationFeedbackGenerator().notificationOccurred(.success)
                Task { await startUploadIfNeeded() }
            }
            return
        }
        if let url = board.url, url.isFileURL {
            let name = url.lastPathComponent
            let mime = AttachmentUploadService.mediaType(forFileExtension: url.pathExtension)
            Task {
                let data: Data? = await Task.detached(priority: .userInitiated) {
                    let scoped = url.startAccessingSecurityScopedResource()
                    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                    return try? Data(contentsOf: url)
                }.value
                await MainActor.run {
                    guard let data else {
                        viewModel.uploads.setHint(String(localized: "《\(name)》读取失败，已跳过"))
                        return
                    }
                    if viewModel.uploads.add(name: name, mediaType: mime, data: data) {
                        UINotificationFeedbackGenerator().notificationOccurred(.success)
                        Task { await startUploadIfNeeded() }
                    }
                }
            }
            return
        }
        if let text = board.string ?? board.url?.absoluteString, !text.isEmpty {
            let current = viewModel.draft
            viewModel.draft = current.isEmpty ? text : current + "\n" + text
            return
        }
        viewModel.uploads.setHint(String(localized: "剪贴板无可粘贴的图片或文件"))
    }

    /// 「提及文件…」接力（＋面板输入组）：来源 sheet 已收起，再延迟一拍呈现宿主
    /// mention 面板（sheet 呈现撞收起转场会被吞——openComposerPanel 120ms 同纪律；
    /// Android onMentionFile 120ms 接力同构 ChatScreen.kt:1809-1816）。面板态由
    /// 宿主持有（onMention 置位 ChatView.showMentionPicker）
    private func presentMentionPickerAfterSheet() {
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            onMention()
        }
    }

    private func presentWhiteboardAfterSheet() {
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            onOpenWhiteboard()
        }
    }

    /// 「上一次输入」接力（＋面板输入组）：prompt 历史单向循环回填上一条发送文本
    /// （走到最早回空草稿重新循环——历史 chip 同语义）；无历史如实提示不静默
    /// （Android onLastInput 同通道；hint 为 iOS 如实补充，Android 静默）
    private func cycleLastInputIntoDraft() {
        if let text = viewModel.cyclePromptHistory() {
            viewModel.draft = text
        } else {
            viewModel.uploads.setHint(String(localized: "暂无发送历史"))
        }
    }

    private func retryThenOpenModelPanel() async {
        if await viewModel.retryModelSelection() {
            presentModelPicker()
        } else {
            showSwitchHint(String(localized: "模型列表获取失败 · 桌面端未回执，点按重试"))
        }
    }

    /// 上下文用量条（连接态=state.runtime.contextUsage；演示态=Mock 动态值）
    private func contextMeter(_ usage: ContextUsageInfo, demo: Bool) -> some View {
        HStack(spacing: T.sp1) {
            Text(demo ? String(localized: "上下文·演示") : String(localized: "上下文"))
                .font(T.font(11))
                .foregroundColor(T.text3)
            ThinProgressBar(progress: usage.fraction, height: 4, tint: T.accent)
                .frame(width: 56)
            Text(usage.percentText)
                .font(T.mono(11))
                .foregroundColor(T.text3)
        }
        .accessibilityIdentifier("05-composer-context")
    }

    // MARK: composer 触发候选面（web promptInputTriggers 四触发对位："/"命令
    // "$"技能 "#"会话 "@"插件+文件；连接态 + draft 首符触发。**不得 trim**：选行
    // 插入的尾随空格正是终止菜单的信号，裁掉会让菜单复活）

    /// 呈现条件：连接态 + draft 首符 ∈ {/,$,#,@} 且余下全为 token 字符（无空格 =
    /// 未进入参数段，含空格即隐去避免输入参数时遮挡；裸触发符即呈现全量候选，web
    /// 空查询同构）。解析 = ChatViewModel.parseComposerTrigger（单测锁定）。
    private var composerTrigger: (symbol: Character, query: String)? {
        guard viewModel.isReadOnly else { return nil }
        return ChatViewModel.parseComposerTrigger(viewModel.draft)
    }

    /// 把 draft 末尾的触发 token 替换为选中的候选（保留前面已写正文）。
    ///
    /// 2026-11-28：触发符可出现在**任意位置**（web 同语义），点选候选时不能
    /// `draft = 候选` 整体覆盖（会抹掉前面正文），必须只换掉尾部 token。
    private func replaceTrailingTrigger(with text: String) {
        let draft = viewModel.draft
        guard !draft.isEmpty else {
            viewModel.draft = text
            return
        }
        if let start = ChatViewModel.trailingTriggerStartIndex(in: draft) {
            let prefix = String(draft[..<start])
            let needsLeadingSpace = !prefix.isEmpty && prefix.last?.isWhitespace == false
            viewModel.draft = prefix + (needsLeadingSpace ? " " : "") + text
            return
        }
        var start = draft.endIndex
        while start > draft.startIndex {
            let prev = draft.index(before: start)
            let ch = draft[prev]
            if ch == " " || ch == "\n" || ch == "\t" { break }
            start = prev
        }
        viewModel.draft = String(draft[..<start]) + text
    }

    /// `$` 技能前缀命中（面板载入后本地过滤）
    private var skillMatches: [SkillInfo] {
        let prefix = composerTrigger?.query ?? ""
        guard composerTrigger?.symbol == "$" else { return [] }
        if prefix.isEmpty { return viewModel.triggerSkills }
        return viewModel.triggerSkills.filter { $0.name.lowercased().hasPrefix(prefix) }
    }

    /// `@` 插件前缀命中
    private var pluginMatches: [PluginCatalogEntry] {
        let prefix = composerTrigger?.query ?? ""
        guard composerTrigger?.symbol == "@" else { return [] }
        if prefix.isEmpty { return viewModel.triggerPlugins }
        return viewModel.triggerPlugins.filter {
            $0.name.lowercased().hasPrefix(prefix) || $0.pluginId.lowercased().hasPrefix(prefix)
        }
    }

    private var slashMenu: some View {
        let trigger = composerTrigger
        // D24 让位形态（2026-12-20 走查，小屏 375×667 + 键盘）：首选 ideal = min(内容高,
        // 上限)——小内容收缩、大内容封顶可滚（面板三联症同款修饰符顺序：frame 出有界提案 →
        // fixedSize 取 ideal）；宿主提案不足时取第二候选——接受更小高度、面板内滚动。
        // 本视图带 layoutPriority(-1) 最后测量，输入行等固定行先按 ideal 占位，不再被
        // 溢出居中排布挤到键盘之下
        return ViewThatFits(in: .vertical) {
            triggerMenuList(trigger: trigger)
                .frame(maxHeight: triggerMenuMaxHeight)
                .fixedSize(horizontal: false, vertical: true)
            triggerMenuList(trigger: trigger)
                .frame(maxHeight: triggerMenuMaxHeight)
        }
        .background(T.bgCard)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(trigger?.symbol == "$" ? "05-skill-menu"
            : trigger?.symbol == "#" ? "05-session-menu"
            : trigger?.symbol == "@" ? "05-mention-menu"
            : "05-slash-menu")
        // 数据装载：技能/插件懒加载一次；# 会话与 @ 文件按 query 防抖检索
        //（web deferred query 同窗；.task(id:) 换 query 自动取消旧任务）
        .task(id: trigger?.symbol) {
            switch trigger?.symbol {
            case "$": await viewModel.loadTriggerSkillsIfNeeded()
            case "@": await viewModel.loadTriggerPluginsIfNeeded()
            case "/": await viewModel.loadTriggerSavedWorkflowsIfNeeded()
            default: break
            }
        }
        .task(id: "\(trigger?.symbol ?? " ")|\(trigger?.query ?? "")") {
            guard let symbol = trigger?.symbol else { return }
            let query = trigger?.query ?? ""
            if symbol == "#" {
                guard !query.isEmpty else { return }
                try? await Task.sleep(nanoseconds: 300_000_000)
                guard !Task.isCancelled else { return }
                await viewModel.loadTriggerSessions(query: query)
            } else if symbol == "@" {
                if query.isEmpty {
                    let searchHits = fileStore.isRemote ? await fileStore.searchFiles("", limit: 25) : []
                    if !searchHits.isEmpty {
                        triggerFileHits = searchHits
                    } else {
                        let tree = await fileStore.fileTree()
                        var flat: [FileNode] = []
                        func collect(_ items: [FileNode]) {
                            for item in items {
                                if !item.isDirectory { flat.append(item) }
                                if let children = item.children { collect(children) }
                                if flat.count >= 25 { return }
                            }
                        }
                        collect(tree)
                        triggerFileHits = flat
                    }
                } else {
                    try? await Task.sleep(nanoseconds: 250_000_000)
                    guard !Task.isCancelled else { return }
                    triggerFileHits = fileStore.isRemote
                        ? await fileStore.searchFiles(query, limit: 30) : []
                }
            }
        }
    }

    /// 候选清单滚动窗本体（slashMenu 的两个 ViewThatFits 候选共用）
    private func triggerMenuList(trigger: (symbol: Character, query: String)?) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                switch trigger?.symbol {
                case "$":
                    triggerSectionHeader(String(localized: "技能"))
                    if skillMatches.isEmpty {
                        triggerHintRow(String(localized: "暂无可用技能"), id: "05-skill-empty")
                    } else {
                        ForEach(skillMatches) { skill in
                            triggerRow(
                                title: "$\(skill.name)",
                                titleFont: T.mono(12, .semibold),
                                titleColor: T.accentText,
                                description: skill.description.isEmpty
                                    ? String(localized: "来源：\(skill.scope)")
                                    : skill.description,
                                id: "05-skill-row-\(skill.name)"
                            ) {
                                // 技能插入 = `$name ` 裸 token——桌面技能激活正则按
                                // `\$([a-z0-9]+(?:-[a-z0-9]+)*)` 从原文提取
                                // 【实证·上游仓 skillsService.ts:238 collectMentionedSkillNames】
                                replaceTrailingTrigger(with: "$\(skill.name) ")
                                inputFocused.wrappedValue = true
                            }
                        }
                    }
                case "#":
                    triggerSectionHeader(String(localized: "会话"))
                    if (trigger?.query ?? "").isEmpty {
                        triggerHintRow(String(localized: "输入关键词搜索会话"), id: "05-session-hint")
                    } else if viewModel.triggerSessionsLoading {
                        triggerHintRow(String(localized: "检索中…"), id: "05-session-loading")
                    } else if viewModel.triggerSessions.isEmpty {
                        triggerHintRow(String(localized: "没有匹配的会话"), id: "05-session-empty")
                    } else {
                        ForEach(viewModel.triggerSessions) { session in
                            triggerRow(
                                title: "#\(session.title)",
                                titleFont: T.font(12, .semibold),
                                titleColor: T.text,
                                description: session.directory.split(whereSeparator: { "/\\".contains($0) })
                                    .last.map(String.init) ?? session.directory,
                                id: "05-session-row-\(session.id)"
                            ) {
                                // 会话插入 = `#<sessionId> `（web INLINE_MENTION_TOKEN_PATTERN
                                // 认 #sess_/session_ 前缀【mentionMarkdown.ts】）
                                replaceTrailingTrigger(with: "#\(session.id) ")
                                inputFocused.wrappedValue = true
                            }
                        }
                    }
                case "@":
                    triggerSectionHeader(String(localized: "插件"))
                    if pluginMatches.isEmpty {
                        triggerHintRow(String(localized: "暂无可用插件"), id: "05-plugin-empty")
                    } else {
                        ForEach(pluginMatches) { entry in
                            triggerRow(
                                title: "@\(entry.name)",
                                titleFont: T.font(12, .semibold),
                                titleColor: T.text,
                                description: entry.description.isEmpty ? entry.pluginId : entry.description,
                                id: "05-plugin-row-\(entry.pluginId)"
                            ) {
                                // 插件插入 = `[@名称](plugin://pluginId) `——身份只在
                                // destination（web buildPluginMentionMarkdown 同规；裸 @名称
                                // 在桌面解析为 subagent 类别不可用）
                                replaceTrailingTrigger(with: Self.pluginMentionMarkdown(entry.name, pluginId: entry.pluginId) + " ")
                                inputFocused.wrappedValue = true
                            }
                        }
                    }
                    triggerSectionHeader(String(localized: "文件"))
                    if triggerFileHits.isEmpty {
                        triggerHintRow(
                            (trigger?.query ?? "").isEmpty
                                ? String(localized: "暂无可引用文件")
                                : String(localized: "没有匹配的文件"),
                            id: "05-file-empty")
                    } else {
                        ForEach(Array(triggerFileHits.enumerated()), id: \.element.id) { _, node in
                            triggerRow(
                                title: "@\(node.name)",
                                titleFont: T.font(12, .semibold),
                                titleColor: T.text,
                                description: node.path,
                                id: "05-file-row-\(node.id)"
                            ) {
                                let mention = ChatViewModel.buildFileMentionMarkdown(
                                    path: node.path,
                                    label: node.name,
                                    isDirectory: node.isDirectory,
                                    workspaceRoot: session.connection.workspace?.path)
                                replaceTrailingTrigger(with: mention + " ")
                                inputFocused.wrappedValue = true
                            }
                        }
                    }
                default:
                    let matches = slashMatchesForCommands
                    ForEach(matches) { command in
                        triggerRow(
                            title: "/\(command.name)",
                            titleFont: T.mono(12, .semibold),
                            titleColor: T.accentText,
                            description: command.description,
                            id: "05-slash-row-\(command.name)"
                        ) {
                            replaceTrailingTrigger(with: "/\(command.name) ")
                            inputFocused.wrappedValue = true
                        }
                    }
                    let workflowMatches = savedWorkflowMatches
                    if !workflowMatches.isEmpty {
                        triggerSectionHeader(String(localized: "已保存工作流"))
                        ForEach(workflowMatches) { wf in
                            triggerRow(
                                title: wf.name,
                                titleFont: T.font(12, .semibold),
                                titleColor: T.seal,
                                description: wf.description.isEmpty ? String(localized: "一键创建会话并运行") : wf.description,
                                id: "05-saved-wf-row-\(wf.name)"
                            ) {
                                replaceTrailingTrigger(with: "")
                                inputFocused.wrappedValue = false
                                Task {
                                    let outcome = await viewModel.launchSavedWorkflow(wf)
                                    if let sid = outcome.sessionId, !sid.isEmpty {
                                        router.pushChat(conversationID: sid)
                                    } else if let failure = outcome.failure {
                                        viewModel.showSlashHint(HumanErrorTranslator.translate(failure).summary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// `/` 命令命中（原 slashMatches 语义收窄为纯命令段：内建 + 桌面 config 合并去重）
    private var slashMatchesForCommands: [WorkspaceConfigInfo.SlashCommand] {
        guard composerTrigger?.symbol == "/" else { return [] }
        let prefix = composerTrigger?.query ?? ""
        if prefix.isEmpty { return viewModel.slashMenuCommands }
        return viewModel.slashMenuCommands.filter { $0.name.lowercased().hasPrefix(prefix) }
    }

    /// P-10：`/` 已保存工作流匹配（前缀空显全部，否则按名称/描述不区分大小写匹配）
    private var savedWorkflowMatches: [SavedWorkflowSummary] {
        guard composerTrigger?.symbol == "/" else { return [] }
        let prefix = composerTrigger?.query ?? ""
        if prefix.isEmpty { return viewModel.triggerSavedWorkflows }
        return viewModel.triggerSavedWorkflows.filter {
            $0.name.lowercased().contains(prefix)
                || $0.description.lowercased().contains(prefix)
        }
    }

    private func triggerSectionHeader(_ title: String) -> some View {
        Text(title)
            .font(T.font(11, .semibold))
            .foregroundColor(T.text3)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, T.sp3)
            .padding(.vertical, T.sp1)
    }

    private func triggerHintRow(_ text: String, id: String) -> some View {
        Text(text)
            .font(T.font(11))
            .foregroundColor(T.text3)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, T.sp3)
            .padding(.vertical, T.sp2)
            .accessibilityIdentifier(id)
    }

    private func triggerRow(
        title: String, titleFont: Font, titleColor: Color,
        description: String, id: String,
        onTap: @escaping () -> Void
    ) -> some View {
        Button {
            onTap()
        } label: {
            HStack(spacing: T.sp2) {
                Text(title)
                    .font(titleFont)
                    .foregroundColor(titleColor)
                    .lineLimit(1)
                Text(description)
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, T.sp3)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(id)
    }

    /// 插件提及插入载体（web buildPluginMentionMarkdown 移植）：`[@名称](plugin://id)`
    /// ——label 仅展示、身份只在 destination；label 的 `\` `[` `]` 逐字转义
    /// （mentionMarkdown.ts escapeMarkdownLabel 同规）。
    static func pluginMentionMarkdown(_ name: String, pluginId: String) -> String {
        let label = name
            .replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "[", with: "\\[")
            .replacingOccurrences(of: "]", with: "\\]")
        return "[@\(label)](plugin://\(pluginId))"
    }

    /// 时长格式（web 同构：秒 / 分秒 / 时分秒）。纯函数，单测直测。
    static func formatWorkingDuration(_ totalSeconds: Int) -> String {
        let s = max(0, totalSeconds)
        if s < 60 { return String(localized: "\(s) 秒") }
        let minutes = s / 60
        let remSeconds = s % 60
        if minutes < 60 { return String(localized: "\(minutes) 分 \(remSeconds) 秒") }
        let hours = minutes / 60
        return String(localized: "\(hours) 时 \(minutes % 60) 分 \(remSeconds) 秒")
    }

    /// 工作流里一秒一秒涨的时长（web `formatRunningWorkDuration` 逐条对齐）。
    ///
    /// 与 [formatWorkingDuration] 的差别（web `lib/workDuration.ts:79-99`）：
    /// **按已完整经过的秒向下取整**（不四舍五入，秒表感），且一旦到分钟就**恒显分钟**
    /// （`1 分 0 秒` 而不是 `1 分`）——运行中的数字每秒都在变，省略零段会让文字宽度跳动。
    static func formatRunningWorkDuration(_ durationMs: Int) -> String {
        let totalSeconds = max(0, durationMs / 1000)
        let hours = totalSeconds / 3600
        let minutes = (totalSeconds % 3600) / 60
        let seconds = totalSeconds % 60
        var parts: [String] = []
        if hours > 0 { parts.append(String(localized: "\(hours) 时")) }
        if hours > 0 || minutes > 0 { parts.append(String(localized: "\(minutes) 分")) }
        parts.append(String(localized: "\(seconds) 秒"))
        return parts.joined(separator: " ")
    }

    /// 已完成回合的工时文案（web `formatConversationWorkDuration` 同口径）：
    /// 天/时/分/秒里只写非零的，**最多两段**（`1 时 3 分`，不写秒）；
    /// 秒向最近取整且至少 1 秒（`0.4 秒` 写成 `1 秒` 而不是 `0 秒`）。
    static func formatWorkedDuration(_ durationMs: Int) -> String {
        let totalSeconds = max(1, Int((Double(durationMs) / 1000).rounded()))
        let days = totalSeconds / 86_400
        let hours = (totalSeconds % 86_400) / 3_600
        let minutes = (totalSeconds % 3_600) / 60
        let seconds = totalSeconds % 60
        var parts: [String] = []
        if days > 0 { parts.append(String(localized: "\(days) 天")) }
        if hours > 0 { parts.append(String(localized: "\(hours) 时")) }
        if minutes > 0 { parts.append(String(localized: "\(minutes) 分")) }
        if seconds > 0 || parts.isEmpty { parts.append(String(localized: "\(seconds) 秒")) }
        return parts.prefix(2).joined(separator: " ")
    }

    private var inputRow: some View {
        HStack(spacing: T.sp2) {
            // P1-1：附件入口（inputRow 首位 📎 44pt 热区；连接态渲染，
            // 演示态无上传面不出入口）
            if viewModel.isReadOnly {
                Button {
                    // 附件来源 sheet 同族：键盘在场时先撤焦、延迟一拍呈现（openComposerPanel
                    // 同根因——同事务发 sheet 会与键盘收起转场相撞被吞）
                    inputFocused.wrappedValue = false
                    Task { @MainActor in
                        try? await Task.sleep(nanoseconds: 120_000_000)
                        showAttachmentSource = true
                    }
                } label: {
                    Image(systemName: "plus.circle")
                        .font(.system(size: 20))
                        .foregroundColor(T.text2)
                        .frame(width: 44, height: 44)
                }
                .accessibilityIdentifier("05-attach-button")
            }

            TextField("发送消息…", text: $viewModel.draft, axis: .vertical)
                .font(T.font(16))
                .foregroundColor(T.text)
                // 上限 8 行（真机报障「输入文字多了看不到全部，高度固定」：4 行上限
                // 长文本不可见）；超出后框内滚动
                .lineLimit(1...8)
                // 内边距按「单行 44 目标高」对称留白：多行时首/末行不被圆角切掉。
                // 2026-11-28 用户「输入框圆角过大，回到第一行或最后一行编辑困难」：
                // Capsule() 是**半圆**（半径 = 高度/2），多行时首末行左右被吃掉大半，
                // 文字贴边不可读也难点到。改固定圆角 rL(=16，单行 44 高≈胶囊观感)，
                // 纵向也不再被压。
                .padding(.horizontal, T.sp3)
                .padding(.vertical, T.sp2 + 2)
                .frame(minHeight: 44)
                .background(T.bgInput)
                .clipShape(RoundedRectangle(cornerRadius: T.rL, style: .continuous))
                .focused(inputFocused)
                .submitLabel(.send)
                .onSubmit { Task { await sendAndHintDelivery() } }
                .accessibilityIdentifier("05-composer-input")

            // P-12：原生本地语音转文字按钮（SFSpeechRecognizer + AVAudioEngine，44×44pt 热区）
            Button {
                let prefix = viewModel.draft.trimmingCharacters(in: .whitespacesAndNewlines)
                Task {
                    if let err = await dictation.toggle(
                        initialPrefix: prefix,
                        onTranscript: { text in
                            viewModel.draft = text
                        }
                    ) {
                        showSwitchHint(err)
                    }
                }
            } label: {
                Image(systemName: dictation.isRecording ? "waveform.circle.fill" : "mic")
                    .font(.system(size: dictation.isRecording ? 20 : 17, weight: .medium))
                    .foregroundColor(dictation.isRecording ? T.seal : T.text2)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(dictation.isRecording ? String(localized: "停止语音听写") : String(localized: "语音听写"))
            .accessibilityIdentifier("05-act-dictation")

            sendButton
        }
    }

    @ViewBuilder
    private var sendButton: some View {
        let hasDraft = !viewModel.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            || !viewModel.uploads.isEmpty
        if viewModel.isReadOnly, viewModel.isRunning, !hasDraft {
            Button {
                Task {
                    if let failure = await viewModel.stopTurn() {
                        sendFailure = failure
                    } else {
                        sendFailure = nil
                    }
                }
                inputFocused.wrappedValue = false
            } label: {
                // V-06「一屏一印」：紧急停止改用松烟墨实心圆（T.accent + T.onAccent），与朱磦发送钮一眼区分
                Image(systemName: "stop.fill")
                    .font(.system(size: 14, weight: .bold))
                    .foregroundColor(T.onAccent)
                    .frame(width: 44, height: 44)
                    .background(T.accent)
                    .clipShape(Circle())
            }
            .buttonStyle(PressableButtonStyle(ctaHaptic: true))
            .accessibilityLabel(String(localized: "停止"))
            .accessibilityIdentifier("05-composer-stop")
        } else {
            let canSend = viewModel.canSend
            let approvalCoPresent = !viewModel.pendingInteractions.isEmpty
            Button {
                Task { await sendAndHintDelivery() }
                inputFocused.wrappedValue = false
            } label: {
                Image(systemName: "arrow.up")
                    .font(.system(size: 17, weight: .bold))
                    .foregroundColor(!canSend ? T.text3 : (approvalCoPresent ? T.accentText : T.onSeal))
                    .frame(width: 44, height: 44)
                    .background(!canSend ? T.bgInput : (approvalCoPresent ? Color.clear : T.seal))
                    .clipShape(Circle())
                    .overlay(
                        Circle().stroke(
                            canSend && approvalCoPresent ? T.accent : Color.clear,
                            lineWidth: 1.5
                        )
                    )
            }
            .buttonStyle(PressableButtonStyle(ctaHaptic: canSend && !approvalCoPresent))
            .disabled(!canSend)
            .accessibilityIdentifier("05-composer-send")
        }
    }

    /// 发送 + 投递提示（queue 档送达后 hint「已加入排队」，消息随后
    /// 经 QueueBarView 回流呈现；now/guide 档无额外提示）。
    /// U-6：失败不再静默——持久错误行（断线子文案区分）+ 草稿已由 viewModel 回填
    /// + 焦点回输入框 + error 触觉；重试钮复用本方法。
    private func sendAndHintDelivery() async {
        let delivered = await viewModel.send()
        if delivered {
            sendFailure = nil
            restoredDraftText = nil
            if viewModel.deliveryMode == "queue" {
                showSwitchHint(String(localized: "已加入排队"))
            }
        } else if let failedText = viewModel.lastSendUndeliveredText, failedText == viewModel.draft {
            // 真正的未送达（guard 路径不算）：草稿已回填，错误行持久在场直至
            // 成功/手动编辑/离开展示。桌面拒收回执的
            // 真实拒因优先（rejected 此前被当「任务已发送」假成功——2026-10-07
            // 修复面：用户看到的必须是桌面端为什么拒，不是泛化「未送达」）
            let disconnected: Bool
            if case .connected = session.mode { disconnected = false } else { disconnected = true }
            let rejection = await viewModel.lastSendRejectionText()
            sendFailure = rejection ?? (disconnected
                ? String(localized: "消息未送达 · 连接已断开，草稿已保留")
                : String(localized: "消息未送达 · 已恢复草稿"))
            restoredDraftText = failedText
            inputFocused.wrappedValue = true
            UINotificationFeedbackGenerator().notificationOccurred(.error)
        }
    }

    /// U-6 重试：携回填后的 draft 重发；成功清错误行，再失败行保留
    private func retrySend() async {
        retryingSend = true
        defer { retryingSend = false }
        await sendAndHintDelivery()
    }

    // MARK: P1-1 待发附件条（横向滚动 72×72 缩略卡 + 进度 + 角标）

    private var attachmentStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: T.sp2) {
                ForEach(viewModel.uploads.items) { item in
                    PendingAttachmentThumb(
                        item: item,
                        onRemove: { viewModel.uploads.remove(item.id) },
                        onRetry: { viewModel.uploads.retry(item.id) })
                }
            }
            .padding(.horizontal, T.sp1)
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-attach-strip")
    }

    // MARK: 附件三来源入队（选定后立即建上传事务，不等发送）

    private func addPhotoPickerItems(_ items: [PhotosPickerItem]) {
        Task {
            for item in items {
                let contentType = item.supportedContentTypes.first
                let ext = contentType?.preferredFilenameExtension ?? "jpg"
                let mediaType = contentType?.preferredMIMEType ?? "image/jpeg"
                guard let data = try? await item.loadTransferable(type: Data.self) else {
                    viewModel.uploads.setHint(String(localized: "照片读取失败，已跳过"))
                    continue
                }
                if viewModel.uploads.add(
                    name: "\(mediaType.hasPrefix("video/") ? "VID" : "IMG")_\(Int(Date().timeIntervalSince1970 * 1000)).\(ext)",
                    mediaType: mediaType, data: data) {
                    await startUploadIfNeeded()
                }
            }
        }
    }

    private func addCameraImage(_ image: UIImage) {
        guard let data = image.jpegData(compressionQuality: 0.9) else {
            viewModel.uploads.setHint(String(localized: "照片编码失败，已跳过"))
            return
        }
        if viewModel.uploads.add(
            name: "IMG_\(Int(Date().timeIntervalSince1970 * 1000)).jpg",
            mediaType: "image/jpeg", data: data) {
            Task { await startUploadIfNeeded() }
        }
    }

    private func importFiles(_ result: Result<[URL], Error>) {
        guard case .success(let urls) = result else { return }
        Task {
            let loaded: [(name: String, mime: String, data: Data?)] = await Task.detached(priority: .userInitiated) {
                urls.map { url in
                    let scoped = url.startAccessingSecurityScopedResource()
                    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                    let data = try? Data(contentsOf: url)
                    let mime = AttachmentUploadService.mediaType(forFileExtension: url.pathExtension)
                    return (url.lastPathComponent, mime, data)
                }
            }.value
            var addedAny = false
            await MainActor.run {
                for item in loaded {
                    guard let data = item.data else {
                        viewModel.uploads.setHint(String(localized: "《\(item.name)》读取失败，已跳过"))
                        continue
                    }
                    if viewModel.uploads.add(name: item.name, mediaType: item.mime, data: data) {
                        addedAny = true
                    }
                }
            }
            // 单路批量补传（§11.2 并发治理：此前每 URL 一路 Task，多选 N 个文件即
            // N 路并发上传事务，可击穿服务端 staged 64MB 预算）
            if addedAny {
                await startUploadIfNeeded()
            }
        }
    }

    /// 选定后立即建上传事务（不等发送）；已在上传中的项自动跳过
    private func startUploadIfNeeded() async {
        _ = await viewModel.uploads.ensureAllCommitted()
    }

    private func pill(icon: String?, text: String, chevron: Bool = false) -> some View {
        HStack(spacing: 4) {
            if let icon {
                Image(systemName: icon).font(.system(size: 10))
            }
            Text(text).font(T.font(11, .medium))
            if chevron {
                Image(systemName: "chevron.up.chevron.down")
                    .font(.system(size: 7.5, weight: .semibold))
                    .foregroundColor(T.text3)
            }
        }
        .foregroundColor(T.text2)
        .padding(.horizontal, T.sp2)
        .frame(height: 26)
        .background(T.bgInput)
        .clipShape(Capsule())
    }
}

// MARK: - P-12 原生本地语音听写（SFSpeechRecognizer + AVAudioEngine，无需远端语音 RPC）

@Observable
@MainActor
final class SpeechDictationController {
    private(set) var isRecording = false

    private var audioEngine: AVAudioEngine?
    private var recognitionRequest: SFSpeechAudioBufferRecognitionRequest?
    private var recognitionTask: SFSpeechRecognitionTask?

    func toggle(
        initialPrefix: String,
        onTranscript: @escaping @MainActor (String) -> Void
    ) async -> String? {
        if isRecording {
            stop()
            return nil
        }

        let speechStatus = await withCheckedContinuation { (cont: CheckedContinuation<SFSpeechRecognizerAuthorizationStatus, Never>) in
            SFSpeechRecognizer.requestAuthorization { status in
                cont.resume(returning: status)
            }
        }
        guard speechStatus == .authorized else {
            return String(localized: "未开启语音识别权限，可在系统设置中开启")
        }

        let micGranted = await AVAudioApplication.requestRecordPermission()
        guard micGranted else {
            return String(localized: "未开启麦克风权限，可在系统设置中开启")
        }

        guard let recognizer = SFSpeechRecognizer(locale: Locale.current) ?? SFSpeechRecognizer(locale: Locale(identifier: "zh-CN")),
              recognizer.isAvailable else {
            return String(localized: "当前设备暂不支持本地语音听写")
        }

        do {
            stop()
            let audioSession = AVAudioSession.sharedInstance()
            try audioSession.setCategory(.record, mode: .measurement, options: .duckOthers)
            try audioSession.setActive(true, options: .notifyOthersOnDeactivation)

            let engine = AVAudioEngine()
            let request = SFSpeechAudioBufferRecognitionRequest()
            request.shouldReportPartialResults = true

            let inputNode = engine.inputNode
            let format = inputNode.outputFormat(forBus: 0)
            guard format.channelCount > 0 else {
                return String(localized: "未检测到可用麦克风输入源")
            }
            inputNode.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
                request.append(buffer)
            }

            engine.prepare()
            try engine.start()

            audioEngine = engine
            recognitionRequest = request
            isRecording = true
            UISelectionFeedbackGenerator().selectionChanged()

            recognitionTask = recognizer.recognitionTask(with: request) { [weak self] result, error in
                Task { @MainActor in
                    if let text = result?.bestTranscription.formattedString, !text.isEmpty {
                        let combined = initialPrefix.isEmpty ? text : "\(initialPrefix) \(text)"
                        onTranscript(combined)
                    }
                    if error != nil || result?.isFinal == true {
                        self?.stop()
                    }
                }
            }
            return nil
        } catch {
            stop()
            return String(localized: "语音听写启动失败，请改用键盘听写")
        }
    }

    func stop() {
        audioEngine?.stop()
        audioEngine?.inputNode.removeTap(onBus: 0)
        recognitionRequest?.endAudio()
        recognitionTask?.cancel()
        audioEngine = nil
        recognitionRequest = nil
        recognitionTask = nil
        if isRecording {
            isRecording = false
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
}


