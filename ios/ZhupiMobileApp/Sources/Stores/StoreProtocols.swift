import Foundation

/// 会话事件流（数据层 → UI）
enum ConversationEvent {
    case conversationsReplaced([Conversation])
    case conversationUpdated(Conversation)
    case messagesReplaced(conversationID: String, messages: [ChatMessage])
    case messageAppended(conversationID: String, message: ChatMessage)
    case messageUpdated(conversationID: String, message: ChatMessage)
    /// 面板态变更（goal/plan/backgroundWorks/subagents 任一键的快照/state.updated 应用）；
    /// 观察方重读面板投影（无行级语义）
    case panelStateUpdated(conversationID: String)
}

/// 会话存储协议。接入真实 ZCode 后端时按此边界替换实现。
protocol ConversationStore: AnyObject, Sendable {
    /// 连接态只读边界：true 时执行类入口（发送/回复提问/审批）由 UI 禁用并提示。
    /// mock 演示实现取协议扩展默认值 false，演示态交互完全不变。
    var isReadOnly: Bool { get }
    func conversations() async -> [Conversation]
    func observeConversations() -> AsyncStream<ConversationEvent>
    func cachedMessages(in conversationID: String) async -> [ChatMessage]
    func messages(in conversationID: String) async -> [ChatMessage]
    /// 发送用户消息；回复经事件流逐字推送（模拟流式输出）。
    /// 返回是否受理（连接态=信封下发成功；false=未送达，调用方可如实反馈）
    @discardableResult
    func send(_ text: String, in conversationID: String) async -> Bool
    func answerQuestion(_ reply: String, in conversationID: String, questionID: String) async
    func createConversation(title: String, directory: String, executor: ExecutorKind,
                            modelSelection: NewSessionModelSelection?) async -> Conversation
    func setPinned(_ pinned: Bool, conversationID: String) async
    func setArchived(_ archived: Bool, conversationID: String) async
    func markRead(conversationID: String) async

    // MARK: 本期接入面（必须声明为本体 requirement）
    //
    // Swift 存在类型（any ConversationStore）对协议扩展中「非 requirement」方法的调用
    // 一律静态分派到默认实现——仅由远端实现覆写不会生效（门禁第 1 轮实证：
    // chips 永不渲染、getView 从未发出）。以下方法在 extension 提供默认实现供
    // mock 演示回退（行为不变），但必须在此声明才能经 any 动态分派到远端实现。
    /// 会话投影错误（`state.control.lastError`；web `ChatErrorBanner` 数据源）。
    ///
    /// 用户报障「执行错误在 app 端无显示」——双端此前零消费点。**必须是本体
    /// requirement**：仅放 extension 默认实现会被 `any ConversationStore` 静态分派
    /// 到默认值，子类覆写不生效（本文件 :34-39 已固化的同型坑，2026-11-29 实证复现）。
    func sessionError(in conversationID: String) async -> SessionErrorInfo?

    /// provider 请求重试态（`state.control.apiRetry`）。
    func apiRetryState(in conversationID: String) async -> ApiRetryState?

