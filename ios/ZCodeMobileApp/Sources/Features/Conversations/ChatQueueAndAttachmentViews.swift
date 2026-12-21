import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

// MARK: - 排队消息条（桌面 composer pending 队列同构：立即 / 编辑 / 删除 / 上移 / 自动排空）

struct QueueBarView: View {
    let queue: ConversationQueueInfo
    /// U-01：主输入框聚焦时自动折叠为单行紧凑摘要条；点击展开时可回调收起键盘
    var forceCollapsed: Bool = false
    var onExpandFromForceCollapse: (() -> Void)? = nil
    var onSendNow: (String) async -> String?
    var onDelete: (String) async -> String?
    var onEdit: (String, String) async -> String?
    var onMoveUp: (String) async -> String?
    /// G13 长按拖排序（web ConversationQueuePanel 桌面 hover-drag 的触屏对位；
    /// beforeId = 落点行 id——把拖起项插到它之前，nil = 拖到队尾）
    var onReorder: ((String, String?) async -> String?)? = nil
    var onToggleAutoDrain: (Bool) async -> String?
    // 编辑锁族（web composer-edit-mode 同构）：begin=持锁进入编辑 / cancel=释放 /
    // releaseLock=解除其他端遗留锁 / lockOwner=归属三态判定
    var onBeginEdit: (String) async -> String?
    var onCancelEdit: (String) async -> Void
    var onReleaseLock: (String) async -> String?
    var lockOwner: (RemoteQueueItem) -> QueueEditLockOwner?

    @State private var editingItemId: String?
    @State private var editingText = ""
    @State private var feedback: String?
    @State private var feedbackClear: Task<Void, Never>?
    // G13 拖拽态：拖起项 id + 当前悬停落点（高亮描边反馈）
    @State private var draggingItemId: String?
    @State private var dropTargetId: String?
    /// U-01：≥2 条排队消息时默认折叠为 32pt 摘要条（用户手动点开后记 true，跌回 <2 条时复位）
    @State private var manualExpandedOverride: Bool? = nil

    private var isCollapsed: Bool {
        if forceCollapsed { return true }
        if editingItemId != nil { return false }
        if let manualExpandedOverride { return !manualExpandedOverride }
        return queue.items.count >= 2
    }

    /// U7：队列拖拽重排锚点计算（对齐上游 ConversationQueuePanel.tsx:88-119）：
    /// - 向上拖（fromIndex > overIndex）：插入目标之前 → beforeQueueItemId = targetId
    /// - 向下拖（fromIndex < overIndex）：插入目标之后 → beforeQueueItemId = 移出 dragged 后 target 的下一项（无下一项即 nil = 队尾）
    static func resolveReorderAnchor(
        itemIds: [String],
        draggedId: String,
        targetId: String
    ) -> String? {
        guard let fromIndex = itemIds.firstIndex(of: draggedId),
              let overIndex = itemIds.firstIndex(of: targetId),
              fromIndex != overIndex else { return targetId }
        if fromIndex > overIndex {
            return targetId
        }
        let remaining = itemIds.filter { $0 != draggedId }
        guard let overAfterRemoval = remaining.firstIndex(of: targetId) else { return nil }
        let nextIndex = overAfterRemoval + 1
        return nextIndex < remaining.count ? remaining[nextIndex] : nil
    }

