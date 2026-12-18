import SwiftUI

// MARK: - O3-A 登录成功（displayName / avatarUrl / tokenSet 摘要）

struct OAuthSuccessView: View {
    @Environment(AppSession.self) private var session
    @Environment(AppSettingsModel.self) private var settings
    var onContinue: () -> Void

    /// 登录直达会话（项 1）状态机：进入本页即自动尝试连上已配对的桌面端
    enum AutoLinkPhase: Equatable {
        case idle
        case connecting(source: String?)
        case connected
        case selecting([AppSession.RelayDeviceSummary])
        case noDevice
        case failed(source: String?, detail: String)
    }
    @State private var autoPhase: AutoLinkPhase = .idle
    @State private var pasteError: String?

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                VStack(spacing: 12) {
                    Image(systemName: "checkmark")
                        .font(.system(size: 24, weight: .bold))
                        .foregroundColor(T.accentText)
                        .frame(width: 56, height: 56)
                        .background(T.accentDim)
                        .clipShape(Circle())
                    Text(String(localized: "已使用 Z.ai 账号登录"))
                        .font(T.font(17, .heavy))
                        .foregroundColor(T.text)
                }
                .padding(.top, T.sp2)

                if let userInfo = session.oauthUserInfo, let tokenSet = session.oauthTokenSet {
                    userCard(userInfo)
                    if settings.effectiveDeveloperMode {
                        tokenSetSummary(tokenSet)
                        bearerNote
                    }
                }
                autoLinkSection
                Spacer(minLength: 16)
                Button(action: onContinue) {
                    HStack {
                        Text(String(localized: "开始使用"))
                        Image(systemName: "chevron.right").font(.system(size: 14, weight: .semibold))
                    }
                    .font(T.font(15, .semibold))
                    .foregroundColor(T.onAccent)
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .background(T.accent)
                    .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .accessibilityIdentifier("o3-btn-continue")
                .padding(.bottom, 12)
            }
            .padding(.horizontal, T.sp6)
        }
        .scrollIndicators(.hidden)
        .task {
            // 登录成功回调链的直达动作：自动发现设备并连接（无设备/失败不静默，
            // 落为下方可行动引导卡）。无配对设备时该调用立即返回，不影响页面呈现。
            guard autoPhase == .idle else { return }
            autoPhase = .connecting(source: session.savedServer?.relay != nil
                ? session.savedServer?.displayName : nil)
            let outcome = await session.autoConnectAfterLogin()
            switch outcome {
            case .connected:
                autoPhase = .connected
            case .needsSelection(let devices):
                autoPhase = .selecting(devices)
            case .noPairedDevice:
                autoPhase = .noDevice
            case .failed(let source):
                autoPhase = .failed(source: source, detail: String(localized: "连接未成功，桌面端可能未在线"))
            }
        }
    }

    // MARK: 登录直达区块（连接中 / 无设备 / 失败三态，全部可行动）

    @ViewBuilder
    private var autoLinkSection: some View {
        switch autoPhase {
        case .idle:
            EmptyView()
        case .connected:
            HStack(spacing: T.sp3) {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 16))
                    .foregroundColor(T.accentText)
                VStack(alignment: .leading, spacing: 1) {
                    Text(String(localized: "已自动连接桌面端"))
                        .font(T.font(13, .semibold))
                        .foregroundColor(T.text)
                    Text(session.savedServer?.displayName ?? String(localized: "我的 Mac"))
                        .font(T.mono(11))
                        .foregroundColor(T.text3)
                        .lineLimit(1)
                }
                Spacer()
            }
            .card(padding: T.sp3)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("o3-card-autolink-connected")
        case .connecting(let source):
            HStack(spacing: T.sp3) {
                SpinnerView(size: 16)
                VStack(alignment: .leading, spacing: 1) {
                    Text(String(localized: "正在连接我的 Mac…"))
                        .font(T.font(13, .semibold))
                        .foregroundColor(T.text)
                    Text(source ?? String(localized: "正在发现已配对的桌面设备"))
                        .font(T.mono(11))
                        .foregroundColor(T.text3)
                        .lineLimit(1)
                }
                Spacer()
            }
            .card(padding: T.sp3)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("o3-card-autolink")
        case .selecting(let devices):
            // 006 多实例：按 MID 分组（AppSession.groupDevicesByMid，web
            // groupWebRemoteControlDevices 同参）——同 MID ≥2 在线实例的组先渲染
            // 组头（web sheetDescription 同文案「这台电脑上有 N 个 ZCode 在线」）
            // 再列实例；单实例组保持平铺。
            let groups = AppSession.groupDevicesByMid(devices)
            VStack(alignment: .leading, spacing: T.sp2) {
                Text(String(localized: "发现多个在线桌面端，选择一个连接"))
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text)
                ForEach(groups) { group in
                    if group.needsInstanceSheet {
                        Text(String(format: String(localized: "这台电脑上有 %lld 个 ZCode 在线，选择要连接的一个"), group.onlineConnections.count))
                            .font(T.font(11))
                            .foregroundColor(T.text3)
                            .accessibilityIdentifier("006-sheet-desc")
                    }
                    ForEach(group.needsInstanceSheet ? group.onlineConnections : [group.onlineConnections.first].compactMap { $0 }) { device in
                        Button {
                            connectSelected(device)
                        } label: {
                            HStack(spacing: T.sp2) {
                                Image(systemName: "desktopcomputer")
                                    .font(.system(size: 12))
                                    .foregroundColor(T.accentText)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(device.displayName)
                                        .font(T.font(13, .medium))
                                        .foregroundColor(T.text)
                                    Text([device.platform, device.version]
                                        .compactMap { $0 }.joined(separator: " · "))
                                        .font(T.mono(10))
                                        .foregroundColor(T.text3)
                                        .lineLimit(1)
                                }
                                Spacer()
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 10, weight: .semibold))
                                    .foregroundColor(T.text3)
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("006-row-\(device.deviceSid)")
                    }
                }
            }
            .card(padding: T.sp3)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("o3-card-autolink-devices")
        case .noDevice:
            autoLinkGuide(
                icon: "desktopcomputer.and.arrow.down", tint: T.orange,
                title: String(localized: "暂未发现已配对的桌面设备"),
                detail: String(localized: "在桌面端打开 Web 远程控制并复制配对链接，回到这里粘贴即可直达；也可以先开始使用，稍后从连接页扫码。"))
        case .failed(let source, let detail):
            autoLinkGuide(
                icon: "exclamationmark.triangle", tint: T.orange,
                title: String(localized: "连接 \(source ?? String(localized: "我的 Mac")) 失败"),
                detail: String(localized: "\(detail)。可检查桌面端是否在线后重试，或重新复制配对链接粘贴。"))
        }
    }

    /// 多设备选择：连接所选设备并切到连接中/失败态。
    private func connectSelected(_ device: AppSession.RelayDeviceSummary) {
        autoPhase = .connecting(source: device.displayName)
        Task {
            let outcome = await session.connectRelayDevice(device)
            await MainActor.run {
                switch outcome {
                case .connected:
                    autoPhase = .connected
                case .needsSelection(let devices):
                    autoPhase = .selecting(devices)
                case .noPairedDevice:
                    autoPhase = .noDevice
                case .failed(let source):
                    autoPhase = .failed(source: source,
                                        detail: String(localized: "连接未成功，桌面端可能未在线"))
                }
            }
        }
    }

    private func autoLinkGuide(icon: String, tint: Color, title: String, detail: String) -> some View {
        VStack(alignment: .leading, spacing: T.sp2) {
            HStack(spacing: T.sp2) {
                Image(systemName: icon)
                    .font(.system(size: 13))
                    .foregroundColor(tint)
                Text(title)
                    .font(T.font(13, .semibold))
                    .foregroundColor(T.text)
                Spacer()
            }
            Text(detail)
                .font(T.font(12))
                .foregroundColor(T.text2)
                .lineSpacing(3)
                .fixedSize(horizontal: false, vertical: true)
            if let pasteError {
                Text(pasteError)
                    .font(T.font(11))
                    .foregroundColor(T.red)
            }
            HStack(spacing: 10) {
                Button {
                    connectFromClipboard()
                } label: {
                    Label(String(localized: "粘贴链接连接"), systemImage: "doc.on.clipboard")
                        .font(T.font(13, .semibold))
                        .foregroundColor(T.onAccent)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(T.accent)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .accessibilityIdentifier("o3-act-paste-link")

                Button {
                    onContinue()
                } label: {
                    Text(String(localized: "先去连接桌面端"))
                        .font(T.font(13, .semibold))
                        .foregroundColor(T.text)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                }
                .accessibilityIdentifier("o3-act-skip-connect")
            }
            .padding(.top, 2)
        }
        .card(padding: T.sp3)
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.orange.opacity(0.45), lineWidth: 1))
        // 透明容器：容器可定位（o3-card-autolink），粘贴/跳过动作保留各自 identifier
        // （同 05-approval-card 处理，容器 identifier 不吞后代）
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("o3-card-autolink")
    }

    /// 剪贴板 → 云中继配对链接 → 既有 connectRelayLink（成功由 dismissFlow 收起本 cover）
    private func connectFromClipboard() {
        guard let text = UIPasteboard.general.string,
              ConnectURLParser.parseRelayLink(text) != nil else {
            pasteError = String(localized: "剪贴板中没有云中继配对链接（桌面端 Web 远程控制 → 复制链接）")
            return
        }
        pasteError = nil
        autoPhase = .connecting(source: String(localized: "剪贴板配对链接"))
        Task {
            await session.connectRelayLink(text)
            if case .connected = session.mode {
                autoPhase = .connected
            } else {
                session.cancelConnecting()
                autoPhase = .failed(source: String(localized: "剪贴板配对链接"), detail: String(localized: "链接无效或桌面端离线"))
            }
        }
    }

    private func userCard(_ userInfo: OAuthUserInfo) -> some View {
        HStack(spacing: 14) {
            OAuthAvatar(userInfo: userInfo, size: 56)
            VStack(alignment: .leading, spacing: 3) {
                Text(userInfo.displayName)
                    .font(T.font(17, .heavy))
                    .foregroundColor(T.text)
                Text(settings.effectiveDeveloperMode
                     ? "@\(userInfo.username) · \(userInfo.id)"
                     : (userInfo.username.isEmpty ? "Z.ai" : "@\(userInfo.username)"))
                    .font(T.mono(12))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
                HStack(spacing: 6) {
                    StatusPill(text: "ZAI · chat.z.ai", kind: .done, compact: true)
                    StatusPill(text: "Coding Plan", kind: .tag, compact: true)
                }
                .padding(.top, 4)
            }
            Spacer()
        }
        .card(padding: T.sp4)
        .accessibilityIdentifier("o3-card-user")
    }

    private func tokenSetSummary(_ tokenSet: OAuthTokenSet) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: T.sp2) {
                Text(String(localized: "凭据摘要 · tokenSet"))
                    .font(T.font(13, .bold))
                    .foregroundColor(T.text2)
                Text(String(localized: "仅存 Keychain"))
                    .font(T.font(11))
                    .foregroundColor(T.text3)
            }
            VStack(spacing: 0) {
                summaryRow(icon: "key", title: "accessToken",
                           detail: "zai access_token · \(OAuthCredentialStore.mask(tokenSet.accessToken))",
                           trailing: String(localized: "掩码"))
                summaryRow(icon: "checkmark.seal", title: "zcodeJwtToken",
                           detail: String(localized: "data.token · zcode JWT · 已签发"), trailing: nil, tint: T.accentText)
                summaryRow(icon: "clock", title: "expiresAt",
                           detail: tokenSet.expiresAt.map {
                               String(localized: "有效期至 \(Self.formatter.string(from: $0)) · 由 expires_in 换算")
                           } ?? String(localized: "未返回 expires_in"), trailing: nil)
            }
            .background(T.bgCard)
            .clipShape(RoundedRectangle(cornerRadius: T.rL))
            .overlay(RoundedRectangle(cornerRadius: T.rL).stroke(T.border, lineWidth: 1))
        }
    }

    private func summaryRow(icon: String, title: String, detail: String, trailing: String?, tint: Color = T.text2) -> some View {
        HStack(spacing: T.sp2) {
            Image(systemName: icon)
                .font(.system(size: 12))
                .foregroundColor(tint)
                .frame(width: 30, height: 30)
                .background(T.bgElevated)
                .clipShape(RoundedRectangle(cornerRadius: 9))
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(T.font(13)).foregroundColor(T.text)
                Text(detail)
                    .font(T.mono(11))
                    .foregroundColor(T.text3)
                    .lineLimit(1)
            }
            Spacer()
            if let trailing {
                Text(trailing).font(T.mono(11)).foregroundColor(T.text3)
            }
        }
        .padding(.horizontal, 14)
        .frame(minHeight: 44)
    }

    private var bearerNote: some View {
        HStack(alignment: .top, spacing: 7) {
            Image(systemName: "curlybraces")
                .font(.system(size: 11))
                .foregroundColor(T.text3)
            Text(String(localized: "后续请求携带 Authorization: Bearer {accessToken}（conversationSharePreviewClient.ts:145，转引）"))
                .font(T.font(11))
                .foregroundColor(T.text3)
        }
    }

    static let formatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd HH:mm"
        return formatter
    }()
}

