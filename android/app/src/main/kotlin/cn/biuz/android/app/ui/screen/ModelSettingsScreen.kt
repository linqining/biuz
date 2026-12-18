package cn.biuz.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.biuz.android.app.R
import cn.biuz.android.app.ui.theme.BiuZAccent
import cn.biuz.android.app.ui.theme.BiuZBgCard
import cn.biuz.android.app.ui.theme.BiuZBorder
import cn.biuz.android.app.ui.theme.BiuZOrange
import cn.biuz.android.app.ui.theme.BiuZRadius
import cn.biuz.android.app.ui.theme.BiuZRed
import cn.biuz.android.app.ui.theme.BiuZSpacing
import cn.biuz.android.app.ui.theme.BiuZText
import cn.biuz.android.app.ui.theme.BiuZText2
import cn.biuz.android.app.ui.theme.BiuZText3
import cn.biuz.android.connection.AppSession
import kotlinx.coroutines.delay

/**
 * 模型设置（iOS ModelSettingsView SettingsView.swift:731-866 对位；D18 2026-11-25
 * Android↔iOS 一致性收敛轮）：连接态拉桌面 model-selection.getView 只读清单（H12——
 * 绑定由桌面端决定，切换入口在会话输入区模型胶囊；点按一行提示引导，3s 自动清除）；
 * 未连接如实空态（连接后同步模型清单——iOS fallbackModels 本地偏好清单 Android 不落：
 * 无本地模型偏好存储面，假清单=可点无效果死交互，AGENTS §5-13）。
 */
@Composable
fun ModelSettingsScreen(
    session: AppSession,
    onBack: () -> Unit,
) {
    val mode by session.mode.collectAsStateWithLifecycle()
    val connected = mode is AppSession.Mode.Connected
    val surface by session.storeSurface.collectAsStateWithLifecycle()

    var loading by remember { mutableStateOf(true) }
    var models by remember { mutableStateOf(listOf<String>()) }
    var activeModel by remember { mutableStateOf<String?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    // H12 点按提示（3s 自动清除；iOS modelTapHint :868-877 同款口径）
    var tapHint by remember { mutableStateOf(false) }
    val tapHintText = stringResource(R.string.model_page_tap_hint)
    LaunchedEffect(tapHint) {
        if (tapHint) {
            delay(3_000)
            tapHint = false
        }
    }

    LaunchedEffect(connected, surface.epoch) {
        if (!connected) {
            loading = false
            models = emptyList()
            activeModel = null
            loadFailed = false
            return@LaunchedEffect
        }
        loading = true
        loadFailed = false
        val info = runCatching {
            surface.conversation.modelSelectionView()
        }.getOrNull()
        if (info != null && info.models.isNotEmpty()) {
            models = info.models
            activeModel = info.activeModel
        } else {
            // null = 读面失败/未返回（store 未连接/方法缺席同语义）；空清单与失败
            // 二分如实文案（iOS providersLoaded/providerLoadFailed 二分同口径）
            models = emptyList()
            activeModel = null
            loadFailed = info == null
        }
        loading = false
    }

    SettingsPageScaffold(
        title = stringResource(R.string.settings_row_model),
        onBack = onBack,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = BiuZSpacing.lg),
        ) {
            item {
                Text(
                    text = stringResource(R.string.model_section_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = BiuZText3,
                    modifier = Modifier.padding(
                        start = BiuZSpacing.sm,
                        top = BiuZSpacing.md,
                        bottom = BiuZSpacing.sm,
                    ),
                )
            }
            when {
                loading -> {
                    item {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(BiuZSpacing.md)
                                .testTag("12-model-loading"),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = BiuZAccent,
                            )
                            Spacer(Modifier.size(BiuZSpacing.sm))
                            Text(
                                text = stringResource(R.string.model_page_loading),
                                fontSize = 12.sp,
                                color = BiuZText3,
                            )
                        }
                    }
                }
                !connected -> {
                    item {
                        Text(
                            text = stringResource(R.string.model_page_not_connected),
                            fontSize = 12.sp,
                            color = BiuZText3,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(BiuZSpacing.md)
                                .testTag("12-model-not-connected"),
                        )
                    }
                }
                models.isEmpty() -> {
                    item {
                        Text(
                            text = stringResource(
                                if (loadFailed) R.string.model_page_load_failed else R.string.model_page_empty,
                            ),
                            fontSize = 12.sp,
                            color = if (loadFailed) BiuZRed else BiuZText3,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(BiuZSpacing.md)
                                .testTag(if (loadFailed) "12-model-failed" else "12-model-empty"),
                        )
                    }
                }
                else -> {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(BiuZRadius.large)
                                .background(BiuZBgCard)
                                .border(1.dp, BiuZBorder, BiuZRadius.large),
                        ) {
                            models.forEachIndexed { index, item ->
                                // H12：连接态列表只读展示——绑定由桌面端决定；上游无远程写接口
                                val isActive = item == activeModel
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = BiuZBorder,
                                        modifier = Modifier.padding(start = BiuZSpacing.md),
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .clickable { tapHint = true }
                                        .padding(horizontal = BiuZSpacing.md)
                                        .testTag("12-model-$item"),
                                ) {
                                    Text(
                                        text = item,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (isActive) BiuZText else BiuZText2,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isActive) {
                                        Icon(
                                            imageVector = Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = BiuZAccent,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Spacer(Modifier.height(BiuZSpacing.sm))
                        // H12 状态说明行（iOS :822-826 同构：连接态声明绑定权威源）
                        Text(
                            text = stringResource(R.string.model_page_readonly_hint),
                            fontSize = 12.sp,
                            color = BiuZText3,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = BiuZSpacing.sm),
                        )
                    }
                }
            }
            if (tapHint) {
                item {
                    Text(
                        text = tapHintText,
                        fontSize = 12.sp,
                        color = BiuZOrange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = BiuZSpacing.sm)
                            .testTag("12-model-tap-hint"),
                    )
                }
            }
        }
    }
}