    /// 向上分页：取更早历史行（拼接去重由实现负责）；返回是否还有更早数据。
    func loadOlder(conversationID: String) async -> Bool
    /// 最近一次 createConversation 失败原文（连接态新建失败行数据源；空串 = 无——
    /// 本体 requirement 声明：any 存在类型下仅 extension 默认实现会被静态分派，
    /// 远端覆写不生效，见「本期接入面」说明）
    func lastCreateFailureText() async -> String
    /// 最近一次归档/取消归档写失败原文（空串 = 无；列表页归档动作如实反馈，
    /// requirement 声明理由同上）
    func lastArchiveFailureText() async -> String
    /// 最近一次任务元数据写（置顶/改名/未读）失败原文（空串 = 无；§11.2 写面
    /// 禁静默——同 lastArchiveFailureText 口径）
    func lastTaskWriteFailureText() async -> String
    /// 会话关闭释放订阅（2026-10-08 回归审核轮 §11.1#2；ChatViewModel deinit 调用，
    /// 远程实现携 subscriptionId 真退订 + 回收水位/revision；requirement 声明理由
    /// 同上——any 存在类型下动态分派）
    func closeConversation(_ conversationID: String) async
    /// 会话最近一次加载失败文本（连接态订阅/历史行拉取失败的 UI 透出面；nil = 无失败
    /// ——空会话与失败由此区分。真机报障「消息区空白且无提示」修复的 read 面：
    /// 订阅失败/rowsRange 失败此前只落 diag 键，UI 完全不可见）
    func conversationLoadFailure(in conversationID: String) async -> String?
    /// 精确「还有更早历史」判定（快照尾窗 firstRowId 驱动——上游 rowsWindow.firstRowId
    /// 【实证·上游仓 snapshot.ts:511-520】；nil = 快照未携/未知 → UI 回退探针语义。
    /// requirement 声明理由同上：any 存在类型下动态分派）。目标/计划/workflow/子代理/
    /// 后台任务面板数据源 = 快照 state 投影（A 区顶层字段，snapshot.ts:560-592），与
    /// rows 尾窗独立——行窗口化不影响它们。
    func hasOlderRows(in conversationID: String) async -> Bool?
    /// 纯内存会话摘要（P0 缓存先行：无 RPC——首屏标题等元数据即时投影；默认 nil，
    /// 远程实现=bootstrap/sessions-index/task 索引合并表的即时读取，全量对账由
    /// conversations() 后台完成）
    func cachedConversation(_ conversationID: String) async -> Conversation?
    /// workspace 级配置目录只读投影（ChatView chips 数据源；nil = 无数据）
    func workspaceConfig() async -> WorkspaceConfigInfo?
    /// composer `$` 技能候选（skills 频道 list {workspacePath}【实证·上游仓 skills.ts:16-22
    /// + 手机 allowlist windowHostAttachmentRpcPolicy.ts:61】；过滤=enabled+glm 源+同名
    /// scope 折叠 workspace>plugin>user【skillsMentionProvider.ts:22-38 同规】。requirement
    /// 声明理由同「本期接入面」——any 存在类型下动态分派）
    func skills() async -> [SkillInfo]
    /// composer `@` 插件候选（zcode-agent getPluginReferenceCatalog【实证·上游仓
    /// zcodeAgentService.ts:5384-5391】；只返回 enabled 且无同名冲突——冲突项上游禁选
    /// fail closed 同规）
    func pluginCatalog() async -> [PluginCatalogEntry]
    /// 会话级模型选择（state.modelSelection——桌面 composer 变更随会话 state delta
    /// 到达；覆盖 workspace 级 getView 作为 chips 权威显示源；provider 是 getView
    /// 失败时同模型/思考档切换的权威兜底源；nil = 无数据）
    func sessionModelSelection(in conversationID: String) async -> (model: String, thought: String?, provider: String?)?
    /// 会话协作模式投影（state.config.mode——上游 onSessionModeChanged 投影，命令面
    /// 与 plan 工具路径共用；chip 权威显示源；nil = 桌面尚未投影）
    func sessionCollaborationMode(in conversationID: String) async -> String?
    /// 工作流产物内容分块读（conversationWorkflowRunArtifactReadV4；nil = 失败/未连接）
    func workflowArtifactContent(
        sessionID: String, runId: String, artifactId: String, version: Int
    ) async -> (data: Data, mediaType: String)?
    /// 桌面端模型选择只读视图（model-selection.getView；nil = 无数据）
    func modelSelectionView() async -> ModelSelectionInfo?
    /// 模型选择变化流（连接态 model-selection.onDidChange 驱动；演示态不产生事件）
    func observeModelSelection() -> AsyncStream<ModelSelectionInfo?>
    /// 待处理交互投影列表（连接态 conversation state.pendingInteractions；演示态空）
    func pendingInteractionList(in conversationID: String) async -> [RemotePendingInteraction]
    /// 运行时初始化态（3.16.2 snapshot.runtimeInitialization；nil = 旧桌面未投影）
    func runtimeInitialization(in conversationID: String) async -> RuntimeInitializationInfo?
    /// G24：工作区 MCP 待审核快照（state.workspaceMcpAdmission；nil = 键缺席不渲染）
    func workspaceMcpAdmission(in conversationID: String) async -> WorkspaceMcpAdmissionState?
    /// G27：后台 bash 输出快照（{sessionId, workId} 无 offset 全量有界；nil = 失败）
    func backgroundBashOutput(in conversationID: String, workId: String) async -> BackgroundBashOutputInfo?
    /// 3.17.2 输入预测 ghost hint（只读无 CAS；能力位门控在实现内；任何异常 = nil 无 hint）
    func inputPrediction(in conversationID: String, draft: String, requestId: String) async -> InputPredictionResult?
    /// 重命名会话（连接态 zcode-task.renameTask 双写；演示态本地改）
    func renameConversation(_ title: String, conversationID: String) async
    /// 标记未读（连接态 zcode-task.setTaskUnread unread:true；compare-and-clear 的反向）
    func markUnread(conversationID: String) async
    /// 已归档会话（连接态 listArchivedTasks 只读拉取 + 本地归档动作合并；演示态空）
    func archivedConversations() async -> [Conversation]
    /// 删除任务（桌面失败任务「清理」/归档区删除同款：zcode-task.deleteTask）
    @discardableResult
    func deleteTask(_ conversationID: String) async -> Bool
    /// 交互应答信封（连接态 v4 resolveInteraction；演示态无交互面）。
    /// A-3：answer 恒为对象按交互族分形（权限 {optionId} / 计划 {action} / 提问
    /// {freeText}|{optionId}），由调用方构造；返回命令回执供如实反馈（nil=未送达）
    @discardableResult
    func resolveInteractionRaw(_ conversationID: String, interactionId: String, answer: JSONValue) async -> JSONValue?
    /// 失败 turn 重试（G-015）：携行元数据精确游标 {rowId, entityId} 下发 retryTurn；
    /// 游标缺失（entityId=nil）时调用方不渲染入口，本实现亦不下发。
    /// 返回命令回执供如实反馈（nil=未送达——此前 `_ =` 丢弃，被拒纯静默）
    @discardableResult
    func retryTurn(_ conversationID: String, rowId: Int, entityId: String?) async -> JSONValue?
    /// 会话派生（G-018）：forkAssistant（session 类放行分支）；返回新会话 id（失败 nil）
    func forkConversation(_ conversationID: String) async -> String?
    /// 会话分组管理写面（G-017，均为索引元数据写、桌面代执行合法）。v1.39 重接
    /// 上游 `task-groups` 频道真实 API【实证·上游仓 task-groups/contract.ts:37-47】：
    /// moveConversationToGroup 全链 = read → save（无同名组时建组）→ move；rename/
    /// color = save（id 在场即更新）；deleteTaskGroup = ungroup（组内任务原位提升到
    /// 顶层，幂等）。返回 nil=成功、非 nil=失败原因（写面禁止静默，UI 必须如实提示）。
    func moveConversationToGroup(_ conversationID: String, groupName: String) async -> String?
    func createTaskGroup(title: String) async -> String?
    func renameTaskGroup(groupId: String, title: String) async -> String?
    func updateTaskGroupColor(groupId: String, color: String) async -> String?
    /// G36 组置顶排序（move 组节点 wire——实现处注释含取证）
    func pinTaskGroupToTop(groupId: String) async -> String?
    /// G36 组排序「上移一位」（move 组节点 + anchor 形态；首组无语义）
    func moveTaskGroupUp(groupId: String, beforeGroupKey: String) async -> String?
    func deleteTaskGroup(groupId: String) async -> String?
    /// 子代理只读转录（G-021）：按 actor.sessionId 拉一页 rowsRange 渲染（无新协议）
    func actorTranscript(sessionId: String, limit: Int) async -> [ChatMessage]
    /// 会话上下文用量（G-021：连接态 state.runtime.contextUsage；演示态 Mock 动态值；nil=无数据不渲染）
    func sessionContextUsage(in conversationID: String) async -> ContextUsageInfo?
    /// 附件预览读（G-014：连接态 attachmentReadV4 分块聚合 image/video/pdf；
    /// 演示态无附件数据恒 nil——无数据不渲染占位死块）
    func attachmentPreview(sessionID: String, ref: String) async -> AttachmentPreview?
    /// 会话全文检索（G-018：连接态 zcode-task listTaskList searchQuery 透传，
    /// 命中含未加载进内存的历史会话；演示态空 → 列表回退本地过滤）
    func searchSessions(_ query: String) async -> [Conversation]
    /// 桌面 workflow 运行进度（要求 5 · 只读：v4 workflowRun.updated 带内事件 +
    /// conversationWorkflowRunsV4 只读族；nil = 无数据不渲染；不新增任何发送命令）
    func workflowRun(in conversationID: String) async -> WorkflowRunSummary?
    /// 会话全部 workflow run（多 run 面板；活 run 优先。缺省退化为单 run 包装）
    func workflowRuns(in conversationID: String) async -> [WorkflowRunSummary]
    // MARK: 会话面板（goal/plan/btw/side；数据源 state.* 只读投影 + 控制命令面）
    /// state.goal 只读投影（nil = 无目标不渲染）
    func goalSummary(in conversationID: String) async -> RemoteGoalSummary?
    /// state.plan 只读投影（nil = 无计划不渲染）
    func planPanel(in conversationID: String) async -> PlanPanelSummary?
    /// state.backgroundWorks 只读投影（btw 面板数据源）
    func backgroundWorks(in conversationID: String) async -> [BackgroundWorkSummary]
    /// state.subagents 只读投影（side 面板数据源）
    func subagentSessions(in conversationID: String) async -> [SubagentSessionSummary]
    /// G28 头像叠组数据源（v4 subagentProjectionState running/ended 完整投影；nil = 无数据）
    func subagentProjection(in conversationID: String) async -> SubagentProjectionState?
    /// `state.activitySummaryDismissed`（v4.0.0 活动摘要忽略集；nil = 无数据）
    func activitySummaryDismissed(in conversationID: String) async -> ActivitySummaryDismissed?
    /// `state.activityAvatarDismissed`（v4.2.0 活动计数与头像组共用边界；nil = 无数据）
    func activityAvatarDismissed(in conversationID: String) async -> ActivitySummaryDismissed?
    /// `state.completedActivityCount`（v4.0.0 完整历史独立 child + Workflow 数；nil = 缺席/旧桌面）
    func completedActivityCount(in conversationID: String) async -> Int?
    /// `state.latestFileChanges`（v4.2.0 最近一轮文件变更摘要；nil = 缺席/无变更）
    func latestFileChanges(in conversationID: String) async -> TurnFileChanges?
    /// 单轮文件变更明细（`conversationFileChangesV4`；失败抛出真实 RPC 拒因）
    func turnFileChanges(
        in sessionID: String,
        targetRowId: Int,
        targetEntityId: String
    ) async throws -> [TurnFileChangeItem]

    /// 本轮 Hook 汇总（`hookInvocation` 行派生；默认空 = 不渲染入口）
    func hookInvocations(in conversationID: String) async -> [HookInvocationInfo]

