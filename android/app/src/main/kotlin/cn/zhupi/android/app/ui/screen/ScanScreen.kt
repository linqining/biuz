package cn.zhupi.android.app.ui.screen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.zhupi.android.app.R
import cn.zhupi.android.app.settings.AppSettingsStore
import cn.zhupi.android.app.ui.scan.QrAnalyzer
import cn.zhupi.android.app.ui.scan.QrFrameDecoder
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgTerm
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiOrangeDim
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.ConnectURLParser
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 扫码取景器（L1-S / L1-S-D 同位，全屏模态）：CameraX PreviewView 取景 + ImageAnalysis
 * 分析帧（专用单线程）→ zxing 纯解码（[QrAnalyzer]/[QrFrameDecoder]）→ 识别即连接。
 *
 * 工程纪律对照（iOS 先例 §5-17②③ 的 Android 对应物）：
 * - **相机初始化禁主线程同步等待**：ProcessCameraProvider.getInstance 的 ListenableFuture
 *   绝不在主线程 get() 阻塞——以 addListener(mainExecutor) 回调承接；回调内 get() 时
 *   future 已完成（非阻塞），bindToLifecycle 在主线程执行是 CameraX 契约要求且非等待面
 *   （iOS AVCaptureSession.startRunning 挂死主线程教训的镜像坑位）；
 * - **预览互操作层禁触摸**：全尺寸拦截层消费全部指针事件，PreviewView 永不成为触达目标
 *   （iOS 预览层 allowsHitTesting(false) 等效；关闭钮等控件置于拦截层之上）；
 * - 相机权限拒绝态 = 中央引导卡（l1-s-card-denied）：去系统设置开启 + 改用手动/剪贴板
 *   输入逃生口（主 CTA 不死路）；识别到非连接内容 = 取景框下内联红字（l1-s-err-inline），
 *   不弹系统弹窗。
 */
