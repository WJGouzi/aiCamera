package com.aicamera.app.ui

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aicamera.app.camera.CameraController
import com.aicamera.app.camera.LutCameraPreviewView
import com.aicamera.app.lut.CubeLut
import com.aicamera.app.lut.LutRepository
import com.aicamera.app.lut.LutStyleItem
import com.aicamera.app.offline.DeviceMotionState
import com.aicamera.app.offline.ExposureStats
import com.aicamera.app.offline.FrameTracker
import com.aicamera.app.offline.LevelSensorMonitor
import com.aicamera.app.offline.LumaFrame
import com.aicamera.app.offline.TrackResult
import com.aicamera.app.storage.AppSettings
import com.aicamera.app.theme.LocalCameraTheme
import com.aicamera.core.AdvisorEngine
import com.aicamera.core.model.FrameMeta
import com.aicamera.core.model.NormalizedBox
import com.aicamera.core.model.NormalizedPoint
import com.aicamera.core.model.PhotoAdvice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private enum class CaptureAspect(val label: String, val ratio: Float) {
    RATIO_4_3("4:3", 3f / 4f),
    RATIO_1_1("1:1", 1f),
    RATIO_16_9("16:9", 9f / 16f),
    FULL("全屏", 9f / 19.5f);

    fun next(): CaptureAspect {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

private val CalmCameraEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private enum class GuidancePhase {
    IDLE,
    ALIGNING,
    ZOOMING,
    READY
}

/**
 * vivo X200 Pro mini 专属单手拍摄主界面：
 * - 顶部极简 3 元素，不出现任何技术术语
 * - 中间 4:3 标准取景窗
 * - 底部 1/3 单手拇指热区：蔡司四焦段（0.6 / 1x / 2 / 3）+ 快门 + 帮我构图
 */
@Composable
fun CameraScreen(
    settings: AppSettings,
    lutRepository: LutRepository,
    activeLutId: String?,
    lutCatalogRevision: Int,
    onActiveLutChanged: (String?) -> Unit,
    onOpenLutLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onTokenUsed: (Int) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val theme = LocalCameraTheme.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val controller = remember { CameraController(context) }
    var previewViewRef by remember { mutableStateOf<LutCameraPreviewView?>(null) }

    var isLutDrawerOpen by remember { mutableStateOf(false) }
    var drawerStyles by remember(lutCatalogRevision) { mutableStateOf(lutRepository.loadDrawerStyles()) }
    val activeStyleItem: LutStyleItem? = remember(drawerStyles, activeLutId, lutCatalogRevision) {
        activeLutId?.let { id ->
            drawerStyles.find { it.id == id } ?: lutRepository.loadAllStyles().find { it.id == id }
        }
    }
    var activeLutIntensity by remember(activeStyleItem?.id) {
        mutableFloatStateOf(activeStyleItem?.lastIntensity ?: 1.0f)
    }
    val activeCubeLut: CubeLut? = remember(activeStyleItem?.id, activeStyleItem?.assetOrFilePath) {
        activeStyleItem?.let { lutRepository.loadCubeLut(it) }
    }

    LaunchedEffect(previewViewRef, activeCubeLut, activeLutIntensity) {
        previewViewRef?.setLut(activeCubeLut, activeLutIntensity)
    }

    var flashOn by remember { mutableStateOf(false) }
    var captureAspect by remember { mutableStateOf(CaptureAspect.RATIO_4_3) }
    var timerSeconds by remember { mutableIntStateOf(0) }
    var countdownRemaining by remember { mutableIntStateOf(0) }
    var minZoom by remember { mutableFloatStateOf(0.6f) }
    var maxZoom by remember { mutableFloatStateOf(10f) }
    var currentZoom by remember { mutableFloatStateOf(1.0f) }
    var paramsApplied by remember { mutableStateOf(false) }

    var motionState by remember { mutableStateOf(DeviceMotionState()) }
    var isTiltAcceptable by remember { mutableStateOf(true) }
    var adviceUiRotation by remember { mutableFloatStateOf(0f) }
    val uiRotation = motionState.uiRotationDegrees
    val animatedUiRotation by animateFloatAsState(
        targetValue = uiRotation,
        animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing),
        label = "uiRotation"
    )
    var guidancePhase by remember { mutableStateOf(GuidancePhase.IDLE) }
    var didAlignToCenter by remember { mutableStateOf(false) }
    var refLuma by remember { mutableStateOf<LumaFrame?>(null) }
    var readyRefLuma by remember { mutableStateOf<LumaFrame?>(null) }
    var readyAnchorYaw by remember { mutableFloatStateOf(0f) }
    var readyAnchorPitch by remember { mutableFloatStateOf(0f) }
    var refZoom by remember { mutableFloatStateOf(1.0f) }
    var trackResult by remember { mutableStateOf(TrackResult(0f, 0f, 1f, reliable = true)) }
    var exposureStats by remember { mutableStateOf(ExposureStats()) }

    var isAnalyzing by remember { mutableStateOf(false) }
    var isAutoAdjusting by remember { mutableStateOf(false) }
    var showEvIndicator by remember { mutableStateOf(false) }
    var showFocusLabel by remember { mutableStateOf(false) }
    var currentAdvice by remember { mutableStateOf<PhotoAdvice?>(null) }
    var toastText by remember { mutableStateOf<String?>(null) }
    var lastSavedUri by remember { mutableStateOf<Uri?>(null) }
    var lastThumbBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

    val density = LocalDensity.current
    var topChromeBottomPx by remember { mutableIntStateOf(0) }
    var idleBottomChromeTopPx by remember { mutableIntStateOf(0) }
    var isZoomDialExpanded by remember { mutableStateOf(false) }
    var zoomInteractionTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(isZoomDialExpanded, zoomInteractionTick) {
        if (isZoomDialExpanded) {
            delay(1800L)
            isZoomDialExpanded = false
        }
    }

    LaunchedEffect(motionState.relativeRollDegrees) {
        val absRoll = abs(motionState.relativeRollDegrees)
        isTiltAcceptable = if (isTiltAcceptable) {
            absRoll <= 7.0f
        } else {
            absRoll <= 4.5f
        }
    }

    val (targetMoveX, targetMoveY) = remember(currentAdvice, adviceUiRotation) {
        currentAdvice?.let { computeTargetMoveVector(it, adviceUiRotation) } ?: (0f to 0f)
    }
    val remainingX = when (guidancePhase) {
        GuidancePhase.ALIGNING -> targetMoveX + trackResult.shiftX
        GuidancePhase.READY -> trackResult.shiftX
        else -> 0f
    }
    val remainingY = when (guidancePhase) {
        GuidancePhase.ALIGNING -> targetMoveY + trackResult.shiftY
        GuidancePhase.READY -> trackResult.shiftY
        else -> 0f
    }
    val remainingDist = hypot(remainingX.toDouble(), remainingY.toDouble()).toFloat()

    val yawDrift = abs(LevelSensorMonitor.normalizeAngleDelta(motionState.yawDegrees - readyAnchorYaw))
    val pitchDrift = abs(motionState.pitchDegrees - readyAnchorPitch)
    val isAngleDrifted = guidancePhase == GuidancePhase.READY && (yawDrift > 14f || pitchDrift > 14f)

    val isSubjectLost = when (guidancePhase) {
        GuidancePhase.ALIGNING -> !trackResult.reliable
        GuidancePhase.READY -> readyRefLuma != null && (!trackResult.reliable || trackResult.score < 0.50f || isAngleDrifted)
        else -> false
    }

    val isAimAligned = when (guidancePhase) {
        GuidancePhase.ALIGNING -> trackResult.reliable && remainingDist <= 0.045f
        GuidancePhase.READY -> readyRefLuma != null && !isSubjectLost && remainingDist <= 0.075f
        else -> false
    }
    val needsMovementGuide = currentAdvice != null &&
        (guidancePhase == GuidancePhase.ALIGNING || (guidancePhase == GuidancePhase.READY && !isAimAligned))

    val remainingOffset = if (needsMovementGuide && !isSubjectLost) {
        Offset(
            x = (remainingX / 0.28f).coerceIn(-1f, 1f),
            y = (remainingY / 0.28f).coerceIn(-1f, 1f)
        )
    } else {
        Offset.Zero
    }

    val liveCropBox = remember(currentAdvice, guidancePhase, didAlignToCenter, trackResult, currentZoom, refZoom) {
        currentAdvice?.let { advice ->
            computeLiveCropBox(
                adviceBox = advice.cropBox,
                phase = guidancePhase,
                didAlignToCenter = didAlignToCenter,
                trackResult = trackResult,
                currentZoom = currentZoom,
                refZoom = refZoom
            )
        }
    }

    val isReadyToShoot =
        currentAdvice != null && guidancePhase == GuidancePhase.READY && !isAutoAdjusting && motionState.isSteady && isTiltAcceptable && isAimAligned

    val shutterPulseTransition = rememberInfiniteTransition(label = "shutterPulse")
    val shutterPulseScale by shutterPulseTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shutterPulseScale"
    )

    val zoomAnim = remember { Animatable(1.0f) }
    val evAnim = remember { Animatable(0.0f) }

    suspend fun animateCameraTo(targetZoom: Float, targetEv: Float, durationMs: Int = 1400) {
        val clampedZoom = targetZoom.coerceIn(minZoom, maxZoom)
        zoomAnim.snapTo(controller.currentZoomRatio)
        evAnim.snapTo(controller.currentEvValue)
        coroutineScope {
            launch {
                zoomAnim.animateTo(
                    targetValue = clampedZoom,
                    animationSpec = tween(durationMillis = durationMs, easing = CalmCameraEasing)
                ) {
                    currentZoom = controller.setZoomRatio(value)
                }
            }
            launch {
                evAnim.animateTo(
                    targetValue = targetEv.coerceIn(-2.0f, 2.0f),
                    animationSpec = tween(durationMillis = durationMs, easing = CalmCameraEasing)
                ) {
                    controller.applyExposureDelta(value)
                }
            }
        }
    }

    // 首次进入加载最近一张 aiCamera 拍摄照片缩略图
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val latest = queryLatestAiCameraUri(context)
            if (latest != null) {
                lastSavedUri = latest
                lastThumbBitmap = loadThumbnailBitmap(context, latest)
            }
        }
    }

    // 每次拍完照立即更新左下角缩略图
    LaunchedEffect(lastSavedUri) {
        val uri = lastSavedUri ?: return@LaunchedEffect
        val thumb = withContext(Dispatchers.IO) { loadThumbnailBitmap(context, uri) }
        if (thumb != null) lastThumbBitmap = thumb
    }

    // B 引擎：陀螺仪水平 + 3D朝向 + 握持稳定性监测（纯离线 0 Token，始终监听以支撑横竖屏 UI 自动旋正）
    DisposableEffect(context) {
        val monitor = LevelSensorMonitor(context) { state ->
            motionState = state
        }
        monitor.start()
        onDispose { monitor.stop() }
    }

    DisposableEffect(Unit) {
        onDispose { controller.release() }
    }

    suspend fun enterReadyWithBaseline() {
        delay(150L)
        val bmp = previewViewRef?.bitmap
        readyRefLuma = if (bmp != null) {
            withContext(Dispatchers.Default) {
                val frame = FrameTracker.toLuma(bmp)
                bmp.recycle()
                frame
            }
        } else {
            null
        }
        readyAnchorYaw = motionState.yawDegrees
        readyAnchorPitch = motionState.pitchDegrees
        trackResult = TrackResult(0f, 0f, 1f, reliable = true)
        guidancePhase = GuidancePhase.READY
    }

    // 实时视觉跟踪（ALIGNING 跟踪对位，READY 持续防漂移监测）
    LaunchedEffect(currentAdvice, guidancePhase, refLuma, readyRefLuma) {
        val activeRef = when (guidancePhase) {
            GuidancePhase.ALIGNING -> refLuma
            GuidancePhase.READY -> readyRefLuma
            else -> null
        } ?: return@LaunchedEffect
        if (currentAdvice == null) return@LaunchedEffect
        while ((guidancePhase == GuidancePhase.ALIGNING || guidancePhase == GuidancePhase.READY) && currentAdvice != null) {
            delay(120L)
            val bmp = previewViewRef?.bitmap ?: continue
            val nextTrack = withContext(Dispatchers.Default) {
                val cur = FrameTracker.toLuma(bmp)
                bmp.recycle()
                FrameTracker.estimateShift(activeRef, cur, trackResult)
            }
            trackResult = nextTrack
        }
    }

    // 阶段 1 -> 阶段 2 自动接力：主体对齐且稳住端平后，再平滑变焦至推荐倍率并采集成片参考帧
    LaunchedEffect(guidancePhase, isAimAligned, motionState.isSteady, isTiltAcceptable) {
        if (guidancePhase == GuidancePhase.ALIGNING && isAimAligned && motionState.isSteady && isTiltAcceptable) {
            val advice = currentAdvice ?: return@LaunchedEffect
            didAlignToCenter = true
            if (abs(advice.zoomRatio - controller.currentZoomRatio) >= 0.15f) {
                guidancePhase = GuidancePhase.ZOOMING
                isAutoAdjusting = true
                animateCameraTo(
                    targetZoom = advice.zoomRatio,
                    targetEv = advice.evDelta,
                    durationMs = 1000
                )
                isAutoAdjusting = false
            }
            enterReadyWithBaseline()
        }
    }

    // 落位稳住时给轻震动提示可直接按快门
    LaunchedEffect(isReadyToShoot) {
        if (isReadyToShoot) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    // 主体对焦锁提示 1.5s 后自动淡出
    LaunchedEffect(currentAdvice) {
        if (currentAdvice != null) {
            showFocusLabel = true
            delay(1500L)
            showFocusLabel = false
        } else {
            showFocusLabel = false
        }
    }

    // 轻提示 2.2 秒后自动淡出
    LaunchedEffect(toastText) {
        if (toastText != null) {
            delay(2200L)
            toastText = null
        }
    }

    fun triggerSmartFraming() {
        val preview = previewViewRef ?: return
        val providerConfig = settings.toProviderConfig()
        if (providerConfig.apiKey.isBlank()) {
            toastText = "请先在右上角设置中填写密钥"
            return
        }
        if (isAnalyzing) return
        isLutDrawerOpen = false
        // 保留用户当前选择的画幅比例（4:3 / 1:1 / 16:9 / 全屏）
        // 重要：AI 分析始终抓取未套用 LUT 的原始画面，避免偏色/黑白滤镜误导构图与光影判断
        val rawBitmap = controller.captureOriginalBitmapForAi(preview)
        if (rawBitmap == null) {
            toastText = "画面尚未就绪，请重试"
            return
        }
        val activeViewfinderRatio = if (preview.width > 0 && preview.height > 0) {
            preview.width.toFloat() / preview.height.toFloat()
        } else {
            captureAspect.ratio
        }
        val capturedRefZoom = controller.currentZoomRatio
        val capturedUiRotation = motionState.uiRotationDegrees
        val isLandscapeCapture = abs(capturedUiRotation) == 90f
        val uprightAspect = if (isLandscapeCapture) 1f / activeViewfinderRatio else activeViewfinderRatio
        isAnalyzing = true
        guidancePhase = GuidancePhase.IDLE
        didAlignToCenter = false
        refLuma = null
        readyRefLuma = null
        currentAdvice = null

        scope.launch {
            try {
                val capturedRefLuma = withContext(Dispatchers.Default) {
                    FrameTracker.toLuma(rawBitmap)
                }
                val jpegBytes = withContext(Dispatchers.Default) {
                    controller.compressBitmapToJpeg(
                        rawBitmap,
                        maxLongEdgePx = providerConfig.maxLongEdgePx,
                        rotateDegrees = -capturedUiRotation
                    )
                }
                val lockedAspectLabel = when (captureAspect) {
                    CaptureAspect.RATIO_4_3 -> if (isLandscapeCapture) "4:3" else "3:4"
                    CaptureAspect.RATIO_1_1 -> "1:1"
                    CaptureAspect.RATIO_16_9 -> if (isLandscapeCapture) "16:9" else "9:16"
                    CaptureAspect.FULL -> "原比例"
                }
                val meta = FrameMeta(
                    currentZoom = capturedRefZoom,
                    minZoom = minZoom,
                    maxZoom = maxZoom,
                    currentEv = controller.currentEvValue,
                    highlightRatio = exposureStats.highlightRatio,
                    shadowRatio = exposureStats.shadowRatio,
                    rollDegrees = motionState.relativeRollDegrees,
                    viewfinderAspect = uprightAspect,
                    lockedAspectLabel = lockedAspectLabel
                )
                val result = withContext(Dispatchers.IO) {
                    AdvisorEngine(providerConfig).analyzeFrame(jpegBytes, meta)
                }
                isAnalyzing = false
                result.onSuccess { rawAdvice ->
                    val advice = mapAdviceToPortraitView(rawAdvice, capturedUiRotation)
                    onTokenUsed(advice.usageTokens)
                    refLuma = capturedRefLuma
                    refZoom = capturedRefZoom
                    adviceUiRotation = capturedUiRotation
                    trackResult = TrackResult(0f, 0f, 1f, reliable = true)
                    currentAdvice = advice
                    paramsApplied = true
                    showEvIndicator = true
                    previewViewRef?.let { pv ->
                        controller.focusAtNormalized(pv, advice.focusPoint.x, advice.focusPoint.y)
                    }
                    val (moveVecX, moveVecY) = computeTargetMoveVector(advice, capturedUiRotation)
                    val needsMove = hypot(moveVecX.toDouble(), moveVecY.toDouble()) >= 0.05
                    if (needsMove) {
                        guidancePhase = GuidancePhase.ALIGNING
                        // 阶段 1 先仅调节亮度，锁定焦段在 capturedRefZoom 以便像素跟踪 1:1 对齐
                        animateCameraTo(
                            targetZoom = capturedRefZoom,
                            targetEv = advice.evDelta,
                            durationMs = 700
                        )
                    } else {
                        guidancePhase = GuidancePhase.ZOOMING
                        isAutoAdjusting = true
                        animateCameraTo(
                            targetZoom = advice.zoomRatio,
                            targetEv = advice.evDelta,
                            durationMs = 1100
                        )
                        isAutoAdjusting = false
                        enterReadyWithBaseline()
                    }
                }.onFailure { err ->
                    android.util.Log.e("aiCamera", "Smart framing request failed", err)
                    runCatching {
                        java.io.File(context.filesDir, "last_error.txt").writeText(
                            "model=${providerConfig.model}\nbaseUrl=${providerConfig.baseUrl}\n${err.stackTraceToString()}"
                        )
                    }
                    val msg = err.message.orEmpty()
                    toastText = when {
                        err is java.net.SocketTimeoutException || "timeout" in msg.lowercase() ->
                            "模型(${providerConfig.model})响应超时，建议换用 VL 系列"
                        "HTTP 401" in msg || "HTTP 403" in msg -> "密钥无效或无权限(${if ("401" in msg) "401" else "403"})，请检查设置"
                        "HTTP 404" in msg -> "模型名称不可用(404)"
                        "HTTP 400" in msg -> "请求被拒绝(400): ${msg.substringAfter("): ").take(24)}"
                        "HTTP 429" in msg -> "接口限流或余额不足(429)"
                        else -> msg.take(40).ifBlank { "网络或密钥异常，请重试" }
                    }
                }
            } catch (t: Throwable) {
                android.util.Log.e("aiCamera", "Smart framing failed", t)
                isAnalyzing = false
                toastText = "分析失败：${t.message?.take(24) ?: "请重试"}"
            }
        }
    }

    val isFullBleed = captureAspect == CaptureAspect.RATIO_16_9 || captureAspect == CaptureAspect.FULL
    val chromeBarBg = Color.Transparent

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(theme.chromeBg)
    ) {
        val screenWidthPx = with(density) { maxWidth.toPx() }
        val screenHeightPx = with(density) { maxHeight.toPx() }
        val fallbackTopPx = with(density) { 88.dp.roundToPx() }
        val fallbackBottomPx = (screenHeightPx - with(density) { 188.dp.toPx() }).roundToInt()
        val effectiveTopPx = if (topChromeBottomPx > 0) topChromeBottomPx else fallbackTopPx
        val effectiveBottomPx = if (idleBottomChromeTopPx > effectiveTopPx) idleBottomChromeTopPx else fallbackBottomPx
        val middleCenterOffsetY = ((effectiveTopPx + effectiveBottomPx) * 0.5f - screenHeightPx * 0.5f).roundToInt()
        // 固定 4:3 取景画面右下角坐标（任何画幅比例下位置保持不变）
        val fourThreeCenterY = (effectiveTopPx + effectiveBottomPx) * 0.5f
        val fourThreeHeightPx = screenWidthPx * (4f / 3f)
        val fourThreeBottomY = (fourThreeCenterY + fourThreeHeightPx * 0.5f).coerceAtMost(effectiveBottomPx.toFloat())

        // 1. 底层自适应摄影取景窗（4:3 / 1:1 保持满宽，16:9 / 全屏 满宽沉浸无左右黑边）
        val viewfinderModifier = when (captureAspect) {
            CaptureAspect.FULL -> Modifier.fillMaxSize()
            CaptureAspect.RATIO_16_9 -> Modifier
                .fillMaxWidth()
                .aspectRatio(CaptureAspect.RATIO_16_9.ratio)
                .align(Alignment.Center)
            CaptureAspect.RATIO_4_3, CaptureAspect.RATIO_1_1 -> Modifier
                .fillMaxWidth()
                .aspectRatio(captureAspect.ratio)
                .align(Alignment.Center)
                .offset { IntOffset(0, middleCenterOffsetY) }
        }

        Box(
            modifier = viewfinderModifier
                .clipToBounds()
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    LutCameraPreviewView(ctx).apply {
                        previewViewRef = this
                        setLut(activeCubeLut, activeLutIntensity)
                        controller.bind(
                            lifecycleOwner = lifecycleOwner,
                            previewView = this,
                            onExposureStats = { stats -> exposureStats = stats },
                            onZoomRangeReady = { minZ, maxZ ->
                                minZoom = minZ
                                maxZoom = maxZ
                            }
                        )
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            CameraOverlay(
                showGrid = settings.enableGridLines,
                showLevel = settings.enableLevelGuide,
                rollDegrees = motionState.rollDegrees,
                relativeRollDegrees = motionState.relativeRollDegrees,
                uiRotationDegrees = uiRotation,
                advice = currentAdvice,
                displayCropBox = liveCropBox,
                animatedEv = evAnim.value,
                showEvIndicator = showEvIndicator,
                remainingOffset = remainingOffset,
                needsMovementGuide = needsMovementGuide,
                isReadyToShoot = isReadyToShoot
            )
        }

        // 2. 顶层悬浮操控界面与提示层（保证任何画幅下按钮与提示都不重叠、左右零黑边）
        Column(modifier = Modifier.fillMaxSize()) {
            // 2.1 顶部极简栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeBarBg)
                    .statusBarsPadding()
                    .onGloballyPositioned { coords ->
                        topChromeBottomPx = coords.positionInRoot().y.roundToInt() + coords.size.height
                    }
                    .height(48.dp)
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .then(if (isFullBleed) Modifier.background(Color.Black.copy(alpha = 0.28f)) else Modifier)
                        .clickable { flashOn = controller.toggleFlash() }
                ) {
                    FlashIcon(
                        flashOn = flashOn,
                        color = if (flashOn) theme.accent else if (isFullBleed) Color.White else theme.textPrimary.copy(alpha = 0.88f),
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(animatedUiRotation)
                    )
                }

                if (paramsApplied || currentAdvice != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = theme.surfaceBg,
                        modifier = Modifier.clickable {
                            scope.launch {
                                isAutoAdjusting = true
                                animateCameraTo(targetZoom = 1.0f, targetEv = 0.0f, durationMs = 650)
                                isAutoAdjusting = false
                                paramsApplied = false
                                showEvIndicator = false
                                currentAdvice = null
                                guidancePhase = GuidancePhase.IDLE
                                refLuma = null
                                readyRefLuma = null
                                toastText = "已还原默认设置"
                            }
                        }
                    ) {
                        Text(
                            text = "${captureAspect.label} · 还原默认",
                            color = theme.textPrimary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = theme.surfaceBg,
                            modifier = Modifier.clickable { captureAspect = captureAspect.next() }
                        ) {
                            Text(
                                text = captureAspect.label,
                                color = theme.textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = theme.surfaceBg,
                            modifier = Modifier.clickable {
                                timerSeconds = when (timerSeconds) {
                                    0 -> 3
                                    3 -> 5
                                    else -> 0
                                }
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                                    .rotate(if (timerSeconds == 0) animatedUiRotation else 0f)
                            ) {
                                TimerIcon(
                                    active = timerSeconds > 0,
                                    color = if (timerSeconds > 0) theme.accent else theme.textSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                if (timerSeconds > 0) {
                                    Text(
                                        text = "${timerSeconds}s",
                                        color = theme.accent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .then(if (isFullBleed) Modifier.background(Color.Black.copy(alpha = 0.28f)) else Modifier)
                        .clickable(onClick = onOpenSettings)
                ) {
                    SettingsGearIcon(
                        color = if (isFullBleed) Color.White else theme.textPrimary.copy(alpha = 0.9f),
                        modifier = Modifier
                            .size(19.dp)
                            .rotate(animatedUiRotation)
                    )
                }
            }

            // 2.2 中间提示与构图建议安全热区（支持双指捏合触发圆弧滚轮变焦、轻点收起风格弹窗）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .pointerInput(isLutDrawerOpen) {
                        detectTapGestures {
                            if (isLutDrawerOpen) {
                                isLutDrawerOpen = false
                            }
                        }
                    }
                    .pointerInput(minZoom, maxZoom) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (abs(zoom - 1f) > 0.005f) {
                                val next = (controller.currentZoomRatio * zoom).coerceIn(minZoom, maxZoom)
                                currentZoom = controller.setZoomRatio(next)
                                isZoomDialExpanded = true
                                zoomInteractionTick++
                            }
                        }
                    }
            ) {
                val readyGreen = Color(0xFF34D399)
                val liveDirectionHint = rememberLiveGuidanceHint(
                    currentAdvice = currentAdvice,
                    phase = guidancePhase,
                    isAimAligned = isAimAligned,
                    isSubjectLost = isSubjectLost,
                    isTiltAcceptable = isTiltAcceptable,
                    isSteady = motionState.isSteady,
                    initDx = targetMoveX,
                    initDy = targetMoveY,
                    remainingX = remainingX,
                    remainingY = remainingY,
                    remainingDist = remainingDist,
                    uiRotationDegrees = uiRotation
                )
                val topHint: String? = when {
                    toastText != null -> toastText
                    isReadyToShoot -> "✓ 已精准到位，直接按快门"
                    liveDirectionHint != null -> liveDirectionHint
                    showFocusLabel -> "已锁定主体对焦"
                    isLutDrawerOpen && activeStyleItem != null -> "${activeStyleItem.brand} · ${activeStyleItem.name} ${(activeLutIntensity * 100f).roundToInt()}%"
                    settings.enableExposureHint && currentAdvice == null -> exposureStats.plainHint
                    else -> null
                }
                val topHintColor = when {
                    toastText != null -> Color.White
                    isReadyToShoot -> readyGreen
                    else -> theme.accent
                }
                val topPillBg = if (isReadyToShoot && toastText == null) {
                    Color(0xD9064E3B)
                } else {
                    Color.Black.copy(alpha = 0.58f)
                }
                val topHintAlign = when (uiRotation) {
                    90f -> Alignment.CenterEnd
                    -90f -> Alignment.CenterStart
                    180f -> Alignment.BottomCenter
                    else -> Alignment.TopCenter
                }
                val topHintPadding = when (uiRotation) {
                    90f -> Modifier.padding(end = 12.dp)
                    -90f -> Modifier.padding(start = 12.dp)
                    180f -> Modifier.padding(bottom = 14.dp)
                    else -> Modifier.padding(top = 14.dp)
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = topHint != null,
                    enter = fadeIn(animationSpec = tween(260)),
                    exit = fadeOut(animationSpec = tween(260)),
                    modifier = Modifier
                        .align(topHintAlign)
                        .then(topHintPadding)
                        .rotateLayout(uiRotation)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = topPillBg,
                        modifier = Modifier
                            .widthIn(max = 260.dp)
                            .rotate(animatedUiRotation)
                    ) {
                        Text(
                            text = topHint.orEmpty(),
                            color = topHintColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }

                // 底部完整构图建议卡（自动生效、不截断文字、动态展示调参状态，横屏自动跟随旋转）
                val adviceAlign = when (uiRotation) {
                    90f -> Alignment.CenterStart
                    -90f -> Alignment.CenterEnd
                    180f -> Alignment.TopCenter
                    else -> Alignment.BottomCenter
                }
                val adviceOuterModifier = when {
                    abs(uiRotation) == 90f -> Modifier
                        .align(adviceAlign)
                        .padding(horizontal = 10.dp)
                        .rotateLayout(uiRotation)
                    else -> Modifier
                        .align(adviceAlign)
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = currentAdvice != null,
                    enter = fadeIn(animationSpec = tween(320)),
                    exit = fadeOut(animationSpec = tween(260)),
                    modifier = adviceOuterModifier
                ) {
                    currentAdvice?.let { advice ->
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = theme.adviceBarBg,
                            border = BorderStroke(0.8.dp, theme.adviceBarBorder),
                            modifier = (if (abs(uiRotation) == 90f) Modifier.widthIn(max = 256.dp) else Modifier.fillMaxWidth())
                                .rotate(animatedUiRotation)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = advice.moveHint,
                                        color = if (theme.isLight) Color(0xFF1A1A1A) else Color.White,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        lineHeight = 18.sp,
                                        maxLines = 3
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = if (isAutoAdjusting) {
                                            "正在自动调参 · ${advice.plainParamSummary}"
                                        } else {
                                            "✓ 已自动调参 · ${advice.plainParamSummary}"
                                        },
                                        color = theme.accent,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = theme.surfaceElevated,
                                    modifier = Modifier.clickable {
                                        scope.launch {
                                            isAutoAdjusting = true
                                            animateCameraTo(targetZoom = 1.0f, targetEv = 0.0f, durationMs = 600)
                                            isAutoAdjusting = false
                                            currentAdvice = null
                                            guidancePhase = GuidancePhase.IDLE
                                            refLuma = null
                                            readyRefLuma = null
                                            paramsApplied = false
                                            showEvIndicator = false
                                            toastText = "已撤销自动调参"
                                        }
                                    }
                                ) {
                                    Text(
                                        text = "撤销",
                                        color = theme.textPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "×",
                                    color = theme.textSecondary,
                                    fontSize = 18.sp,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable {
                                            currentAdvice = null
                                            guidancePhase = GuidancePhase.IDLE
                                            refLuma = null
                                            readyRefLuma = null
                                            showEvIndicator = false
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                // 倒计时大字提示
                if (countdownRemaining > 0) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = countdownRemaining.toString(),
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 72.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.rotate(animatedUiRotation)
                        )
                    }
                }
            }

            // 2.3 底部单手拇指操控区（vivo X200 Pro mini 6.31" 黄金热区）
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(chromeBarBg)
                    .onGloballyPositioned { coords ->
                        if (!isLutDrawerOpen) {
                            idleBottomChromeTopPx = coords.positionInRoot().y.roundToInt()
                        }
                    }
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
            // 展开风格弹窗时在快门上方平滑切换显示色彩风格抽屉，并临时隐藏变焦条
            if (isLutDrawerOpen) {
                LutStyleDrawer(
                    styles = drawerStyles,
                    activeStyleId = activeStyleItem?.id,
                    activeIntensity = activeLutIntensity,
                    repository = lutRepository,
                    onSelectStyle = { style ->
                        if (style == null) {
                            onActiveLutChanged(null)
                            activeLutIntensity = 1.0f
                        } else {
                            onActiveLutChanged(style.id)
                            activeLutIntensity = style.lastIntensity
                        }
                    },
                    onIntensityChanged = { value ->
                        activeLutIntensity = value
                        activeStyleItem?.let { item ->
                            lutRepository.updateStyleIntensity(item.id, value)
                            drawerStyles = lutRepository.loadDrawerStyles()
                        }
                    },
                    onOpenLibrary = {
                        isLutDrawerOpen = false
                        onOpenLutLibrary()
                    },
                    onCollapse = { isLutDrawerOpen = false }
                )
            } else {
                // vivo 原生风格半圆弧形滚轮焦段条（支持 0.6x ~ 100x 硬件全倍率平滑滑动）
                VivoZoomControl(
                    currentZoom = currentZoom,
                    minZoom = minZoom,
                    maxZoom = maxZoom,
                    expanded = isZoomDialExpanded,
                    uiRotationDegrees = animatedUiRotation,
                    onExpandedChange = { isZoomDialExpanded = it },
                    onZoomChanged = { target ->
                        currentZoom = controller.setZoomRatio(target)
                    },
                    onAnimateZoomTo = { target ->
                        scope.launch {
                            animateCameraTo(
                                targetZoom = target,
                                targetEv = controller.currentEvValue,
                                durationMs = 420
                            )
                        }
                    },
                    onInteractionTick = { zoomInteractionTick++ }
                )
            }

            // 底部三键：相册 | 经典快门 | 帮我构图
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // 相册入口（实时显示刚拍照片缩略图）
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(theme.surfaceBg)
                        .border(1.dp, theme.divider, RoundedCornerShape(12.dp))
                        .clickable {
                            val intent = if (lastSavedUri != null) {
                                Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(lastSavedUri, "image/*")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            } else {
                                Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                            }
                            runCatching { context.startActivity(intent) }
                        }
                ) {
                    val thumb = lastThumbBitmap
                    if (thumb != null) {
                        Image(
                            bitmap = thumb,
                            contentDescription = "最新照片",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .rotate(animatedUiRotation)
                        )
                    } else {
                        AlbumPlaceholderIcon(
                            color = theme.textSecondary,
                            modifier = Modifier
                                .size(22.dp)
                                .rotate(animatedUiRotation)
                        )
                    }
                }

                // 经典实体感快门（支持定时倒计时、落位翠绿呼吸脉冲、所见即所得裁切保存）
                val activeShutterColor = when {
                    isReadyToShoot -> Color(0xFF34D399)
                    paramsApplied -> theme.accent
                    else -> theme.shutterRing
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(72.dp)
                        .scale(if (isReadyToShoot) shutterPulseScale else 1.0f)
                        .clip(CircleShape)
                        .border(
                            width = if (isReadyToShoot) 3.5.dp else 3.dp,
                            color = activeShutterColor,
                            shape = CircleShape
                        )
                        .clickable(enabled = countdownRemaining == 0) {
                            fun executeShot() {
                                val activeAdvice = currentAdvice
                                val pv = previewViewRef
                                val activeRatio = if (pv != null && pv.width > 0 && pv.height > 0) {
                                    pv.width.toFloat() / pv.height.toFloat()
                                } else {
                                    captureAspect.ratio
                                }
                                val visibleSensorBox = computeVisibleSensorBox(activeRatio)
                                val activeInnerBox = liveCropBox ?: activeAdvice?.cropBox
                                val effectiveCropBox = if (activeAdvice != null && activeInnerBox != null) {
                                    val boxW = activeInnerBox.x2 - activeInnerBox.x1
                                    val boxH = activeInnerBox.y2 - activeInnerBox.y1
                                    if (boxW >= 0.94f && boxH >= 0.94f) {
                                        visibleSensorBox
                                    } else {
                                        visibleSensorBox?.let { outer -> composeCropBoxes(outer, activeInnerBox) }
                                            ?: activeInnerBox
                                    }
                                } else {
                                    visibleSensorBox
                                }
                                controller.takePhoto(
                                    cropBox = effectiveCropBox,
                                    lut = activeCubeLut,
                                    lutIntensity = activeLutIntensity,
                                    onSaved = { uri ->
                                        lastSavedUri = uri
                                        toastText = when {
                                            activeAdvice != null && activeStyleItem != null ->
                                                "已按${captureAspect.label}构图与${activeStyleItem.brand}风格保存"
                                            activeAdvice != null ->
                                                "已按${captureAspect.label}构图框保存到相册"
                                            activeStyleItem != null ->
                                                "已按「${activeStyleItem.brand} · ${activeStyleItem.name}」保存到相册"
                                            else -> "已保存到相册"
                                        }
                                    },
                                    onError = { msg -> toastText = msg }
                                )
                            }
                            if (timerSeconds > 0) {
                                scope.launch {
                                    for (sec in timerSeconds downTo 1) {
                                        countdownRemaining = sec
                                        delay(1000L)
                                    }
                                    countdownRemaining = 0
                                    executeShot()
                                }
                            } else {
                                executeShot()
                            }
                        }
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(theme.shutterFill)
                    ) {
                        theme.shutterInnerDot?.let { dotColor ->
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                        }
                    }
                }

                // 智能构图（原生取景框纯图标按钮，无文字、无霓虹渐变）
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(theme.surfaceBg)
                        .border(
                            width = 1.2.dp,
                            color = if (currentAdvice != null || isAnalyzing) theme.accent else theme.accent.copy(alpha = 0.78f),
                            shape = CircleShape
                        )
                        .clickable(enabled = !isAnalyzing) { triggerSmartFraming() }
                ) {
                    if (isAnalyzing) {
                        CircularProgressIndicator(
                            color = theme.accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(22.dp)
                        )
                    } else {
                        SmartFramingIcon(
                            hasAdvice = currentAdvice != null,
                            color = theme.accent,
                            modifier = Modifier
                                .size(24.dp)
                                .rotate(animatedUiRotation)
                        )
                    }
                }
            }
            }
        }

        // 3. 最高层级悬浮「色彩风格」入口：无论何种画幅，坐标永久固定在 4:3 取景窗右下角且不被手势层遮挡
        if (!isLutDrawerOpen && currentAdvice == null) {
            val isStyleActive = activeStyleItem != null
            val btnSizeDp = 42.dp
            val marginDp = 14.dp
            val btnSizePx = with(density) { btnSizeDp.toPx() }
            val marginPx = with(density) { marginDp.toPx() }
            val topOffsetPx = (fourThreeBottomY - btnSizePx - marginPx).coerceAtLeast(effectiveTopPx.toFloat())
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        IntOffset(
                            x = -marginPx.roundToInt(),
                            y = topOffsetPx.roundToInt()
                        )
                    }
                    .size(btnSizeDp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.54f))
                    .border(
                        width = if (isStyleActive) 1.4.dp else 1.dp,
                        color = if (isStyleActive) theme.accent else Color.White.copy(alpha = 0.36f),
                        shape = CircleShape
                    )
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        isLutDrawerOpen = true
                    }
            ) {
                LutStyleIcon(
                    active = isStyleActive,
                    color = Color.White.copy(alpha = 0.92f),
                    accentColor = theme.accent,
                    modifier = Modifier
                        .size(22.dp)
                        .rotate(animatedUiRotation)
                )
            }
        }
    }
}

