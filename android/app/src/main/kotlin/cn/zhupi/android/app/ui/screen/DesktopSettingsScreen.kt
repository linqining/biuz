package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.LocalAppSettings
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.components.ZhupiLoadingState
import cn.zhupi.android.app.ui.components.ZhupiNoticeKind
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.DesktopSettingsError
import cn.zhupi.android.connection.DesktopSettingsRow
import cn.zhupi.android.connection.loadDesktopSettings
import cn.zhupi.android.connection.updateDesktopSetting
import cn.zhupi.android.protocol.JSONValue
import kotlinx.coroutines.launch

/**
 * 屏 028 · 桌面设置同步（iOS `P2ExtrasViews.swift:2298` DesktopSettingsPage 的 Android 对位）。
 *
 * 数据面：`setting.get` 读 + `setting.update({设置名: 新值})` 单键补丁写
 * （[loadDesktopSettings]/[updateDesktopSetting]，channel=setting【实证·上游仓 channels.ts:106】）。
 * 行渲染：boolean→toggle；string/int/double→可点编辑；readonly→仅展示；
 * toggle 与编辑一律先确认弹层再下发（桌面配置写即时生效，影响所有运行中会话）；
 * 取消不落本地值（行值恒读 entries，自动回弹——iOS 同契约）。
 * 四态：未连接（引导 U-7）/ 加载中 / 列表 / 失败+重试；空/失败诚实占位不给假数据。
 *
 * §5-15 纪律（呈现期捕获传参）：确认弹层回调捕获 `pc`（呈现期值），先发命令后清
 * pendingChange；禁止回调内回读宿主状态（先清后发 = 永不发出）。
 */
