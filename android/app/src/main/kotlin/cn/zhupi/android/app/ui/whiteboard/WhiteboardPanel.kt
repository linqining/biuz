package cn.zhupi.android.app.ui.whiteboard

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText3

/**
 * 屏 036 · 白板浮层（会话页内全屏覆盖层，web 侧栏面板的移动对位；
 * 语义与常量见 [WhiteboardModel] 头注——零 RPC 纯客户端，1280×800、
 * 六色板、笔宽 2–18、eraser=画背景色、addStroke 清 redo 栈）。
 *
 * 「添加到聊天」：web = PNG dataURL + 自定义事件插入 composer（WhiteboardPane.tsx:205-216）；
 * 原生对位 = 导出 PNG 字节经 [onAddToChat] 直插会话 composer 附件管道
 * （Android `ChatViewModel.enqueueAttachment` / iOS `uploads.add`），完全同效。
 */
@Composable
fun WhiteboardPanel(
    workspaceKey: String,
    onAddToChat: (ByteArray) -> Boolean,
    onClose: () -> Unit,
) {
    // 展示期解析（remember 块/apply 非 Composable；新板默认名走 whiteboard_title 资源）
    val defaultBoardName = stringResource(R.string.whiteboard_title)
    var board by remember { mutableStateOf(WhiteboardBoardStore.boardFor(workspaceKey, defaultBoardName)) }
    fun apply(mutation: (WhiteboardDocument) -> WhiteboardDocument) {
        board = WhiteboardBoardStore.mutate(workspaceKey, defaultBoardName, mutation)
    }
    var tool by remember { mutableStateOf(WhiteboardTool.pen) }
    var color by remember { mutableStateOf(WhiteboardDocument.DEFAULT_COLOR) }
    var strokeWidth by remember { mutableStateOf(4f) }
    var draft by remember { mutableStateOf<WhiteboardStroke?>(null) }
    var exportNotice by remember { mutableStateOf<String?>(null) }
    var exportIsError by remember { mutableStateOf(false) }

    BackHandler(onBack = onClose)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZhupiBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("36-whiteboard-panel"),
    ) {
        // 头部：关闭 + 名称即改（web Input onBlur 即改同口径；空串忽略）
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable { onClose() },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_close),
                    tint = ZhupiText,
                    modifier = Modifier.size(20.dp),
                )
            }
            BasicTextField(
                value = board.name,
                onValueChange = { newName -> apply { WhiteboardMutations.rename(it, newName) } },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ZhupiText,
                ),
                modifier = Modifier
                    .weight(1f)
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgInput)
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                    .testTag("36-name-field"),
            )
            val addedText = stringResource(R.string.whiteboard_added_to_chat)
            val addFailedText = stringResource(R.string.whiteboard_add_failed)
            Text(
                text = stringResource(R.string.whiteboard_add_to_chat),
                fontSize = 12.sp,
                color = ZhupiAccent,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .clickable {
                        val bytes = exportPng(board)
                        val ok = onAddToChat(bytes)
                        exportNotice = if (ok) addedText else addFailedText
                        exportIsError = !ok
                    }
                    .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                    .testTag("36-act-add-to-chat"),
            )
        }
        androidx.compose.material3.HorizontalDivider(color = ZhupiBorder)

        exportNotice?.let { notice ->
            ZhupiInlineNotice(
                message = notice,
                kind = if (exportIsError) {
                    cn.zhupi.android.app.ui.components.ZhupiNoticeKind.Error
                } else {
                    cn.zhupi.android.app.ui.components.ZhupiNoticeKind.Info
                },
                modifier = Modifier.padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
                tag = "36-export-notice",
            )
        }

        // 画布（1280×800 文档空间按宽适配；笔迹在文档坐标存储，渲染时 ×scale）
        Box(
            modifier = Modifier.fillMaxWidth().weight(1f).padding(ZhupiSpacing.md),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(
                        WhiteboardDocument.CANVAS_WIDTH.toFloat() / WhiteboardDocument.CANVAS_HEIGHT.toFloat(),
                    )
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White)
                    .border(1.dp, ZhupiBorder, RoundedCornerShape(8.dp))
                    .pointerInput(tool, color, strokeWidth) {
                        val scale = size.width / WhiteboardDocument.CANVAS_WIDTH.toFloat()
                        detectDragGestures(
                            onDragStart = { pos ->
                                draft = WhiteboardStroke(
                                    tool = tool,
                                    color = color,
                                    width = strokeWidth.toDouble(),
                                    points = listOf(WhiteboardPoint((pos.x / scale).toDouble(), (pos.y / scale).toDouble())),
                                )
                            },
                            onDrag = { change, _ ->
                                val current = draft ?: return@detectDragGestures
                                draft = current.copy(
                                    points = current.points + WhiteboardPoint(
                                        (change.position.x / scale).toDouble(),
                                        (change.position.y / scale).toDouble(),
                                    ),
                                )
                            },
                            onDragEnd = {
                                // addStroke = 追加 + 清空 redo 栈（web 同口径）
                                draft?.let { stroke -> apply { WhiteboardMutations.addStroke(it, stroke) } }
                                draft = null
                            },
                            onDragCancel = { draft = null },
                        )
                    },
            ) {
                val scale = size.width / WhiteboardDocument.CANVAS_WIDTH.toFloat()
                val bgColor = Color(android.graphics.Color.parseColor(WhiteboardDocument.BACKGROUND_COLOR))
                drawRect(color = bgColor)
                for (stroke in board.strokes) drawWhiteboardStroke(stroke, scale, bgColor)
                draft?.let { drawWhiteboardStroke(it, scale, bgColor) }
            }
        }

        // 工具行：pen/eraser + 六色板 + 笔宽（2–18 滑条）
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ZhupiSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            ToolButton(
                icon = Icons.Outlined.Draw,
                contentDescription = stringResource(R.string.whiteboard_brush_cd),
                selected = tool == WhiteboardTool.pen,
                tag = "36-tool-pen",
            ) { tool = WhiteboardTool.pen }
            ToolButton(
                icon = Icons.AutoMirrored.Outlined.Backspace,
                contentDescription = stringResource(R.string.whiteboard_eraser_cd),
                selected = tool == WhiteboardTool.eraser,
                tag = "36-tool-eraser",
            ) { tool = WhiteboardTool.eraser }
            Spacer0()
            WhiteboardDocument.SWATCHES.forEach { swatch ->
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { color = swatch }
                        .testTag("36-swatch-$swatch"),
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(android.graphics.Color.parseColor(swatch)))
                            .border(
                                if (color == swatch) 2.dp else 1.dp,
                                if (color == swatch) ZhupiAccent else ZhupiBorder,
                                RoundedCornerShape(999.dp),
                            ),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ZhupiSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Slider(
                value = strokeWidth,
                onValueChange = { strokeWidth = it },
                valueRange = WhiteboardDocument.MIN_STROKE_WIDTH.toFloat()..
                    WhiteboardDocument.MAX_STROKE_WIDTH.toFloat(),
                // 笔宽滑杆是**中性控件**，不是主操作：只锁 thumb 的话，active track 会落到
                // Material 默认 primary（= 朱磦），真机读作「一条红色告警条 + 右端红点」。
                // 一律取墨（中性强调），与「朱磦只盖在决议/主 CTA 上」一致。
                colors = SliderDefaults.colors(
                    thumbColor = ZhupiAccent,
                    activeTrackColor = ZhupiAccent,
                ),
                modifier = Modifier.weight(1f).testTag("36-width-slider"),
            )
            Text(
                text = strokeWidth.toInt().toString(),
                fontSize = 11.sp,
                color = ZhupiText3,
                modifier = Modifier.padding(start = ZhupiSpacing.sm).testTag("36-width-value"),
            )
        }

        // 动作行：撤销/重做/清空（web 同语义：addStroke 清 redo 栈）
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionIconButton(
                Icons.AutoMirrored.Filled.Undo,
                stringResource(R.string.action_undo),
                board.canUndo,
                "36-act-undo",
            ) {
                apply { WhiteboardMutations.undo(it) }
            }
            ActionIconButton(
                Icons.AutoMirrored.Filled.Redo,
                stringResource(R.string.action_redo),
                board.canRedo,
                "36-act-redo",
            ) {
                apply { WhiteboardMutations.redo(it) }
            }
            ActionText(stringResource(R.string.whiteboard_clear), true, "36-act-clear") { apply { WhiteboardMutations.clear(it) } }
        }
    }
}

