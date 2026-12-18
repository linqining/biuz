import XCTest
@testable import ZCodeMobile

/// 凭据读取语义单测（web v3.18.2 凭证安全对齐，2026-11-19）
///
/// 权威源：`packages/shared/src/credential-security/systemCredentialCipher.ts:61-75`
/// ——「密文损坏」与「系统钥匙串不可用」必须是两个不同的错误码，
/// 否则上层恢复逻辑会把「库锁定」当成登录失效误删数据。
/// 清理白名单唯一判据：`packages/shared/src/oauth.ts:42-56 isCredentialDecryptError`。
final class CredentialReadPolicyTests: XCTestCase {

    // MARK: ① OSStatus → 语义三分

    func testItemNotFoundIsAbsentNotFailure() {
        XCTAssertEqual(CredentialReadPolicy.classify(status: errSecItemNotFound, payload: nil), .absent)
        XCTAssertEqual(
            CredentialReadPolicy.classify(status: errSecItemNotFound, payload: Data("x".utf8)),
            .absent,
            "没有记录时不得因 payload 判损坏",
        )
    }

    func testSuccessWithPayloadIsValue() {
        let payload = Data("token".utf8)
        XCTAssertEqual(CredentialReadPolicy.classify(status: errSecSuccess, payload: payload), .value(payload))
    }

    func testSuccessWithoutPayloadIsCorrupt() {
        // 成功却没数据 = 库实现异常 → 结构非法（corrupt 是唯一可清理档）
        XCTAssertEqual(CredentialReadPolicy.classify(status: errSecSuccess, payload: nil), .failed(.corrupt))
        XCTAssertEqual(CredentialReadPolicy.classify(status: errSecSuccess, payload: Data()), .failed(.corrupt))
    }

    func testInteractionAndAuthStatusAreAuthFailed() {
        for status in [errSecAuthFailed, errSecUserCanceled, errSecInteractionNotAllowed, errSecInteractionRequired] {
            XCTAssertEqual(CredentialReadPolicy.reason(for: status), .authFailed, "status=\(status)")
        }
    }

    func testDecodeStatusIsCorrupt() {
        XCTAssertEqual(CredentialReadPolicy.reason(for: errSecDecode), .corrupt)
    }

    func testUnknownStatusDefaultsToUnavailableNeverCorrupt() {
        // web :67-75：系统库锁定/缺失不能冒充密文损坏——未知码一律按不可用（保留数据）
        for status: OSStatus in [errSecNotAvailable, -1, -25300 - 1, 99999] {
            let reason = CredentialReadPolicy.reason(for: status)
            XCTAssertNotEqual(reason, .corrupt, "status=\(status) 不得判损坏")
            XCTAssertEqual(reason, .unavailable, "status=\(status) 应判不可用")
        }
    }

    // MARK: ② 处置方案（清理白名单）

    func testRecoveryMapping() {
        XCTAssertEqual(CredentialFailureReason.itemNotFound.recovery, .requireLogin)
        XCTAssertEqual(CredentialFailureReason.unavailable.recovery, .keepDataAndRetry)
        XCTAssertEqual(CredentialFailureReason.authFailed.recovery, .keepDataAndRetry)
        XCTAssertEqual(CredentialFailureReason.corrupt.recovery, .purgeAndRequireLogin)
    }

    func testOnlyCorruptCanPurge() {
        for reason in CredentialFailureReason.allCases {
            XCTAssertEqual(
                CredentialReadPolicy.canPurge(reason),
                reason == .corrupt,
                "只有 corrupt 允许清理：\(reason)",
            )
        }
    }

    // MARK: ③ 三端同口径的稳定错误码

    func testWebErrorCodesAligned() {
        XCTAssertEqual(CredentialFailureReason.corrupt.webErrorCode, "ZCODE_CREDENTIAL_DECRYPT_FAILED")
        XCTAssertEqual(CredentialFailureReason.unavailable.webErrorCode, "CREDENTIAL_SECURE_STORAGE_UNAVAILABLE")
        XCTAssertEqual(CredentialFailureReason.authFailed.webErrorCode, "CREDENTIAL_SECURE_STORAGE_UNAVAILABLE")
    }

