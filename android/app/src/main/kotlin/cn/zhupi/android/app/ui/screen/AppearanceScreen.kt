package cn.zhupi.android.app.ui.screen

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
import cn.zhupi.android.app.R
import cn.zhupi.android.app.settings.AppAppearance
import cn.zhupi.android.app.settings.AppSettingsStore
import cn.zhupi.android.app.ui.components.ZhupiSegmentedPicker
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.app.ui.theme.UiFontScale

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
    val preview = cn.zhupi.android.app.ui.theme.CodePreviewScale.current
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
                .padding(horizontal = ZhupiSpacing.lg),
        ) {
            Spacer(Modifier.height(ZhupiSpacing.md))
            SettingsGroup(title = stringResource(R.string.appearance_title)) {
                Column(modifier = Modifier.padding(ZhupiSpacing.md)) {
                    ZhupiSegmentedPicker(
                        options = AppAppearance.entries.map { it to label(it) },
                        selected = current,
                        onSelect = { settings.setAppearance(it) },
                        tagForOption = { _, a -> "13-appearance-${a.stored}" },
                    )
                    Spacer(Modifier.height(ZhupiSpacing.sm))
                    Text(
                        text = stringResource(R.string.appearance_hint),
                        fontSize = 12.sp,
                        color = ZhupiText3,
                    )
                }
            }

            Spacer(Modifier.height(ZhupiSpacing.lg))
            SettingsGroup(title = stringResource(R.string.appearance_ui_font_fmt, fontScalePx)) {
                Column(modifier = Modifier.padding(ZhupiSpacing.md)) {
                    ZhupiSegmentedPicker(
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

            Spacer(Modifier.height(ZhupiSpacing.lg))
            SettingsGroup(title = stringResource(R.string.appearance_code_preview)) {
                Column(modifier = Modifier.padding(ZhupiSpacing.md)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = stringResource(R.string.appearance_code_font), fontSize = 14.sp, color = ZhupiText, modifier = Modifier.weight(1f))
                        Text(text = "$codeFontPx px", fontSize = 13.sp, color = ZhupiText3)
                    }
                    Slider(
                        value = codeFontPx.toFloat(),
                        onValueChange = { raw ->
                            val snapped = kotlin.math.round(raw).toInt().coerceIn(12, 20)
                            if (snapped != codeFontPx) {
                                cn.zhupi.android.app.ui.theme.CodePreviewScale.current =
                                    preview.copy(fontSizePx = snapped)
                            }
                        },
                        valueRange = 12f..20f,
                        steps = 7,
                        colors = SliderDefaults.colors(
                            thumbColor = ZhupiAccent,
                            activeTrackColor = ZhupiAccent,
                            inactiveTrackColor = ZhupiBorder,
                        ),
                    )
                }
                HorizontalDivider(color = ZhupiBorder, modifier = Modifier.padding(start = ZhupiSpacing.md))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = stringResource(R.string.appearance_line_numbers), fontSize = 14.sp, color = ZhupiText, modifier = Modifier.weight(1f))
                    Switch(
                        checked = showLineNumbers,
                        onCheckedChange = { checked ->
                            cn.zhupi.android.app.ui.theme.CodePreviewScale.current =
                                preview.copy(showLineNumbers = checked)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = ZhupiOnAccent,
                            checkedTrackColor = ZhupiAccent,
                            uncheckedThumbColor = ZhupiText3,
                            uncheckedTrackColor = ZhupiBgInput,
                        ),
                    )
                }
                HorizontalDivider(color = ZhupiBorder, modifier = Modifier.padding(start = ZhupiSpacing.md))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = stringResource(R.string.appearance_wrap), fontSize = 14.sp, color = ZhupiText, modifier = Modifier.weight(1f))
                    Switch(
                        checked = wrapLongLines,
                        onCheckedChange = { checked ->
                            cn.zhupi.android.app.ui.theme.CodePreviewScale.current =
                                preview.copy(wrapLongLines = checked)
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = ZhupiOnAccent,
                            checkedTrackColor = ZhupiAccent,
                            uncheckedThumbColor = ZhupiText3,
                            uncheckedTrackColor = ZhupiBgInput,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(ZhupiSpacing.xl))
        }
    }
}