@Composable
fun DesktopSettingsScreen(
    session: AppSession,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val effectiveDeveloperMode = LocalAppSettings.current.effectiveDeveloperMode
    var loading by remember { mutableStateOf(true) }
    var rows by remember { mutableStateOf<List<DesktopSettingsRow>>(emptyList()) }
    var notConnected by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeIsError by remember { mutableStateOf(false) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<DesktopSettingsRow?>(null) }
    var editText by remember { mutableStateOf("") }
    var pendingChange by remember { mutableStateOf<PendingChange?>(null) }

    suspend fun load() {
        loading = true
        failure = null
        notConnected = false
        try {
            val fetched = session.loadDesktopSettings()
            rows = filterVisibleDesktopSettings(
                fetched = fetched,
                developerMode = effectiveDeveloperMode,
            )
        } catch (e: DesktopSettingsError.NotConnected) {
            notConnected = true
            rows = emptyList()
        } catch (e: DesktopSettingsError.Failed) {
            failure = e.message
        } catch (e: Throwable) {
            failure = e.message ?: e::class.simpleName ?: ""
        } finally {
            loading = false
        }
    }

    val mode by session.mode.collectAsStateWithLifecycle()
    val connected = mode is AppSession.Mode.Connected
    LaunchedEffect(connected, effectiveDeveloperMode) {
        if (connected) {
            load()
        } else {
            notConnected = true
            rows = emptyList()
            loading = false
        }
    }

    // 键 → 中文名（一次性解析；对话框/提示/行标题统一用它——键名只留 testTag 供排障）。
    // mapValues 是 inline，可在其 lambda 里取 stringResource。
    val keyDisplayNames = keyNameRes.mapValues { (_, res) -> stringResource(res) }
    val updatedTemplate = stringResource(R.string.desktop_notice_updated)
    fun dispatch(change: PendingChange) {
        if (busyKey != null) return
        busyKey = change.key
        notice = null
        scope.launch {
            val error = session.updateDesktopSetting(change.key, change.newValue)
            busyKey = null
            if (error == null) {
                notice = updatedTemplate.format(keyDisplayNames[change.key] ?: change.key)
                noticeIsError = false
                load()
            } else {
                // 失败：行值回弹（本地未改，读自 entries）+ 错误提示常驻上屏
                notice = error
                noticeIsError = true
            }
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.desktop_settings_title),
        onBack = onBack,
    ) {
        HorizontalDivider(color = ZhupiBorder)

        when {
            notConnected -> ZhupiEmptyState(
                title = stringResource(R.string.desktop_not_connected),
                hint = stringResource(R.string.desktop_not_connected_hint),
                modifier = Modifier.testTag("12-desktop-not-connected"),
            )

            loading && rows.isEmpty() -> ZhupiLoadingState(
                text = stringResource(R.string.desktop_loading),
                tag = "12-desktop-loading",
            )

            failure != null -> Column(
                modifier = Modifier.fillMaxWidth().padding(ZhupiSpacing.md),
                verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
            ) {
                ZhupiInlineNotice(
                    message = stringResource(R.string.desktop_load_failed) + " · " + failure,
                    onRetry = { scope.launch { load() } },
                    tag = "12-desktop-load-error",
                )
            }

            rows.isEmpty() -> ZhupiEmptyState(
                title = stringResource(R.string.desktop_empty),
                hint = failure ?: stringResource(R.string.desktop_empty_hint),
                modifier = Modifier.testTag("12-desktop-empty"),
            )

            else -> Column(modifier = Modifier.fillMaxSize()) {
                if (notice != null) {
                    ZhupiInlineNotice(
                        message = notice.orEmpty(),
                        kind = if (noticeIsError) ZhupiNoticeKind.Error else ZhupiNoticeKind.Info,
                        modifier = Modifier.padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                        tag = "12-desktop-notice",
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = ZhupiSpacing.md, end = ZhupiSpacing.md,
                        top = ZhupiSpacing.sm, bottom = ZhupiSpacing.xl,
                    ),
                ) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ZhupiRadius.medium)
                                .background(ZhupiBgCard)
                                .border(1.dp, ZhupiBorder, ZhupiRadius.medium),
                        ) {
                            rows.forEachIndexed { index, entry ->
                                SettingRowView(
                                    entry = entry,
                                    busy = busyKey == entry.key,
                                    onToggle = { newValue ->
                                        // U-12：可逆布尔开关直改直生效 + 行内提示，无需二次确认弹窗
                                        dispatch(PendingChange(entry.key, JSONValue.Bool(newValue)))
                                    },
                                    onEdit = {
                                        editText = editSeed(entry.value)
                                        editing = entry
                                    },
                                )
                                if (index != rows.lastIndex) {
                                    HorizontalDivider(color = ZhupiBorder)
                                }
                            }
                        }
                        Spacer(Modifier.height(ZhupiSpacing.xs))
                        Text(
                            text = stringResource(R.string.desktop_footer),
                            fontSize = 11.sp,
                            color = ZhupiText3,
                            modifier = Modifier.padding(horizontal = ZhupiSpacing.xs).testTag("12-desktop-footer"),
                        )
                    }
                }
            }
        }
    }

    // 编辑弹层：枚举型设置呈现离散选项（避免手敲被桌面 zod 拒收）；其余标量 string/number 走文本框
    editing?.let { entry ->
        // 资源键在 Composable 作用域解析成显示标签（enum 校验错误文案模板同理先解析，
        // 提交回调内不可调 stringResource）
        val invalidIntTemplate = stringResource(R.string.desktop_invalid_int_fmt)
        val invalidDoubleTemplate = stringResource(R.string.desktop_invalid_double_fmt)
        val invalidParseText = stringResource(R.string.desktop_invalid_parse)
        val enumOptions = desktopSettingEnumChoices(entry.key)?.map { (choiceValue, labelRes) ->
            choiceValue to stringResource(labelRes)
        }
        if (enumOptions != null) {
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(stringResource(R.string.desktop_edit_title, keyDisplayNames[entry.key] ?: entry.key)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
                        enumOptions.forEach { (choiceValue, choiceLabel) ->
                            val isSelected = choiceValue == entry.value
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ZhupiRadius.small)
                                    .clickable {
                                        editing = null
                                        if (choiceValue != entry.value) {
                                            // U-12：可逆枚举单步选中即生效，废除双层弹窗
                                            dispatch(PendingChange(entry.key, choiceValue))
                                        }
                                    }
                                    .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.sm)
                                    .testTag("12-desktop-enum-${entry.key}-$choiceLabel"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = choiceLabel,
                                    fontSize = 14.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) ZhupiAccent else ZhupiText,
                                    modifier = Modifier.weight(1f),
                                )
                                if (isSelected) {
                                    Text(text = "✓", fontSize = 13.sp, color = ZhupiAccent)
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { editing = null }) {
                        Text(stringResource(R.string.desktop_act_cancel))
                    }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(stringResource(R.string.desktop_edit_title, keyDisplayNames[entry.key] ?: entry.key)) },
                text = {
                    Column {
                        Text(
                            text = stringResource(
                                R.string.desktop_edit_message,
                                keyDisplayNames[entry.key] ?: entry.key,
                                displayValueText(entry.value),
                            ),
                            fontSize = 12.sp,
                            color = ZhupiText2,
                        )
                        Spacer(Modifier.height(ZhupiSpacing.sm))
                        OutlinedTextField(
                            value = editText,
                            onValueChange = { editText = it },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (entry.value is JSONValue.Str) {
                                    KeyboardType.Text
                                } else {
                                    KeyboardType.Decimal
                                },
                            ),
                            modifier = Modifier.fillMaxWidth().testTag("12-desktop-field-value"),
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val trimmed = editText.trim()
                            editing = null
                            // 空输入不提交不上屏错误（iOS 同口径：guard !text.isEmpty）
                            if (trimmed.isEmpty()) return@TextButton
                            val commit = commitEdit(entry, trimmed)
                            if (commit != null) {
                                pendingChange = commit
                            } else {
                                notice = commitInvalidMessage(
                                    keyDisplayNames[entry.key] ?: entry.key,
                                    entry,
                                    trimmed,
                                    invalidIntTemplate,
                                    invalidDoubleTemplate,
                                    invalidParseText,
                                )
                                noticeIsError = true
                            }
                        },
                        modifier = Modifier.testTag("12-desktop-act-save"),
                    ) { Text(stringResource(R.string.desktop_act_update)) }
                },
                dismissButton = {
                    TextButton(onClick = { editing = null }) {
                        Text(stringResource(R.string.desktop_act_cancel))
                    }
                },
            )
        }
    }

    // 修改确认弹层（硬要求：桌面配置写即时生效）。呈现期捕获 pc，先发后清（§5-15）。
    pendingChange?.let { pc ->
        AlertDialog(
            onDismissRequest = { pendingChange = null },
            title = { Text(stringResource(R.string.desktop_confirm_title, keyDisplayNames[pc.key] ?: pc.key)) },
            text = { Text(stringResource(R.string.desktop_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingChange = null
                        dispatch(pc)
                    },
                    modifier = Modifier.testTag("12-desktop-confirm-update"),
                ) { Text(stringResource(R.string.desktop_act_update)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingChange = null }) {
                    Text(stringResource(R.string.desktop_act_cancel))
                }
            },
        )
    }
}