    // MARK: ④ 文案（不暴露材料、可执行）

    func testMessagesAreActionableAndNotLeaking() {
        XCTAssertEqual(CredentialReadPolicy.message(for: .itemNotFound), "", "没有记录不需要额外提示")
        for reason in [CredentialFailureReason.unavailable, .authFailed, .corrupt] {
            let message = CredentialReadPolicy.message(for: reason)
            XCTAssertFalse(message.isEmpty, "\(reason) 必须有可执行提示")
            XCTAssertFalse(message.contains("token"), "文案不得出现凭据字面量")
        }
    }

    // MARK: ⑤ 账户层读取结果（值/没有/失败三分）

    func testOAuthOutcomeAccessors() {
        let tokenSet = OAuthTokenSet(accessToken: "a", zcodeJwtToken: "j", expiresAt: nil)
        let user = OAuthUserInfo(id: "u", username: "u", displayName: "U", avatarUrl: nil)
        let value = OAuthCredentialReadOutcome.value(tokenSet: tokenSet, userInfo: user)
        XCTAssertEqual(value.credentials?.tokenSet.zcodeJwtToken, "j")
        XCTAssertNil(value.failure)

        let failed = OAuthCredentialReadOutcome.failed(.unavailable)
        XCTAssertNil(failed.credentials, "不可用时不得返回半截凭据")
        XCTAssertEqual(failed.failure, .unavailable)

        XCTAssertNil(OAuthCredentialReadOutcome.absent.credentials)
        XCTAssertNil(OAuthCredentialReadOutcome.absent.failure)
    }

    func testDecodingFailureIsCorrupt() {
        XCTAssertEqual(CredentialReadPolicy.classifyDecodingFailure(), .failed(.corrupt))
    }

    // MARK: ⑥ 镜像脱敏与 OAuth state 掩码（C0-2 / C0-3）

    func testServerRegistryMirrorStripsTokenAndPassHash() throws {
        let suiteName = "CredentialReadPolicyTests.mirror.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let config = ServerConfig(
            id: "srv-1",
            name: "Mac Studio",
            host: "192.168.1.24",
            port: 3000,
            useTLS: false,
            token: "secret-lan-token-xyz",
            lastConnectedAt: Date(timeIntervalSince1970: 1_700_000_000),
            preferredWorkspacePath: "/Users/mac/project",
            relay: RelayLinkConfig(
                wssURL: "wss://zcode.z.ai/api/v1/remote/ws2",
                machineName: "Mac Studio",
                deviceSid: "sid-abc",
                passHash: "secret-relay-hash-999",
                desktopAppVersion: "4.2.0",
                protocolVersion: 2,
                deviceMid: "mid-xyz"
            )
        )

        ServerRegistry.syncMirror([config], defaults: defaults)
        let rawData = try XCTUnwrap(defaults.data(forKey: "server.configs.mirror.v1"))
        let rawJSON = try XCTUnwrap(String(data: rawData, encoding: .utf8))
        XCTAssertFalse(rawJSON.contains("secret-lan-token-xyz"), "UserDefaults 镜像禁止存明文 token")
        XCTAssertFalse(rawJSON.contains("secret-relay-hash-999"), "UserDefaults 镜像禁止存明文 passHash")
        XCTAssertFalse(rawJSON.contains("\"token\""), "脱敏镜像 schema 不得包含 token 字段")
        XCTAssertFalse(rawJSON.contains("\"passHash\""), "脱敏镜像 schema 不得包含 passHash 字段")

