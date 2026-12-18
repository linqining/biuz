import SwiftUI

/// U-11：错误恢复动作分类
enum HumanErrorRecoveryKind: String, Equatable, Sendable {
    case resyncAndRetry
    case retry
    case reconnect
}

/// U-11：人话报错与技术原文双层承载模型
/// 遵循 AGENTS §5-12「不静默吞错 ≠ 向普通用户裸甩协议内脏」：
/// - `summary`：面向普通用户的一句话原因（剥离协议键名、异常类名、UUID、绝对路径）
/// - `technicalDetail`：完整保留服务端 `reasonCode` / RPC 方法 / fault 原文，开发者模式内联直显，普通模式收进「详情」折叠层
/// - `recovery`：可选一键自愈动作（CAS 水位失步 → 同步并重试；超时/瞬断 → 重试；断连 → 重新连接）
struct HumanTranslatedError: Equatable, Sendable {
    let summary: String
    let technicalDetail: String
    let recovery: HumanErrorRecoveryKind?

    var userSummary: String { summary }

    var recoveryTitle: String? {
        switch recovery {
        case .resyncAndRetry:
            return String(localized: "同步并重试")
        case .retry:
            return String(localized: "重试")
        case .reconnect:
            return String(localized: "重新连接")
        case nil:
            return nil
        }
    }

    var hasDistinctDetail: Bool {
        let trimmedDetail = technicalDetail.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedSummary = summary.trimmingCharacters(in: .whitespacesAndNewlines)
        return !trimmedDetail.isEmpty && trimmedDetail != trimmedSummary
    }
}

/// U-11：统一错误翻译纯函数（零依赖、可单测）
struct HumanErrorTranslator {