private fun Modifier.rotateLayout(degrees: Float): Modifier {
    if (abs(degrees) != 90f) return this
    return this.layout { measurable, constraints ->
        val placeable = measurable.measure(
            constraints.copy(
                minWidth = 0,
                minHeight = 0,
                maxWidth = constraints.maxHeight,
                maxHeight = constraints.maxWidth
            )
        )
        layout(placeable.height, placeable.width) {
            placeable.place(
                x = (placeable.height - placeable.width) / 2,
                y = (placeable.width - placeable.height) / 2
            )
        }
    }
}

private fun mapAdviceToPortraitView(advice: PhotoAdvice, uiRotationDegrees: Float): PhotoAdvice {
    if (uiRotationDegrees == 0f) return advice
    val b = advice.cropBox
    val fp = advice.focusPoint
    val mappedBox = when (uiRotationDegrees) {
        90f -> NormalizedBox(
            x1 = (1f - b.y2).coerceIn(0f, 1f),
            y1 = b.x1.coerceIn(0f, 1f),
            x2 = (1f - b.y1).coerceIn(0f, 1f),
            y2 = b.x2.coerceIn(0f, 1f)
        )
        -90f -> NormalizedBox(
            x1 = b.y1.coerceIn(0f, 1f),
            y1 = (1f - b.x2).coerceIn(0f, 1f),
            x2 = b.y2.coerceIn(0f, 1f),
            y2 = (1f - b.x1).coerceIn(0f, 1f)
        )
        else -> NormalizedBox(
            x1 = (1f - b.x2).coerceIn(0f, 1f),
            y1 = (1f - b.y2).coerceIn(0f, 1f),
            x2 = (1f - b.x1).coerceIn(0f, 1f),
            y2 = (1f - b.y1).coerceIn(0f, 1f)
        )
    }
    val mappedFocus = when (uiRotationDegrees) {
        90f -> NormalizedPoint(x = (1f - fp.y).coerceIn(0f, 1f), y = fp.x.coerceIn(0f, 1f))
        -90f -> NormalizedPoint(x = fp.y.coerceIn(0f, 1f), y = (1f - fp.x).coerceIn(0f, 1f))
        else -> NormalizedPoint(x = (1f - fp.x).coerceIn(0f, 1f), y = (1f - fp.y).coerceIn(0f, 1f))
    }
    return advice.copy(cropBox = mappedBox, focusPoint = mappedFocus)
}

