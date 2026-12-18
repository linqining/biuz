package cn.biuz.android.app.ui

/**
 * 导航路由表（M2 起随连接/会话链路逐步实装；设置里程碑 +settings 族四路由）。
 * chat 路由携带 sessionId（桌面端规范 id，形如 sess_*）。
 */
object Routes {
    const val CONNECT = "connect"
    const val SCAN = "scan"
    const val LOGIN = "login"
    const val DEVICES = "devices"
    const val SHARE = "share/{code}"
    const val SESSIONS = "sessions"
    const val PENDING_APPROVALS = "pending_approvals" // R1 待批收件箱（跨会话摘要）
    const val BEHAVIOR_SETTINGS = "settings/behavior" // G41 行为设置（setting 频道五键策展面）
    const val COMMAND_CENTER = "command_center" // G38 命令中心统一搜索（三 scope + 历史）
    const val SETTINGS = "settings"
    const val CHAT = "chat/{sessionId}"
    const val LANGUAGE = "settings/language"
    const val ABOUT = "settings/about"
    const val USAGE = "settings/usage"
    // 文件页（Diff 审查根 + 目录树 + 文件预览；预览携 path/name/size 查询参数，
    // path 含斜杠经 Uri.encode 过路由。D22 起支持 source/sessionId 查询参数——
    // 会话页 ⋯「更改」直达会话变更源并显式锚定 sessionId，缺席 = 原行为）
    const val FILES = "files?source={source}&sessionId={sessionId}"
    const val FILES_TREE = "filesTree"
    const val FILES_PREVIEW = "filesPreview?path={path}&name={name}&size={size}"

    /** D22 会话页 ⋯「更改」直达：默认落会话变更源 + 显式 sessionId（iOS SessionChangesSheet 同位）。 */
    fun filesWithSession(sessionId: String): String =
        "files?source=session&sessionId=${android.net.Uri.encode(sessionId)}"

    fun chat(sessionId: String): String = "chat/${android.net.Uri.encode(sessionId)}"

    /** 能力清单（记忆 / 技能 / MCP / 插件）：{kind} ∈ memory|skills|mcp|plugins */
    const val CAPABILITY = "capability/{kind}"

    fun capability(kind: String): String = "capability/$kind"

    /** 015 外观设置 */
    const val APPEARANCE = "appearance"

    /** D18 模型设置（连接态 model-selection.getView 只读清单；H12 绑定由桌面端决定） */
    const val MODEL = "settings/model"

    /** D18 诊断与日志（connect.log 导出；R2 裁决 dev-gate 入口） */
    const val DIAGNOSTICS = "settings/diagnostics"

    /** 019 归档管理 */
    const val ARCHIVES = "archives"

    /** 028 桌面设置同步（setting.get 读 / setting.update 单键补丁写） */
    const val DESKTOP_SETTINGS = "settings/desktop"

    /** G43 自动归档（setting 频道 taskAutoArchiveEnabled/OlderThanDays 两键；iOS .autoArchive 同位） */
    const val AUTO_ARCHIVE = "settings/auto_archive"

    /** 023 自动化（定时任务 + 运行历史；zcode-agent.listAutomations 只读） */
    const val AUTOMATIONS = "settings/automations"

    /** 027 个性化（web LocalOnlyPersonalizationHint 同口径，零服务调用指引页） */
    const val PERSONALIZATION = "settings/personalization"

    /** 024 钩子（hooks.loadHooks 只读清单） */
    const val HOOKS = "settings/hooks"

    /** 026 子智能体（subagents.list 只读清单） */
    const val SUBAGENTS = "settings/subagents"

    /** 018 项目管理（project.readTree 只读清单第一波） */
    const val PROJECTS = "settings/projects"

    /** 执行输出（模型轨迹） */
    const val TASK_OUTPUT = "taskOutput/{sessionId}"

    fun taskOutput(sessionId: String): String = "taskOutput/${android.net.Uri.encode(sessionId)}"

    fun share(code: String): String = "share/" + android.net.Uri.encode(code)

    fun filesPreview(path: String, name: String, size: Long?): String =
        "filesPreview?path=${android.net.Uri.encode(path)}" +
            "&name=${android.net.Uri.encode(name)}" +
            "&size=${size ?: -1L}"
}