    /// 最近一次命令的传输层错误原文（nil = 无/空）。动作失败时 UI 呈现真实拒因用。
    func lastCommandErrorText() async -> String?
    /// 目标暂停/继续（pauseGoal / resumeGoal；桌面代执行；返回命令回执供失败反馈）
    @discardableResult
    func setGoalPaused(_ paused: Bool, conversationID: String) async -> JSONValue?
    /// 停止当前运行中的 turn（stop {expectedForegroundExecutionId?}）
    @discardableResult
    func stopTurn(sessionId: String) async -> JSONValue?
    @discardableResult
    func cancelWork(_ conversationID: String, workId: String) async -> JSONValue?
    /// 停止运行中/parked 的后台子代理（stopSubagent {taskId, executionId}）
    @discardableResult
    func stopSubagent(_ conversationID: String, taskId: String, executionId: String) async -> JSONValue?
    /// 恢复工作流运行（resumeWorkflowRun {workId, name?}；返回命令回执供失败反馈）
    @discardableResult
    func resumeWorkflowRun(_ conversationID: String, workId: String, name: String?) async -> JSONValue?
    /// 工作流运行设置（amendWorkflowRunSettings {workId, subagentModel?, maxConcurrency?}）：
    /// 双重可选语义——nil 参数 = 不修改该键；.some(nil) = 置 null（跟随主模型/解除上限）。
    /// 返回命令回执供失败反馈
    @discardableResult
    func amendWorkflowRunSettings(
        _ conversationID: String, workId: String,
        subagentModel: String??, maxConcurrency: Int??) async -> JSONValue?
    /// G25：这次 run 对应的已保存工作流（nil = 未保存/未连接/查询失败——失败不挡保存）
    func savedWorkflowForRun(in conversationID: String, runId: String) async -> WorkflowRunSavedRef?
    /// G25：从 run 保存工作流（target_exists 返回后由 UI 确认覆盖再重发 overwrite:true）
    func saveWorkflowRun(
        in conversationID: String, runId: String, name: String, description: String,
        scope: String, overwrite: Bool) async -> WorkflowRunSaveOutcome
    /// 主模型/思考强度切换（switchModelConfig {provider, model, thought}；桌面代执行，
    /// onDidChange 回流驱动 chips 同步）
    @discardableResult
    func switchModelConfig(_ conversationID: String, provider: String, model: String, thought: String?) async -> JSONValue?
    /// 主动全量 resync（服务端重发快照；amend 停旧换新后拉新 run 用，实现内节流）
    func triggerResync(_ conversationID: String) async
    /// 模型可用思考档（workspace-config configOptions 词表；getView 不携带）
    func thoughtLevels(for model: String) async -> [String]
    /// 排队队列只读投影（state.queue；nil = 无排队）
    func queueInfo(in conversationID: String) async -> ConversationQueueInfo?
    /// 队列条目立即发送（CAS）
    @discardableResult
    func sendQueuedNow(_ conversationID: String, queueItemId: String) async -> JSONValue?
    /// 队列条目文本编辑（editorId：持有编辑锁时必携——原地替换后同一命令释放锁）
    @discardableResult
    func editQueueItem(_ conversationID: String, queueItemId: String, newText: String, editorId: String?) async -> JSONValue?
    /// 划词派生会话（createSelectionSideSession：firstInput{text}，父会话由信封 sessionId 指定；
    /// 返回 child sessionId（ack.result 判别联合解析），nil = 拒绝/不支持）
    @discardableResult
    func createSelectionSideSession(_ conversationID: String, firstInputText: String) async -> String?
    /// fork 显式行游标（「从某条消息 fork」入口；nil target = 列表级最新游标语义）
    @discardableResult
    func forkConversation(_ conversationID: String, explicitTarget: (rowId: Int, entityId: String)?) async -> String?
    /// 进入队列项编辑（持锁；CLI 内存权威，冻结期间自动续跑停在该项前）
    @discardableResult
    func lockQueueItemEdit(_ conversationID: String, queueItemId: String, editorId: String) async -> JSONValue?
    /// 释放队列项编辑锁（取消编辑 / 解除其他端遗留锁）
    @discardableResult
    func releaseQueueItemEdit(_ conversationID: String, queueItemId: String) async -> JSONValue?
    /// 队列条目删除
    @discardableResult
    func deleteQueueItem(_ conversationID: String, queueItemId: String) async -> JSONValue?
    /// 队列条目重排（beforeQueueItemId=nil = 移到队尾）
    @discardableResult
    func reorderQueueItem(_ conversationID: String, queueItemId: String, beforeQueueItemId: String?) async -> JSONValue?
    /// 自动排空开关（CAS）
    @discardableResult
    func setAutoDrain(_ conversationID: String, enabled: Bool) async -> JSONValue?

    // MARK: v4 命令扩容（发送层；payload 未取证项以远端实现注释为准，UI 接入前探针定形）
    /// 协作模式切换（Plan/Build；CAS 类，mode: "plan"|"build"）
    @discardableResult
    func switchCollaborationMode(_ conversationID: String, mode: String) async -> JSONValue?
    /// 投递/跟随模式（CAS 类；A-2：mode 值域 queue|guide——now 档为本地语义，
    /// 调用方拦截不下发命令，见 ChatViewModel.setDeliveryMode）
    @discardableResult
    func setFollowupMode(_ conversationID: String, mode: String) async -> JSONValue?
    /// 助手消息轻反馈（CAS+row-target；value true=赞 false=踩 nil=取消；
    /// entityId 缺失时远端实现拒发——调用方须先保证游标在场再渲染入口）
    @discardableResult
    func setAssistantFeedback(
        _ conversationID: String, rowId: Int, entityId: String?, value: Bool?) async -> JSONValue?
    /// 编辑用户消息并重发（CAS+row-target，与 retryTurn 同族；rowId+entityId 为行游标）
    @discardableResult
    func editUserQuery(
        _ conversationID: String, rowId: Int, entityId: String?, newText: String) async -> JSONValue?
    /// 压缩上下文（非 CAS；完成判定另看 contextUsage 回落）
    @discardableResult
    func compact(_ conversationID: String) async -> JSONValue?
    /// 挂起交互「稍后处理」（{interactionId}；命令本体未取证）
    @discardableResult
    func snoozeInteractionAutoResolution(
        _ conversationID: String, interactionId: String) async -> JSONValue?
    /// 目标下发（改 state.goal；按 CAS 预期处理，探针裁决）
    @discardableResult
    func sendGoalCommand(_ conversationID: String, text: String) async -> JSONValue?
    /// 启动已保存工作流（conversationID 传 nil = 无会话上下文，会话由桌面创建；
    /// 回执 result.sessionId 宽容提取交调用方跳转；args 为动态参数表单键值）。
    /// 签名对齐 wire schema {name, scope?, args?}（command.ts:236-240【实证·上游仓】
    /// ——旧 workflowId 形态是臆造键，RemoteConversationStore 实现已改 name+scope，
    /// 2026-11-25 G25 随再次运行入口把协议签名一并修正）
    @discardableResult
    func startSavedWorkflow(
        _ conversationID: String?, name: String, scope: String?,
        args: [String: JSONValue]?) async -> JSONValue?
    /// P-10：拉取当前工作区已保存工作流清单（`zcode-agent.listSavedWorkflows`）
    func listSavedWorkflows() async -> [SavedWorkflowSummary]
    // MARK: workspace hook 信任审核（web 对齐：respond/request/toggle/revoke 四命令，
    // 均非 CAS 普通信封；payload 基座 M8e 字段族由远端实现从挂起交互透传）
    /// 应答信任审核（decision:{action:'trust_selected', reviewItemIds}，web 实证唯一
    /// action）；返回命令回执供如实反馈（nil=未送达/无挂起交互）
    @discardableResult
    func respondWorkspaceHookReview(
        _ conversationID: String, reviewItemIds: [String]) async -> JSONValue?
    /// 主动请求重发信任审核（{sessionId, remoteSessionId?, workspaceIdentity,
    /// bundleDigest}，web 两调用点取证；无 digest 可携返回 nil）
    @discardableResult
    func requestWorkspaceHookReview(_ conversationID: String) async -> JSONValue?
    /// 单条审核项信任开关（{reviewItemId, enabled}；web 仅 schema 无调用点，
    /// enabled 语义未取证——暂无 UI 入口）
    @discardableResult
    func toggleWorkspaceHookReviewItem(
        _ conversationID: String, reviewItemId: String, enabled: Bool) async -> JSONValue?
    /// 撤销已信任 hook 项（{reviewItemIds}；写桌面信任账本，UI 必须带确认弹层）
    @discardableResult
    func revokeWorkspaceHookTrust(
        _ conversationID: String, reviewItemIds: [String]) async -> JSONValue?
    /// A-4 附件上传事务（web 对齐）：四条 **channel RPC**（zcode-agent 直发，非 v4 会话
    /// 命令、无信封）。全部 strict 键集——Begin 8 键 / Chunk 5 键 / Commit·Abort 3 键，
    /// 多一个键都会被 zod 拒收（不带 workspacePath/workspaceIdentity）。远端实现注入
    /// connectionId（握手注册 clientId）；失败以 Result.failure 携错误文本回传 UI。
    /// 演示态默认实现返回 failure（无上传面）。
    func attachmentBeginV4(
        sessionID: String, uploadId: String, fileName: String, mime: String,
        totalBytes: Int, totalChunks: Int, checksum: String
    ) async -> Result<AttachmentBeginOutcome, AttachmentRPCError>
    /// 分块下发；成功值 = 回执 nextChunkIndex（进度判定=其恒等于 chunkIndex+1，web PCe 同款）
    func attachmentChunkV4(
        sessionID: String, uploadId: String, chunkIndex: Int, dataBase64: String
    ) async -> Result<Int, AttachmentRPCError>
    /// 事务收口；成功值 = 回执 ref（随 sendText attachments 携带）
    func attachmentCommitV4(sessionID: String, uploadId: String) async -> Result<String, AttachmentRPCError>
    /// 失败路径中止（尽力收口；Abort 送达与否影响重试是否重开新事务）
    func attachmentAbortV4(sessionID: String, uploadId: String) async -> Result<Void, AttachmentRPCError>
    /// 携附件发送（P1-1）：attachments 为 committed 引用列表，随 sendText payload
    /// `attachments` 字段下发。B-1（web 对齐）：元素键 `{ref, fileName, mime, bytes}`
    /// （bundle 三处独立构造同形、sendText schema `attachments: ta(Do).optional()`
    /// 【移植·bundle 逆向】；首击回执待真机探针）。refs 为空时行为与 send 一致。
    /// 演示态默认实现忽略附件直发文本——演示态无上传面，不会携带非空 refs）。
    /// requestedDelivery 投递模式（P1-2）：nil/空串不携带键；"startNow" 为 now 档
    /// 恒携值（A-2 修正，web sendText delivery 枚举 startNow|queue|guide【实证】）；
    /// "queue" 形态已探针活体验证（diag 探针在案），"guide" 属 sendText 三路
    /// admission 词表【移植】。经 any ConversationStore 调用无默认实参，须显式传。
    /// modelSelection（P0 修复 2026-10-07「新建会话模型/思考强度没带到会话」）：
    /// 新建会话 draft 路径（附件/slash 交接）的会话前选择随首条 sendText
    /// `modelSelection` 下发【实证·上游仓 command.ts sendText schema——迁移注释
    /// 明说「第一方用户提交始终显式携带」；形状同 firstInput.modelSelection】；
    /// nil 不携带键。回执判定【实证·上游仓 command.ts commandAckSchema】：
    /// status ∈ accepted|rejected|stale|duplicate|noop|failed——非 accepted 视为
    /// 未送达（拒因经 sendRejectionText 读出，撤销乐观回显，禁假成功）。
    @discardableResult
    func sendWithAttachments(
        _ text: String, attachments: [OutgoingAttachment], requestedDelivery: String?,
        modelSelection: NewSessionModelSelection?,
        in conversationID: String) async -> Bool