private fun rotateVectorToPortrait(vx: Float, vy: Float, uiRotationDegrees: Float): Pair<Float, Float> {
    return when (uiRotationDegrees) {
        90f -> -vy to vx
        -90f -> vy to -vx
        180f, -180f -> -vx to -vy
        else -> vx to vy
    }
}

private fun rotateVectorFromPortrait(vx: Float, vy: Float, uiRotationDegrees: Float): Pair<Float, Float> {
    return when (uiRotationDegrees) {
        90f -> vy to -vx
        -90f -> -vy to vx
        180f, -180f -> -vx to -vy
        else -> vx to vy
    }
}

private fun computeTargetMoveVector(advice: PhotoAdvice, uiRotationDegrees: Float = 0f): Pair<Float, Float> {
    val initDx = ((advice.cropBox.x1 + advice.cropBox.x2) * 0.5f) - 0.5f
    val initDy = ((advice.cropBox.y1 + advice.cropBox.y2) * 0.5f) - 0.5f
    val hint = advice.moveHint

    val hintDx = when {
        "左移" in hint || "往左" in hint || "向左" in hint || "偏左" in hint || "左下" in hint || "左上" in hint || ("左" in hint && ("调" in hint || "移" in hint || "挪" in hint)) -> -0.09f
        "右移" in hint || "往右" in hint || "向右" in hint || "偏右" in hint || "右下" in hint || "右上" in hint || ("右" in hint && ("调" in hint || "移" in hint || "挪" in hint)) -> 0.09f
        else -> 0f
    }
    val hintDy = when {
        "上移" in hint || "往上" in hint || "向上" in hint || "抬高" in hint || "略仰" in hint || "左上" in hint || "右上" in hint || ("上" in hint && ("调" in hint || "移" in hint || "挪" in hint)) -> -0.09f
        "下移" in hint || "往下" in hint || "向下" in hint || "压低" in hint || "略俯" in hint || "左下" in hint || "右下" in hint || ("下" in hint && ("调" in hint || "移" in hint || "挪" in hint)) -> 0.09f
        else -> 0f
    }

    val (rotHintDx, rotHintDy) = rotateVectorToPortrait(hintDx, hintDy, uiRotationDegrees)
    val targetX = if (abs(initDx) >= 0.055f) initDx else rotHintDx
    val targetY = if (abs(initDy) >= 0.055f) initDy else rotHintDy
    return targetX to targetY
}