        let restored = ServerRegistry.mirroredServers(defaults: defaults)
        XCTAssertEqual(restored.count, 1)
        XCTAssertEqual(restored[0].id, "srv-1")
        XCTAssertEqual(restored[0].host, "192.168.1.24")
        XCTAssertEqual(restored[0].token, "")
        XCTAssertEqual(restored[0].relay?.deviceSid, "sid-abc")
        XCTAssertEqual(restored[0].relay?.deviceMid, "mid-xyz")
        XCTAssertNil(restored[0].relay?.passHash)
    }

    func testServerRegistryMirroredServersScrubsLegacyPlaintextBlob() throws {
        let suiteName = "CredentialReadPolicyTests.legacy.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let legacyConfig = ServerConfig(
            id: "srv-legacy",
            name: "Legacy",
            host: "10.0.0.2",
            port: 3000,
            useTLS: false,
            token: "legacy-secret-token",
            lastConnectedAt: nil,
            preferredWorkspacePath: nil,
            relay: RelayLinkConfig(
                wssURL: "wss://zcode.z.ai/ws?mid=1",
                machineName: "Legacy",
                deviceSid: "sid-old",
                passHash: "legacy-pass-hash",
                desktopAppVersion: nil,
                protocolVersion: 1,
                deviceMid: nil
            )
        )
        let legacyData = try JSONEncoder().encode([legacyConfig])
        defaults.set(legacyData, forKey: "server.configs.mirror.v1")

        let restored = ServerRegistry.mirroredServers(defaults: defaults)
        XCTAssertEqual(restored.count, 1)
        XCTAssertEqual(restored[0].token, "")
        XCTAssertNil(restored[0].relay?.passHash)

        // 读过之后旧明文镜像应就地清洗为脱敏版
        let scrubbedData = try XCTUnwrap(defaults.data(forKey: "server.configs.mirror.v1"))
        let scrubbedJSON = try XCTUnwrap(String(data: scrubbedData, encoding: .utf8))
        XCTAssertFalse(scrubbedJSON.contains("legacy-secret-token"))
        XCTAssertFalse(scrubbedJSON.contains("legacy-pass-hash"))
    }

    func testOAuthStateMaskPrefixSuffix() {
        XCTAssertEqual(OAuthCredentialStore.maskPrefixSuffix(""), "—")
        XCTAssertEqual(OAuthCredentialStore.maskPrefixSuffix("short123"), "••••••••t123")
        XCTAssertEqual(
            OAuthCredentialStore.maskPrefixSuffix("st_abcdef1234567890wxyz"),
            "st_abc••••wxyz"
        )
    }

    // MARK: ⑦ S3 OAuth 回调严格 scheme+host 校验 & S4 诊断导出脱敏

    func testOAuthCallbackURLStrictSchemeAndHostValidation() {
        let provider = ZaiOAuthProvider()
        XCTAssertTrue(provider.isCallbackURL(URL(string: "https://zcode.z.ai/remote/v4?state=abc&code=123")!))
        XCTAssertTrue(provider.isCallbackURL(URL(string: "https://zcode.z.ai/cn/share/callback?state=abc&code=123")!))
        XCTAssertFalse(
            provider.isCallbackURL(URL(string: "http://zcode.z.ai/remote/v4?state=abc&code=123")!),
            "禁止 https 回调降级为 http")
        XCTAssertFalse(
            provider.isCallbackURL(URL(string: "https://evil.example/cn/share/callback?state=abc&code=123")!),
            "禁止任意外部域冒充回调")
        XCTAssertFalse(
            provider.isCallbackURL(URL(string: "https://zcode.z.ai/remote/v4")!),
            "/remote/v4 缺少 state 与 code/authCode/error 不得误判为回调")
    }

    func testDiagnosticsSanitizeSensitiveTextMasksSecrets() {
        let raw = "GET /ws?token=sec123&hash=h999&code=c777&jwt=eyJhbGciOiJIUzI1NiJ9 Authorization: Bearer topsecret-jwt"
        let cleaned = DiagnosticsExportView.sanitizeSensitiveText(raw)
        XCTAssertFalse(cleaned.contains("sec123"))
        XCTAssertFalse(cleaned.contains("h999"))
        XCTAssertFalse(cleaned.contains("c777"))
        XCTAssertFalse(cleaned.contains("eyJhbGciOiJIUzI1NiJ9"))
        XCTAssertFalse(cleaned.contains("topsecret-jwt"))
        XCTAssertTrue(cleaned.contains("token=***"))
        XCTAssertTrue(cleaned.contains("hash=***"))
        XCTAssertTrue(cleaned.contains("code=***"))
        XCTAssertTrue(cleaned.contains("jwt=***"))
        XCTAssertTrue(cleaned.contains("Authorization: ***"))
    }
}
