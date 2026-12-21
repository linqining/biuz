import Foundation

extension RemoteConversationStore {

    // MARK: 会话上下文用量（G-021：v4 state.usage.contextWindow 优先，退化旧态）
    //
    // 【实证·ZCode v4 snapshot.ts:201-218】：
    // state.usage.contextWindow.{usedTokens, maxTokens, autoCompactThresholdTokens}；
    // 旧桌面 schema 为 state.runtime.contextUsage.{used, size}。nil = 桌面未回报 → UI 不渲染。

    func sessionContextUsage(in conversationID: String) async -> ContextUsageInfo? {
        guard let dict = snapshotState[conversationID]?.objectValue else { return nil }
        if let usageObj = dict["usage"]?.objectValue {
            let cumulative: ContextCumulativeUsage? = usageObj["cumulative"]?.objectValue.flatMap { c in
                func tokenCount(_ key: String) -> Int64? {
                    if let i = c[key]?.intValue { return Int64(i) }
                    if let d = c[key]?.doubleValue, d.isFinite { return Int64(d.rounded()) }
                    return nil
                }
                guard let input = tokenCount("inputTokens"),
                      let output = tokenCount("outputTokens"),
                      let cacheRead = tokenCount("cacheReadTokens"),
                      let cacheWrite = tokenCount("cacheWriteTokens") else { return nil }
                return ContextCumulativeUsage(
                    inputTokens: input,
                    outputTokens: output,
                    cacheReadTokens: cacheRead,
                    cacheWriteTokens: cacheWrite)
            }
            if let cw = usageObj["contextWindow"]?.objectValue,
               let used = cw["usedTokens"]?.intValue,
               let max = cw["maxTokens"]?.intValue, max > 0 {
                let threshold = cw["autoCompactThresholdTokens"]?.intValue
                return ContextUsageInfo(
                    used: used,
                    size: max,
                    autoCompactThresholdTokens: threshold,
                    cumulative: cumulative)
            }
        }
        let legacy = dict["runtime"]?.objectValue?["contextUsage"]?.objectValue
            ?? dict["contextUsage"]?.objectValue
        guard let used = legacy?["used"]?.intValue,
              let size = legacy?["size"]?.intValue, size > 0 else { return nil }
        return ContextUsageInfo(used: used, size: size)
    }

    // MARK: 附件预览读（G-014：attachmentReadV4 分块聚合）

    /// 桌面 schema（zcode-protocol-v4/transport.ts:955-1024）：
    /// params {sessionId, ref, target?, attachmentIndex?, offset, limit≤chunkMax}，
    /// result {dataBase64, mediaType(image/*|video/*|application/pdf), totalBytes, nextOffset?}。
    /// 分块循环聚合；上限 60 块 ≈ 30MB（=attachmentPreviewMaxChunks，core.ts:92——
    /// 2026-10-08 回归审核轮 §11.1#10：此前 8 块 ≈4MB 是旧 4MB 通道时代口径，20MB
    /// 放宽后大图/附件回显被静默截断成花图；越界 = 截断，按上游 previewTruncated
    /// 语义作失败处理，禁止拿前缀冒充完整预览）；失败返回 nil（UI 不渲染占位死块）。
    /// 附件预览进程内缓存（2026-11-28 用户「图片没缓存，每次打开会话都重新加载一遍」）。
    ///
    /// 此前每次进会话 `AttachmentThumbView` 都从零走 `attachmentReadV4` 分块读（大图
    /// 数十块、跨中继更慢），用户看到的是「每次都要重新加载」。ref 是内容寻址
    /// （`zcode-artifact://…/tool-result-<uuid>`），同一 ref 内容不变，可安全长期缓存。
    /// 上限 60 项（LRU 淘汰；单张最大 ~30MB 上限下取 60 是内存与命中率的折中）。
    static let attachmentPreviewCacheLimit = 60

    func cachedPreview(_ key: String) -> AttachmentPreview? {
        guard let hit = attachmentPreviewCache[key] else { return nil }
        // LRU 提权（actor 隔离实例态，换服/重连随 Store 重建自动清空）
        if let idx = attachmentPreviewCacheOrder.firstIndex(of: key) {
            attachmentPreviewCacheOrder.remove(at: idx)
            attachmentPreviewCacheOrder.append(key)
        }
        return hit
    }

    func storePreview(_ key: String, _ value: AttachmentPreview) {
        attachmentPreviewCache[key] = value
        attachmentPreviewCacheOrder.removeAll { $0 == key }
        attachmentPreviewCacheOrder.append(key)
        while attachmentPreviewCacheOrder.count > Self.attachmentPreviewCacheLimit {
            let evicted = attachmentPreviewCacheOrder.removeFirst()
            attachmentPreviewCache.removeValue(forKey: evicted)
        }
    }