private fun computeLiveCropBox(
    adviceBox: NormalizedBox,
    phase: GuidancePhase,
    didAlignToCenter: Boolean,
    trackResult: TrackResult,
    currentZoom: Float,
    refZoom: Float
): NormalizedBox {
    return when (phase) {
        GuidancePhase.ALIGNING -> {
            if (!trackResult.reliable) return adviceBox
            val bw = adviceBox.x2 - adviceBox.x1
            val bh = adviceBox.y2 - adviceBox.y1
            val cx = (((adviceBox.x1 + adviceBox.x2) * 0.5f) + trackResult.shiftX)
                .coerceIn(bw * 0.5f + 0.02f, 0.98f - bw * 0.5f)
            val cy = (((adviceBox.y1 + adviceBox.y2) * 0.5f) + trackResult.shiftY)
                .coerceIn(bh * 0.5f + 0.02f, 0.98f - bh * 0.5f)
            NormalizedBox(
                x1 = (cx - bw * 0.5f).coerceIn(0.02f, 0.96f),
                y1 = (cy - bh * 0.5f).coerceIn(0.02f, 0.96f),
                x2 = (cx + bw * 0.5f).coerceIn(0.04f, 0.98f),
                y2 = (cy + bh * 0.5f).coerceIn(0.04f, 0.98f)
            )
        }
        GuidancePhase.ZOOMING, GuidancePhase.READY -> {
            val scale = (currentZoom / refZoom.coerceAtLeast(0.5f)).coerceAtLeast(1f)
            val bw = ((adviceBox.x2 - adviceBox.x1) * scale).coerceAtMost(0.96f)
            val bh = ((adviceBox.y2 - adviceBox.y1) * scale).coerceAtMost(0.96f)
            val baseCx = if (didAlignToCenter) 0.5f else (adviceBox.x1 + adviceBox.x2) * 0.5f
            val baseCy = if (didAlignToCenter) 0.5f else (adviceBox.y1 + adviceBox.y2) * 0.5f
            val dx = if (phase == GuidancePhase.READY && trackResult.reliable) trackResult.shiftX else 0f
            val dy = if (phase == GuidancePhase.READY && trackResult.reliable) trackResult.shiftY else 0f
            val cx = (baseCx + dx).coerceIn(bw * 0.5f + 0.02f, 0.98f - bw * 0.5f)
            val cy = (baseCy + dy).coerceIn(bh * 0.5f + 0.02f, 0.98f - bh * 0.5f)
            NormalizedBox(
                x1 = (cx - bw * 0.5f).coerceIn(0.02f, 0.96f),
                y1 = (cy - bh * 0.5f).coerceIn(0.02f, 0.96f),
                x2 = (cx + bw * 0.5f).coerceIn(0.04f, 0.98f),
                y2 = (cy + bh * 0.5f).coerceIn(0.04f, 0.98f)
            )
        }
        GuidancePhase.IDLE -> adviceBox
    }
}