    /// held 态确认重发（2026-10-08 回归审核轮 §11.2，上游 command.ts:78-95：
    /// 暂停队列〔setAutoDrain(false)〕下 sendText 被拒 heldQueueDispositionRequired
    /// / guard.heldQueueConfirmationStale 后，携 disposition
    /// （clearQueueAndSend|keepQueueAndSend）+ expectedHeldQueueItemIds 重发）
    @discardableResult
    func sendHeldConfirmed(
        _ text: String, attachments: [OutgoingAttachment],
        disposition: String, expectedHeldQueueItemIds: [String],
        requestedDelivery: String?, modelSelection: NewSessionModelSelection?,
        in conversationID: String) async -> Bool

    /// 最近一次发送是否卡在 held 确认（确认弹层数据源；成功重发/新发送即清）
    func heldQueueConfirmationPending(in conversationID: String) async -> Bool

    /// 当前挂起队列条目 id 集（确认重发 expectedHeldQueueItemIds 数据源）
    func queueHeldItemIds(in conversationID: String) async -> [String]

    /// 最近一次 sendText 的桌面拒因（nil = 无在案拒因；sendWithAttachments 拒绝
    /// 时写入、成功时清除——UI 错误行据实呈现「桌面端拒绝（…）」而非泛化未送达）
    func sendRejectionText(in conversationID: String) async -> String?
}

/// 附件预览结果（G-014）
struct AttachmentPreview: Equatable, Identifiable {
    var id: String { ref }
    var ref: String = ""
    var data: Data
    var mediaType: String   // image/* | video/* | application/pdf
    var totalBytes: Int
}

/// 随 sendText 下发的待发附件引用（P1-1 上传链路产物；attachmentCommitV4 收口后的
/// 最终附件引用 + 展示元数据）。B-1：字段名与 web wire 元素键一比一
/// `{ref, fileName, mime, bytes}`（bundle 三处独立构造同形【移植·bundle 逆向】）。
struct OutgoingAttachment: Equatable {
    var ref: String
    var fileName: String
    var mime: String
    var bytes: Int
}

/// attachmentBeginV4 回执（web state 判别联合【移植·bundle 逆向】）：
/// staging 携 nextChunkIndex（已收块数，续传起点）；committed 直接给 ref
/// （checksum 命中已上传附件的短路路径，免分块直取引用）。
enum AttachmentBeginOutcome {
    case staging(nextChunkIndex: Int)
    case committed(ref: String)
}

/// 附件事务 RPC 失败（错误文本直出 UI 失败行；channel 异常/回执形状不识别/未连接）
struct AttachmentRPCError: Error {
    let text: String
}

extension ConversationStore {
    func cachedMessages(in conversationID: String) async -> [ChatMessage] { [] }

    /// 会话列表级读面失败文本（nil = 正常）。
    ///
    /// 2026-11-28：会话列表页此前**没有错误态**（`RemoteConversationStore.conversationsLoadFailure()`
    /// 全仓零调用点），同步失败与真空态共用同一屏。抽到协议层（默认 nil，远端 store 覆写），
    /// 列表页据此区分「没会话」与「没同步上」。
    func conversationsLoadFailure() -> String? { nil }

    var isReadOnly: Bool { false }

    // MARK: 以下能力仅远端实现覆写；默认实现让 mock 演示无需感知（演示行为不变）

    /// 最近一次 createConversation 失败原文（空串 = 无失败/未尝试；连接态新建失败行
    /// 数据源——真实拒收原因上屏，禁止假成功，§5.11 口径）
    func lastCreateFailureText() async -> String { "" }

    /// 最近一次归档/取消归档写失败原文（空串 = 无；列表页归档动作如实反馈——
    /// 写面禁止静默：曾因失败只回滚 override 不回滚缓存也不提示，归档行「本会话在、
    /// 重启蒸发」，用户报障 2026-10-07「归档的会话又丢了」）
    func lastArchiveFailureText() async -> String { "" }

    /// 任务元数据写失败默认空（远程实现返回真实拒因）
    func lastTaskWriteFailureText() async -> String { "" }

    /// 会话关闭释放默认空操作（远程实现真退订；演示/Mock/Empty 无订阅面）
    func closeConversation(_ conversationID: String) async {}

    /// 向上分页：取更早历史行（拼接去重由实现负责）；返回是否还有更早数据。
    func loadOlder(conversationID: String) async -> Bool { false }

    // 投影错误/重试态的默认实现（要求在本体声明 `:49-56`；此处供 Empty/Mock 回退）。
    // **必须两处都有**：本体 requirement 决定动态分派走子类型实现，extension 默认
    // 决定未覆写者的合法兜底——只留其一都会出问题（前者=静默丢弃，后者=静态分派）。
    func sessionError(in conversationID: String) async -> SessionErrorInfo? { nil }
    func apiRetryState(in conversationID: String) async -> ApiRetryState? { nil }

    /// 加载失败透出（演示态无失败面，恒 nil——空会话按正常空态呈现）
    func conversationLoadFailure(in conversationID: String) async -> String? { nil }

    /// 精确「还有更早历史」默认 nil（演示态无翻页面——探针语义由调用方回退）
    func hasOlderRows(in conversationID: String) async -> Bool? { nil }
    func cachedConversation(_ conversationID: String) async -> Conversation? { nil }

    /// workspace 级配置目录只读投影（ChatView chips 数据源；nil = 无数据）
    func workspaceConfig() async -> WorkspaceConfigInfo? { nil }
    func skills() async -> [SkillInfo] { [] }
    func pluginCatalog() async -> [PluginCatalogEntry] { [] }

    /// 桌面端模型选择只读视图（model-selection.getView；nil = 无数据）
    func modelSelectionView() async -> ModelSelectionInfo? { nil }
    func sessionModelSelection(in conversationID: String) async -> (model: String, thought: String?, provider: String?)? { nil }
    func sessionCollaborationMode(in conversationID: String) async -> String? { nil }
    func workflowArtifactContent(
        sessionID: String, runId: String, artifactId: String, version: Int
    ) async -> (data: Data, mediaType: String)? { nil }

