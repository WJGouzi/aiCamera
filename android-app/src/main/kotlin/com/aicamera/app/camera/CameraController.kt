package com.aicamera.app.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.View
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.aicamera.app.lut.CubeLut
import com.aicamera.app.lut.CubeLutProcessor
import com.aicamera.app.offline.ExposureStats
import com.aicamera.app.offline.YuvExposureAnalyzer
import com.aicamera.core.model.NormalizedBox
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * CameraX 极简控制器：
 * 负责 4:3 预览（OpenGL ES 3.0 3D LUT 管线）、焦段切换（适配 vivo X200 Pro mini 0.6/1x/2x/3x）、
 * 曝光补偿、对焦测光与相册保存（支持按取景框裁切 + 3D LUT 成片映射保存）。
 */
class CameraController(private val context: Context) {

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var flashMode: Int = ImageCapture.FLASH_MODE_OFF

    var minZoomRatio: Float = 0.6f
        private set
    var maxZoomRatio: Float = 10.0f
        private set
    var currentZoomRatio: Float = 1.0f
        private set
    var currentEvValue: Float = 0.0f
        private set

    @OptIn(ExperimentalCamera2Interop::class)
    fun bind(
        lifecycleOwner: LifecycleOwner,
        previewView: LutCameraPreviewView,
        onExposureStats: (ExposureStats) -> Unit,
        onZoomRangeReady: (Float, Float) -> Unit,
        onFacesDetected: (List<NormalizedBox>) -> Unit = {}
    ) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            var sensorActiveArray: Rect? = null
            var sensorOrientation = 90
            var lastFaceEmitMs = 0L