private fun rememberLiveGuidanceHint(
    currentAdvice: PhotoAdvice?,
    phase: GuidancePhase,
    isAimAligned: Boolean,
    isSubjectLost: Boolean,
    isTiltAcceptable: Boolean,
    isSteady: Boolean,
    initDx: Float,
    initDy: Float,
    remainingX: Float,
    remainingY: Float,
    remainingDist: Float,
    uiRotationDegrees: Float = 0f
): String? {
    if (currentAdvice == null) return null
    if (phase == GuidancePhase.ZOOMING) return "已对齐主体，正在平滑变焦…"
    if (isSubjectLost) return "主体已偏离画面，请移回原目标"
    val (uInitDx, uInitDy) = rotateVectorFromPortrait(initDx, initDy, uiRotationDegrees)
    val (uRemX, uRemY) = rotateVectorFromPortrait(remainingX, remainingY, uiRotationDegrees)
    if (!isAimAligned && (phase == GuidancePhase.ALIGNING || phase == GuidancePhase.READY)) {
        if (phase == GuidancePhase.READY) {
            return if (abs(uRemX) >= abs(uRemY)) {
                if (uRemX < 0f) "画面偏了，往左移回构图位置" else "画面偏了，往右移回构图位置"
            } else {
                if (uRemY < 0f) "画面偏了，略往上移回构图位置" else "画面偏了，略往下移回构图位置"
            }
        }
        if (remainingDist <= 0.10f) return "就快对齐中心圆环了，微调一下"
        return if (abs(uRemX) >= abs(uRemY)) {
            if (uRemX < 0f) {
                if (uInitDx > 0.03f) "右移过头了，往左回一点" else "继续往左移，对准目标圆环"
            } else {
                if (uInitDx < -0.03f) "左移过头了，往右回一点" else "继续往右移，对准目标圆环"
            }
        } else {
            if (uRemY < 0f) {
                if (uInitDy > 0.03f) "往下太过了，镜头略往上移" else "镜头略抬高/上移，对准目标圆环"
            } else {
                if (uInitDy < -0.03f) "抬太高了，镜头略往下移" else "镜头略压低/下移，对准目标圆环"
            }
        }
    }
    if (!isTiltAcceptable) return "画面有点歪，端平手机"
    if (phase == GuidancePhase.ALIGNING && isAimAligned && !isSteady) return "已对准主体，稳住手机"
    if (phase == GuidancePhase.READY && !isSteady) return "稳住手机即可拍"
    return null
}