    /// 模型选择变化流（连接态 model-selection.onDidChange 驱动；演示态不产生事件）
    func observeModelSelection() -> AsyncStream<ModelSelectionInfo?> {
        AsyncStream { $0.finish() }
    }

    /// 待处理交互投影列表（演示态无交互面，返回空）
    func pendingInteractionList(in conversationID: String) async -> [RemotePendingInteraction] { [] }

    /// 运行时初始化态（演示态无 runtime，nil）
    func runtimeInitialization(in conversationID: String) async -> RuntimeInitializationInfo? { nil }
    func workspaceMcpAdmission(in conversationID: String) async -> WorkspaceMcpAdmissionState? { nil }
    func backgroundBashOutput(in conversationID: String, workId: String) async -> BackgroundBashOutputInfo? { nil }
    func inputPrediction(in conversationID: String, draft: String, requestId: String) async -> InputPredictionResult? { nil }

    /// 重命名会话（mock 默认本地改，连接态由远端实现双写覆写）
    func renameConversation(_ title: String, conversationID: String) async {}

    /// 标记未读（mock 默认本地置 1，连接态由远端实现双写覆写）
    func markUnread(conversationID: String) async {}

    /// 已归档会话（演示态空：归档行即刻从列表消失，与既有行为一致）
    func archivedConversations() async -> [Conversation] { [] }

    /// G43：批量删除已归档任务（web archivedTaskDeletion 同构；按行 workspace 分组一次
    /// RPC；返回 deleted/skipped/failed/unavailable 计数——演示态 unavailable=全数）
    func deleteArchivedTasks(_ conversations: [Conversation]) async -> (
        deleted: Int, skipped: Int, failed: Int, unavailable: Int
    ) { (0, 0, 0, conversations.count) }
    func deleteTask(_ conversationID: String) async -> Bool { false }

    /// 交互应答信封（演示态无挂起交互，默认空实现）
    @discardableResult
    func resolveInteractionRaw(_ conversationID: String, interactionId: String, answer: JSONValue) async -> JSONValue? { nil }

    /// 失败 turn 重试（演示态无游标面，默认空实现）
    @discardableResult
    func retryTurn(_ conversationID: String, rowId: Int, entityId: String?) async -> JSONValue? { nil }

    /// 会话派生（演示态本地无桌面 fork 面，默认 nil）
    func forkConversation(_ conversationID: String) async -> String? { nil }

    /// 会话分组写面（演示/未连接态本地无桌面组面，默认如实失败——写面禁止静默假成功）
    func moveConversationToGroup(_ conversationID: String, groupName: String) async -> String? {
        String(localized: "未连接桌面端，分组未同步")
    }
    func createTaskGroup(title: String) async -> String? {
        String(localized: "未连接桌面端，分组未创建")
    }

    func renameTaskGroup(groupId: String, title: String) async -> String? {
        String(localized: "未连接桌面端，分组未同步")
    }
    /// G36 组置顶排序（move 组节点 wire，见实现处注释）
    func pinTaskGroupToTop(groupId: String) async -> String? { nil }
    func moveTaskGroupUp(groupId: String, beforeGroupKey: String) async -> String? { nil }

    func updateTaskGroupColor(groupId: String, color: String) async -> String? {
        String(localized: "未连接桌面端，分组未同步")
    }
    func deleteTaskGroup(groupId: String) async -> String? {
        String(localized: "未连接桌面端，分组未同步")
    }

    /// 子代理只读转录（演示态无远端行面，默认空）
    func actorTranscript(sessionId: String, limit: Int) async -> [ChatMessage] { [] }

    /// 会话上下文用量（演示态默认由 Mock 覆写；协议默认无数据）
    func sessionContextUsage(in conversationID: String) async -> ContextUsageInfo? { nil }

    /// 附件预览读（演示态无附件读面，默认 nil）
    func attachmentPreview(sessionID: String, ref: String) async -> AttachmentPreview? { nil }

    /// 会话全文检索（演示态空；列表回退本地过滤）
    func searchSessions(_ query: String) async -> [Conversation] { [] }

    /// 桌面 workflow 运行进度（协议默认无数据不渲染；Mock 对运行中演示会话覆写提供演示 run）
    func workflowRun(in conversationID: String) async -> WorkflowRunSummary? { nil }

    /// 会话全部 workflow run（缺省退化为单 run 包装；远端实现覆写多源合并）
    func workflowRuns(in conversationID: String) async -> [WorkflowRunSummary] {
        [await workflowRun(in: conversationID)].compactMap { $0 }
    }

    // MARK: 会话面板（演示态无桌面 state 面，全部默认空/无数据；控制命令默认空实现）
    func goalSummary(in conversationID: String) async -> RemoteGoalSummary? { nil }
    func planPanel(in conversationID: String) async -> PlanPanelSummary? { nil }
    func backgroundWorks(in conversationID: String) async -> [BackgroundWorkSummary] { [] }
    func subagentSessions(in conversationID: String) async -> [SubagentSessionSummary] { [] }
    func subagentProjection(in conversationID: String) async -> SubagentProjectionState? { nil }
    func activitySummaryDismissed(in conversationID: String) async -> ActivitySummaryDismissed? { nil }
    func activityAvatarDismissed(in conversationID: String) async -> ActivitySummaryDismissed? { nil }
    func completedActivityCount(in conversationID: String) async -> Int? { nil }
    func latestFileChanges(in conversationID: String) async -> TurnFileChanges? { nil }
    func turnFileChanges(
        in sessionID: String,
        targetRowId: Int,
        targetEntityId: String
    ) async throws -> [TurnFileChangeItem] { [] }
    func hookInvocations(in conversationID: String) async -> [HookInvocationInfo] { [] }
    func lastCommandErrorText() async -> String? { nil }
    func setGoalPaused(_ paused: Bool, conversationID: String) async -> JSONValue? { nil }
    func stopTurn(sessionId: String) async -> JSONValue? { nil }
    func cancelWork(_ conversationID: String, workId: String) async -> JSONValue? { nil }
    func stopSubagent(_ conversationID: String, taskId: String, executionId: String) async -> JSONValue? { nil }
    func resumeWorkflowRun(_ conversationID: String, workId: String, name: String?) async -> JSONValue? { nil }
    func amendWorkflowRunSettings(
        _ conversationID: String, workId: String,
        subagentModel: String??, maxConcurrency: Int??) async -> JSONValue? { nil }
    func savedWorkflowForRun(in conversationID: String, runId: String) async -> WorkflowRunSavedRef? { nil }
    func saveWorkflowRun(
        in conversationID: String, runId: String, name: String, description: String,
        scope: String, overwrite: Bool) async -> WorkflowRunSaveOutcome {
        .failed(String(localized: "演示态不支持保存工作流"))
    }
    func switchModelConfig(_ conversationID: String, provider: String, model: String, thought: String?) async -> JSONValue? { nil }
    func triggerResync(_ conversationID: String) async {}
    func thoughtLevels(for model: String) async -> [String] { [] }
    func queueInfo(in conversationID: String) async -> ConversationQueueInfo? { nil }
    func sendQueuedNow(_ conversationID: String, queueItemId: String) async -> JSONValue? { nil }
    func editQueueItem(_ conversationID: String, queueItemId: String, newText: String, editorId: String?) async -> JSONValue? { nil }
    func createSelectionSideSession(_ conversationID: String, firstInputText: String) async -> String? { nil }
    func forkConversation(_ conversationID: String, explicitTarget: (rowId: Int, entityId: String)?) async -> String? { nil }
    func lockQueueItemEdit(_ conversationID: String, queueItemId: String, editorId: String) async -> JSONValue? { nil }
    func releaseQueueItemEdit(_ conversationID: String, queueItemId: String) async -> JSONValue? { nil }
    func deleteQueueItem(_ conversationID: String, queueItemId: String) async -> JSONValue? { nil }
    func reorderQueueItem(_ conversationID: String, queueItemId: String, beforeQueueItemId: String?) async -> JSONValue? { nil }
    func setAutoDrain(_ conversationID: String, enabled: Bool) async -> JSONValue? { nil }