    func attachmentPreview(sessionID: String, ref: String) async -> AttachmentPreview? {
        // 命中缓存直接返回（同一会话反复进出、列表滚动重挂都不再发 RPC）
        let cacheKey = "\(sessionID)|\(ref)"
        if let hit = cachedPreview(cacheKey) { return hit }
        // 中继瞬断（Reconnecting）会打断分块读：首败退避 1.2s 重试一次
        if let first = await attachmentPreviewOnce(sessionID: sessionID, ref: ref) {
            storePreview(cacheKey, first)
            return first
        }
        try? await Task.sleep(nanoseconds: 1_200_000_000)
        let retried = await attachmentPreviewOnce(sessionID: sessionID, ref: ref)
        if let retried { storePreview(cacheKey, retried) }
        return retried
    }

    func attachmentPreviewOnce(sessionID: String, ref: String) async -> AttachmentPreview? {
        guard let connection else { return nil }
        var chunks: [String] = []
        var mediaType: String?
        var totalBytes = 0
        var offset = 0
        let chunkLimit = 512 * 1024
        defer { if DiagnosticAttachmentFlag.enabled { UserDefaults.standard.set("ref=\(ref) chunks=\(chunks.count) mediaType=\(mediaType ?? "nil") bytes=\(totalBytes)", forKey: "diag.attachment.last") } }
        var expectMore = true
        for _ in 0..<60 { // 上限 60 块 ≈ 30MB（attachmentPreviewMaxChunks）
            var builder = JSONObjectBuilder()
            applySessionTarget(&builder, sessionID: sessionID)
            builder.set("ref", ref)
            builder.set("offset", offset)
            builder.set("limit", chunkLimit)
            do {
                let result = try await connection.call("zcode-agent", "attachmentReadV4", .json(.object(builder.fields)))
                guard let dict = result.jsonValue?.objectValue,
                      let base64 = dict["dataBase64"]?.stringValue else {
                    if DiagnosticAttachmentFlag.enabled {
                        UserDefaults.standard.set("no dataBase64: \(String(describing: result.jsonValue).prefix(300))", forKey: "diag.attachment.err")
                    }
                    return nil
                }
                chunks.append(base64)
                if mediaType == nil { mediaType = dict["mediaType"]?.stringValue }
                totalBytes = dict["totalBytes"]?.intValue ?? totalBytes
                guard let next = dict["nextOffset"]?.intValue else {
                    expectMore = false
                    break
                }
                offset = next
            } catch {
                if DiagnosticAttachmentFlag.enabled {
                    UserDefaults.standard.set("ERR \(String(describing: error).prefix(300))", forKey: "diag.attachment.err")
                }
                return nil
            }
        }
        // 循环耗尽仍有 nextOffset = 截断（上游 fault.attachment.previewTruncated 同
        // 语义）：不作部分预览，交 failed 分支
        if expectMore {
            if DiagnosticAttachmentFlag.enabled {
                UserDefaults.standard.set("preview truncated bytes=\(totalBytes)", forKey: "diag.attachment.err")
            }
            return nil
        }
        guard let mediaType else { return nil }
        guard let data = Self.decodeAttachmentChunks(chunks) else {
            if DiagnosticAttachmentFlag.enabled {
                let totalLen = chunks.reduce(0) { $0 + $1.count }
                UserDefaults.standard.set("base64 decode failed len=\(totalLen) chunks=\(chunks.count)", forKey: "diag.attachment.err")
            }
            return nil
        }
        return AttachmentPreview(ref: ref, data: data, mediaType: mediaType, totalBytes: totalBytes)
    }

    /// 分块 base64 解码（§5-8 实证：512 KiB 分块 % 3 == 2，每块尾部自带 '=' padding；
    /// Apple Foundation `Data(base64Encoded:options:)` 遇到串中 '=' 会静默截断后续字节而非
    /// 返回 nil，因此必须逐块独立解码后拼接，严禁先 `joined()` 再整串解码）。
    static func decodeAttachmentChunks(_ chunks: [String]) -> Data? {
        guard !chunks.isEmpty else { return nil }
        var assembled = Data()
        for chunk in chunks {
            guard let part = Data(base64Encoded: chunk, options: [.ignoreUnknownCharacters]) else {
                return nil
            }
            assembled.append(part)
        }
        return assembled.isEmpty ? nil : assembled
    }