@Composable
private fun ToolButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
            .clip(ZhupiRadius.small)
            .background(if (selected) ZhupiBgCard else Color.Transparent)
            .border(1.dp, if (selected) ZhupiAccent else ZhupiBorder, ZhupiRadius.small)
            .clickable { onClick() }
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny)
            .testTag(tag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) ZhupiAccent else ZhupiText3,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ActionIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
            .clip(ZhupiRadius.small)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny)
            .testTag(tag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) ZhupiText else ZhupiText3,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ActionText(label: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .defaultMinSize(minWidth = 44.dp, minHeight = 40.dp)
            .clip(ZhupiRadius.small)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.tiny)
            .testTag(tag),
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (enabled) ZhupiText else ZhupiText3,
        )
    }
}

@Composable
private fun Spacer0() = Box(modifier = Modifier.size(2.dp))

/** DrawScope 渲染（drawWhiteboardStroke lib/whiteboard.ts:126-152 直译：eraser=背景色、
 *  round cap/join、单点=实心圆 r=width/2；线宽/坐标 ×scale 落画布像素）。 */
private fun DrawScope.drawWhiteboardStroke(stroke: WhiteboardStroke, scale: Float, backgroundColor: Color) {
    val first = stroke.points.firstOrNull() ?: return
    val paintColor = if (stroke.tool == WhiteboardTool.eraser) backgroundColor
    else Color(android.graphics.Color.parseColor(stroke.color))
    val lineWidth = (stroke.width * scale).toFloat()
    if (stroke.points.size == 1) {
        drawCircle(
            color = paintColor,
            radius = lineWidth / 2f,
            center = Offset(first.x.toFloat() * scale, first.y.toFloat() * scale),
        )
        return
    }
    val path = Path()
    path.moveTo(first.x.toFloat() * scale, first.y.toFloat() * scale)
    for (point in stroke.points.drop(1)) {
        path.lineTo(point.x.toFloat() * scale, point.y.toFloat() * scale)
    }
    drawPath(path, color = paintColor, style = Stroke(width = lineWidth, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
}

/** PNG 导出（web exportWhiteboardDataUrl 同构：1280×800 白底 + 全量笔画重绘）。 */
fun exportPng(board: WhiteboardDocument): ByteArray {
    val bitmap = Bitmap.createBitmap(board.width, board.height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val bgPaint = Paint().apply { color = android.graphics.Color.WHITE }
    canvas.drawRect(0f, 0f, board.width.toFloat(), board.height.toFloat(), bgPaint)
    val paint = Paint().apply {
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    for (stroke in board.strokes) {
        val first = stroke.points.firstOrNull() ?: continue
        paint.color = if (stroke.tool == WhiteboardTool.eraser) {
            android.graphics.Color.WHITE
        } else {
            android.graphics.Color.parseColor(stroke.color)
        }
        paint.strokeWidth = stroke.width.toFloat()
        if (stroke.points.size == 1) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(first.x.toFloat(), first.y.toFloat(), stroke.width.toFloat() / 2f, paint)
            continue
        }
        paint.style = Paint.Style.STROKE
        val path = android.graphics.Path()
        path.moveTo(first.x.toFloat(), first.y.toFloat())
        for (point in stroke.points.drop(1)) {
            path.lineTo(point.x.toFloat(), point.y.toFloat())
        }
        canvas.drawPath(path, paint)
    }
    val out = java.io.ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    bitmap.recycle()
    return out.toByteArray()
}
