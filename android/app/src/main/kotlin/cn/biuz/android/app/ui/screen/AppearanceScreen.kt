package cn.biuz.android.app.ui.screen

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import cn.biuz.android.app.ui.components.BiuzSegmentedPicker
import cn.biuz.android.app.ui.theme.BiuZAccent
import cn.biuz.android.app.ui.theme.BiuZBg
import cn.biuz.android.app.ui.theme.BiuZBgCard
import cn.biuz.android.app.ui.theme.BiuZBgInput
import cn.biuz.android.app.ui.theme.BiuZBorder
import cn.biuz.android.app.ui.theme.BiuZOnAccent
import cn.biuz.android.app.ui.theme.BiuZRadius
import cn.biuz.android.app.ui.theme.BiuZSpacing
import cn.biuz.android.app.ui.theme.BiuZText
import cn.biuz.android.app.ui.theme.BiuZText2
import cn.biuz.android.app.ui.theme.BiuZText3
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
    var fontScalePx by remember { mutableIntStateOf(UiFontScale.px) }
    val preview = cn.biuz.android.app.ui.theme.CodePreviewScale.current
    val codeFontPx = preview.fontSizePx
    val showLineNumbers = preview.showLineNumbers
    val wrapLongLines = preview.wrapLongLines

    @Composable
    fun label(appearance: AppAppearance): String = when (appearance) {
        AppAppearance.SYSTEM -> stringResource(R.string.appearance_system)
        AppAppearance.LIGHT -> stringResource(R.string.settings_appearance_light)
        AppAppearance.DARK -> stringResource(R.string.settings_appearance_dark)
    }

    SettingsPageScaffold(
        title = stringResource(R.string.appearance_title),
        onBack = onBack,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = BiuZSpacing.lg),
        ) {
            Spacer(Modifier.height(BiuZSpacing.md))
            SettingsGroup(title = stringResource(R.string.appearance_title)) {
                Column(modifier = Modifier.padding(BiuZSpacing.md)) {
                    BiuzSegmentedPicker(
                        options = AppAppearance.entries.map { it to label(it) },
                        selected = current,
                        onSelect = { settings.setAppearance(it) },
                        tagForOption = { _, a -> "13-appearance-${a.stored}" },
                    )
                    Spacer(Modifier.height(BiuZSpacing.sm))
                    Text(
                        text = stringResource(R.string.appearance_hint),
                        fontSize = 12.sp,
                        color = BiuZText3,
                    )
                }
            }

            Spacer(Modifier.height(BiuZSpacing.lg))
            SettingsGroup(title = stringResource(R.string.appearance_ui_font_fmt, fontScalePx)) {
                Column(modifier = Modifier.padding(BiuZSpacing.md)) {
                    BiuzSegmentedPicker(
                        options = listOf(12, 13, 14, 16, 18, 20).map { it to "$it" },
                        selected = fontScalePx,
                        onSelect = { candidate ->
                            fontScalePx = candidate
                            UiFontScale.px = candidate
                        },
                        tagForOption = { _, c -> "13-font-scale-$c" },
                    )
                }
            }

            Spacer(Modifier.height(BiuZSpacing.lg))
            SettingsGroup(title = stringResource(R.string.appearance_code_preview)) {
                Column(modifier = Modifier.padding(BiuZSpacing.md)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = stringResource(R.string.appearance_code_font), fontSize = 14.sp, color = BiuZText, modifier = Modifier.weight(1f))
                        Text(text = "$codeFontPx px", fontSize = 13.sp, color = BiuZText3)
                    }
                    Slider(
                        value = codeFontPx.toFloat(),
                        onValueChange = { raw ->
                            val snapped = kotlin.math.round(raw).toInt().coerceIn(12, 20)
                            if (snapped != codeFontPx) {
                                cn.biuz.android.app.ui.theme.CodePreviewScale.current =
                                    preview.copy(fontSizePx = snapped)
                            }
                        },
                        valueRange = 12f..20f,
                        steps = 7,
                        colors = SliderDefaults.colors(
                            thumbColor = BiuZAccent,
                            activeTrackColor = BiuZAccent,
                            inactiveTrackColor = BiuZBorder,
                        ),
                    )
                }
                HorizontalDivider(color = BiuZBorder, modifier = Modifier.padding(start = BiuZSpacing.md))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = stringResource(R.string.appearance_line_numbers), fontSize = 14.sp, color = BiuZText, modifier = Modifier.weight(1f))
                    Switch(
                        checked = showLineNumbers,
                        onCheckedChange = { checked ->
                            cn.biuz.android.app.ui.theme.CodePreviewScale.current =
                                preview.copy(showLineNumbers = checked)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = BiuZOnAccent,
                            checkedTrackColor = BiuZAccent,
                            uncheckedThumbColor = BiuZText3,
                            uncheckedTrackColor = BiuZBgInput,
                        ),
                    )
                }
                HorizontalDivider(color = BiuZBorder, modifier = Modifier.padding(start = BiuZSpacing.md))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = stringResource(R.string.appearance_wrap), fontSize = 14.sp, color = BiuZText, modifier = Modifier.weight(1f))
                    Switch(
                        checked = wrapLongLines,
                        onCheckedChange = { checked ->
                            cn.biuz.android.app.ui.theme.CodePreviewScale.current =
                                preview.copy(wrapLongLines = checked)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = BiuZOnAccent,
                            checkedTrackColor = BiuZAccent,
                            uncheckedThumbColor = BiuZText3,
                            uncheckedTrackColor = BiuZBgInput,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(BiuZSpacing.xl))
        }
    }
}
