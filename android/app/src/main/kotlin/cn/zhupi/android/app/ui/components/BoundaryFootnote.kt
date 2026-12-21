package cn.zhupi.android.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiText3

/**
 * 数据边界页脚（`app_foot_boundary`）：三条短句按「 · 」分隔符拆成逐行居中排布。
 * 360dp 中文下单段排版末行只剩一个「读」字、连接落地页同串把「文件只读」从词中拆开
 * （2026-12-20 第 13 轮走查 A-D18）；逐句成行后每句 ≤14 字恒不折行，英文每句也单行放得下。
 * 无分隔符的译文退化为单行原文（不丢字）。
 */
@Composable
fun BoundaryFootnote(modifier: Modifier = Modifier) {
    val text = stringResource(R.string.app_foot_boundary)
    val lines = remember(text) { text.split(SEPARATOR) }
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        lines.forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.labelSmall,
                color = ZhupiText3,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private const val SEPARATOR = " · "
