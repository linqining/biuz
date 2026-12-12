package cn.biuz.android.app.ui.screen

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.biuz.android.app.R
import cn.biuz.android.app.settings.AppAppearance
import cn.biuz.android.app.settings.AppSettingsStore
import cn.biuz.android.app.ui.theme.BiuZBg
import cn.biuz.android.app.ui.theme.BiuZBorder
import cn.biuz.android.app.ui.theme.BiuZRadius
import cn.biuz.android.app.ui.theme.BiuZSpacing
import cn.biuz.android.app.ui.theme.BiuZSeal
import cn.biuz.android.app.ui.theme.BiuZText
import cn.biuz.android.app.ui.theme.BiuZText2
import cn.biuz.android.app.ui.theme.BiuZText3
import cn.biuz.android.app.ui.theme.BiuZBgCard
import cn.biuz.android.app.ui.theme.BiuZBgInput
import cn.biuz.android.app.ui.theme.UiFontScale

/**
 * 外观设置（`/remote/v4#settings/appearance`）—— iOS `AppearanceSettingsView`
 * （SettingsView.swift:939-980）同构：三档 `跟随系统 / 朱批 · 浅色 / 朱批 · 深色` + 勾选 + 说明。
 * 选择即时生效（主题重组换肤）并持久化（`settings.appearance`）。
 */
@Composable
fun AppearanceScreen(
    settings: AppSettingsStore,
    onBack: () -> Unit,
) {
    val current by settings.appearance.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var fontScalePx by remember { mutableIntStateOf(UiFontScale.px) }
    val previewPrefs = remember { context.getSharedPreferences("zcode.code.preview.v1", Context.MODE_PRIVATE) }
    var codeFontPx by remember { mutableIntStateOf(previewPrefs.getInt("fontSizePx", UiFontScale.DEFAULT_PX).coerceIn(12, 20)) }
    var showLineNumbers by remember { mutableStateOf(previewPrefs.getBoolean("showLineNumbers", true)) }
    var wrapLongLines by remember { mutableStateOf(previewPrefs.getBoolean("wrapLongLines", false)) }

    @Composable
    fun label(appearance: AppAppearance): String = when (appearance) {
        AppAppearance.SYSTEM -> stringResource(R.string.appearance_system)
        AppAppearance.LIGHT -> "朱批 · 浅色"
        AppAppearance.DARK -> "朱批 · 深色"
    }

    Column(modifier = Modifier.fillMaxSize().background(BiuZBg).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = BiuZSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "‹",
                fontSize = 26.sp,
                color = BiuZText,
                modifier = Modifier
                    .clip(BiuZRadius.small)
                    .clickable { onBack() }
                    .padding(horizontal = BiuZSpacing.md),
            )
            Text(
                text = stringResource(R.string.appearance_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = BiuZText,
            )
        }
        androidx.compose.material3.HorizontalDivider(color = BiuZBorder)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = BiuZSpacing.md),
        ) {
            AppAppearance.entries.forEach { appearance ->
                val selected = appearance == current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(BiuZRadius.small)
                        .clickable { settings.setAppearance(appearance) }
                        .padding(horizontal = BiuZSpacing.sm, vertical = BiuZSpacing.lg)
                        .testTag("13-appearance-${appearance.stored}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label(appearance),
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        color = BiuZText,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        // 选中勾统一取朱磦（SettingsUi 的选择行同款）；原为墨色——
                        // 同一套「设置态选中」在设置页是朱磦、在外观页是墨，两套语义
                        Text(text = "✓", fontSize = 14.sp, color = BiuZSeal)
                    }
                }
                androidx.compose.material3.HorizontalDivider(color = BiuZBorder)
            }
            Text(
                text = stringResource(R.string.appearance_hint),
                fontSize = 12.sp,
                color = BiuZText3,
                modifier = Modifier.padding(top = BiuZSpacing.sm),
            )

            Spacer(Modifier.height(BiuZSpacing.xl))
            androidx.compose.material3.HorizontalDivider(color = BiuZBorder)
            Spacer(Modifier.height(BiuZSpacing.md))
            Text(
                text = "界面字号 ($fontScalePx px)",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = BiuZText,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = BiuZSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(BiuZSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(12, 13, 14, 16, 18, 20).forEach { candidate ->
                    val picked = fontScalePx == candidate
                    Text(
                        text = "$candidate",
                        fontSize = 13.sp,
                        fontWeight = if (picked) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (picked) BiuZSeal else BiuZText2,
                        modifier = Modifier
                            .clip(BiuZRadius.small)
                            .background(if (picked) BiuZBgCard else BiuZBgInput)
                            .clickable {
                                fontScalePx = candidate
                                UiFontScale.px = candidate
                            }
                            .padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.xs)
                            .testTag("13-font-scale-$candidate"),
                    )
                }
            }

            Spacer(Modifier.height(BiuZSpacing.md))
            androidx.compose.material3.HorizontalDivider(color = BiuZBorder)
            Spacer(Modifier.height(BiuZSpacing.md))
            Text(
                text = "代码预览偏好",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = BiuZText,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = BiuZSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(BiuZSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "代码字号", fontSize = 14.sp, color = BiuZText, modifier = Modifier.weight(1f))
                listOf(12, 14, 16, 18).forEach { candidate ->
                    val picked = codeFontPx == candidate
                    Text(
                        text = "$candidate",
                        fontSize = 12.sp,
                        color = if (picked) BiuZSeal else BiuZText2,
                        modifier = Modifier
                            .clip(BiuZRadius.small)
                            .background(if (picked) BiuZBgCard else BiuZBgInput)
                            .clickable {
                                codeFontPx = candidate
                                previewPrefs.edit().putInt("fontSizePx", candidate).apply()
                            }
                            .padding(horizontal = BiuZSpacing.sm, vertical = BiuZSpacing.xs),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = BiuZSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "显示行号", fontSize = 14.sp, color = BiuZText, modifier = Modifier.weight(1f))
                Switch(
                    checked = showLineNumbers,
                    onCheckedChange = { checked ->
                        showLineNumbers = checked
                        previewPrefs.edit().putBoolean("showLineNumbers", checked).apply()
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = BiuZSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "长行自动换行", fontSize = 14.sp, color = BiuZText, modifier = Modifier.weight(1f))
                Switch(
                    checked = wrapLongLines,
                    onCheckedChange = { checked ->
                        wrapLongLines = checked
                        previewPrefs.edit().putBoolean("wrapLongLines", checked).apply()
                    },
                )
            }
            Spacer(Modifier.height(BiuZSpacing.xl))
        }
    }
}