    private func showFeedback(_ message: String?) {
        guard let message else { return }
        feedbackClear?.cancel()
        feedback = message
        feedbackClear = Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { feedback = nil }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: T.sp1) {
            HStack(spacing: T.sp2) {
                Button {
                    withAnimation(.easeInOut(duration: 0.16)) {
                        if forceCollapsed {
                            manualExpandedOverride = true
                            onExpandFromForceCollapse?()
                        } else {
                            manualExpandedOverride = isCollapsed
                        }
                    }
                } label: {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "square.stack.3d.up.fill")
                            .font(.system(size: 11))
                            .foregroundColor(T.seal)
                        Text(String(localized: "排队中 \(queue.items.count)"))
                            .font(T.font(12, .semibold))
                            .foregroundColor(T.text)
                        if isCollapsed, let firstText = queue.items.first?.text.trimmingCharacters(in: .whitespacesAndNewlines), !firstText.isEmpty {
                            Text(firstText)
                                .font(T.font(11))
                                .foregroundColor(T.text3)
                                .lineLimit(1)
                        }
                        Image(systemName: isCollapsed ? "chevron.up" : "chevron.down")
                            .font(.system(size: 10, weight: .semibold))
                            .foregroundColor(T.text3)
                        Spacer(minLength: 0)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-queue-toggle-expand")

                Button {
                    Task {
                        if let message = await onToggleAutoDrain(!queue.autoDrain) {
                            showFeedback(message)
                        }
                    }
                } label: {
                    Text(queue.autoDrain
                        ? String(localized: "自动排空 · 开")
                        : String(localized: "自动排空 · 关"))
                        .font(T.font(11, .semibold))
                        .foregroundColor(queue.autoDrain ? T.accentText : T.text3)
                        .padding(.horizontal, T.sp2)
                        .padding(.vertical, 5)
                        .background(queue.autoDrain ? T.accentDim.opacity(0.5) : T.bgInput)
                        .clipShape(Capsule())
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("05-queue-act-autodrain")
            }
            if !isCollapsed {
                if !queue.autoDrain {
                    HStack(spacing: T.sp2) {
                        Image(systemName: "pause.circle.fill")
                            .font(.system(size: 11))
                            .foregroundColor(T.orange)
                        Text(queue.pauseReason == "error"
                            ? String(localized: "自动发送已暂停（执行异常）")
                            : String(localized: "自动发送已暂停"))
                            .font(T.font(11))
                            .foregroundColor(T.orange)
                        Spacer(minLength: 0)
                        Button {
                            Task {
                                if let message = await onToggleAutoDrain(true) {
                                    showFeedback(message)
                                }
                            }
                        } label: {
                            Text(String(localized: "继续发送"))
                                .font(T.font(11, .semibold))
                                .foregroundColor(T.accentText)
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("05-queue-act-resume")
                    }
                    .padding(.horizontal, T.sp2)
                    .background(T.orange.opacity(0.1))
                    .clipShape(RoundedRectangle(cornerRadius: T.rS))
                }
                ForEach(queue.items) { item in
                    queueRow(item)
                }
            }
            if let message = feedback {
                Text(message)
                    .font(T.font(11))
                    .foregroundColor(T.orange)
            }
        }
        .padding(.horizontal, T.sp4)
        .padding(.vertical, isCollapsed ? 0 : T.sp1)
        .background(T.tabbarBg)
        .overlay(alignment: .top) { Divider().overlay(T.border) }
        .onChange(of: queue.items.count) { _, newCount in
            if newCount < 2 { manualExpandedOverride = nil }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-queue-bar")
    }

    /// 单条排队消息（立即 / 编辑 / 删除 / 上移；guide 模式条目标注）
    private func queueRow(_ item: RemoteQueueItem) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            if editingItemId == item.id {
                HStack(spacing: T.sp2) {
                    TextField("编辑排队内容", text: $editingText, axis: .vertical)
                        .font(T.font(13))
                        .foregroundColor(T.text)
                        .lineLimit(1...4)
                        .padding(.horizontal, T.sp2)
                        .padding(.vertical, 6)
                        .background(T.bgInput)
                        .clipShape(RoundedRectangle(cornerRadius: T.rS))
                    Button {
                        Task {
                            let message = await onEdit(item.id, editingText)
                            if message == nil {
                                editingItemId = nil
                            } else {
                                showFeedback(message)
                            }
                        }
                    } label: {
                        Text(String(localized: "保存"))
                            .font(T.font(12, .semibold))
                            .foregroundColor(T.onAccent)
                            .padding(.horizontal, T.sp2)
                            .frame(minHeight: 32)
                            .background(T.accent)
                            .clipShape(Capsule())
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    Button {
                        Task { await onCancelEdit(item.id) } // 释放编辑锁
                        editingItemId = nil
                    } label: {
                        Text(String(localized: "取消"))
                            .font(T.font(12))
                            .foregroundColor(T.text2)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            } else {
                let owner = lockOwner(item)
                HStack(alignment: .center, spacing: T.sp2) {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: T.sp1) {
                            if item.isCompact {
                                Text("/compact")
                                    .font(T.mono(10, .semibold))
                                    .foregroundColor(T.accentText)
                                    .padding(.horizontal, 5)
                                    .padding(.vertical, 1)
                                    .background(T.accentDim.opacity(0.5))
                                    .clipShape(RoundedRectangle(cornerRadius: 4))
                            }
                            let displayText: String = {
                                guard item.isCompact else { return item.text }
                                let trimmed = item.text.trimmingCharacters(in: .whitespacesAndNewlines)
                                if trimmed.lowercased() == "/compact" {
                                    return String(localized: "压缩上下文")
                                }
                                if trimmed.lowercased().hasPrefix("/compact ") {
                                    return String(trimmed.dropFirst("/compact ".count))
                                }
                                return trimmed
                            }()
                            if !displayText.isEmpty {
                                Text(displayText)
                                    .font(T.font(12))
                                    .foregroundColor(owner == .other ? T.text2 : T.text)
                                    .lineLimit(2)
                            }
                        }
                        if item.isGuide {
                            Text(String(localized: "引导模式"))
                                .font(T.mono(10))
                                .foregroundColor(T.seal)
                        }
                        if !item.attachmentNames.isEmpty {
                            Text(item.attachmentNames.joined(separator: " · "))
                                .font(T.mono(10))
                                .foregroundColor(T.text3)
                                .lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                    if owner == .other {
                        // 其他端持锁（CLI 编辑锁）：锁定行隐藏 立即/编辑/删除/上移，
                        // 显示「其他端编辑中」+「解除」（web ConversationQueuePanel:297-318 同构）
                        Text(String(localized: "其他端编辑中"))
                            .font(T.font(11))
                            .foregroundColor(T.text3)
                        rowAction(icon: "lock.open", label: String(localized: "解除")) {
                            let message = await onReleaseLock(item.id)
                            showFeedback(message)
                        }
                        .accessibilityIdentifier("05-queue-act-release-\(item.id)")
                    } else {
                        // U-07：收敛为 [立即] + [⋯] 两颗 ≥44pt 热区按钮，消灭 23×28pt 四连钮误删陷阱（§5-14 Menu 纪律）
                        HStack(spacing: 4) {
                            rowAction(icon: "arrow.up.circle.fill", label: String(localized: "立即")) {
                                let message = await onSendNow(item.id)
                                showFeedback(message)
                            }
                            .accessibilityIdentifier("05-queue-act-send-\(item.id)")

                            Menu {
                                if !item.isCompact {
                                    Button {
                                        Task {
                                            if let message = await onBeginEdit(item.id) {
                                                showFeedback(message)
                                            } else {
                                                editingText = item.text
                                                editingItemId = item.id
                                            }
                                        }
                                    } label: {
                                        Label(String(localized: "编辑"), systemImage: "pencil")
                                    }
                                    .accessibilityIdentifier("05-queue-act-edit-\(item.id)")
                                }
                                if queue.items.first?.id != item.id {
                                    Button {
                                        Task {
                                            let message = await onMoveUp(item.id)
                                            showFeedback(message)
                                        }
                                    } label: {
                                        Label(String(localized: "上移"), systemImage: "arrow.up.to.line")
                                    }
                                    .accessibilityIdentifier("05-queue-act-moveup-\(item.id)")
                                }
                                Button(role: .destructive) {
                                    Task {
                                        let message = await onDelete(item.id)
                                        showFeedback(message)
                                    }
                                } label: {
                                    Label(String(localized: "删除"), systemImage: "trash")
                                }
                                .accessibilityIdentifier("05-queue-act-delete-\(item.id)")
                            } label: {
                                Image(systemName: "ellipsis")
                                    .font(.system(size: 13, weight: .semibold))
                                    .foregroundColor(T.text2)
                                    .frame(width: 30, height: 30)
                                    .background(T.bgInput)
                                    .clipShape(Circle())
                                    .frame(width: 44, height: 44)
                                    .contentShape(Rectangle())
                            }
                            .accessibilityIdentifier("05-queue-act-more-\(item.id)")
                        }
                        .accessibilityElement(children: .contain)
                    }
                }
                .padding(.horizontal, T.sp2)
                .padding(.vertical, 2)
                .background(T.bgCard)
                .clipShape(RoundedRectangle(cornerRadius: T.rS))
                .accessibilityElement(children: .contain)
                .overlay(
                    RoundedRectangle(cornerRadius: T.rS).stroke(
                        dropTargetId == item.id && draggingItemId != nil && draggingItemId != item.id
                            ? T.seal : T.border,
                        lineWidth: dropTargetId == item.id && draggingItemId != nil ? 1.5 : 1))
                // G13 长按拖排序（onDrag 触屏长按即起；DropDelegate 管落点高亮与
                // 松手 reorder——isTargeted Binding 形态给不了逐行回调，delegate 同规）
                .onDrag {
                    draggingItemId = item.id
                    return NSItemProvider(object: item.id as NSString)
                }
                .onDrop(
                    of: [UTType.text],
                    delegate: QueueDropDelegate(
                        item: item,
                        draggingItemId: $draggingItemId,
                        dropTargetId: $dropTargetId,
                        onDrop: { draggedId, targetId in
                            let beforeId = Self.resolveReorderAnchor(
                                itemIds: queue.items.map(\.id),
                                draggedId: draggedId,
                                targetId: targetId)
                            Task {
                                let message = await onReorder?(draggedId, beforeId)
                                showFeedback(message)
                            }
                        }))
            }
        }
    }

    private func rowAction(
        icon: String, label: String,
        action: @escaping () async -> Void
    ) -> some View {
        Button {
            Task { await action() }
        } label: {
            HStack(spacing: 3) {
                Image(systemName: icon)
                    .font(.system(size: 11))
                if !label.isEmpty {
                    Text(label).font(T.font(11, .semibold))
                }
            }
            .foregroundColor(T.text2)
            .padding(.horizontal, label.isEmpty ? 8 : T.sp2)
            .frame(minHeight: 30)
            .background(T.bgInput)
            .clipShape(Capsule())
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}


// MARK: - 添加附件来源 sheet（P1-1；2026-11-26 对齐 Android AttachSourceSheet
// 扩两组六行：上传组=拍照/照片图库/文件/从剪贴板添加，输入组=提及文件…/上一次输入）
//
// 自绘底部面板：confirmationDialog 在本 OS 版本会渲染成锚定 popover（用户报障
// 「弹窗都弹到什么地方去了」2026-10-07；P2ExtrasViews.swift:65 同款先例），改 sheet
// 承载。六行大热区选项两组（HorizontalDivider 分隔，同 Android 上传/输入分组）+ 取消；
// 选中经回调置 pendingAttachmentSource 再收起，由宿主 onDismiss 接力呈现真正的
// 选择器/动作（避免同视图双 sheet 竞态）。

/// 附件/输入来源六通道（ComposerBar 接力呈现用）
enum AttachmentSource: Identifiable {
    case camera
    case photos
    case files
    case clipboard
    case mentionFiles
    case lastInput
    case whiteboard
    var id: String {
        switch self {
        case .camera: return "camera"
        case .photos: return "photos"
        case .files: return "files"
        case .clipboard: return "clipboard"
        case .mentionFiles: return "mention-files"
        case .lastInput: return "last-input"
        case .whiteboard: return "whiteboard"
        }
    }
}

struct AttachmentSourceSheet: View {
    /// 选中来源（宿主收起 sheet 后于 onDismiss 接力呈现对应选择器/动作）
    var onPick: (AttachmentSource) -> Void
    var supportsWhiteboard: Bool = true
    @Environment(\.dismiss) private var dismiss

    /// 上传组四通道（Android AttachSourceSheet 上传组同序同词面）。标题是 String 元组位，
    /// 必须显式查表——裸字面量喂给 `Text(String)` 不走 xcstrings（英文 locale 实拍泄漏，
    /// 2026-12-20 走查第 3 轮；AGENTS §5-18② 同类）
    private var uploadOptions: [(AttachmentSource, String, String, String)] {
        [
            (.camera, "camera.fill", String(localized: "拍照"), String(localized: "使用相机拍摄一张图片")),
            (.photos, "photo.on.rectangle", String(localized: "照片图库"), String(localized: "从图库选择图片")),
            (.files, "doc", String(localized: "文件"), String(localized: "从文件 App 选择（PDF、文本等）")),
            (.clipboard, "doc.on.clipboard", String(localized: "从剪贴板添加"), String(localized: "粘贴图片、文件或文本")),
        ]
    }

    /// 输入组通道（P-07：白板移入 `+` 附件面板，释放会话顶栏黄金位）
    private var inputOptions: [(AttachmentSource, String, String, String)] {
        var rows: [(AttachmentSource, String, String, String)] = [
            (.mentionFiles, "at", String(localized: "提及文件…"), String(localized: "选择文件插入 @ 引用")),
            (.lastInput, "clock.arrow.circlepath", String(localized: "上一次输入"), String(localized: "回填上一条发送文本")),
        ]
        if supportsWhiteboard {
            rows.append((.whiteboard, "scribble.variable", String(localized: "白板"), String(localized: "手绘草图并添加到当前对话")))
        }
        return rows
    }

    var body: some View {
        VStack(spacing: T.sp3) {
            Capsule().fill(T.borderStrong).frame(width: 36, height: 4).padding(.top, T.sp2)
            HStack {
                Text("添加附件").font(T.font(16, .bold)).foregroundColor(T.text)
                Spacer()
            }
            .padding(.horizontal, T.sp4)
            ScrollView {
                VStack(spacing: T.sp2) {
                    ForEach(uploadOptions, id: \.0.id) { source, icon, title, subtitle in
                        sheetRow(source: source, icon: icon, title: title, subtitle: subtitle)
                    }
                    Divider()
                    ForEach(inputOptions, id: \.0.id) { source, icon, title, subtitle in
                        sheetRow(source: source, icon: icon, title: title, subtitle: subtitle)
                    }
                }
                .padding(.horizontal, T.sp4)
            }
            .scrollIndicators(.hidden)
            Button {
                dismiss()
            } label: {
                Text("取消")
                    .font(T.font(15, .medium))
                    .foregroundColor(T.text2)
                    .frame(maxWidth: .infinity, minHeight: 46)
                    .background(T.bgInput)
                    .clipShape(Capsule())
            }
            .padding(.horizontal, T.sp4)
            .accessibilityIdentifier("05-attach-sheet-cancel")
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity)
        .background(T.bgElevated)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-attach-sheet")
    }

    /// 行卡片（原三行样式沿用：图标圆底 + 标题/副文案 + chevron；minHeight 60 ≥ 44 热区）
    private func sheetRow(source: AttachmentSource, icon: String, title: String, subtitle: String) -> some View {
        Button {
            onPick(source)
        } label: {
            HStack(spacing: T.sp3) {
                Image(systemName: icon)
                    .font(.system(size: 15))
                    .foregroundColor(T.accentText)
                    .frame(width: 38, height: 38)
                    .background(T.accentDim)
                    .clipShape(Circle())
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(T.font(15, .medium)).foregroundColor(T.text)
                    Text(subtitle).font(T.font(12)).foregroundColor(T.text3)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundColor(T.text3.opacity(0.6))
            }
            .padding(.horizontal, T.sp3)
            .frame(minHeight: 60)
            .background(T.bgCard)
            .clipShape(RoundedRectangle(cornerRadius: T.rM))
            .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.border, lineWidth: 1))
        }
        .buttonStyle(PressableButtonStyle())
        .accessibilityIdentifier("05-attach-sheet-\(source.id)")
    }
}

// MARK: - 待发附件缩略卡（P1-1）
//
// 72×72 缩略规格 = AttachmentThumbView（132×96+T.rM+T.border 描边）等比缩；
// 底部 4px ThinProgressBar + mono 百分比；成功勾角标 / 失败橙角标（点按重试）；
// 右上角 ✕ 移除（44pt 热区、T.bgCard 半透明圆底）。非图片 doc.icon 占位
// （mediaType 判定同 AttachmentThumbView）。
/// 待发图片全屏预览（点缩略图打开；纯本地数据，零 RPC）。
/// 交互与会话流图片预览一致：点任意处关闭、右上 ✕ 同效、捏合双指缩放。
struct PendingImagePreview: View {
    let image: UIImage?
    let name: String
    @Environment(\.dismiss) private var dismiss
    @State private var scale: CGFloat = 1

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .scaleEffect(scale)
                    .gesture(
                        MagnificationGesture()
                            .onChanged { scale = max(1, $0) }
                            .onEnded { _ in if scale < 1 { scale = 1 } }
                    )
                    .onTapGesture { dismiss() }
                    .accessibilityIdentifier("05-attach-preview-image")
            } else {
                Text("图片无法解码")
                    .font(T.font(13))
                    .foregroundColor(.white.opacity(0.7))
            }
            VStack {
                HStack {
                    Text(name)
                        .font(T.mono(11))
                        .foregroundColor(.white.opacity(0.8))
                        .lineLimit(1)
                    Spacer()
                    Button { dismiss() } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundColor(.white)
                            .frame(width: 44, height: 44)
                            .background(Color.black.opacity(0.45))
                            .clipShape(Circle())
                    }
                    .accessibilityIdentifier("05-attach-preview-close")
                }
                .padding(.horizontal, T.sp4)
                .padding(.top, T.sp2)
                Spacer()
            }
        }
        .statusBarHidden(true)
    }
}