    // MARK: 附件上传事务（A-4 对齐 web：Begin/Chunk/Commit/Abort 四条 channel RPC）
    //
    // web 事务【实证·上游开源仓 github.com/zai-org/ZCode，packages/ui/src/v4/
    // attachmentUploadTransaction.ts（2026-10-07 克隆取证）】：客户端参数里**没有
    // connectionId**——`common = {...workspace, sessionId, uploadId}`，connectionId
    // 由桌面 host facade 注入（zcodeAgentConnectionScope.withTrustedConnection：
    // 剥掉客户端伪造的 connectionId/clientMode 再写可信真值）。此前移动端自作主张
    // 多发 `connectionId: registeredClientId`（2026-10-06「bundle 不可见注入点」的
    // 猜测），远端面 strict 校验即拒——真机「附件不能上传」根因之一，已删，与 web
    // 客户端参数逐键对齐：
    // ① Begin `{workspacePath, workspaceIdentity?, sessionId, uploadId, fileName, mime,
    //    totalBytes, totalChunks, checksum:"sha256:"+64hex}` → 回执 state 判别联合
    //    staging{nextChunkIndex} | committed{nextChunkIndex, ref}；
    // ② Chunk `{...common, chunkIndex, dataBase64}` → `{uploadId, nextChunkIndex}`，
    //    进度判定 = nextChunkIndex === chunkIndex+1；
    // ③ Commit `{...common}` → `{ref}`；④ Abort 同 Commit 形（Begin 成功后的失败路径收口）。
    // 384KB/块（ATTACHMENT_UPLOAD_CHUNK_BYTES=384*1024）；uploadId 客户端生成
    // `upload-<uuid>`；限额真值【实证·上游仓 zcode-protocol-v4/core.ts
    // PROTOCOL_V4_LIMITS】：attachmentMaxBytes=20MB、attachmentUploadMaxChunks=64
    // （384KB×64=24MB > 20MB，字节上限先绑定）。
    // ReadOnlyGate：附件事务为桌面存储写非手机直写，zcode-agent 默认面放行
    // （ReadOnlyGate.swift:227 注释）。中继瞬断首败 1.2s 退避重试一次（AGENTS §5.8）；
    // 失败以 Result.failure 携 RPCError 文本回传调用方（禁止静默吞错，U-5 同口径）。

    /// channel 错误 → UI 可读文本（name+message 保留服务端原词，供失败行如实展示）
    nonisolated private static func attachmentWireError(_ error: Error) -> String {
        if let rpcError = error as? RPCError {
            return "\(rpcError.name): \(rpcError.message)"
        }
        return error.localizedDescription
    }

    /// §11 diag.attach.last：附件事务最近一次往返取证（方法 + 回执/错误原文前缀；
    /// 真机首击回执取证用，验收后随 diag 清理波次移除）
    nonisolated private static func attachmentDiag(method: String, detail: String) {
        UserDefaults.standard.set(
            "\(method) \(detail.prefix(400))", forKey: "diag.attach.last")
    }

    /// 未连接时的统一失败文本（连接句柄已释放——断线/拆除后）
    nonisolated private static let attachmentNotConnectedText = "NotConnected: 未连接桌面端"

    /// 开启（或幂等续接）上传事务。同 uploadId 重发 Begin 时桌面按已收块数回报
    /// staging.nextChunkIndex——调用方以此为续传起点（web PCe 循环同款起点语义）。
    func attachmentBeginV4(
        sessionID: String, uploadId: String, fileName: String, mime: String,
        totalBytes: Int, totalChunks: Int, checksum: String
    ) async -> Result<AttachmentBeginOutcome, AttachmentRPCError> {
        guard let connection else { return .failure(AttachmentRPCError(text: Self.attachmentNotConnectedText)) }
        var builder = JSONObjectBuilder()
        // 会话域 workspace 信封（实机实证 2026-10-06：缺 workspacePath 被
        // "Invalid params" 拒——web 由 channel 层注入同款信封，bundle strict
        // schema 只约束内层键，服务端实际校验含信封）
        applySessionTarget(&builder, sessionID: sessionID)
        builder.set("uploadId", uploadId)
        builder.set("sessionId", sessionID)
        builder.set("fileName", fileName)
        builder.set("mime", mime)
        builder.set("totalBytes", totalBytes)
        builder.set("totalChunks", totalChunks)
        builder.set("checksum", checksum)
        // 参数层 strict 校验（构造与校验同源：transport.ts:832-952 附件四方法全
        // .strict()——正则/限额在本地构造期即爆，替代「发出后服务端 zod 拒」）
        let paramCheck = PValidator.validate(
            .object(builder.fields),
            schema: .object(CommandSchemas.attachmentBeginParamsShape()),
            path: "attachmentBeginV4")
        guard paramCheck.isValid else {
            return .failure(AttachmentRPCError(
                text: String(localized: "参数校验失败：") + paramCheck.errors.joined(separator: "; ")))
        }
        do {
            let ack = try await connection.call(
                "zcode-agent", "attachmentBeginV4", .json(.object(builder.fields)))
            Self.attachmentDiag(
                method: "begin", detail: String(describing: ack.jsonValue).prefix(400).description)
            return Self.parseBegin(ack.jsonValue)
        } catch {
            Self.attachmentDiag(
                method: "begin-err",
                detail: Self.attachmentWireError(error))
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            do {
                let ack = try await connection.call(
                    "zcode-agent", "attachmentBeginV4", .json(.object(builder.fields)))
                return Self.parseBegin(ack.jsonValue)
            } catch {
                return .failure(AttachmentRPCError(text: Self.attachmentWireError(error)))
            }
        }
    }