            @Suppress("DEPRECATION")
            val previewBuilder = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)

            // 端侧 0 Token / 0 GMS 硬件人脸检测先验
            val ext = Camera2Interop.Extender(previewBuilder)
            ext.setCaptureRequestOption(
                CaptureRequest.STATISTICS_FACE_DETECT_MODE,
                CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
            )
            ext.setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    val now = System.currentTimeMillis()
                    if (now - lastFaceEmitMs < 300L) return
                    lastFaceEmitMs = now
                    val faces = extractNormalizedFaces(result, sensorActiveArray, sensorOrientation)
                    onFacesDetected(faces)
                }
            })

            val preview = previewBuilder.build()
                .also { it.setSurfaceProvider(previewView) }

            @Suppress("DEPRECATION")
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setFlashMode(flashMode)
                .build()
            imageCapture = capture

            @Suppress("DEPRECATION")
            val analysis = ImageAnalysis.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(analysisExecutor, YuvExposureAnalyzer(onExposureStats)) }

            runCatching {
                provider.unbindAll()
                val bound = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    capture,
                    analysis
                )
                camera = bound
                runCatching {
                    val cam2Info = Camera2CameraInfo.from(bound.cameraInfo)
                    sensorActiveArray = cam2Info.getCameraCharacteristic(
                        CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
                    )
                    sensorOrientation = cam2Info.getCameraCharacteristic(
                        CameraCharacteristics.SENSOR_ORIENTATION
                    ) ?: 90
                }
                bound.cameraInfo.zoomState.observe(lifecycleOwner) { zoomState ->
                    minZoomRatio = zoomState.minZoomRatio
                    maxZoomRatio = zoomState.maxZoomRatio
                    currentZoomRatio = zoomState.zoomRatio
                    onZoomRangeReady(minZoomRatio, maxZoomRatio)
                }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun extractNormalizedFaces(
        result: TotalCaptureResult,
        activeArray: Rect?,
        sensorOrientation: Int
    ): List<NormalizedBox> {
        return runCatching {
            val faces = result.get(CaptureResult.STATISTICS_FACES) ?: return emptyList()
            if (faces.isEmpty()) return emptyList()
            val cropRect = result.get(CaptureResult.SCALER_CROP_REGION) ?: activeArray ?: return emptyList()
            val cw = cropRect.width().toFloat().coerceAtLeast(1f)
            val ch = cropRect.height().toFloat().coerceAtLeast(1f)

            faces.take(4).mapNotNull { face ->
                val b = face.bounds
                val sx1 = ((b.left - cropRect.left) / cw).coerceIn(0f, 1f)
                val sy1 = ((b.top - cropRect.top) / ch).coerceIn(0f, 1f)
                val sx2 = ((b.right - cropRect.left) / cw).coerceIn(0f, 1f)
                val sy2 = ((b.bottom - cropRect.top) / ch).coerceIn(0f, 1f)
                if (sx2 <= sx1 || sy2 <= sy1) return@mapNotNull null

                // 将传感器坐标系映射到竖屏正向取景坐标系（后置摄像头通常 sensorOrientation = 90）
                val portraitBox = when (sensorOrientation) {
                    90 -> NormalizedBox(
                        x1 = (1f - sy2).coerceIn(0f, 1f),
                        y1 = sx1.coerceIn(0f, 1f),
                        x2 = (1f - sy1).coerceIn(0f, 1f),
                        y2 = sx2.coerceIn(0f, 1f)
                    )
                    270 -> NormalizedBox(
                        x1 = sy1.coerceIn(0f, 1f),
                        y1 = (1f - sx2).coerceIn(0f, 1f),
                        x2 = sy2.coerceIn(0f, 1f),
                        y2 = (1f - sx1).coerceIn(0f, 1f)
                    )
                    180 -> NormalizedBox(
                        x1 = (1f - sx2).coerceIn(0f, 1f),
                        y1 = (1f - sy2).coerceIn(0f, 1f),
                        x2 = (1f - sx1).coerceIn(0f, 1f),
                        y2 = (1f - sy1).coerceIn(0f, 1f)
                    )
                    else -> NormalizedBox(sx1, sy1, sx2, sy2)
                }
                if (portraitBox.x2 - portraitBox.x1 < 0.02f || portraitBox.y2 - portraitBox.y1 < 0.02f) {
                    null
                } else {
                    portraitBox
                }
            }
        }.getOrDefault(emptyList())
    }

    fun toggleFlash(): Boolean {
        flashMode = if (flashMode == ImageCapture.FLASH_MODE_OFF) {
            ImageCapture.FLASH_MODE_ON
        } else {
            ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
        return flashMode == ImageCapture.FLASH_MODE_ON
    }

    fun setZoomRatio(targetRatio: Float): Float {
        val cam = camera ?: return currentZoomRatio
        val clamped = targetRatio.coerceIn(minZoomRatio, maxZoomRatio)
        cam.cameraControl.setZoomRatio(clamped)
        currentZoomRatio = clamped
        return clamped
    }

    fun applyExposureDelta(evDelta: Float) {
        val cam = camera ?: return
        val expState = cam.cameraInfo.exposureState
        if (!expState.isExposureCompensationSupported) return
        val step = expState.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val range = expState.exposureCompensationRange
        val targetIndex = (evDelta / step).roundToInt().coerceIn(range.lower, range.upper)
        cam.cameraControl.setExposureCompensationIndex(targetIndex)
        currentEvValue = targetIndex * step
    }

    fun focusAtNormalized(view: View, normX: Float, normY: Float) {
        val cam = camera ?: return
        val display = view.display ?: return
        if (view.width <= 0 || view.height <= 0) return
        val x = normX.coerceIn(0.05f, 0.95f) * view.width
        val y = normY.coerceIn(0.05f, 0.95f) * view.height
        val factory = DisplayOrientedMeteringPointFactory(
            display,
            cam.cameraInfo,
            view.width.toFloat(),
            view.height.toFloat()
        )
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun resetParameters() {
        setZoomRatio(1.0f)
        applyExposureDelta(0.0f)
    }

    /**
     * AI 构图抓帧：从 GL 离屏 FBO 抓取未套用 LUT 的原始预览帧（确保黑白/偏色 LUT 不影响构图与光影判断）
     */
    fun captureOriginalBitmapForAi(previewView: LutCameraPreviewView): Bitmap? {
        return previewView.captureOriginalBitmap() ?: previewView.bitmap
    }

    /**
     * 可在后台线程安全执行：将抓到的预览帧按当前握持朝向旋正后缩放压缩至 512px JPEG（约 25~40KB），用于低 Token 云端构图分析
     */
    fun compressBitmapToJpeg(
        bitmap: Bitmap,
        maxLongEdgePx: Int = 512,
        jpegQuality: Int = 65,
        rotateDegrees: Float = 0f
    ): ByteArray {
        val upright = if (rotateDegrees != 0f) {
            val m = Matrix().apply { postRotate(rotateDegrees) }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        } else {
            bitmap
        }
        val longEdge = max(upright.width, upright.height)
        val scale = if (longEdge > maxLongEdgePx) maxLongEdgePx.toFloat() / longEdge else 1f
        val targetW = max(1, (upright.width * scale).roundToInt())
        val targetH = max(1, (upright.height * scale).roundToInt())

        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(upright, targetW, targetH, true)
        } else {
            upright
        }

        return try {
            ByteArrayOutputStream().use { baos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(30, 95), baos)
                baos.toByteArray()
            }
        } finally {
            if (scaled !== upright) scaled.recycle()
            if (upright !== bitmap) upright.recycle()
            bitmap.recycle()
        }
    }

    fun takePhoto(
        cropBox: NormalizedBox? = null,
        lut: CubeLut? = null,
        lutIntensity: Float = 1.0f,
        uiRotationDegrees: Float = 0f,
        onSaved: (Uri) -> Unit,
        onError: (String) -> Unit
    ) {
        val capture = imageCapture ?: run {
            onError("相机尚未就绪")
            return
        }
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val name = "aiCamera_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA)
            .format(System.currentTimeMillis())

        val hasLut = lut != null && lutIntensity > 0.001f
        val needsOrientationFix = uiRotationDegrees != 0f
        if (cropBox == null && !hasLut && !needsOrientationFix) {
            val contentValues = buildMediaStoreValues(name)
            val outputOptions = ImageCapture.OutputFileOptions.Builder(
                context.contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                contentValues
            ).build()

            capture.takePicture(
                outputOptions,
                mainExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        outputFileResults.savedUri?.let(onSaved) ?: onError("保存完成但未返回相册地址")
                    }

                    override fun onError(exception: ImageCaptureException) {
                        onError(exception.message ?: "拍照失败")
                    }
                }
            )
            return
        }

        // 有取景框裁切或开启 3D LUT 时：拍全幅临时图，旋正 + 裁切 + 套用 LUT 后写入系统相册（默认仅保存风格成片）
        val tempFile = File(context.cacheDir, "raw_${System.currentTimeMillis()}.jpg")
        val tempOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        capture.takePicture(
            tempOptions,
            ioExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    try {
                        val savedUri = processAndSaveToGallery(
                            tempFile = tempFile,
                            cropBox = cropBox,
                            lut = if (hasLut) lut else null,
                            lutIntensity = lutIntensity,
                            uiRotationDegrees = uiRotationDegrees,
                            displayName = name
                        )
                        mainExecutor.execute { onSaved(savedUri) }
                    } catch (t: Throwable) {
                        mainExecutor.execute { onError(t.message ?: "处理保存失败") }
                    } finally {
                        tempFile.delete()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    tempFile.delete()
                    mainExecutor.execute { onError(exception.message ?: "拍照失败") }
                }
            }
        )
    }

    private fun buildMediaStoreValues(displayName: String): ContentValues {
        return ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/aiCamera")
            }
        }
    }

    private fun processAndSaveToGallery(
        tempFile: File,
        cropBox: NormalizedBox?,
        lut: CubeLut?,
        lutIntensity: Float,
        uiRotationDegrees: Float,
        displayName: String
    ): Uri {
        val orientation = ExifInterface(tempFile.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
        val decoded = BitmapFactory.decodeFile(tempFile.absolutePath)
            ?: throw IllegalStateException("无法解码拍摄照片")
        val upright = rotateIfNeeded(decoded, orientation)

        var cropped: Bitmap? = null
        var graded: Bitmap? = null
        var orientedFinal: Bitmap? = null
        try {
            val afterCrop = if (cropBox != null) {
                val w = upright.width
                val h = upright.height
                val left = (cropBox.x1 * w).roundToInt().coerceIn(0, max(0, w - 16))
                val top = (cropBox.y1 * h).roundToInt().coerceIn(0, max(0, h - 16))
                val right = (cropBox.x2 * w).roundToInt().coerceIn(left + 16, w)
                val bottom = (cropBox.y2 * h).roundToInt().coerceIn(top + 16, h)
                Bitmap.createBitmap(upright, left, top, right - left, bottom - top).also {
                    cropped = it
                }
            } else {
                upright
            }

            val afterLut = if (lut != null && lutIntensity > 0.001f) {
                CubeLutProcessor.applyToBitmap(afterCrop, lut, lutIntensity).also {
                    graded = it
                }
            } else {
                afterCrop
            }

            // 横屏/倒置拍摄时按握持重力朝向旋正物理像素，保证竖屏查看相册与左下角预览缩略图均为正向
            val finalBitmap = if (uiRotationDegrees != 0f) {
                val matrix = Matrix().apply { postRotate(-uiRotationDegrees) }
                Bitmap.createBitmap(
                    afterLut, 0, 0, afterLut.width, afterLut.height, matrix, true
                ).also { orientedFinal = it }
            } else {
                afterLut
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                buildMediaStoreValues(displayName)
            ) ?: throw IllegalStateException("相册写入失败")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    if (!finalBitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                        throw IllegalStateException("图片压缩写入失败")
                    }
                } ?: throw IllegalStateException("无法打开相册输出流")
                return uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } finally {
            if (orientedFinal != null && orientedFinal !== graded && orientedFinal !== cropped && orientedFinal !== upright) {
                orientedFinal?.recycle()
            }
            if (graded != null && graded !== cropped && graded !== upright) graded?.recycle()
            if (cropped != null && cropped !== upright) cropped?.recycle()
            if (upright !== decoded) decoded.recycle()
            if (!upright.isRecycled) upright.recycle()
        }
    }

    private fun rotateIfNeeded(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun release() {
        analysisExecutor.shutdown()
        ioExecutor.shutdown()
    }
}
