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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import cn.zhupi.android.app.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.AutoArchiveSettings
import kotlinx.coroutines.launch

/**
 * G43 自动归档设置页（iOS `AutoArchiveSettingsPage` 同构，2026-11-25 从归档列表页
 * 内联块迁出为独立设置子页）。
 *
 * 为什么迁出：原实现是嵌在归档列表搜索框下方的自绘卡（13sp 标题 + 12sp 胶囊 chips），
 * 与设置族「分组标题 + 纸底卡 + 48/56dp 行」的语言不一致（2026-11-25 用户报
 * 「自动归档…页面设计风格不符」）。归档页只留列表本体，设置项回设置页分组。
 *
 * 数据面：`autoArchiveSettings()` / `setAutoArchiveSetting(enabled, olderThanDays)`
 * （setting 频道两键，见 RemoteConversationStore）；写直接下发不确认（web toggle
 * 变更即发），busy 期禁改 + 失败原文上屏，写永不重试防双写。
 * 键与档位【实证·上游仓 validationAppSettings.ts:555-557 +
 * TASK_AUTO_ARCHIVE_DAY_OPTIONS=[3,7,14,30] settingsPageHelpers.ts:69】。
 */
@Composable
fun AutoArchiveSettingsScreen(
    session: AppSession,
    onBack: () -> Unit,
) {
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val mode by session.mode.collectAsStateWithLifecycle()
    val store = surface.conversation
    val scope = rememberCoroutineScope()
    val connected = mode is AppSession.Mode.Connected
    // 失败文案在组合期解析（load/write 是非组合作用域的挂起函数）
    val needConnectionText = stringResource(R.string.settings_need_connection)
    val loadFailedText = stringResource(R.string.settings_load_failed)
    val context = androidx.compose.ui.platform.LocalContext.current

    var loading by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf<AutoArchiveSettings?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    suspend fun load() {
        loading = true
        errorText = null
        settings = runCatching { store.autoArchiveSettings() }.getOrNull()
        if (settings == null) {
            errorText = if (connected) loadFailedText else needConnectionText
        }
        loading = false
    }

    LaunchedEffect(connected) { load() }

    fun write(enabled: Boolean?, days: Int?) {
        if (busy) return
        busy = true
        errorText = null
        scope.launch {
            val failure = store.setAutoArchiveSetting(enabled = enabled, olderThanDays = days)
            busy = false
            if (failure != null) {
                errorText = context.getString(R.string.settings_write_failed_fmt, failure)
            } else {
                settings = settings?.copy(
                    enabled = enabled ?: settings?.enabled ?: false,
                    olderThanDays = days ?: settings?.olderThanDays ?: 30,
                ) ?: AutoArchiveSettings(enabled = enabled == true, olderThanDays = days ?: 30)
            }
        }
    }

    SettingsPageScaffold(title = stringResource(R.string.autoarchive_title), onBack = onBack) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ZhupiSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.lg),
        ) {
            Spacer(Modifier.height(ZhupiSpacing.sm))
            when {
                loading && settings == null -> Text(
                    text = stringResource(R.string.settings_loading),
                    fontSize = 13.sp,
                    color = ZhupiText3,
                    modifier = Modifier
                        .padding(vertical = ZhupiSpacing.offsetLg)
                        .testTag("12-auto-archive-loading"),
                )

                settings == null -> Column(verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm)) {
                    Text(
                        text = errorText ?: stringResource(R.string.settings_load_failed_short),
                        fontSize = 13.sp,
                        color = ZhupiRed,
                        modifier = Modifier
                            .padding(vertical = ZhupiSpacing.lg)
                            .testTag("12-auto-archive-failed"),
                    )
                    Text(
                        text = stringResource(R.string.state_action_retry),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { scope.launch { load() } }
                            .padding(ZhupiSpacing.sm)
                            .testTag("12-auto-archive-retry"),
                    )
                }

                else -> {
                    val current = settings
                    SettingsGroup(title = stringResource(R.string.settings_row_auto_archive)) {
                        SettingsToggleRow(
                            title = stringResource(R.string.autoarchive_switch_title),
                            subtitle = stringResource(R.string.autoarchive_switch_sub),
                            isOn = current?.enabled == true,
                            onToggle = { newValue -> write(enabled = newValue, days = null) },
                            testTagId = "12-auto-archive-switch",
                            enabled = !busy,
                        )
                        // 上游 settingsPageHelpers.tsx:74-75：保留时长在开关关闭态也保持可见可调，
                        // 允许用户先选好天数再开启自动归档，防止刚开启即按默认天数误归档旧任务。
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            text = stringResource(R.string.autoarchive_retention),
                            style = MaterialTheme.typography.labelMedium,
                            color = ZhupiText3,
                            modifier = Modifier.padding(
                                start = ZhupiSpacing.md,
                                top = ZhupiSpacing.sm,
                                bottom = ZhupiSpacing.xxs,
                            ),
                        )
                        listOf(3, 7, 14, 30).forEachIndexed { index, days ->
                            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SettingsCheckRow(
                                title = stringResource(R.string.autoarchive_days_fmt, days),
                                selected = current?.olderThanDays == days,
                                testTagId = "12-auto-archive-day-$days",
                                onClick = { write(enabled = null, days = days) },
                            )
                        }
                    }
                    errorText?.let {
                        Text(text = it, fontSize = 12.sp, color = ZhupiRed)
                    }
                    Text(
                        text = stringResource(R.string.autoarchive_footer),
                        fontSize = 11.sp,
                        color = ZhupiText3,
                    )
                    Spacer(Modifier.height(ZhupiSpacing.xl))
                }
            }
        }
    }
}