    // MARK: v4 命令扩容（演示态无桌面命令面，全部默认空实现；远端实现覆写）
    func switchCollaborationMode(_ conversationID: String, mode: String) async -> JSONValue? { nil }
    func setFollowupMode(_ conversationID: String, mode: String) async -> JSONValue? { nil }
    func setAssistantFeedback(
        _ conversationID: String, rowId: Int, entityId: String?, value: Bool?) async -> JSONValue? { nil }
    @discardableResult
    func editUserQuery(
        _ conversationID: String, rowId: Int, entityId: String?, newText: String) async -> JSONValue? { nil }
    func compact(_ conversationID: String) async -> JSONValue? { nil }
    func snoozeInteractionAutoResolution(
        _ conversationID: String, interactionId: String) async -> JSONValue? { nil }
    func sendGoalCommand(_ conversationID: String, text: String) async -> JSONValue? { nil }
    func startSavedWorkflow(
        _ conversationID: String?, name: String, scope: String?,
        args: [String: JSONValue]?) async -> JSONValue? { nil }
    func listSavedWorkflows() async -> [SavedWorkflowSummary] { [] }
    // MARK: workspace hook 信任审核（演示态无 hook 审核面，默认空实现；远端实现覆写）
    func respondWorkspaceHookReview(
        _ conversationID: String, reviewItemIds: [String]) async -> JSONValue? { nil }
    func requestWorkspaceHookReview(_ conversationID: String) async -> JSONValue? { nil }
    func toggleWorkspaceHookReviewItem(
        _ conversationID: String, reviewItemId: String, enabled: Bool) async -> JSONValue? { nil }
    func revokeWorkspaceHookTrust(
        _ conversationID: String, reviewItemIds: [String]) async -> JSONValue? { nil }
    func attachmentBeginV4(
        sessionID: String, uploadId: String, fileName: String, mime: String,
        totalBytes: Int, totalChunks: Int, checksum: String
    ) async -> Result<AttachmentBeginOutcome, AttachmentRPCError> {
        .failure(AttachmentRPCError(text: String(localized: "演示态无附件上传面")))
    }
    func attachmentChunkV4(
        sessionID: String, uploadId: String, chunkIndex: Int, dataBase64: String
    ) async -> Result<Int, AttachmentRPCError> {
        .failure(AttachmentRPCError(text: String(localized: "演示态无附件上传面")))
    }
    func attachmentCommitV4(sessionID: String, uploadId: String) async -> Result<String, AttachmentRPCError> {
        .failure(AttachmentRPCError(text: String(localized: "演示态无附件上传面")))
    }
    func attachmentAbortV4(sessionID: String, uploadId: String) async -> Result<Void, AttachmentRPCError> {
        .failure(AttachmentRPCError(text: String(localized: "演示态无附件上传面")))
    }
    func sendWithAttachments(
        _ text: String, attachments: [OutgoingAttachment], requestedDelivery: String?,
        modelSelection: NewSessionModelSelection?,
        in conversationID: String) async -> Bool {
        await send(text, in: conversationID)
    }

    /// held 确认面默认实现（演示/Mock 无暂停队列概念；如实失败不假成功）
    func sendHeldConfirmed(
        _ text: String, attachments: [OutgoingAttachment],
        disposition: String, expectedHeldQueueItemIds: [String],
        requestedDelivery: String?, modelSelection: NewSessionModelSelection?,
        in conversationID: String) async -> Bool { false }

    func heldQueueConfirmationPending(in conversationID: String) async -> Bool { false }

    func queueHeldItemIds(in conversationID: String) async -> [String] { [] }

    /// 拒因读面默认实现（演示态无桌面拒收面，恒 nil；Remote 实现覆写）
    func sendRejectionText(in conversationID: String) async -> String? { nil }
}

/// workspace-config topic 投影（workspace-config/<workspacePath> 快照/delta 的只读映射）
struct WorkspaceConfigInfo: Equatable {
    struct Option: Equatable, Identifiable {
        var id: String
        var name: String
        var currentValue: String
        var values: [String]
    }
    struct SlashCommand: Equatable, Identifiable {
        var id: String { name }
        var name: String
        var description: String
    }
    var options: [Option] = []
    var slashCommands: [SlashCommand] = []
}

/// composer `$` 技能候选行（skills 频道 list 的 SkillSummary 移动投影；字段词表
/// 【实证·上游仓 skills-types.ts:10-36】：id/name/description/path/scope/enabled/pluginName?。
/// scope = workspace|user|plugin；pluginName 仅 plugin scope 携带）。
struct SkillInfo: Equatable, Identifiable {
    let id: String
    let name: String
    let description: String
    let path: String
    let scope: String
    let enabled: Bool
    let pluginName: String?
}

/// composer `@` 插件候选行（zcode-agent getPluginReferenceCatalog 回执投影；字段词表
/// 【实证·上游仓 zcode-protocol/index.ts:3247-3270】：pluginId（`name@marketplace` 稳定
/// 身份）/name/marketplace/description?/enabled/conflictingPluginIds[]。插入载体
/// `[@名称](plugin://pluginId)`——身份只在 destination【mentionMarkdown.ts 同规】）。
struct PluginCatalogEntry: Equatable, Identifiable {
    let pluginId: String
    let name: String
    let marketplace: String
    let description: String
    let enabled: Bool
    let conflicted: Bool
    var id: String { pluginId }
}

/// model-selection.getView 只读投影（桌面端可选模型/思考档 + 当前绑定）
struct ModelSelectionInfo: Equatable {
    var models: [String] = []
    var activeModel: String?
    var thoughtLevels: [String] = []
    var activeThoughtLevel: String?
    /// 模型 → 可用思考档（getView per-model 词表【实证·上游仓 provider/facades.ts
    /// ModelSelectionModelView `{modelId, config}` + web bundle yB 同构读取
    /// `config.optionSpecs.reasoningLevel.values`】；`modelThoughtLevels` 键同义兜底）。
    /// web v4 工具栏思考菜单的唯一数据源；键 = modelId（label 不同时双键兼容）
    var thoughtByModel: [String: [String]] = [:]
    /// 套餐分组（个人套餐/体验套餐/团队套餐…；providerId 含 start-plan → 体验、
    /// individual-coding-plan → 个人、team-coding-plan → 团队；缺席 = 未分组）
    var planGroups: [ModelPlanGroup] = []
    /// 模型 → 所属 providerId（switchModelConfig 需要三元组 provider/model/thought）
    var modelProviders: [String: String] = [:]
    /// 「套餐|模型」→ providerId（同名模型跨套餐各组各计——modelProviders 按裸名做键
    /// 后到覆盖先到，点个人套餐行发出体验套餐 providerId，2026-10-08 报障根因）
    var modelProvidersByPlan: [String: String] = [:]
    /// 当前绑定的 providerId（getView preferredSelection/effective.selection；
    /// 裸名查询时跨套餐消歧的权威源）
    var activeProviderId: String?

    /// 是否携带可选模型清单（2026-10-08 报障「对话框模型选不了」根修）：getView
    /// 失败/空回执时 overlay 会种出「非 nil 但空」的实例——chips 靠 state 叠加仍可
    /// 显示 activeModel，面板却是零行。以此区分「可开门」与「需重拉」，替代
    /// `!= nil` 判据（retryModelSelection 短路死锁根因）
    var hasSelectableModels: Bool {
        !models.isEmpty || !planGroups.isEmpty
    }

    /// 行键中的纯模型名（「套餐|模型」→ 模型；裸名原样）——switchModelConfig /
    /// firstInput.modelSelection 的 modelId 恒携纯模型名，套餐前缀只用于本地解析
    func modelLabel(forRowKey key: String?) -> String {
        guard let key, key.contains("|") else { return key ?? "" }
        return key.split(separator: "|", maxSplits: 1).last.map(String.init) ?? key
    }

    /// 选择行 providerId 解析。`rowKey` = 面板行键「套餐|模型」（复合表权威）；
    /// 裸模型名回退序：当前绑定模型取 activeProviderId（桌面绑定即真相）→
    /// modelProviders[裸名]（同名跨套餐时歧义遗留，仅旧缓存兜底）
    func provider(forRowKey key: String?, model: String) -> String? {
        let label: String
        if let key, key.contains("|") {
            if let byPlan = modelProvidersByPlan[key] { return byPlan }
            label = modelLabel(forRowKey: key)
        } else {
            label = model
        }
        if label == activeModel, let active = activeProviderId, !active.isEmpty { return active }
        return modelProviders[label]
    }
}