    static func translate(_ raw: String, reasonCode: String? = nil) -> HumanTranslatedError {
        let trimmedRaw = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedCode = reasonCode?.trimmingCharacters(in: .whitespacesAndNewlines)
        let combinedDetail: String = {
            if let code = trimmedCode, !code.isEmpty, !trimmedRaw.contains(code) {
                return trimmedRaw.isEmpty ? code : "[\(code)] \(trimmedRaw)"
            }
            return trimmedRaw
        }()

        guard !combinedDetail.isEmpty else {
            return HumanTranslatedError(
                summary: String(localized: "操作未完成，请稍后重试"),
                technicalDetail: "",
                recovery: .retry
            )
        }

        let probe = ((trimmedCode ?? "") + " " + trimmedRaw).lowercased()

        // 1. CAS / baseRevision / baseLogEpoch / 水位失步 / 并发版本冲突 → 同步并重试
        if matchesAny(probe, keywords: [
            "baserevision", "baselogepoch", "stale", "watermark",
            "revision_mismatch", "revision mismatch", "epoch_mismatch", "epoch mismatch",
            "cas command", "cas_conflict", "casconflict", "out_of_sync", "outofsync",
            "client.missingstate", "client.missingrevision", "client.stalerevision",
            "version conflict", "水位", "版本过期", "状态过期",
        ]) {
            return HumanTranslatedError(
                summary: String(localized: "会话进度已更新，需同步最新状态后重试"),
                technicalDetail: combinedDetail,
                recovery: .resyncAndRetry
            )
        }

        // 2. 超时 / 繁忙 / 瞬态网络抖动 → 重试（先于断连判定，避免 timeout 被归为彻底断连）
        if matchesAny(probe, keywords: [
            "timeout", "timed out", "timeoutcancellation", "deadline exceeded",
            "etimedout", "rate limit", "too many requests", "429", "502", "503", "504",
            "temporarily unavailable", "server busy", "超时", "响应较慢",
        ]) {
            return HumanTranslatedError(
                summary: String(localized: "桌面端响应超时，请稍后重试"),
                technicalDetail: combinedDetail,
                recovery: .retry
            )
        }

        // 3. 连接断开 / 通道关闭 / 未连接 → 重新连接
        if matchesAny(probe, keywords: [
            "notconnected", "not_connected", "not connected", "disconnected",
            "connection closed", "socket closed", "websocket", "epipe",
            "econnreset", "econnrefused", "enetunreach", "ehostunreach",
            "network connection was lost", "offline", "不在连接态", "未连接桌面端",
            "连接中断", "连接已断开", "通信中断",
        ]) {
            return HumanTranslatedError(
                summary: String(localized: "与桌面端连接已中断，请检查网络或重新连接"),
                technicalDetail: combinedDetail,
                recovery: .reconnect
            )
        }

        // 4. ReadOnlyGate 移动端只读安全边界
        if matchesAny(probe, keywords: [
            "readonlygate", "read-only gate", "readonly_blocked", "只读边界",
        ]) {
            return HumanTranslatedError(
                summary: String(localized: "移动端处于安全只读保护，该写操作请在电脑端完成"),
                technicalDetail: combinedDetail,
                recovery: nil
            )
        }

        // 5. 会话不存在 / 工作区已切换
        if matchesAny(probe, keywords: [
            "sessionnotfound", "session_not_found", "session not found",
            "conversation not found", "会话不存在",
        ]) {
            return HumanTranslatedError(
                summary: String(localized: "未找到该会话，可能已在桌面端移除或切换了工作区"),
                technicalDetail: combinedDetail,
                recovery: nil
            )
        }

        // 6. Git 常见冲突 / 无已暂存变更 / 非 Git 仓库
        if matchesAny(probe, keywords: ["not a git repository", "不是 git 仓库"]) {
            return HumanTranslatedError(
                summary: String(localized: "当前工作区尚未初始化 Git 仓库"),
                technicalDetail: combinedDetail,
                recovery: nil
            )
        }
        if matchesAny(probe, keywords: ["nothing to commit", "no staged changes", "没有已暂存"]) {
            return HumanTranslatedError(
                summary: String(localized: "暂无已暂存的文件变更可提交"),
                technicalDetail: combinedDetail,
                recovery: nil
            )
        }
        if matchesAny(probe, keywords: ["non-fast-forward", "rejected", "fetch first"])
            && matchesAny(probe, keywords: ["git", "push", "branch"]) {
            return HumanTranslatedError(
                summary: String(localized: "远端分支有新提交，请先在桌面端拉取合并后再推送"),
                technicalDetail: combinedDetail,
                recovery: nil
            )
        }

        // 7. 协议/RPC/zod/异常类名清洗
        let cleaned = sanitizeForHuman(trimmedRaw)
        if looksTechnical(cleaned) || cleaned.isEmpty {
            return HumanTranslatedError(
                summary: String(localized: "桌面端未能完成该操作，请重试或展开详情查看原因"),
                technicalDetail: combinedDetail,
                recovery: .retry
            )
        }

        return HumanTranslatedError(
            summary: cleaned,
            technicalDetail: combinedDetail,
            recovery: .retry
        )
    }

    static func translateAck(_ ack: JSONValue?) -> HumanTranslatedError? {
        guard let ack else {
            return translate(String(localized: "命令未送达（连接中断或不在连接态）"), reasonCode: "client.notDelivered")
        }
        let parsed = CommandAck(ack)
        guard parsed.isFailure else { return nil }
        let raw = parsed.failureText ?? parsed.message ?? parsed.status ?? "rejected"
        return translate(raw, reasonCode: parsed.reasonCode)
    }

    /// 清洗绝对路径、内部前缀（桌面端拒绝（xxx）：/ 本地拦截（client.xxx）：）、裸会话 UUID
    static func sanitizeForHuman(_ raw: String) -> String {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)

        // 剥离「桌面端拒绝（reasonCode）：」「本地拦截（client.xxx）：」包装壳，保留可读尾句
        text = text.replacingOccurrences(
            of: #"^(?:桌面端拒绝|本地拦截)（[A-Za-z0-9_.\-:]+）[：:]\s*"#,
            with: "",
            options: .regularExpression
        )
        if text.hasSuffix("）"),
           text.range(of: #"^(?:桌面端拒绝|本地拦截)（[A-Za-z0-9_.\-:]+）$"#, options: .regularExpression) != nil {
            return ""
        }

        // 剥离本机/桌面绝对路径
        text = text.replacingOccurrences(
            of: #"/(?:Users|var|tmp|private|home|opt)/[^\s，。,;:)）]+"#,
            with: String(localized: "桌面目录"),
            options: .regularExpression
        )