@Composable
fun ScanScreen(
    session: AppSession,
    settings: AppSettingsStore,
    onClose: () -> Unit,
    onManualInput: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    // 手动族入口文案 gating（与连接页同源：设置页品牌行 7 连击 || -ZCodeDevMode）
    val developerModePersisted by settings.developerMode.collectAsStateWithLifecycle()
    val developerMode = developerModePersisted || settings.developerModeStartupArgument

    // MARK: 相机权限三态（正常取景 / 请求中 / 拒绝引导卡）
    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var permissionDenied by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        permissionDenied = !granted
    }
    LaunchedEffect(Unit) {
        if (!permissionGranted) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    // MARK: 扫码态
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var inlineError by remember { mutableStateOf<String?>(null) }
    var connectStarted by remember { mutableStateOf(false) }
    val analyzerExecutor = remember {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "zhupi-qr-analyzer").apply { isDaemon = true }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            analyzerExecutor.shutdown()
            // 解绑走已绑实例引用（不碰未完成的 ListenableFuture——禁主线程同步等待）
            runCatching { boundProvider?.unbindAll() }
            boundProvider = null
        }
    }

    // 识别回调（分析线程或相册解码到达 → 主线程处理；连接动作经 ConnectFlow 三路共用）
    fun handleDecoded(raw: String, fromGallery: Boolean = false) {
        scope.launch {
            if (connectStarted) return@launch
            if (ConnectURLParser.extractLink(raw) == null) {
                val msg = context.getString(R.string.scan_unrecognized)
                inlineError = msg
                if (fromGallery) {
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            connectStarted = true
            val error = ConnectFlow.connectFromText(context, session, raw)
            if (error != null) {
                inlineError = error
                connectStarted = false
                if (fromGallery) {
                    Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                }
            } else {
                onClose()
            }
        }
    }

    // P-05 相册选二维码截图：后台采样解码喂入 QrFrameDecoder，命中走同一 handleDecoded 回调
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val decoded = withContext(Dispatchers.Default) {
                decodeQrFromImageUri(context, uri)
            }
            if (decoded != null) {
                handleDecoded(decoded, fromGallery = true)
            } else {
                val msg = context.getString(R.string.scan_gallery_no_qr)
                inlineError = msg
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun launchGalleryPicker() {
        inlineError = null
        galleryLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }

    // MARK: 相机会话装配（future 监听回调承接，禁主线程阻塞等待）
    LaunchedEffect(permissionGranted, previewView) {
        val pv = previewView
        if (!permissionGranted || pv == null) return@LaunchedEffect
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                val provider = try {
                    future.get() // 回调时序 = future 已完成，此 get 非阻塞
                } catch (e: Exception) {
                    cameraError = context.getString(R.string.scan_cam_init_fail_fmt, e.message ?: e.javaClass.simpleName)
                    return@addListener
                }
                try {
                    provider.unbindAll()
                    val preview = Preview.Builder().build()
                    preview.setSurfaceProvider(pv.surfaceProvider)
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(analyzerExecutor, QrAnalyzer(onDecoded = { raw -> handleDecoded(raw) }))
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                    boundProvider = provider
                } catch (e: Exception) {
                    cameraError = context.getString(R.string.scan_cam_unavailable_fmt, e.message ?: e.javaClass.simpleName)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    // MARK: 取景框扫描线
    val scanLineTransition = rememberInfiniteTransition(label = "scanLine")
    val scanLineY by scanLineTransition.animateFloat(
        initialValue = 0.06f,
        targetValue = 0.94f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "scanLineY",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ZhupiBgTerm),
    ) {
        // MARK: 相机预览（互操作层；触摸被下方拦截层全量消费，View 永不收到事件）
        if (permissionGranted && cameraError == null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        // 互操作层禁触摸的第二道闸：View 自身不可点击/聚焦
                        isClickable = false
                        isFocusable = false
                    }.also { previewView = it }
                },
            )
            // 预览互操作层禁触摸（allowsHitTesting(false) 等效）：全尺寸拦截层消费全部
            // 指针事件（置于 AndroidView 之上、控件之下——控件仍在最前，正常可点）
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .androidNoTouchInterceptor(),
            )
        }

        when {
            !permissionGranted && !permissionDenied -> {
                // 系统权限弹窗在场（首个 ON_RESUME 后弹）；App 层只留背景提示
                Text(
                    text = stringResource(R.string.scan_requesting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            permissionDenied -> {
                CameraDeniedCard(
                    inlineError = inlineError,
                    onOpenSystemSettings = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                .setData(Uri.parse("package:${context.packageName}")),
                        )
                    },
                    onPickGallery = ::launchGalleryPicker,
                    onRetryPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    onFallback = onManualInput ?: onClose,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            cameraError != null -> {
                // 无相机设备/启动失败：如实呈现 + 相册/手动输入逃生口
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(ZhupiSpacing.xl),
                ) {
                    Text(
                        text = cameraError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(ZhupiSpacing.md))
                    OutlinedButton(
                        onClick = onManualInput ?: onClose,
                        modifier = Modifier.height(44.dp),
                    ) {
                        Text(stringResource(R.string.scan_fallback_manual))
                    }
                }
            }

            else -> {
                // MARK: 取景框（iOS ScanView 同构：216dp 框 + 四角括号 + 居中标题）
                // 括号色跟随本页常驻的「黑底白字」chrome（2026-12-20 走查 D29-A）：预览页无相机
                // 时是纯黑底、暗光场景 likewise，浅色主题下 ZhupiAccent=墨色 #17181A 在黑底上
                // 对比度≈1.1:1 等于不可见（小屏模拟器实拍四角只剩轮廓）；本页标题/提示本就
                // 硬编码 Color.White，括号同源不随主题翻转。
                val accentColor = Color.White
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    Box(
                        modifier = Modifier
                            .width(216.dp)
                            .aspectRatio(1f),
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val corner = size.minDimension * 0.14f
                            val bracketWidth = 3.dp.toPx()
                            fun cornerPath(x: Float, y: Float, dx: Float, dy: Float) {
                                drawLine(
                                    accentColor,
                                    Offset(x, y),
                                    Offset(x + dx * corner, y),
                                    strokeWidth = bracketWidth,
                                    cap = StrokeCap.Round,
                                )
                                drawLine(
                                    accentColor,
                                    Offset(x, y),
                                    Offset(x, y + dy * corner),
                                    strokeWidth = bracketWidth,
                                    cap = StrokeCap.Round,
                                )
                            }
                            cornerPath(0f, 0f, 1f, 1f)
                            cornerPath(size.width, 0f, -1f, 1f)
                            cornerPath(0f, size.height, 1f, -1f)
                            cornerPath(size.width, size.height, -1f, -1f)
                            // 扫描线
                            val y = size.height * scanLineY
                            drawLine(
                                accentColor.copy(alpha = ZhupiAlpha.dense),
                                Offset(size.width * 0.06f, y),
                                Offset(size.width * 0.94f, y),
                                strokeWidth = 2.dp.toPx(),
                            )
                        }
                    }
                    Spacer(Modifier.height(ZhupiSpacing.md))
                    Text(
                        text = stringResource(R.string.scan_viewfinder_title),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = ZhupiSpacing.lg),
                    )
                    Spacer(Modifier.height(ZhupiSpacing.xs))
                    // D28-A（2026-12-20 走查，小屏 360dp + 英文）：提示行无横向内边距，
                    // 「Scan the QR code on your computer, or tap Photos to pick a screenshot」
                    // 一行 ≈348dp 两端只剩 6dp——补内边距折成居中两行（与下方内联红字同边距）
                    Text(
                        text = stringResource(
                            if (developerMode) R.string.scan_viewfinder_hint
                            else R.string.scan_viewfinder_hint_simple,
                        ),
                        fontSize = 11.sp,
                        fontFamily = if (developerMode) FontFamily.Monospace else FontFamily.Default,
                        color = Color.White.copy(alpha = ZhupiAlpha.dense),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = ZhupiSpacing.lg),
                    )
                    inlineError?.let { error ->
                        Spacer(Modifier.height(ZhupiSpacing.sm))
                        Text(
                            // l1-s-err-inline：取景框下内联红字（不弹系统弹窗）
                            text = error,
                            fontSize = 11.sp,
                            color = ZhupiRed,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = ZhupiSpacing.lg),
                        )
                    }
                }
            }
        }

        // 顶栏全状态常驻（含相机拒权态/无相机态均可点关闭或从相册选二维码）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs),
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.scan_close_cd),
                    tint = Color.White,
                )
            }
            Text(
                text = stringResource(R.string.scan_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(ZhupiRadius.small)
                    .clickable(onClick = ::launchGalleryPicker)
                    .padding(horizontal = ZhupiSpacing.sm)
                    .testTag("l1-s-btn-gallery"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.PhotoLibrary,
                    contentDescription = stringResource(R.string.scan_gallery_action),
                    tint = Color.White,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.scan_gallery_action),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                )
            }
        }
    }
}