/// 模型套餐分组（选择器按组分节展示；同一模型可同时出现在个人与体验两组——配额不同）
struct ModelPlanGroup: Equatable, Identifiable {
    var plan: String
    var models: [String]
    var id: String { plan }
}

/// 新建会话的会话前模型选择（createSession firstInput.modelSelection）。
/// 字段名与 web 端 sendText/createSession 载荷一致：
/// {providerId, modelId, options:{reasoningLevel}}（provider/model/thought 三元组同源）。
struct NewSessionModelSelection: Equatable {
    var providerId: String
    var modelId: String
    var reasoningLevel: String
}

/// 会话累计 token 用量（v4 state.usage.cumulative【实证·上游仓 snapshot.ts:211-216】）。
struct ContextCumulativeUsage: Equatable {
    var inputTokens: Int64
    var outputTokens: Int64
    var cacheReadTokens: Int64
    var cacheWriteTokens: Int64

    var totalTokens: Int64 {
        inputTokens + outputTokens + cacheReadTokens + cacheWriteTokens
    }
}

/// 会话上下文用量（G-021：会话流工具行真实数据源）。
/// 连接态来自会话 state.usage（contextWindow.{usedTokens, maxTokens, autoCompactThresholdTokens}
/// + cumulative）优先，退化旧态 state.runtime.contextUsage.{used, size}；nil = 无数据 → UI 不渲染进度条。
struct ContextUsageInfo: Equatable {
    var used: Int
    var size: Int
    var autoCompactThresholdTokens: Int? = nil
    var cumulative: ContextCumulativeUsage? = nil

    var fraction: Double {
        guard size > 0 else { return 0 }
        return min(1, Double(used) / Double(size))
    }

    var percentText: String {
        "\(Int((fraction * 100).rounded()))%"
    }
}

/// 任务审批决议结果（U-5：approve/reject 如实回传，禁止无条件假成功）
enum TaskDecisionOutcome: Equatable {
    /// 回执 accepted/noop/applied/ok
    case accepted
    /// 会话无待审批交互（可能已在桌面端处理）
    case interactionMissing
    /// 回执拒绝（附 reasonCode/status 详情）
    case rejected(String)
    /// 未送达（ack nil：连接断开/不在连接态）
    case undelivered
}

/// 任务存储协议
protocol TaskStore: AnyObject, Sendable {
    /// 连接态只读边界（同 ConversationStore.isReadOnly）
    var isReadOnly: Bool { get }
    func tasks() async -> [TaskRecord]
    func observeTasks() -> AsyncStream<[TaskRecord]>
    /// 审批决议（U-4：optionId 透传——A-3 后 answer={optionId}，四族
    /// allowOnce/allowAlways/rejectOnce/rejectAlways 由 UI 拼好传入）
    @discardableResult
    func approve(taskID: String, optionId: String) async -> TaskDecisionOutcome
    @discardableResult
    func reject(taskID: String, optionId: String) async -> TaskDecisionOutcome
    /// 停止任务（连接态 v4 stop 桌面代执行）。返回失败文案（nil = 已送达/演示态）——
    /// M2 写面如实回传：停止失败此前静默，用户无从得知任务是否真的停了
    @discardableResult
    func stop(taskID: String) async -> String?
    func retry(taskID: String) async
    /// 模型轨迹行（conversation 行投影；v1.39 起无 terminalStream——无只读终端协议面）
    func trajectoryLines(taskID: String) async -> [TerminalLine]

    // MARK: 本期接入面（必须声明为本体 requirement，同 ConversationStore 的分派约束）
    /// getTaskConfigOptions 只读投影（option 名 → 当前值；nil = 无数据）
    func taskConfigOptions(taskID: String) async -> [String: String]?
    /// getTaskModelSelection 只读投影（当前绑定模型显示名；nil = 无数据）
    func taskModelSelection(taskID: String) async -> String?
    /// getTaskTokenUsage 只读投影；nil = 无数据
    func taskTokenUsage(taskID: String) async -> TaskTokenUsage?
    /// 服务端全文搜索（连接态 listTaskList searchQuery 透传；演示态返回空走本地过滤）
    func searchTasks(_ query: String) async -> [TaskRecord]
}

extension TaskStore {
    var isReadOnly: Bool { false }

    // MARK: 以下只读能力仅远端实现覆写；默认实现让 mock 演示无需感知

    /// getTaskConfigOptions 只读投影（option 名 → 当前值；nil = 无数据）
    func taskConfigOptions(taskID: String) async -> [String: String]? { nil }

    /// getTaskModelSelection 只读投影（当前绑定模型显示名；nil = 无数据）
    func taskModelSelection(taskID: String) async -> String? { nil }

    /// getTaskTokenUsage 只读投影；nil = 无数据
    func taskTokenUsage(taskID: String) async -> TaskTokenUsage? { nil }

    /// 服务端全文搜索（演示态空：看板保持本地标题过滤）
    func searchTasks(_ query: String) async -> [TaskRecord] { [] }
}

/// getTaskTokenUsage 只读投影（ZCodeTaskTokenUsageResult 子集）
struct TaskTokenUsage: Equatable {
    var input: Int
    var output: Int
    var total: Int
}

/// 文件与 Diff 存储协议
protocol FileStore: AnyObject, Sendable {
    func fileTree() async -> [FileNode]
    func diffFiles() async -> [DiffFile]
    func content(of path: String) async -> String
    /// 按绝对路径读图片字节（`file.readMediaPreview`）。
    ///
    /// 2026-11-27 用户「这种读取图片的看 web 怎么实现，应该要允许我点击查看图片」：
    /// Read 工具读图时**行里没有图片本体**——CLI 把 image block 拍平成占位文本
    /// `[Attached image/jpeg: Read image]`，字节只落成 session artifact，而 v4 投影层
    /// （`projection-rows.ts:187-206`）不把 artifact 带进 toolCall 行。web 因此改走按
    /// **路径**取的 `file.readMediaPreview`（PreviewPane 点开 chip 后同款；手机白名单
    /// `windowHostAttachmentRpcPolicy.ts:22` 已放行 File 通道）。回执
    /// `FileMediaPreview {path, mediaType, dataBase64, totalBytes}`（shared/protocol.ts:51-56）；
    /// 上限默认 4MiB / 最大 8MiB（fileService.ts:34-35），超限抛错 → 返回 nil 由 UI 如实降级。
    func mediaPreview(path: String) async -> FileMediaPreview?
    /// 逐文件决定（连接态=git.stagePaths/unstagePaths 桌面代执行；path=DiffFile.stagePath
    /// ?? path）。**返回 nil=成功；非 nil=可直接上屏的错误文案（含服务端 reason）**——
    /// 写面禁止静默吞错（2026-10-06 回归纪律）。
    func setFileDecision(path: String, approved: Bool?) async -> String?
    /// 全部批准（未决文件一次性 stagePaths）。返回值语义同 setFileDecision。
    func approveAll() async -> String?

    // MARK: 本期接入面（必须声明为本体 requirement，同 ConversationStore 的分派约束）
    /// 远端实现标记（连接态）：搜索/分页读/会话维度变更等远端能力仅连接态提供
    var isRemote: Bool { get }
    /// 服务端搜索（file.searchWorkspaceFiles）；演示态返回空走本地过滤
    func searchFiles(_ query: String, limit: Int) async -> [FileNode]
    /// git.getChanges 是否有超出有界展示（20 条）的更多变更（「更多」提示判定）
    func hasMoreChanges(sourceId: String) async -> Bool
    /// 按 sourceId（unstaged/staged/branch）拉取工作区变更；默认实现忽略维度（mock 单维度）
    func diffFiles(sourceId: String) async -> [DiffFile]
    /// P-11：支持按需扩展拉取上限（默认 20，点「加载更多 (+20)」递增）
    func diffFiles(sourceId: String, limit: Int) async -> [DiffFile]
    /// 有界读一页文本（readTextFile offset/length + totalBytes）；默认实现整读后包装
    func contentPage(of path: String, offset: Int, length: Int) async -> FileContentPage
    /// 二进制预览首块（file.readBinaryPreview，图片/PDF 只读预览；演示态/失败返回 nil）
    func binaryPreview(of path: String, maxBytes: Int) async -> Data?
    /// 会话维度文件变更（conversationFileChangesV4）；演示态返回空
    func sessionDiffFiles(sessionId: String) async -> [DiffFile]
    /// 文件树变更通知（file-watcher.onDynamicChange 驱动；演示态立即结束）
    func observeFileTreeChanges() -> AsyncStream<Void>