        // 剥离裸会话 UUID / sess_xxx 标识
        text = text.replacingOccurrences(
            of: #"\b(?:sess|conv|run|interaction)_[A-Za-z0-9\-]{10,}\b"#,
            with: "",
            options: .regularExpression
        )
        text = text.replacingOccurrences(
            of: #"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"#,
            with: "",
            options: .regularExpression
        )

        return text.trimmingCharacters(in: CharacterSet(charactersIn: " ·:：")).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func looksTechnical(_ text: String) -> Bool {
        let lower = text.lowercased()
        return matchesAny(lower, keywords: [
            "rpcerror", "zoderror", "invalid_type", "unrecognized_keys",
            "fault.", "proto.", "client.", "exception", "stacktrace",
            "{\"code\":", "[{\"code\":", "undefined is not", "cannot read properties of",
            "nsurlerrordomain", "kcfstreamerror",
        ])
    }

    private static func matchesAny(_ lower: String, keywords: [String]) -> Bool {
        for keyword in keywords where lower.contains(keyword) {
            return true
        }
        return false
    }
}

/// U-11：通用人话报错横幅（支持「详情」折叠、开发者模式直显原文、一键自愈 CTA）
struct HumanErrorBanner: View {
    let rawError: String
    var reasonCode: String? = nil
    var identifier: String = "human-error-banner"
    var retryIdentifier: String? = nil
    var isRecovering: Bool = false
    var onRecover: ((HumanErrorRecoveryKind) -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    @Environment(AppSettingsModel.self) private var settings
    @State private var showTechnical = false

    var body: some View {
        let translated = HumanErrorTranslator.translate(rawError, reasonCode: reasonCode)
        let devMode = settings.effectiveDeveloperMode
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(alignment: .center, spacing: T.sp2) {
                Image(systemName: "exclamationmark.circle.fill")
                    .font(.system(size: 13))
                    .foregroundColor(T.red)
                Text(devMode ? translated.technicalDetail : translated.summary)
                    .font(T.font(12, .medium))
                    .foregroundColor(T.text)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                if !devMode, translated.hasDistinctDetail {
                    Button {
                        withAnimation(.easeInOut(duration: 0.15)) {
                            showTechnical.toggle()
                        }
                    } label: {
                        Text(showTechnical ? String(localized: "收起详情") : String(localized: "详情"))
                            .font(T.font(11, .medium))
                            .foregroundColor(T.text3)
                            .padding(.horizontal, T.sp2)
                            .frame(minHeight: 36)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("\(identifier)-detail-toggle")
                }
                if let recovery = translated.recovery,
                   let ctaTitle = translated.recoveryTitle,
                   let onRecover {
                    Button {
                        onRecover(recovery)
                    } label: {
                        HStack(spacing: 4) {
                            if isRecovering {
                                SpinnerView(color: T.onSeal, size: 11)
                            }
                            Text(isRecovering ? String(localized: "处理中…") : ctaTitle)
                                .font(T.font(12, .semibold))
                                .foregroundColor(T.onSeal)
                        }
                        .padding(.horizontal, T.sp3)
                        .frame(minHeight: 36)
                        .background(T.seal)
                        .clipShape(Capsule())
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .disabled(isRecovering)
                    .accessibilityIdentifier(retryIdentifier ?? "\(identifier)-cta")
                }
                if let onDismiss {
                    Button(action: onDismiss) {
                        Image(systemName: "xmark")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundColor(T.text3)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("\(identifier)-dismiss")
                }
            }
            if !devMode, showTechnical, translated.hasDistinctDetail {
                Text(translated.technicalDetail)
                    .font(T.mono(11))
                    .foregroundColor(T.text2)
                    .textSelection(.enabled)
                    .padding(T.sp2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(T.bgCode)
                    .clipShape(RoundedRectangle(cornerRadius: T.rS))
                    .accessibilityIdentifier("\(identifier)-detail")
            }
        }
        .padding(.horizontal, T.sp3)
        .padding(.vertical, 6)
        .background(T.bgCard)
        .clipShape(RoundedRectangle(cornerRadius: T.rM))
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.redLine, lineWidth: 1))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }
}