/** 待确认的修改（确认弹层呈现中；null = 无）。 */
private data class PendingChange(val key: String, val newValue: JSONValue)

/**
 * 设置键 → 中文名映射资源（iOS DesktopSettingsPage.keyNames 同表同序，
 * 【实证·上游仓 packages/ui/src/i18n/locales/zh-CN.ts +
 * validationAppSettings.ts:533+ appSettingsObjectSchema】）。
 *
 * **白名单制**：上游 `setting.get` 回整份 `AppSettings`，含大量 renderer 内部状态
 * （recentProjects / lastWorkspaceSession / sourceServers / connectionProfiles /
 * *MigrationInitialized / *Version / *UpdatedAt）。这些既不是可调设置也没有中文名，
 * 原样上屏就是一列英文 camelCase 键（2026-11-25 用户报「桌面设置还有些英文没有对应的
 * 中文」）。只有本表收录的键才渲染；未知键（含桌面后续新增项）不展示，收录后再开。
 */
/**
 * P-09：桌面设置白名单瘦身与开发者门控。
 *
 * 已移除纯桌面端 Electron 窗口/托盘/内嵌终端/内嵌浏览器/本地证书类键
 * （如 `closeToTrayOnWindows`、`desktopZoomLevel`、`desktopChromiumHardwareAccelerationEnabled`、
 * `terminalFontFamily`、`httpProxyCaCertPath` 等），并去重已在设置主页/自动归档页独立承载的
 * `messageStreamShowReasoning`、`messageStreamShowTodos`、`taskAutoArchive*`，
 * 仅保留移动端远程控制有意义的 Agent 行为与宿主运行设置。
 * 运维/代理类键（[devOnlyDesktopKeys]）仅在 `developerMode = true` 时展示。
 */