    /// Begin 回执解析：state 判别联合（committed 短路给 ref；staging 给续传起点；
    /// 形状不识别如实报错——本方法形状【移植·bundle 逆向】，首击待真机探针）
    nonisolated private static func parseBegin(_ json: JSONValue?) -> Result<AttachmentBeginOutcome, AttachmentRPCError> {
        guard let dict = json?.objectValue else {
            return .failure(AttachmentRPCError(text: String(localized: "回执形状未识别：\(String(describing: json).prefix(160))")))
        }
        switch dict["state"]?.stringValue {
        case "committed":
            guard let ref = dict["ref"]?.stringValue, !ref.isEmpty else {
                return .failure(AttachmentRPCError(text: String(localized: "committed 回执缺 ref：\(String(describing: dict).prefix(160))")))
            }
            return .success(.committed(ref: ref))
        case "staging":
            guard let next = dict["nextChunkIndex"]?.intValue else {
                return .failure(AttachmentRPCError(text: String(localized: "staging 回执缺 nextChunkIndex：\(String(describing: dict).prefix(160))")))
            }
            return .success(.staging(nextChunkIndex: next))
        default:
            return .failure(AttachmentRPCError(text: String(localized: "回执 state 未识别：\(String(describing: dict).prefix(160))")))
        }
    }

