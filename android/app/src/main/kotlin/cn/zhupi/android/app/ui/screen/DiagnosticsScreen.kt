package cn.zhupi.android.app.ui.screen

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession

/**
 * 诊断与日志（iOS DiagnosticsExportView P2ExtrasViews.swift:862-945 对位；D18
 * 2026-11-25 Android↔iOS 一致性收敛轮）：打包连接日志（connect.log）与应用版本、
 * 连接模式脱敏摘要用于问题反馈。凭据与令牌不落盘——日志行再滤 token= 段双保险
 * （iOS :927-930 同口径；P0 凭据防御）。
 *
 * APP-DIFF 平台：iOS 经 ActivityView 分享 .txt 文件；Android 等价承载 =
 * ACTION_SEND text/plain 系统分享面板（落 .txt 需 FileProvider 清单基建，独立轮）。
 * 入口行 R3 撤 dev-gate（D18b：iOS SettingsView :438-439 为普通行，Android 对齐；
 * 页内凭据/令牌防御口径不变——token= 段双保险照旧）。
 */
@Composable
fun DiagnosticsScreen(
    session: AppSession,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val mode by session.mode.collectAsStateWithLifecycle()
    var errorText by remember { mutableStateOf<String?>(null) }

    SettingsPageScaffold(
        title = stringResource(R.string.diagnostics_title),
        onBack = onBack,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(ZhupiSpacing.lg),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer, ZhupiRadius.large)
                    .padding(ZhupiSpacing.md),
            ) {
                Text(
                    text = stringResource(R.string.diagnostics_section_title),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ZhupiText3,
                )
                Spacer(Modifier.height(ZhupiSpacing.xs))
                Text(
                    text = stringResource(R.string.diagnostics_desc),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = ZhupiText2,
                )
            }
            Spacer(Modifier.height(ZhupiSpacing.md))
            Button(
                onClick = {
                    errorText = exportDiagnostics(session, mode, context)
                },
                shape = ZhupiRadius.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = ZhupiAccent,
                    contentColor = ZhupiOnAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("12-diag-act-export"),
            ) {
                Text(
                    text = stringResource(R.string.diagnostics_act_export),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            errorText?.let { error ->
                Spacer(Modifier.height(ZhupiSpacing.sm))
                Text(
                    text = error,
                    fontSize = 12.sp,
                    color = ZhupiRed,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("12-diag-error"),
                )
            }
        }
    }
}

/**
 * 组装诊断文本并交系统分享。返回 null = 分享面板已起（成功路径）；
 * 非空 = 失败文案（如实上屏——写面失败不吞错，§5-12）。
 */
private fun exportDiagnostics(
    session: AppSession,
    mode: AppSession.Mode,
    context: android.content.Context,
): String? {
    val lines = mutableListOf<String>()
    lines += "朱批 Diagnostics · ${java.util.Date()}"
    runCatching {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        lines += "appVersion: ${packageInfo.versionName} (${packageInfo.longVersionCode})"
    }
    lines += "osVersion: Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})"
    // P0 凭据防御（iOS modeSummary 同口径）：Mode 携 ServerConfig（含 token/relay），
    // 诊断只允许模式名 + 电脑显示名 + 错误摘要，凭据字段一律不落盘
    lines += "connectionMode: " + when (mode) {
        is AppSession.Mode.Demo -> "demo"
        is AppSession.Mode.Connecting -> "connecting(${mode.server.displayName})"
        is AppSession.Mode.Connected -> "connected(${mode.server.displayName})"
        is AppSession.Mode.ConnectFailed -> "connectFailed(${mode.server.displayName}, ${mode.error.headline})"
        is AppSession.Mode.Disconnected -> "disconnected(${mode.server.displayName})"
    }
    lines += "oauthLoggedIn: ${session.isLoggedIn}"
    lines += "servers: " + session.savedServers.joinToString(", ") {
        "${it.displayName}(relay=${it.relay != null})"
    }
    lines += ""
    lines += "--- connect.log ---"
    for (log in session.connectLogs) {
        lines += "[${log.kind}] ${sanitizeDiagnosticsText(log.text)}"
    }
    val body = sanitizeDiagnosticsText(lines.joinToString("\n"))
    return try {
        val send = Intent(Intent.ACTION_SEND)
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, body)
        send.putExtra(Intent.EXTRA_SUBJECT, "zhupi-diagnostics")
        context.startActivity(Intent.createChooser(send, null))
        null
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }
}

/** 诊断导出全文统一脱敏（token=/hash=/code=/jwt=/Bearer/Authorization），防凭据随分享文件外泄 */
internal fun sanitizeDiagnosticsText(raw: String): String = raw
    .replace(Regex("(?i)(token|hash|code|jwt)=[^\\s&\"']*"), "$1=***")
    .replace(Regex("(?i)Bearer\\s+[^\\s\"']+"), "Bearer ***")
    .replace(Regex("(?i)Authorization:\\s*[^\\r\\n]+"), "Authorization: ***")
