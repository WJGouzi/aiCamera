package com.aicamera.app.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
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
 * 负责 4:3 预览、焦段切换（适配 vivo X200 Pro mini 0.6/1x/2x/3x）、曝光补偿、对焦测光与相册保存（支持按取景框裁切保存）。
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

    fun bind(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        onExposureStats: (ExposureStats) -> Unit,
        onZoomRangeReady: (Float, Float) -> Unit
    ) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            @Suppress("DEPRECATION")
            val preview = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .build()
                .also { it.surfaceProvider = previewView.surfaceProvider }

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
                bound.cameraInfo.zoomState.observe(lifecycleOwner) { zoomState ->
                    minZoomRatio = zoomState.minZoomRatio
                    maxZoomRatio = zoomState.maxZoomRatio
                    currentZoomRatio = zoomState.zoomRatio
                    onZoomRangeReady(minZoomRatio, maxZoomRatio)
                }
            }
        }, ContextCompat.getMainExecutor(context))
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

    fun focusAtNormalized(previewView: PreviewView, normX: Float, normY: Float) {
        val cam = camera ?: return
        val x = normX.coerceIn(0.05f, 0.95f) * previewView.width
        val y = normY.coerceIn(0.05f, 0.95f) * previewView.height
        val point = previewView.meteringPointFactory.createPoint(x, y)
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
     * 必须在主线程调用（CameraX PreviewView.bitmap 要求主线程），用于快速抓取当前预览帧
     */
    fun captureBitmapOnMainThread(previewView: PreviewView): Bitmap? = previewView.bitmap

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

        if (cropBox == null) {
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

        // 有推荐取景框时：先拍全幅临时图，按 EXIF 旋正并严格按取景框裁切后写入系统相册
        val tempFile = File(context.cacheDir, "raw_${System.currentTimeMillis()}.jpg")
        val tempOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        capture.takePicture(
            tempOptions,
            ioExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    try {
                        val savedUri = cropAndSaveToGallery(tempFile, cropBox, name)
                        mainExecutor.execute { onSaved(savedUri) }
                    } catch (t: Throwable) {
                        mainExecutor.execute { onError(t.message ?: "裁切保存失败") }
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

    private fun cropAndSaveToGallery(
        tempFile: File,
        cropBox: NormalizedBox,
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
        try {
            val w = upright.width
            val h = upright.height
            val left = (cropBox.x1 * w).roundToInt().coerceIn(0, max(0, w - 16))
            val top = (cropBox.y1 * h).roundToInt().coerceIn(0, max(0, h - 16))
            val right = (cropBox.x2 * w).roundToInt().coerceIn(left + 16, w)
            val bottom = (cropBox.y2 * h).roundToInt().coerceIn(top + 16, h)

            cropped = Bitmap.createBitmap(upright, left, top, right - left, bottom - top)
            val resolver = context.contentResolver
            val uri = resolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                buildMediaStoreValues(displayName)
            ) ?: throw IllegalStateException("相册写入失败")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    if (!cropped.compress(Bitmap.CompressFormat.JPEG, 95, out)) {
                        throw IllegalStateException("图片压缩写入失败")
                    }
                } ?: throw IllegalStateException("无法打开相册输出流")
                return uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } finally {
            if (cropped != null && cropped !== upright) cropped.recycle()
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