    /// 分块下发。成功值 = 回执 nextChunkIndex（调用方校验 === chunkIndex+1）。
    func attachmentChunkV4(
        sessionID: String, uploadId: String, chunkIndex: Int, dataBase64: String
    ) async -> Result<Int, AttachmentRPCError> {
        guard let connection else { return .failure(AttachmentRPCError(text: Self.attachmentNotConnectedText)) }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: sessionID)
        builder.set("uploadId", uploadId)
        builder.set("sessionId", sessionID)
        builder.set("chunkIndex", chunkIndex)
        builder.set("dataBase64", dataBase64)
        // 参数层 strict 校验（含 chunk base64 自带 padding + ≤512KiB 解码上限——
        // A11 不变量本地前移）
        let paramCheck = PValidator.validate(
            .object(builder.fields),
            schema: .object(CommandSchemas.attachmentChunkParamsShape()),
            path: "attachmentChunkV4")
        guard paramCheck.isValid else {
            return .failure(AttachmentRPCError(
                text: String(localized: "参数校验失败：") + paramCheck.errors.joined(separator: "; ")))
        }
        do {
            let ack = try await connection.call(
                "zcode-agent", "attachmentChunkV4", .json(.object(builder.fields)))
            return Self.parseNextChunkIndex(ack.jsonValue)
        } catch {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            do {
                let ack = try await connection.call(
                    "zcode-agent", "attachmentChunkV4", .json(.object(builder.fields)))
                return Self.parseNextChunkIndex(ack.jsonValue)
            } catch {
                return .failure(AttachmentRPCError(text: Self.attachmentWireError(error)))
            }
        }
    }

    /// Chunk 回执解析：`{uploadId, nextChunkIndex}`（strict）——仅取进度游标
    nonisolated private static func parseNextChunkIndex(_ json: JSONValue?) -> Result<Int, AttachmentRPCError> {
        guard let next = json?.objectValue?["nextChunkIndex"]?.intValue else {
            return .failure(AttachmentRPCError(text: String(localized: "回执缺 nextChunkIndex：\(String(describing: json).prefix(160))")))
        }
        return .success(next)
    }

    /// 事务收口。成功值 = 回执 ref（strict `{ref}`——sendText attachments 携带值）。
    func attachmentCommitV4(sessionID: String, uploadId: String) async -> Result<String, AttachmentRPCError> {
        guard let connection else { return .failure(AttachmentRPCError(text: Self.attachmentNotConnectedText)) }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: sessionID)
        builder.set("uploadId", uploadId)
        builder.set("sessionId", sessionID)
        let paramCheck = PValidator.validate(
            .object(builder.fields),
            schema: .object(CommandSchemas.attachmentFinishParamsShape()),
            path: "attachmentCommitV4")
        guard paramCheck.isValid else {
            return .failure(AttachmentRPCError(
                text: String(localized: "参数校验失败：") + paramCheck.errors.joined(separator: "; ")))
        }
        do {
            let ack = try await connection.call(
                "zcode-agent", "attachmentCommitV4", .json(.object(builder.fields)))
            Self.attachmentDiag(
                method: "commit", detail: String(describing: ack.jsonValue).prefix(400).description)
            guard let ref = ack.jsonValue?.objectValue?["ref"]?.stringValue, !ref.isEmpty else {
                return .failure(AttachmentRPCError(text: String(localized: "回执缺 ref：\(String(describing: ack.jsonValue).prefix(160))")))
            }
            return .success(ref)
        } catch {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            do {
                let ack = try await connection.call(
                    "zcode-agent", "attachmentCommitV4", .json(.object(builder.fields)))
                guard let ref = ack.jsonValue?.objectValue?["ref"]?.stringValue, !ref.isEmpty else {
                    return .failure(AttachmentRPCError(text: String(localized: "回执缺 ref：\(String(describing: ack.jsonValue).prefix(160))")))
                }
                return .success(ref)
            } catch {
                return .failure(AttachmentRPCError(text: Self.attachmentWireError(error)))
            }
        }
    }

    /// 失败路径中止（web PCe catch 分支同款：Begin 成功后的事务失败尽力收口）。
    /// Abort 失败不掩盖原始错误——调用方将「中止未送达」并入失败提示，孤儿事务由
    /// 桌面端超时回收。
    func attachmentAbortV4(sessionID: String, uploadId: String) async -> Result<Void, AttachmentRPCError> {
        guard let connection else { return .failure(AttachmentRPCError(text: Self.attachmentNotConnectedText)) }
        var builder = JSONObjectBuilder()
        applySessionTarget(&builder, sessionID: sessionID)
        builder.set("uploadId", uploadId)
        builder.set("sessionId", sessionID)
        let paramCheck = PValidator.validate(
            .object(builder.fields),
            schema: .object(CommandSchemas.attachmentFinishParamsShape()),
            path: "attachmentAbortV4")
        guard paramCheck.isValid else {
            return .failure(AttachmentRPCError(
                text: "参数校验失败：" + paramCheck.errors.joined(separator: "; ")))
        }
        do {
            _ = try await connection.call(
                "zcode-agent", "attachmentAbortV4", .json(.object(builder.fields)))
            return .success(())
        } catch {
            return .failure(AttachmentRPCError(text: Self.attachmentWireError(error)))
        }
    }

    /// 附件读取诊断开关（e2e 可关；默认开，验收后移除）
    enum DiagnosticAttachmentFlag { static let enabled = true }

    // MARK: workspace-config 只读投影（ChatView chips 数据源）

    func workspaceConfig() async -> WorkspaceConfigInfo? {
        await ensureWorkspaceConfigHandler()
        if workspaceConfigState.options.isEmpty, workspaceConfigState.slashCommands.isEmpty {
            return nil
        }
        return workspaceConfigState
    }

    /// 模型可用思考档。**优先 getView per-model 词表**（web v4 工具栏 yB 同构——
    /// `providers[].models[].config.optionSpecs.reasoningLevel.values`【实证·上游仓
    /// provider/facades.ts + bundle】）；workspace-config 词表退居次位：本机桌面
    /// v3.14.4 对手机不推 workspace-config（桌面日志 2026-10-07 零服务痕迹、
    /// §6「旧版本不支持时订阅静默失败」实证），留作新桌面兜底。入参为裸 modelId
    /// （chips/新建 sheet 同口径；getView label 相异时已双键）。
    func thoughtLevels(for model: String) async -> [String] {
        if let levels = modelSelectionCache?.thoughtByModel[model], !levels.isEmpty {
            return levels
        }
        await ensureWorkspaceConfigHandler()
        return workspaceConfigThoughtByModel[model] ?? []
    }

    /// 注册 workspace-config 帧处理器（connection 侧已连接即订阅，handler 晚注册由重放缓存兜底）
    func ensureWorkspaceConfigHandler() async {
        guard !workspaceConfigHandlerRegistered else { return }
        workspaceConfigHandlerRegistered = true
        let topic = "workspace-config/\(workspace.path)"
        await connection?.setFrameHandler(topic: topic) { [weak self] frame in
            Task { await self?.handleWorkspaceConfigFrame(frame) }
        }
    }

    /// 快照整体替换 / delta 唯一 op（config.updated）整体替换（conflated 最新态纪律，绝不深合并）
    func handleWorkspaceConfigFrame(_ frame: V4TopicFrame) {
        if let config = frame.snapshot?.objectValue?["config"] {
            applyWorkspaceConfig(config)
        }
        for delta in frame.deltas {
            guard let dict = delta.objectValue,
                  dict["op"]?.stringValue == "config.updated",
                  let config = dict["config"] else { continue }
            applyWorkspaceConfig(config)
        }
    }

    func applyWorkspaceConfig(_ config: JSONValue) {
        var info = WorkspaceConfigInfo()
        // 思考档词表源（web 端 Wxt：type=select 的 configOption.options，或 values[] 对象形态
        // {value, modelThoughtLevels,...}，_ce schema 同源）；供 chips 思考菜单使用
        for option in config["configOptions"]?.arrayValue ?? [] {
            guard let optionDict = option.objectValue else { continue }
            let entries = (optionDict["options"]?.arrayValue ?? [])
                + (optionDict["values"]?.arrayValue ?? [])
            for value in entries {
                guard let v = value.objectValue else { continue }
                let levels = v["modelThoughtLevels"]?.arrayValue?.compactMap(\.stringValue) ?? []
                guard !levels.isEmpty else { continue }
                // 键对齐【实证·上游仓 model-selection.ts:34 formatModelPickerValue】：
                // configOptions 模型条目 value 为复合串 `providerId/modelId[$reasoningLevel]`
                // （如 "account:zai-start-plan/GLM-5.3-Flash"），chips/新建 sheet 均以裸
                // modelId 查询——曾按复合串整串建键，查询必 miss → 思考档退化 getView/
                // 静态梯（静态梯含 medium，GLM-5.3 系列 variants 仅 [low,max,high]，首条
                // turn model_creation 被拒 Reasoning effort "medium" not supported，真机
                // 报障 2026-10-07 sess_ce4531a1）
                let rawKey = v["value"]?.stringValue ?? v["modelId"]?.stringValue
                if let modelId = Self.configOptionModelId(rawKey) {
                    workspaceConfigThoughtByModel[modelId] = levels
                }
            }
        }
        // 每次应用覆盖写（首个快照可能为空，config.updated 随后补全）
        if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil {
            var shape = "options=\(config["configOptions"]?.arrayValue?.count ?? 0)"
            for option in config["configOptions"]?.arrayValue ?? [] {
                guard let d = option.objectValue else { continue }
                let optionValues = (d["options"]?.arrayValue ?? []).compactMap {
                    $0.objectValue?["value"]?.stringValue ?? $0.stringValue
                }
                shape += " | id=\(d["id"]?.stringValue ?? "?") type=\(d["type"]?.stringValue ?? "?") opts=[\(optionValues.prefix(8).joined(separator: ","))]"
            }
            shape += " || thoughtByModel=\(workspaceConfigThoughtByModel.map { "\($0.key.prefix(12)):\($0.value)" }.joined(separator: ",").prefix(300))"
            // slashCommands 取证（斜杠命令面数据源：桌面 config 下发的命令清单；
            // 空列表 = 该桌面未推送，移动端斜杠菜单退化为内建集）
            let pushed = (config["slashCommands"]?.arrayValue ?? []).compactMap {
                $0.objectValue?["name"]?.stringValue
            }
            shape += " || slash=\(pushed.joined(separator: ","))"
            UserDefaults.standard.set(String(shape.prefix(1600)), forKey: "diag.wc.dump")
            UserDefaults.standard.synchronize()
        }
        for option in config["configOptions"]?.arrayValue ?? [] {
            guard let dict = option.objectValue,
                  let id = dict["id"]?.stringValue else { continue }
            let current: String
            switch dict["currentValue"] {
            case .string(let value): current = value
            case .bool(let value): current = value ? String(localized: "开") : String(localized: "关")
            default: current = "--"
            }
            info.options.append(WorkspaceConfigInfo.Option(
                id: id,
                name: dict["name"]?.stringValue ?? id,
                currentValue: current,
                values: (dict["options"]?.arrayValue ?? []).compactMap {
                    $0.objectValue?["name"]?.stringValue ?? $0.objectValue?["value"]?.stringValue
                }))
        }
        for command in config["slashCommands"]?.arrayValue ?? [] {
            guard let dict = command.objectValue,
                  let rawName = dict["name"]?.stringValue else { continue }
            // 名字归一化【实证·上游仓 slashCommandHelpers.normalizeSlashCommandValue】：
            // CLI 可能直接下发 "/init" 形态（带前导斜杠），不剥离则菜单渲染成
            // "//init"、前缀过滤永不命中——上游同款 strip 前导斜杠
            let name = rawName.trimmingCharacters(in: .whitespaces)
                .replacingOccurrences(of: "^/+", with: "", options: .regularExpression)
            guard !name.isEmpty else { continue }
            info.slashCommands.append(WorkspaceConfigInfo.SlashCommand(
                name: name,
                description: dict["description"]?.stringValue ?? ""))
        }
        workspaceConfigState = info
    }

    /// configOptions 模型条目键归一为裸 modelId：`providerId/modelId` /
    /// `providerId/modelId$reasoningLevel`（$ 为档位分隔符，上游仓
    /// model-selection.ts:31 ZCODE_MODEL_REASONING_SEPARATOR）→ 取首个 `/` 之后、
    /// 剥离 `$` 档位后缀；无 `/` 按裸 modelId 原样返回（宽容旧桌面纯字符串形态）。
    /// 拆分规则逐字对齐上游 parseModelPickerValue（model-selection.ts:43）：
    /// `$` 在段首/段尾不视为分隔符，整段作 modelId。
    static func configOptionModelId(_ raw: String?) -> String? {
        guard let raw, !raw.isEmpty else { return nil }
        guard let slash = raw.firstIndex(of: "/") else { return raw }
        let modelPart = raw[raw.index(after: slash)...]
        guard let dollar = modelPart.firstIndex(of: "$"),
              dollar != modelPart.startIndex,
              modelPart.index(after: dollar) != modelPart.endIndex else {
            return String(modelPart)
        }
        return String(modelPart[modelPart.startIndex..<dollar])
    }

    // MARK: model-selection 只读视图（桌面端模型/思考档展示，不调 set*）

    func modelSelectionView() async -> ModelSelectionInfo? {
        if let modelSelectionCache { return modelSelectionCache }
        guard let connection else { return nil }
        // getView 入参 {selection: null}（不带当前选择 → 返回缺省视图 + preferredSelection）
        var builder = JSONObjectBuilder()
        builder.set("selection", JSONValue.null)
        do {
            let result = try await connection.call(
                "model-selection", "getView", .json(.object(builder.fields)))
            guard let view = result.jsonValue?.objectValue else { return nil }
            // 一次性取证：providers[] 原始形态 + 顶层思考档字段定位（验收后移除）
            if UserDefaults.standard.string(forKey: "diag.wf.mode") != nil,
               UserDefaults.standard.string(forKey: "diag.ms.dump") == nil {
                let providerSummaries = (view["providers"]?.arrayValue ?? []).map { provider -> String in
                    guard let d = provider.objectValue else { return "?" }
                    let ids = (d["models"]?.arrayValue ?? []).compactMap { $0.objectValue?["modelId"]?.stringValue ?? $0.stringValue }
                    let levels = d["models"]?.arrayValue?.compactMap {
                        $0.objectValue?["modelThoughtLevels"]?.arrayValue?.compactMap(\.stringValue)
                    } ?? []
                    return "pid=\(d["providerId"]?.stringValue ?? "?") models=\(ids) modelLevels=\(levels)"
                }
                let thoughtish = view.filter { key, _ in
                    let k = key.lowercased()
                    return k.contains("thought") || k.contains("reason") || k.contains("option") || k.contains("level")
                }.map { "\(String(describing: $1).prefix(300))" }.joined(separator: " ¦ ")
                UserDefaults.standard.set(
                    "topKeys=\(view.keys.sorted().joined(separator: "|")) thoughtish=\(thoughtish.prefix(900)) | \(providerSummaries.joined(separator: " | ").prefix(700))",
                    forKey: "diag.ms.dump")
                UserDefaults.standard.synchronize()
            }
            let info = Self.parseModelSelectionView(view)
            // 空清单不入缓存：缓存命中即短路重拉（空清单锁死会让重试面永远命中
            // 空缓存——模型/思考可选性修复的兜底面）；成功非空才广播
            if !info.models.isEmpty {
                modelSelectionCache = info
                yieldModelSelection()
            }
            return info
        } catch {
            return nil
        }
    }

    /// nonisolated + Task 跳回 actor：同步协议要求的 witness 不受 actor 执行器保护，
    /// 构建闭包内不得直接改 actor 状态（observeConversations 处有完整根因说明）
    nonisolated func observeModelSelection() -> AsyncStream<ModelSelectionInfo?> {
        AsyncStream { continuation in
            let key = UUID()
            continuation.onTermination = { _ in
                Task { await self.removeModelSelectionContinuation(key) }
            }
            Task {
                await self.registerModelSelectionContinuation(key, continuation: continuation)
            }
        }
    }

    func registerModelSelectionContinuation(
        _ key: UUID, continuation: AsyncStream<ModelSelectionInfo?>.Continuation
    ) {
        modelSelectionContinuations[key] = continuation
        continuation.yield(modelSelectionCache)
        if !modelSelectionSubscribed {
            modelSelectionSubscribed = true
            Task { await ensureModelSelectionSubscribed() }
        }
    }

    func removeModelSelectionContinuation(_ key: UUID) {
        modelSelectionContinuations.removeValue(forKey: key)
    }

    func ensureModelSelectionSubscribed() async {
        guard let connection, modelSelectionSubscription == nil else { return }
        // onDidChange：固定事件（无参），收到即失效缓存重拉
        modelSelectionSubscription = await connection.listen(
            "model-selection", "onDidChange", .undefined) { [weak self] _ in
            guard let self else { return }
            Task { await self.refreshModelSelection() }
        }
    }

    func refreshModelSelection() async {
        modelSelectionCache = nil
        _ = await modelSelectionView()
    }

    func yieldModelSelection() {
        for continuation in modelSelectionContinuations.values {
            continuation.yield(modelSelectionCache)
        }
    }

    /// getView 回执 → ModelSelectionInfo（宽容解析：providers[].models 兼容字符串/对象形态）
    nonisolated static func parseModelSelectionView(_ view: [String: JSONValue]) -> ModelSelectionInfo {
        var info = ModelSelectionInfo()
        var models: [String] = []
        var thoughtLevels: [String] = []
        var modelProviders: [String: String] = [:]
        var modelProvidersByPlan: [String: String] = [:]
        // 套餐分组：providerId → 组名（web 端 model picker 同口径；provider 顺序保持）
        var groupsByPlan: [String: [String]] = [:]
        var planOrder: [String] = []
        func planName(for providerId: String) -> String? {
            if providerId.contains("individual-coding-plan") { return String(localized: "个人套餐") }
            if providerId.contains("start-plan") { return String(localized: "体验套餐") }
            if providerId.contains("team-coding-plan") { return String(localized: "团队套餐") }
            return nil
        }
        for provider in view["providers"]?.arrayValue ?? [] {
            guard let providerDict = provider.objectValue else { continue }
            let providerId = providerDict["providerId"]?.stringValue ?? ""
            let plan = planName(for: providerId)
            // 分组名权威（【实证·上游仓 modelSelectionGroups.ts:53-58】：桌面菜单每
            // provider 一组，label = providerName?.trim() || providerId）：非套餐 provider
            // 以自己的显示名成组——**每 provider 恒有一组**（含零模型 provider，桌面菜单
            // 同样渲染空组）。此前非套餐 provider 不成组、其模型全靠 modelProviders 裸名
            // 表落「其他」桶——同名模型跨 provider（真机实证：gpt-6-sol 同时在
            // new-provider 与 commandcode 下）被后到 provider 覆盖裸名表，整组塌缩消失
            // （用户报障「模型供应商没列全：桌面有 new-provider-4 等更多」根因之一）。
            let providerName = providerDict["providerName"]?.stringValue
                ?? providerDict["name"]?.stringValue
                ?? providerDict["label"]?.stringValue
            let groupName = plan
                ?? providerName.flatMap {
                    let trimmed = $0.trimmingCharacters(in: .whitespacesAndNewlines)
                    return trimmed.isEmpty ? nil : trimmed
                }
                ?? (providerId.isEmpty ? nil : providerId)
            if let groupName, groupsByPlan[groupName] == nil {
                planOrder.append(groupName)
                groupsByPlan[groupName] = []
            }
            // 思考档兜底源：provider config.optionSpecs.reasoningLevel.values
            // （模型条目 modelThoughtLevels 缺席时的权威词表）
            let config = providerDict["config"]?.objectValue
                ?? providerDict["effectiveConfig"]?.objectValue
            for level in config?["optionSpecs"]?.objectValue?["reasoningLevel"]?
                .objectValue?["values"]?.arrayValue ?? [] {
                if let levelName = level.stringValue, !thoughtLevels.contains(levelName) {
                    thoughtLevels.append(levelName)
                }
            }
            for model in providerDict["models"]?.arrayValue ?? [] {
                var label: String?
                if let name = model.stringValue {
                    label = name
                } else if let modelDict = model.objectValue {
                    label = modelDict["label"]?.stringValue
                        ?? modelDict["name"]?.stringValue
                        ?? modelDict["modelId"]?.stringValue
                        ?? modelDict["id"]?.stringValue
                    // per-model 思考档词表【实证·上游仓 provider/facades.ts
                    // ModelSelectionModelView `{modelId, config}`；web v4 工具栏
                    // yB 唯一数据源 `config.optionSpecs.reasoningLevel.values`
                    // （bundle 逆向同构）】——本机桌面 v3.14.4 对手机不推
                    // workspace-config（桌面日志零服务痕迹），getView 是唯一可用
                    // 词表源；provider 级 optionSpecs 是旧猜测形态，仅并入并集兜底。
                    // modelId 为权威键；label 相异时双键（sheet 以 label 展示/查询）
                    if let modelId = modelDict["modelId"]?.stringValue {
                        var perModel = (modelDict["config"]?.objectValue?["optionSpecs"]?
                            .objectValue?["reasoningLevel"]?.objectValue?["values"]?
                            .arrayValue ?? []).compactMap(\.stringValue)
                        if perModel.isEmpty {
                            perModel = (modelDict["modelThoughtLevels"]?.arrayValue ?? [])
                                .compactMap(\.stringValue)
                        }
                        if !perModel.isEmpty {
                            info.thoughtByModel[modelId] = perModel
                            if let label, label != modelId {
                                info.thoughtByModel[label] = perModel
                            }
                        }
                    }
                    for level in modelDict["modelThoughtLevels"]?.arrayValue ?? [] {
                        if let levelName = level.stringValue, !thoughtLevels.contains(levelName) {
                            thoughtLevels.append(levelName)
                        }
                    }
                }
                guard let label else { continue }
                if !models.contains(label) { models.append(label) }
                if !providerId.isEmpty { modelProviders[label] = providerId }
                if let groupName {
                    // 同组内去重，跨组保留（同一模型走不同套餐配额）
                    if !(groupsByPlan[groupName]?.contains(label) ?? false) {
                        groupsByPlan[groupName, default: []].append(label)
                    }
                    // 复合键表：同名模型跨组各计（裸名表后到覆盖先到——点个人套餐行
                    // 发出体验套餐 providerId，2026-10-08 报障）
                    if !providerId.isEmpty {
                        modelProvidersByPlan["\(groupName)|\(label)"] = providerId
                    }
                }
            }
        }
        info.models = models
        info.thoughtLevels = thoughtLevels
        info.planGroups = planOrder.map { ModelPlanGroup(plan: $0, models: groupsByPlan[$0] ?? []) }
        info.modelProviders = modelProviders
        info.modelProvidersByPlan = modelProvidersByPlan
        // 当前绑定优先 preferredSelection（{providerId, modelId, options:{reasoningLevel}}）；
        // 退化 effectiveSelection（上游顶层键，facades.ts:201 EffectiveModelSelectionResult）
        // → effective.selection（历史宽容形态）
        let selection = view["preferredSelection"]?.objectValue
            ?? view["effectiveSelection"]?.objectValue
            ?? view["effective"]?.objectValue?["selection"]?.objectValue
        info.activeModel = selection?["modelId"]?.stringValue
        info.activeProviderId = selection?["providerId"]?.stringValue
        info.activeThoughtLevel = selection?["options"]?.objectValue?["reasoningLevel"]?.stringValue
        return info
    }

}