/**
 * 相册 Uri → 有界采样 Bitmap（最大边 ≤ 2048px 防大图 OOM）→ ARGB 像素喂入 [QrFrameDecoder.decodeArgbQr]。
 */
private fun decodeQrFromImageUri(context: Context, uri: Uri): String? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, bounds)
    }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 2048) {
        sample *= 2
    }
    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, decodeOpts)
    } ?: return null
    try {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        QrFrameDecoder.decodeArgbQr(pixels, w, h)
    } finally {
        bitmap.recycle()
    }
}.getOrNull()

/**
 * 预览互操作层禁触摸拦截（Modifier 承载）：全尺寸消费全部指针事件，
 * 保证 PreviewView 永不成为事件目标（拦截层置于 AndroidView 之上、控件之下）。
 */
private fun Modifier.androidNoTouchInterceptor(): Modifier = this.then(
    Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent().changes.forEach { it.consume() }
            }
        }
    },
)

@Composable
private fun CameraDeniedCard(
    inlineError: String?,
    onOpenSystemSettings: () -> Unit,
    onPickGallery: () -> Unit,
    onRetryPermission: () -> Unit,
    onFallback: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.md),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ZhupiSpacing.xl)
            .clip(ZhupiRadius.large)
            .background(ZhupiBgCard)
            .border(1.dp, ZhupiBorder, ZhupiRadius.large)
            .padding(ZhupiSpacing.lg),
    ) {
        // l1-s-card-denied：相机权限拒绝引导卡（提供系统设置、相册选码、直跳手动输入三路出口）
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(ZhupiOrangeDim),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.QrCodeScanner,
                contentDescription = null,
                tint = ZhupiOrange,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            text = stringResource(R.string.scan_denied_title),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = ZhupiText,
        )
        Text(
            text = stringResource(R.string.scan_denied_body_simple),
            fontSize = 12.sp,
            color = ZhupiText3,
            textAlign = TextAlign.Center,
        )
        inlineError?.let { error ->
            Text(
                text = error,
                fontSize = 12.sp,
                color = ZhupiRed,
                textAlign = TextAlign.Center,
            )
        }
        Button(
            onClick = onOpenSystemSettings,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp),
            shape = ZhupiRadius.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = ZhupiAccent,
                contentColor = ZhupiOnAccent,
            ),
        ) {
            Text(
                text = stringResource(R.string.scan_open_settings),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        OutlinedButton(
            onClick = onPickGallery,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .testTag("l1-s-denied-gallery"),
            shape = ZhupiRadius.medium,
        ) {
            Icon(
                imageVector = Icons.Outlined.PhotoLibrary,
                contentDescription = null,
                tint = ZhupiText,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(ZhupiSpacing.xs))
            Text(
                text = stringResource(R.string.scan_gallery_action),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
            )
        }
        OutlinedButton(
            onClick = onFallback,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .testTag("l1-s-btn-manual"),
            shape = ZhupiRadius.medium,
        ) {
            Text(
                text = stringResource(R.string.scan_fallback_manual),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
            )
        }
        androidx.compose.material3.TextButton(onClick = onRetryPermission) {
            Text(
                text = stringResource(R.string.scan_retry_permission),
                fontSize = 12.sp,
                color = ZhupiText3,
            )
        }
    }
}
