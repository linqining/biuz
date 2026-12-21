package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import cn.zhupi.android.app.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.JSONValue
import kotlinx.coroutines.launch

/** G41 页内装载三态。 */
private sealed interface BehaviorPhase {
    data object Loading : BehaviorPhase
    data class Failed(val message: String) : BehaviorPhase
    data object Loaded : BehaviorPhase
}

/**
 * G41 行为设置页（web AgentBehaviorSectionContent 移动端同构，2026-11-25 与 iOS
 * BehaviorSettingsPage 同策展面）：桌面行为设置五键原生分组——读写走 setting 频道
 * （RemoteConversationStore.behaviorSettings/setBehaviorSetting；键权威【实证·上游仓
 * settingsPageHelpers.tsx:826-992】）。写直接下发（web toggle 变更即发；busy 期
 * 禁改 + 失败错误行；写永不重试防双写）。
 */
@Composable
fun BehaviorSettingsScreen(
    session: AppSession,
    onBack: () -> Unit,
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val mode by session.mode.collectAsStateWithLifecycle()
    val appSettings = cn.zhupi.android.app.ui.LocalAppSettings.current
    val store = surface.conversation
    val scope = rememberCoroutineScope()
    val connected = mode is AppSession.Mode.Connected
    // 失败文案在组合期解析：LaunchedEffect / 点击回调不是组合作用域，取不到 stringResource
    val needConnectionText = stringResource(R.string.settings_need_connection)
    val loadFailedText = stringResource(R.string.settings_load_failed)
    val context = androidx.compose.ui.platform.LocalContext.current

    var phase by remember { mutableStateOf<BehaviorPhase>(BehaviorPhase.Loading) }
    var interactionBehavior by remember { mutableStateOf("queue") }
    var askAutoResolution by remember { mutableStateOf(true) }
    var modelIoRetention by remember { mutableStateOf(false) }
    var showTodos by remember { mutableStateOf(false) }
    var showReasoning by remember { mutableStateOf(true) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }

    suspend fun applySettings(settings: Map<String, JSONValue>) {
        interactionBehavior = settings["zcodeInteractionBehavior"]?.stringValue ?: "queue"
        askAutoResolution = settings["askUserQuestionAutoResolutionEnabled"]?.boolValue ?: true
        modelIoRetention = settings["modelIoFullRetentionEnabled"]?.boolValue ?: false
        showTodos = settings["messageStreamShowTodos"]?.boolValue ?: false
        appSettings.setShowTodosInStream(showTodos)
        showReasoning = settings["messageStreamShowReasoning"]?.boolValue ?: true
        appSettings.setShowThinkingProcess(showReasoning)
        (store as? cn.zhupi.android.store.RemoteConversationStore)
            ?.setShowThinkingProcessInPlace(showReasoning)
    }

    LaunchedEffect(connected, surface.epoch) {
        if (!connected) {
            phase = BehaviorPhase.Failed(needConnectionText)
            return@LaunchedEffect
        }
        phase = BehaviorPhase.Loading
        val settings = runCatching { store.behaviorSettings() }.getOrNull()
        if (settings == null) {
            phase = BehaviorPhase.Failed(loadFailedText)
        } else {
            applySettings(settings)
            phase = BehaviorPhase.Loaded
            errorText = null
        }
    }

    fun write(key: String, value: JSONValue, onApplied: () -> Unit) {
        if (busyKey != null) return
        busyKey = key
        errorText = null
        scope.launch {
            val failure = runCatching { store.setBehaviorSetting(key, value) }
                .getOrNull().let { it as String? }
            busyKey = null
            if (failure == null) {
                onApplied()
            } else {
                errorText = context.getString(R.string.settings_write_failed_fmt, failure)
            }
        }
    }

    SettingsPageScaffold(title = stringResource(R.string.behavior_title), onBack = onBack) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ZhupiSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.lg),
        ) {
            Spacer(Modifier.height(ZhupiSpacing.sm))
            when (val current = phase) {
                is BehaviorPhase.Loading -> Text(
                    text = stringResource(R.string.settings_loading),
                    fontSize = 13.sp,
                    color = ZhupiText3,
                    modifier = Modifier
                        .padding(vertical = ZhupiSpacing.offsetLg)
                        .testTag("12-behavior-loading"),
                )
                is BehaviorPhase.Failed -> Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                    Text(
                        text = current.message,
                        fontSize = 13.sp,
                        color = ZhupiRed,
                        modifier = Modifier
                            .padding(vertical = ZhupiSpacing.lg)
                            .testTag("12-behavior-failed"),
                    )
                    Text(
                        text = stringResource(R.string.state_action_retry),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ZhupiAccent,
                        modifier = Modifier
                            .clip(ZhupiRadius.small)
                            .clickable {
                                scope.launch {
                                    phase = BehaviorPhase.Loading
                                    val settings = runCatching { store.behaviorSettings() }.getOrNull()
                                    if (settings == null) {
                                        phase = BehaviorPhase.Failed(loadFailedText)
                                    } else {
                                        applySettings(settings)
                                        phase = BehaviorPhase.Loaded
                                    }
                                }
                            }
                            .padding(ZhupiSpacing.sm)
                            .testTag("12-behavior-retry"),
                    )
                }
                BehaviorPhase.Loaded -> {
                    // 与设置主页同一设计语言：分组标题 + 纸底卡 + 48/56dp 行（原为
                    // 自绘 SectionCard + 12sp 胶囊 chips——2026-11-25 用户报「设计风格不符」）
                    SettingsGroup(title = stringResource(R.string.behavior_group_interaction)) {
                        Text(
                            text = stringResource(R.string.behavior_approval_response),
                            style = MaterialTheme.typography.labelMedium,
                            color = ZhupiText3,
                            modifier = Modifier.padding(
                                start = ZhupiSpacing.md,
                                top = ZhupiSpacing.sm,
                                bottom = ZhupiSpacing.xxs,
                            ),
                        )
                        SettingsCheckRow(
                            title = stringResource(R.string.behavior_queue),
                            selected = interactionBehavior == "queue",
                            testTagId = "12-behavior-interaction-queue",
                            onClick = {
                                write("zcodeInteractionBehavior", JSONValue.Str("queue")) {
                                    interactionBehavior = "queue"
                                }
                            },
                        )
                        HorizontalDivider(color = ZhupiBorder)
                        SettingsCheckRow(
                            title = stringResource(R.string.behavior_guide),
                            selected = interactionBehavior == "guide",
                            testTagId = "12-behavior-interaction-guide",
                            onClick = {
                                write("zcodeInteractionBehavior", JSONValue.Str("guide")) {
                                    interactionBehavior = "guide"
                                }
                            },
                        )
                        HorizontalDivider(color = ZhupiBorder)
                        SettingsToggleRow(
                            title = stringResource(R.string.behavior_ask_auto),
                            subtitle = stringResource(R.string.behavior_ask_auto_sub),
                            isOn = askAutoResolution,
                            onToggle = { newValue ->
                                write("askUserQuestionAutoResolutionEnabled", JSONValue.Bool(newValue)) {
                                    askAutoResolution = newValue
                                }
                            },
                            testTagId = "12-behavior-ask-auto",
                            enabled = busyKey == null,
                        )
                    }
                    // P-09：「显示思考过程」与「显示待办」已在设置主页统一承载并双向同步，此处不再重复罗列防多处脑裂
                    SettingsGroup(title = stringResource(R.string.behavior_group_data)) {
                        SettingsToggleRow(
                            title = stringResource(R.string.behavior_modelio),
                            subtitle = stringResource(R.string.behavior_modelio_sub),
                            isOn = modelIoRetention,
                            onToggle = { newValue ->
                                write("modelIoFullRetentionEnabled", JSONValue.Bool(newValue)) {
                                    modelIoRetention = newValue
                                }
                            },
                            testTagId = "12-behavior-modelio",
                            enabled = busyKey == null,
                        )
                    }
                    errorText?.let {
                        Text(text = it, fontSize = 12.sp, color = ZhupiRed)
                    }
                    Text(
                        text = stringResource(R.string.behavior_footer),
                        fontSize = 11.sp,
                        color = ZhupiText3,
                    )
                    Spacer(Modifier.height(ZhupiSpacing.xl))
                }
            }
        }
    }
}