internal val devOnlyDesktopKeys: Set<String> = setOf(
    "httpProxy",
    "httpProxyNoProxy",
    "dataBaseDir",
)

internal val desktopOnlyPrunedKeys: Set<String> = setOf(
    "closeToTrayOnWindows",
    "desktopZoomLevel",
    "desktopChromiumHardwareAccelerationEnabled",
    "terminalFontFamily",
    "terminalInheritSystemProfile",
    "integratedTerminalShell",
    "httpProxyCaCertPath",
    "embeddedBrowserAllowInsecureCertificates",
    "embeddedBrowserViewportPreference",
    "fileTreeHtmlClickOpensBrowser",
    "computerUseComposerEntryHidden",
    "receivePreviewUpdates",
    "autoDownloadAndInstallUpdates",
)

internal val keyNameRes: Map<String, Int> = mapOf(
    // 通用与防休眠
    "locale" to R.string.desktop_key_locale,
    "localePreference" to R.string.desktop_key_localePreference,
    "keepAwakeWhileRunning" to R.string.desktop_key_keepAwakeWhileRunning,
    // Agent 远程行为（去重思考过程/待办/自动归档）
    "zcodeInteractionBehavior" to R.string.desktop_key_zcodeInteractionBehavior,
    "askUserQuestionAutoResolutionEnabled" to R.string.desktop_key_askUserQuestionAutoResolutionEnabled,
    "pluginAutoRecommendationEnabled" to R.string.desktop_key_pluginAutoRecommendationEnabled,
    "modelIoFullRetentionEnabled" to R.string.desktop_key_modelIoFullRetentionEnabled,
    "nativeSearchEnhancementsEnabled" to R.string.desktop_key_nativeSearchEnhancementsEnabled,
    "toolSearchMode" to R.string.desktop_key_toolSearchMode,
    "agentAlwaysBackgroundEnabled" to R.string.desktop_key_agentAlwaysBackgroundEnabled,
    "totalTokensReminderEnabled" to R.string.desktop_key_totalTokensReminderEnabled,
    "replyLanguage" to R.string.desktop_key_replyLanguage,
    "memoryEnabled" to R.string.desktop_key_memoryEnabled,
    "proactiveSuggestionsEnabled" to R.string.desktop_key_proactiveSuggestionsEnabled,
    "dynamicWorkflowMode" to R.string.desktop_key_dynamicWorkflowMode,
    // 套餐区域
    "providerFamilyDomain" to R.string.desktop_key_providerFamilyDomain,
    "providerFamilyConnectionSelections" to R.string.desktop_key_providerFamilyConnectionSelections,
    // 开发者/运维向（仅 effectiveDeveloperMode 开启时展示）
    "httpProxy" to R.string.desktop_key_httpProxy,
    "httpProxyNoProxy" to R.string.desktop_key_httpProxyNoProxy,
    "dataBaseDir" to R.string.desktop_key_dataBaseDir,
)

internal fun filterVisibleDesktopSettings(
    fetched: List<DesktopSettingsRow>,
    developerMode: Boolean,
): List<DesktopSettingsRow> {
    val order = keyNameRes.keys.withIndex().associate { (i, k) -> k to i }
    val hasLocalePreference = fetched.any { it.key == "localePreference" }
    return fetched
        .filter { row ->
            row.key in keyNameRes &&
                row.key !in desktopOnlyPrunedKeys &&
                !(row.key == "locale" && hasLocalePreference) &&
                (developerMode || row.key !in devOnlyDesktopKeys)
        }
        .sortedWith(compareBy({ order[it.key] ?: Int.MAX_VALUE }, { it.key }))
}

/**
 * 已知枚举型桌面设置候选值【实证·上游仓 validationAppSettings.ts + protocol.ts +
 * app-runtime-preferences.ts + dynamic-workflow-feature.ts + settingsPageHelpers.tsx】。
 * 标签返回 @StringRes（UI 走查本地化：显示在 Composable 作用域 stringResource 解析；
 * 语言自身名（endonym）两表同词不翻译）。
 */