/// 头像位：avatarUrl 渲染；data:image base64 解码；无图渐变+首字母兜底
struct OAuthAvatar: View {
    let userInfo: OAuthUserInfo
    var size: CGFloat = 48

    var body: some View {
        Group {
            if let image = decodedImage {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
            } else if let urlString = userInfo.avatarUrl, urlString.hasPrefix("http"), let url = URL(string: urlString) {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image.resizable().scaledToFill()
                    } else {
                        fallback
                    }
                }
            } else {
                fallback
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
    }

    private var fallback: some View {
        Text(String(userInfo.displayName.prefix(1)).uppercased())
            .font(T.font(size * 0.4, .heavy))
            .foregroundColor(T.text)
            .frame(width: size, height: size)
            .background(T.bgInput)
    }

    private var decodedImage: UIImage? {
        guard let urlString = userInfo.avatarUrl,
              urlString.lowercased().hasPrefix("data:image"),
              let commaIndex = urlString.firstIndex(of: ",") else { return nil }
        let base64 = String(urlString[urlString.index(after: commaIndex)...])
        guard let data = Data(base64Encoded: base64) else { return nil }
        return UIImage(data: data)
    }
}

// MARK: - O3-B 失败 / 用户取消 · 重试（五态对照）

struct OAuthFailureView: View {
    @Environment(AppSettingsModel.self) private var settings
    let error: OAuthError
    let stateValue: String
    var onRetry: () -> Void
    var onSwitchProvider: () -> Void
    var onSkip: () -> Void