struct PendingAttachmentThumb: View {
    let item: PendingAttachment
    var onRemove: () -> Void
    var onRetry: () -> Void

    /// 解码缓存（§11.2：previewImage 此前是 computed property——每块送达更新
    /// uploadedBytes 触发重渲染，20MB/54 块即 54 次全尺寸 UIImage 解码，大图
    /// 上传期间 CPU/内存尖峰）。视图本地 @State 缓存一次解码结果
    @State private var cachedPreview: UIImage?
    /// 点图全屏预览（2026-11-25 用户报「图片没有预览——点击的时候可以预览」）
    @State private var showPreview = false

    private var previewImage: UIImage? {
        if let cachedPreview { return cachedPreview }
        guard item.isImage, let image = UIImage(data: item.data) else { return nil }
        return image
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            thumbnail
            Text(item.name)
                .font(T.mono(10))
                .foregroundColor(T.text3)
                .lineLimit(1)
                .truncationMode(.middle)
                .frame(width: 72, alignment: .leading)
        }
        .onAppear {
            if cachedPreview == nil, item.isImage {
                cachedPreview = UIImage(data: item.data)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("05-attach-item")
    }

    private var thumbnail: some View {
        ZStack(alignment: .topTrailing) {
            ZStack(alignment: .bottom) {
                base
                if item.state == .uploading {
                    VStack(spacing: 1) {
                        ThinProgressBar(progress: item.progress, height: 4, tint: T.accent)
                        Text(item.percentText)
                            .font(T.mono(10))
                            .foregroundColor(T.text2)
                    }
                    .padding(.horizontal, 4)
                    .padding(.bottom, 3)
                }
                if item.state == .pending {
                    SpinnerView(size: 14).padding(4)
                }
            }
            .frame(width: 72, height: 72)
            .overlay(alignment: .topLeading) { statusBadge }

            // ✕ 移除（44pt 热区包住 18pt 圆底——同 targetRow 热区口径）
            Button(action: onRemove) {
                Image(systemName: "xmark")
                    .font(.system(size: 8, weight: .bold))
                    .foregroundColor(T.text2)
                    .frame(width: 18, height: 18)
                    .background(T.bgCard.opacity(0.9))
                    .clipShape(Circle())
            }
            .buttonStyle(.plain)
            .frame(width: 44, height: 44, alignment: .topTrailing)
            .accessibilityIdentifier("05-attach-remove")
        }
    }

    private var base: some View {
        Group {
            if let image = previewImage {
                // 缩略图必须**在外层 72×72 帧内**填满裁切（2026-11-25 用户报「图片没有
                // 预览」：此前 scaledToFill 在 72 帧之外求值，图按自身尺寸溢出/被二次裁，
                // 实际看到的是缩到很小的一团，认不出内容）
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
                    .frame(width: 72, height: 72)
                    .clipped()
            } else {
                T.bgInput
                    .overlay(
                        Image(systemName: item.isImage ? "photo"
                            : (item.isVideo ? "video.fill" : "doc.fill"))
                            .font(.system(size: 18))
                            .foregroundColor(T.text3))
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: T.rS))
        .overlay(RoundedRectangle(cornerRadius: T.rS).stroke(T.border, lineWidth: 1))
        .contentShape(RoundedRectangle(cornerRadius: T.rS))
        .onTapGesture {
            // 失败点条目重试（失败角标「点条目重试」）；其余态点图全屏预览
            if item.state == .failed {
                onRetry()
            } else if previewImage != nil {
                showPreview = true
            }
        }
        .fullScreenCover(isPresented: $showPreview) {
            PendingImagePreview(image: previewImage, name: item.name)
        }
    }

    @ViewBuilder
    private var statusBadge: some View {
        switch item.state {
        case .committed:
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: 15))
                .foregroundColor(T.accentText)
                .padding(3)
        case .failed:
            Image(systemName: "exclamationmark.circle.fill")
                .font(.system(size: 15))
                .foregroundColor(T.orange)
                .padding(3)
        default:
            EmptyView()
        }
    }
}

// MARK: - 相机拍摄（P1-1 附件来源①：UIImagePickerController camera 封装）
//
// 权限键 NSCameraUsageDescription（project.yml：扫码 + 附件拍摄双用途文案）。
struct CameraPicker: UIViewControllerRepresentable {
    var onImage: (UIImage) -> Void
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let controller = UIImagePickerController()
        if UIImagePickerController.isSourceTypeAvailable(.camera) {
            controller.sourceType = .camera
        }
        controller.delegate = context.coordinator
        return controller
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: CameraPicker
        init(_ parent: CameraPicker) { self.parent = parent }

        func imagePickerController(
            _ picker: UIImagePickerController,
            didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            if let image = info[.originalImage] as? UIImage {
                parent.onImage(image)
            }
            parent.dismiss()
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            parent.dismiss()
        }
    }
}