internal fun desktopSettingEnumChoices(key: String): List<Pair<JSONValue, Int>>? {
    val locales = listOf(
        "zh-CN" to R.string.desktop_lang_zh_cn,
        "en-US" to R.string.desktop_lang_en_us,
        "ja-JP" to R.string.desktop_lang_ja_jp,
        "ko-KR" to R.string.desktop_lang_ko_kr,
        "es-ES" to R.string.desktop_lang_es_es,
        "pt-BR" to R.string.desktop_lang_pt_br,
        "ru-RU" to R.string.desktop_lang_ru_ru,
        "id-ID" to R.string.desktop_lang_id_id,
        "hi-IN" to R.string.desktop_lang_hi_in,
        "tr-TR" to R.string.desktop_lang_tr_tr,
    )
    return when (key) {
        "zcodeInteractionBehavior" -> listOf(
            JSONValue.Str("queue") to R.string.desktop_value_queue,
            JSONValue.Str("guide") to R.string.desktop_value_guide,
        )
        "toolSearchMode" -> listOf(
            JSONValue.Str("auto") to R.string.desktop_value_auto,
            JSONValue.Str("local") to R.string.desktop_value_local,
            JSONValue.Str("off") to R.string.desktop_value_off_choice,
        )
        "dynamicWorkflowMode" -> listOf(
            JSONValue.Str("") to R.string.desktop_value_follow_default,
            JSONValue.Str("disabled") to R.string.desktop_value_off_choice,
            JSONValue.Str("onDemand") to R.string.desktop_value_on_demand,
            JSONValue.Str("alwaysOn") to R.string.desktop_value_always_on,
        )
        "providerFamilyDomain" -> listOf(
            JSONValue.Str("") to R.string.desktop_value_auto,
            JSONValue.Str("zai") to R.string.desktop_value_zai,
            JSONValue.Str("bigmodel") to R.string.desktop_value_bigmodel,
        )
        "locale" -> locales.map { (code, label) -> JSONValue.Str(code) to label }
        "localePreference" -> listOf(JSONValue.Str("system") to R.string.desktop_value_system) +
            locales.map { (code, label) -> JSONValue.Str(code) to label }
        "taskAutoArchiveOlderThanDays" ->
            listOf(3, 7, 14, 30).map { d -> JSONValue.Int(d) to R.string.desktop_value_days_fmt }
        else -> null
    }
}

/** 行渲染（boolean→toggle；string/number→可点编辑；readonly→无箭头）。 */
@Composable
private fun SettingRowView(
    entry: DesktopSettingsRow,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
) {
    val mapped = keyNameRes[entry.key]
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ZhupiSpacing.md)
            .heightIn(min = 48.dp)
            .testTag("12-desktop-setting-row-${entry.key}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            // 只显示中文名：原始键名副行已撤（2026-11-25 用户报英文残留）。
            // 键名仍留在 testTag（12-desktop-setting-row-<key>）供排障与 E2E 定位。
            Text(
                text = mapped?.let { stringResource(it) } ?: entry.key,
                fontSize = 15.sp,
                color = ZhupiText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp).testTag("12-desktop-busy-${entry.key}"),
                strokeWidth = 2.dp,
                color = ZhupiAccent,
            )
        } else {
            TrailingView(entry = entry, onToggle = onToggle, onEdit = onEdit)
        }
    }
}