    var body: some View {
        ScrollView {
            VStack(spacing: T.sp3) {
                errorCard
                Button(action: onRetry) {
                    Label(String(localized: "重新登录"), systemImage: "arrow.clockwise")
                        .font(T.font(15, .semibold))
                        .foregroundColor(T.onAccent)
                        .frame(maxWidth: .infinity, minHeight: 48)
                        .background(T.accent)
                        .clipShape(RoundedRectangle(cornerRadius: T.rM))
                }
                .accessibilityIdentifier("o3-btn-retry")

                HStack(spacing: 10) {
                    Button(action: onSwitchProvider) {
                        Label(String(localized: "改用 BigModel 登录"), systemImage: "key")
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.text)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                    }
                    .accessibilityIdentifier("o3-btn-switch-provider")
                    Button(action: onSkip) {
                        Label(String(localized: "跳过 · 连接桌面端"), systemImage: "display")
                            .font(T.font(14, .semibold))
                            .foregroundColor(T.text)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.borderStrong, lineWidth: 1))
                    }
                    .accessibilityIdentifier("o3-btn-skip")
                }

                if settings.effectiveDeveloperMode {
                    comparisonList
                }
                Spacer(minLength: 12)
                Text(settings.effectiveDeveloperMode
                     ? String(localized: "重试保留发起参数（client_id / redirect_uri）并重置一次性 state\n登录非使用前提：可跳过登录直接连接局域网桌面端")
                     : String(localized: "局域网直连电脑无需登录账号，可直接跳过并扫码配对"))
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .multilineTextAlignment(.center)
                    .lineSpacing(3)
                    .padding(.bottom, 10)
            }
            .padding(.horizontal, T.sp4)
            .padding(.top, T.sp2)
        }
        .scrollIndicators(.hidden)
    }

    private var errorCard: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: "exclamationmark.triangle.fill")
                    .font(.system(size: 17))
                    .foregroundColor(error == .userCancelled ? T.text2 : T.red)
                    .frame(width: 44, height: 44)
                    .background(error == .userCancelled ? T.bgInput : T.redDim)
                    .clipShape(RoundedRectangle(cornerRadius: 13))
                VStack(alignment: .leading, spacing: 5) {
                    Text(error.title)
                        .font(T.font(15, .bold))
                        .foregroundColor(T.text)
                    if settings.effectiveDeveloperMode {
                        HStack(spacing: 8) {
                            Text(errCode)
                                .font(T.mono(11))
                                .foregroundColor(T.text2)
                                .padding(.horizontal, T.sp2)
                                .padding(.vertical, 3)
                                .background(T.bgInput)
                                .clipShape(RoundedRectangle(cornerRadius: 6))
                                .accessibilityIdentifier("o3-err-code")
                            Text("state=\(OAuthCredentialStore.maskPrefixSuffix(stateValue))")
                                .font(T.mono(11))
                                .foregroundColor(T.text3)
                        }
                    }
                }
            }
            Text(explanation)
                .font(T.font(13))
                .foregroundColor(T.text2)
                .lineSpacing(3)
        }
        .card(padding: 14)
        .overlay(RoundedRectangle(cornerRadius: T.rM).stroke(T.redLine, lineWidth: 1))
    }

    private var errCode: String {
        switch error {
        case .userCancelled: return String(localized: "未产生 code · 未产生 error")
        case .serverError(let detail): return "error=\(detail)"
        case .stateMismatch: return String(localized: "state 缺失或不匹配")
        case .exchangeFailed(let detail): return "EXCHANGE · \(detail)"
        case .keychainFailed: return String(localized: "KEYCHAIN 写入失败")
        }
    }

    private var explanation: String {
        if settings.effectiveDeveloperMode {
            switch error {
            case .userCancelled:
                return String(localized: "你在授权 Sheet 中取消了授权（✕ / 下拉抓手 / 页内「取消」等价），未产生 code 亦无 error 参数。重新登录即可再次发起，登录状态不受影响。")
            case .serverError(let detail):
                return String(localized: "授权服务器返回 error=\(detail)。可重试或改用 BigModel 登录；若持续出现请检查账号状态。")
            case .stateMismatch:
                return String(localized: "回调 state 与发起值不一致或缺失（state 必填，防 CSRF）。为安全起见不接受降级，请重新发起授权。")
            case .exchangeFailed(let detail):
                return String(localized: "POST /api/v1/oauth/token 失败（\(detail)）。请检查网络后重试；code/token 不回显。")
            case .keychainFailed:
                return String(localized: "令牌交换成功但凭据写入 Keychain 失败。请重试登录；若持续失败请检查系统存储设置。")
            }
        }
        switch error {
        case .userCancelled:
            return String(localized: "你已取消本次登录授权。可随时点击重新登录，或跳过登录先连接局域网电脑。")
        case .serverError:
            return String(localized: "账号授权未通过，请重试或切换登录方式；若持续失败请检查账号状态。")
        case .stateMismatch:
            return String(localized: "本次登录安全校验已过期或未通过，请重新发起登录。")
        case .exchangeFailed:
            return String(localized: "登录验证请求失败，请检查手机网络连接后重试。")
        case .keychainFailed:
            return String(localized: "登录信息未能保存到本机安全存储，请重试登录。")
        }
    }

    private var comparisonList: some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(String(localized: "常见登录失败对照 · 5 态"))
                .font(T.font(13, .bold))
                .foregroundColor(T.text2)
            VStack(spacing: 0) {
                comparisonRow(id: "o3-row-cancel", icon: "xmark", tint: T.text2,
                              title: String(localized: "用户取消 / Sheet 关闭"),
                              detail: String(localized: "✕ / 下拉 / 页内取消 → 未产生 code → 重新登录"))
                comparisonRow(id: "o3-row-error-param", icon: "exclamationmark.triangle", tint: T.red,
                              title: String(localized: "授权服务器返回 error"),
                              detail: String(localized: "按 error 值展示原因（如 access_denied）→ 重试或换 Provider"))
                comparisonRow(id: "o3-row-state", icon: "shield", tint: T.orange,
                              title: String(localized: "state 缺失或不匹配"),
                              detail: String(localized: "防伪校验失败（state 必填，缺失即报错）→ 重新发起，不接受降级"))
                comparisonRow(id: "o3-row-exchange", icon: "wifi", tint: T.blue,
                              title: String(localized: "令牌交换失败"),
                              detail: String(localized: "POST /api/v1/oauth/token 超时或响应 code≠0 → 检查网络后重试"))
                comparisonRow(id: "o3-row-keychain", icon: "shield.lefthalf.filled", tint: T.orange,
                              title: String(localized: "Keychain 写入失败"),
                              detail: String(localized: "交换成功但凭据落地失败 → 就地错误态，重试登录"))
            }
            .background(T.bgCard)
            .clipShape(RoundedRectangle(cornerRadius: T.rL))
            .overlay(RoundedRectangle(cornerRadius: T.rL).stroke(T.border, lineWidth: 1))
        }
    }

    private func comparisonRow(id: String, icon: String, tint: Color, title: String, detail: String) -> some View {
        HStack(spacing: T.sp2) {
            Image(systemName: icon)
                .font(.system(size: 12))
                .foregroundColor(tint)
                .frame(width: 30, height: 30)
                .background(T.bgElevated)
                .clipShape(RoundedRectangle(cornerRadius: 9))
            VStack(alignment: .leading, spacing: 1) {
                Text(title).font(T.font(14, .semibold)).foregroundColor(T.text)
                Text(detail)
                    .font(T.font(11))
                    .foregroundColor(T.text3)
                    .lineLimit(2)
            }
            Spacer()
        }
        .padding(.horizontal, 14)
        .frame(minHeight: 48)
        .accessibilityIdentifier(id)
    }
}