    // MARK: 一站式提交 + 检查点（P3-8/P3-11：git / git-checkpoint 写族 UI 化，连接态 only）
    /// AI 生成本次提交信息（git.generateCommitMessage，paths=已暂存文件）；
    /// 失败返回 nil（UI 降级为手写）。演示态不可达。
    func generateCommitMessage(paths: [String]) async -> String?
    /// 提交身份只读预检（git.getIdentity {workspacePath}，web GitBranchSwitcher 与
    /// getChanges('staged') 并发调用同面）；nil = 调用失败（区别于「已读取但字段空」）。
    /// 回执字段未在 web 消费点出现——name/email 宽容解析【未取证】。
    func gitIdentity() async -> GitIdentityInfo?
    /// 提交已暂存变更（git.commit，提交集由桌面端 git index 定义）；
    /// 成功判定以回执为准：hash 非 nil 且非空=提交生效；回执缺失/hash 键缺席/
    /// 空串（含空提交 nothing to commit）一律失败，errorMessage 必带可读原因
    ///（含服务端 reason，UI 如实上屏）——绝不把未生效提交渲染成「已提交」。
    func commit(message: String) async -> GitCommitOutcome
    /// git.push {workspacePath}：推送当前分支到远端
    func gitPush() async -> GitPushOutcome
    /// git.getRepositorySummary {workspacePath}：当前分支名/远端名/领先落后提交数（U-12 推送确认防呆）
    func repositorySummary() async -> GitRepositorySummary?
    /// 最近一次 branch comparison 标签（"base → head"）
    func branchComparisonLabel() async -> String?
    /// 检查点清单（git-checkpoint.diffCheckpoints，按时间倒序）；
    /// nil = 拉取失败（区别于空清单）。
    func checkpoints() async -> [CheckpointInfo]?
    /// 创建检查点（git-checkpoint.createCheckpoint，note 可选说明）。
    func createCheckpoint(note: String?) async -> Bool
    /// 恢复工作区到检查点（git-checkpoint.restoreBetweenCheckpoints，破坏性——
    /// UI 侧硬要求 destructive 确认弹层）。
    func restoreCheckpoint(_ checkpoint: CheckpointInfo) async -> Bool
}

extension FileStore {
    /// 远端实现标记（连接态）：搜索/分页读/会话维度变更等远端能力仅连接态提供，
    /// mock 演示恒为 false（演示态交互完全不变）。
    var isRemote: Bool { false }

    /// 服务端搜索（file.searchWorkspaceFiles）；仅远端实现，演示态返回空走本地过滤。
    func searchFiles(_ query: String, limit: Int) async -> [FileNode] { [] }

    /// 按路径读图片预览（file.readMediaPreview）；仅远端实现。
    /// 演示/未连接态返回 nil —— UI 不渲染图片块（禁造假面，§5-13）。
    func mediaPreview(path: String) async -> FileMediaPreview? { nil }

    /// git.getChanges 是否有超出有界展示（20 条）的更多变更（「更多」提示判定）
    func hasMoreChanges(sourceId: String) async -> Bool { false }

    /// 按 sourceId（unstaged/staged）拉取工作区变更；默认实现忽略维度（mock 单维度）
    func diffFiles(sourceId: String) async -> [DiffFile] {
        await diffFiles()
    }

    func diffFiles(sourceId: String, limit: Int) async -> [DiffFile] {
        let all = await diffFiles(sourceId: sourceId)
        return Array(all.prefix(max(1, limit)))
    }

    /// 有界读一页文本（readTextFile offset/length + totalBytes）；
    /// 默认实现整读后包装（mock 全量返回、不截断），演示行为不变。
    func contentPage(of path: String, offset: Int, length: Int) async -> FileContentPage {
        guard offset == 0 else { return FileContentPage(content: "", totalBytes: 0, isTruncated: false) }
        let full = await content(of: path)
        return FileContentPage(content: full, totalBytes: full.utf8.count, isTruncated: false)
    }

    /// 二进制预览（演示态无远端读面，返回 nil → UI 降级说明文案）
    func binaryPreview(of path: String, maxBytes: Int) async -> Data? { nil }

    /// 会话维度文件变更（conversationFileChangesV4）；演示态返回空。
    func sessionDiffFiles(sessionId: String) async -> [DiffFile] { [] }

    /// 文件树变更通知（file-watcher.onDynamicChange 驱动；演示态立即结束）。
    func observeFileTreeChanges() -> AsyncStream<Void> {
        AsyncStream { $0.finish() }
    }

    // MARK: 一站式提交 + 检查点（演示态默认实现：入口不渲染，以下永不触达）
    func generateCommitMessage(paths: [String]) async -> String? { nil }
    /// git.getIdentity（演示态不可达，默认 nil）
    func gitIdentity() async -> GitIdentityInfo? { nil }
    func commit(message: String) async -> GitCommitOutcome {
        GitCommitOutcome(hash: nil, errorMessage: nil)
    }
    func gitPush() async -> GitPushOutcome {
        GitPushOutcome(target: nil, errorMessage: nil)
    }
    func repositorySummary() async -> GitRepositorySummary? { nil }
    func branchComparisonLabel() async -> String? { nil }
    func checkpoints() async -> [CheckpointInfo]? { nil }
    func createCheckpoint(note: String?) async -> Bool { false }
    func restoreCheckpoint(_ checkpoint: CheckpointInfo) async -> Bool { false }
}

/// git.commit 回执：hash 非 nil 且非空=提交生效（回执 hash 为成功唯一凭据）；
/// 失败 hash=nil，errorMessage 必带可读原因（服务端 fault message 优先——写面禁止静默）。
struct GitCommitOutcome {
    var hash: String?
    var errorMessage: String?
}

struct GitPushOutcome: Equatable {
    var target: String?
    var errorMessage: String?
}

struct GitRepositorySummary: Equatable, Sendable {
    var branchName: String?
    var remoteName: String?
    var ahead: Int?
    var behind: Int?
}

/// 检查点行（P3-11：git-checkpoint.diffCheckpoints 宽容投影——id/时间/说明字段名
/// 均未取证，多形态兼容见 RemoteFileStore.parseCheckpoint；时间支持毫秒/ISO 双形态）
struct CheckpointInfo: Identifiable, Equatable {
    var id: String
    var date: Date?
    var label: String?
}

/// git.getIdentity 只读投影（提交面板预检）。回执字段未在 web 消费点出现
/// 【未取证】——name/email 宽容解析（name|userName / email|userEmail）；
/// 两字段可同时为 nil（身份对象在场但配置缺失，web 端此态禁用提交按钮）。
struct GitIdentityInfo: Equatable {
    var name: String?
    var email: String?

    /// 是否完整（web identityMissing 口径：缺任一字段视为未配置）
    var isComplete: Bool {
        !(name ?? "").isEmpty && !(email ?? "").isEmpty
    }

    var displayText: String {
        switch (name, email) {
        case let (name?, email?): return "\(name) <\(email)>"
        case let (name?, nil): return name
        case let (nil, email?): return email
        default: return ""
        }
    }
}

/// readTextFile 分页读结果（FileTextSlice 口径：content + totalBytes）
struct FileContentPage {
    var content: String
    var totalBytes: Int
    var isTruncated: Bool
}

/// `file.readMediaPreview` 回执（shared/protocol.ts:51-56 `FileMediaPreview`）投影。
struct FileMediaPreview: Equatable {
    var path: String
    var mediaType: String
    var dataBase64: String
    var totalBytes: Int

    /// 解码后的字节（公差：忽略换行/空白；非法 base64 返回 nil 不崩）
    var data: Data? {
        let cleaned = dataBase64.filter { !$0.isWhitespace }
        return Data(base64Encoded: cleaned, options: .ignoreUnknownCharacters)
    }

    var isImage: Bool { mediaType.hasPrefix("image/") }
}

/// 设置存储协议（UserDefaults 持久化）
protocol SettingsStore: Sendable {
    func load() -> AppSettings
    func save(_ settings: AppSettings)
}