@Composable
private fun TrailingView(
    entry: DesktopSettingsRow,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
) {
    when (val value = entry.value) {
        is JSONValue.Bool ->
            // 开关不即时下发：触发确认弹层后再改（取消自动回弹：值恒读 entries）
            Switch(
                checked = value.value,
                onCheckedChange = { newValue ->
                    if (newValue != value.value) onToggle(newValue)
                },
                colors = SwitchDefaults.colors(checkedTrackColor = ZhupiAccent),
                modifier = Modifier.testTag("12-desktop-toggle-${entry.key}"),
            )
        else -> if (entry.readonly) {
            Text(
                text = displayValueText(value),
                fontSize = 11.sp,
                color = ZhupiText3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .clickable { onEdit() }
                    .padding(horizontal = ZhupiSpacing.tiny, vertical = ZhupiSpacing.sm)
                    .testTag("12-desktop-edit-${entry.key}"),
            ) {
                Text(
                    text = displayValueText(value),
                    fontSize = 11.sp,
                    color = ZhupiText2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                androidx.compose.material3.Icon(
                    imageVector = androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.padding(start = ZhupiSpacing.xxs).size(16.dp),
                )
            }
        }
    }
}

/** 显示值（bool→开/关；string 枚举中文化；未命中回退原值——词表之外内部态如实显示）。 */
@Composable
private fun displayValueText(value: JSONValue): String = when (value) {
    is JSONValue.Bool -> stringResource(if (value.value) R.string.desktop_value_on else R.string.desktop_value_off)
    is JSONValue.Int -> value.value.toString()
    is JSONValue.Double -> value.value.toString()
    is JSONValue.Str ->
        if (value.value.isEmpty()) stringResource(R.string.desktop_value_empty)
        else localizedEnumText(value.value)
    else -> "-"
}

/**
 * 常见枚举档位中文化（未命中回退原词，不猜测——真实的自由文本如字体名/语言名/路径
 * 保持原样）。档位值来源【实证·上游仓】：zcodeInteractionBehavior queue/guide
 * （validationAppSettings.ts:52）；toolSearchMode 三档（settings.toolSearch.*）；
 * dynamicWorkflowMode disabled/onDemand/alwaysOn（dynamic-workflow-feature.ts:9）。
 */
@Composable
private fun localizedEnumText(s: String): String = when (s) {
    "zh-CN" -> stringResource(R.string.desktop_value_zh_cn)
    "en-US" -> "English"
    "system" -> stringResource(R.string.desktop_value_system)
    "queue" -> stringResource(R.string.desktop_value_queue)
    "guide" -> stringResource(R.string.desktop_value_guide)
    "zai" -> stringResource(R.string.desktop_value_zai)
    "bigmodel" -> stringResource(R.string.desktop_value_bigmodel)
    "auto" -> stringResource(R.string.desktop_value_auto)
    "local" -> stringResource(R.string.desktop_value_local)
    "off" -> stringResource(R.string.desktop_value_off_choice)
    "disabled" -> stringResource(R.string.desktop_value_off_choice)
    "onDemand" -> stringResource(R.string.desktop_value_on_demand)
    "alwaysOn" -> stringResource(R.string.desktop_value_always_on)
    "shell" -> stringResource(R.string.desktop_value_shell)
    "cmd" -> "CMD"
    "git-bash" -> "Git Bash"
    "powershell", "pwsh" -> "PowerShell"
    else -> s
}

/** 编辑弹层初值（bool/复合形态不进编辑弹层，走 toggle 或只读展示）。 */
private fun editSeed(value: JSONValue): String = when (value) {
    is JSONValue.Int -> value.value.toString()
    is JSONValue.Double -> value.value.toString()
    is JSONValue.Str -> value.value
    else -> ""
}

/**
 * 编辑提交（纯函数）：按原值形态规整——int/double 校验可解析（不可解析返回 null，
 * 由调用方上屏错误），其余按字符串下发。调用方先 gate 空输入。
 */
private fun commitEdit(entry: DesktopSettingsRow, text: String): PendingChange? = when (val v = entry.value) {
    is JSONValue.Int -> text.toIntOrNull()?.let { PendingChange(entry.key, JSONValue.Int(it)) }
    is JSONValue.Double -> text.toDoubleOrNull()?.let { PendingChange(entry.key, JSONValue.Double(it)) }
    is JSONValue.Str -> PendingChange(entry.key, JSONValue.Str(text))
    else -> null // 复合形态不进编辑链（防御；入口已 gate）
}

/** int/double 校验失败的错误文案（commitEdit 返回 null 且非空输入时；名字传显示名）。
 *  模板由调用方在 Composable 作用域 stringResource 解析后传入（本地化，UI 走查轮）。 */
private fun commitInvalidMessage(
    displayName: String,
    entry: DesktopSettingsRow,
    text: String,
    intTemplate: String,
    doubleTemplate: String,
    parseFailText: String,
): String = when (entry.value) {
    is JSONValue.Int -> String.format(java.util.Locale.ROOT, intTemplate, displayName, text)
    is JSONValue.Double -> String.format(java.util.Locale.ROOT, doubleTemplate, displayName, text)
    else -> parseFailText
}