private fun computeVisibleSensorBox(targetRatio: Float): NormalizedBox? {
    val sensorRatio = 3f / 4f
    return when {
        abs(targetRatio - sensorRatio) < 0.02f -> null
        targetRatio > sensorRatio -> {
            val visibleH = (sensorRatio / targetRatio).coerceIn(0.2f, 1f)
            val margin = (1f - visibleH) / 2f
            NormalizedBox(0f, margin, 1f, 1f - margin)
        }
        else -> {
            val visibleW = (targetRatio / sensorRatio).coerceIn(0.2f, 1f)
            val margin = (1f - visibleW) / 2f
            NormalizedBox(margin, 0f, 1f - margin, 1f)
        }
    }
}

private fun composeCropBoxes(outer: NormalizedBox, inner: NormalizedBox): NormalizedBox {
    val outerW = (outer.x2 - outer.x1).coerceAtLeast(0.05f)
    val outerH = (outer.y2 - outer.y1).coerceAtLeast(0.05f)
    return NormalizedBox(
        x1 = (outer.x1 + inner.x1 * outerW).coerceIn(0f, 1f),
        y1 = (outer.y1 + inner.y1 * outerH).coerceIn(0f, 1f),
        x2 = (outer.x1 + inner.x2 * outerW).coerceIn(0f, 1f),
        y2 = (outer.y1 + inner.y2 * outerH).coerceIn(0f, 1f)
    )
}

private fun queryLatestAiCameraUri(context: Context): Uri? {
    return runCatching {
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("%aiCamera%")
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            sortOrder
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
                ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            } else {
                null
            }
        }
    }.getOrNull()
}

private fun loadThumbnailBitmap(context: Context, uri: Uri): ImageBitmap? {
    return runCatching {
        val resolver = context.contentResolver
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, boundsOpts) }
        val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
        var sample = 1
        while (maxDim / sample > 240) sample *= 2

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
            ?: return null

        val orientation = resolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL

        val rotated = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> rotateBitmap(raw, 90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> rotateBitmap(raw, 180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> rotateBitmap(raw, 270f)
            else -> raw
        }
        val size = min(rotated.width, rotated.height)
        val x = (rotated.width - size) / 2
        val y = (rotated.height - size) / 2
        val square = Bitmap.createBitmap(rotated, x, y, size, size)
        if (rotated !== raw) raw.recycle()
        if (square !== rotated) rotated.recycle()
        square.asImageBitmap()
    }.getOrNull()
}

private fun rotateBitmap(src: Bitmap, degrees: Float): Bitmap {
    val m = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
}
