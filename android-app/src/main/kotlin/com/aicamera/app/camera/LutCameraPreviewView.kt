package com.aicamera.app.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.core.content.ContextCompat
import com.aicamera.app.lut.CubeLut
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * OpenGL ES 3.0 实时 3D LUT 相机取景器：
 * - 实现 CameraX Preview.SurfaceProvider 与 TextureView.SurfaceTextureListener
 * - 通过 GL_TEXTURE_3D 三线性插值实现 60fps 实时所见即所得调色
 * - 严格按 FILL_CENTER 居中裁切逻辑适配 4:3 / 1:1 / 16:9 / 全屏
 * - 提供 captureOriginalBitmap() 在离屏 FBO 上以 0 LUT 强度读出原始无风格帧，确保 AI 构图判断不受滤镜干扰
 */
class LutCameraPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : TextureView(context, attrs), Preview.SurfaceProvider, TextureView.SurfaceTextureListener {

    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglReady = false

    private var program = 0
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var fboId = 0
    private var fboTexId = 0
    private var fboW = 0
    private var fboH = 0

    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraSurface: Surface? = null
    private var pendingSurfaceRequest: SurfaceRequest? = null

    private var viewWidth = 0
    private var viewHeight = 0
    private var cameraWidth = 0
    private var cameraHeight = 0
    private var rotationDegrees = 90

    @Volatile
    private var activeLut: CubeLut? = null

    @Volatile
    private var activeIntensity: Float = 1.0f

    @Volatile
    private var lutDirty: Boolean = false

    private val stMatrix = FloatArray(16)
    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(QUAD_COORDS.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(QUAD_COORDS)
            position(0)
        }

    // Uniform locations
    private var locStMatrix = -1
    private var locCropScale = -1
    private var locOesTex = -1
    private var locLutTex = -1
    private var locHasLut = -1
    private var locIntensity = -1
    private var locLutSize = -1
    private var locDomainMin = -1
    private var locDomainSpan = -1

    init {
        surfaceTextureListener = this
        isOpaque = true
    }

    fun setLut(lut: CubeLut?, intensity: Float) {
        activeLut = lut
        activeIntensity = intensity.coerceIn(0f, 1f)
        lutDirty = true
        glHandler?.post {
            if (eglReady) {
                renderFrame(updateTexImage = false)
            }
        }
    }

    fun captureOriginalBitmap(maxEdgePx: Int = 720): Bitmap? {
        val handler = glHandler ?: return null
        if (!eglReady || viewWidth <= 0 || viewHeight <= 0) return null

        val longEdge = max(viewWidth, viewHeight)
        val scale = if (longEdge > maxEdgePx) maxEdgePx.toFloat() / longEdge else 1f
        val targetW = max(1, (viewWidth * scale).roundToInt())
        val targetH = max(1, (viewHeight * scale).roundToInt())

        var result: Bitmap? = null
        val latch = CountDownLatch(1)
        val posted = handler.post {
            try {
                result = readOriginalFrameOffscreen(targetW, targetH)
            } catch (t: Throwable) {
                Log.e(TAG, "captureOriginalBitmap failed", t)
            } finally {
                latch.countDown()
            }
        }
        if (!posted) return null
        latch.await(900, TimeUnit.MILLISECONDS)
        return result
    }

    override fun onSurfaceRequested(request: SurfaceRequest) {
        val handler = ensureGlThread()
        handler.post {
            pendingSurfaceRequest?.willNotProvideSurface()
            pendingSurfaceRequest = request
            request.setTransformationInfoListener(ContextCompat.getMainExecutor(context)) { info ->
                rotationDegrees = info.rotationDegrees
            }
            if (eglReady) {
                attachSurfaceRequest(request)
            }
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        val handler = ensureGlThread()
        handler.post {
            initEglAndGl(surface)
            pendingSurfaceRequest?.let { attachSurfaceRequest(it) }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        glHandler?.post {
            if (eglReady) renderFrame(updateTexImage = false)
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val handler = glHandler
        if (handler != null) {
            val latch = CountDownLatch(1)
            handler.post {
                releaseGlResources()
                latch.countDown()
            }
            latch.await(600, TimeUnit.MILLISECONDS)
        }
        stopGlThread()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun ensureGlThread(): Handler {
        val existing = glHandler
        if (existing != null && glThread?.isAlive == true) return existing
        val thread = HandlerThread("LutGlRenderer").apply { start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler
        return handler
    }

    private fun stopGlThread() {
        glThread?.quitSafely()
        glThread = null
        glHandler = null
    }

    private fun initEglAndGl(outputSurfaceTexture: SurfaceTexture) {
        if (eglReady) return
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            Log.e(TAG, "eglInitialize failed")
            return
        }
        val configAttrib = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(display, configAttrib, 0, configs, 0, 1, numConfigs, 0)
        val config = configs[0] ?: return

        val ctxAttrib = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val ctx = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttrib, 0)
        val surface = EGL14.eglCreateWindowSurface(
            display,
            config,
            outputSurfaceTexture,
            intArrayOf(EGL14.EGL_NONE),
            0
        )
        if (!EGL14.eglMakeCurrent(display, surface, surface, ctx)) {
            Log.e(TAG, "eglMakeCurrent failed")
            return
        }

        eglDisplay = display
        eglContext = ctx
        eglSurface = surface

        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        locStMatrix = GLES30.glGetUniformLocation(program, "uStMatrix")
        locCropScale = GLES30.glGetUniformLocation(program, "uCropScale")
        locOesTex = GLES30.glGetUniformLocation(program, "uOesTex")
        locLutTex = GLES30.glGetUniformLocation(program, "uLutTex")
        locHasLut = GLES30.glGetUniformLocation(program, "uHasLut")
        locIntensity = GLES30.glGetUniformLocation(program, "uIntensity")
        locLutSize = GLES30.glGetUniformLocation(program, "uLutSize")
        locDomainMin = GLES30.glGetUniformLocation(program, "uDomainMin")
        locDomainSpan = GLES30.glGetUniformLocation(program, "uDomainSpan")

        val texIds = IntArray(2)
        GLES30.glGenTextures(2, texIds, 0)
        oesTextureId = texIds[0]
        lutTextureId = texIds[1]

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        // 预初始化 1x1x1 单位 3D LUT 纹理，确保 sampler3D 绑定始终完整
        uploadDummy3dLut()
        lutDirty = activeLut != null
        eglReady = true
    }

    private fun attachSurfaceRequest(request: SurfaceRequest) {
        if (!eglReady) return
        cameraSurface?.release()
        cameraSurfaceTexture?.release()

        val res = request.resolution
        cameraWidth = res.width
        cameraHeight = res.height

        val camTex = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(res.width, res.height)
            setOnFrameAvailableListener({
                glHandler?.post { renderFrame(updateTexImage = true) }
            }, glHandler)
        }
        val surface = Surface(camTex)
        cameraSurfaceTexture = camTex
        cameraSurface = surface

        request.provideSurface(surface, ContextCompat.getMainExecutor(context)) {
            glHandler?.post {
                if (cameraSurface === surface) {
                    surface.release()
                    camTex.release()
                    cameraSurface = null
                    cameraSurfaceTexture = null
                }
            }
        }
        pendingSurfaceRequest = null
    }

    private fun renderFrame(updateTexImage: Boolean) {
        if (!eglReady || program == 0) return
        val camTex = cameraSurfaceTexture ?: return
        if (updateTexImage) {
            runCatching { camTex.updateTexImage() }.onFailure { return }
        }
        camTex.getTransformMatrix(stMatrix)

        if (lutDirty) {
            uploadActiveLutTexture()
            lutDirty = false
        }

        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)

        drawQuad(forceOriginal = false)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun readOriginalFrameOffscreen(targetW: Int, targetH: Int): Bitmap? {
        if (!eglReady || program == 0) return null
        val camTex = cameraSurfaceTexture ?: return null
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        camTex.getTransformMatrix(stMatrix)

        ensureFbo(targetW, targetH)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glViewport(0, 0, targetW, targetH)
        drawQuad(forceOriginal = true)

        val buf = ByteBuffer.allocateDirect(targetW * targetH * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, targetW, targetH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        // OpenGL 原点在左下角，按行翻转为 Android Bitmap 左上角坐标系
        val rawInts = IntArray(targetW * targetH)
        buf.rewind()
        val flippedInts = IntArray(targetW * targetH)
        val byteArray = ByteArray(targetW * targetH * 4)
        buf.get(byteArray)

        for (y in 0 until targetH) {
            val srcRow = y * targetW * 4
            val dstRow = (targetH - 1 - y) * targetW
            for (x in 0 until targetW) {
                val p = srcRow + x * 4
                val r = byteArray[p].toInt() and 0xFF
                val g = byteArray[p + 1].toInt() and 0xFF
                val b = byteArray[p + 2].toInt() and 0xFF
                val a = byteArray[p + 3].toInt() and 0xFF
                flippedInts[dstRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(flippedInts, targetW, targetH, Bitmap.Config.ARGB_8888)
    }

    private fun ensureFbo(width: Int, height: Int) {
        if (fboId != 0 && fboW == width && fboH == height) return
        if (fboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            GLES30.glDeleteTextures(1, intArrayOf(fboTexId), 0)
        }
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        fboId = fbos[0]
        fboTexId = texs[0]
        fboW = width
        fboH = height

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTexId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, fboTexId, 0
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun drawQuad(forceOriginal: Boolean) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(program)

        val (cropX, cropY) = computeFillCenterCropScale()
        GLES30.glUniform2f(locCropScale, cropX, cropY)
        GLES30.glUniformMatrix4fv(locStMatrix, 1, false, stMatrix, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(locOesTex, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(locLutTex, 1)

        val lut = activeLut
        val useLut = !forceOriginal && lut != null && activeIntensity > 0.001f
        GLES30.glUniform1f(locHasLut, if (useLut) 1.0f else 0.0f)
        GLES30.glUniform1f(locIntensity, if (useLut) activeIntensity else 0.0f)
        if (lut != null) {
            GLES30.glUniform1f(locLutSize, lut.size.toFloat())
            GLES30.glUniform3f(locDomainMin, lut.domainMin[0], lut.domainMin[1], lut.domainMin[2])
            val spanR = (lut.domainMax[0] - lut.domainMin[0]).takeIf { it > 1e-4f } ?: 1f
            val spanG = (lut.domainMax[1] - lut.domainMin[1]).takeIf { it > 1e-4f } ?: 1f
            val spanB = (lut.domainMax[2] - lut.domainMin[2]).takeIf { it > 1e-4f } ?: 1f
            GLES30.glUniform3f(locDomainSpan, spanR, spanG, spanB)
        } else {
            GLES30.glUniform1f(locLutSize, 1.0f)
            GLES30.glUniform3f(locDomainMin, 0f, 0f, 0f)
            GLES30.glUniform3f(locDomainSpan, 1f, 1f, 1f)
        }

        vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, vertexBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun computeFillCenterCropScale(): Pair<Float, Float> {
        if (viewWidth <= 0 || viewHeight <= 0 || cameraWidth <= 0 || cameraHeight <= 0) {
            return 1f to 1f
        }
        val rotated = rotationDegrees == 90 || rotationDegrees == 270
        val camW = if (rotated) cameraHeight.toFloat() else cameraWidth.toFloat()
        val camH = if (rotated) cameraWidth.toFloat() else cameraHeight.toFloat()
        val camRatio = camW / camH
        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
        return if (viewRatio > camRatio) {
            // View 更宽：水平铺满，垂直居中裁切
            1f to (camRatio / viewRatio)
        } else {
            // View 更窄长（如 16:9 / 全屏）：垂直铺满，水平居中裁切
            (viewRatio / camRatio) to 1f
        }
    }

    private fun uploadDummy3dLut() {
        val buf = ByteBuffer.allocateDirect(4).apply {
            put(0)
            put(0)
            put(0)
            put(255.toByte())
            position(0)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8,
            1, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
        )
    }

    private fun uploadActiveLutTexture() {
        val lut = activeLut ?: return
        val buf = ByteBuffer.allocateDirect(lut.rgbaBytes.size).apply {
            put(lut.rgbaBytes)
            position(0)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8,
            lut.size, lut.size, lut.size, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
        )
    }

    private fun releaseGlResources() {
        eglReady = false
        pendingSurfaceRequest?.willNotProvideSurface()
        pendingSurfaceRequest = null
        cameraSurface?.release()
        cameraSurface = null
        cameraSurfaceTexture?.release()
        cameraSurfaceTexture = null

        if (eglDisplay !== EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
            if (fboId != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
                GLES30.glDeleteTextures(1, intArrayOf(fboTexId), 0)
                fboId = 0
                fboTexId = 0
            }
            if (oesTextureId != 0 || lutTextureId != 0) {
                GLES30.glDeleteTextures(2, intArrayOf(oesTextureId, lutTextureId), 0)
                oesTextureId = 0
                lutTextureId = 0
            }
            if (program != 0) {
                GLES30.glDeleteProgram(program)
                program = 0
            }
            EGL14.eglMakeCurrent(
                eglDisplay,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT
            )
            if (eglSurface !== EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext !== EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    private fun createProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES30.glGetShaderInfoLog(shader)}")
        }
        return shader
    }

    companion object {
        private const val TAG = "LutCameraPreviewView"

        // x, y, u, v
        private val QUAD_COORDS = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )

        private const val VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uStMatrix;
uniform vec2 uCropScale;
out vec2 vTexCoord;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vec2 centered = (aTexCoord - 0.5) * uCropScale + 0.5;
    vec4 transformed = uStMatrix * vec4(centered, 0.0, 1.0);
    vTexCoord = transformed.xy;
}
"""

        private const val FRAGMENT_SHADER = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
precision mediump sampler3D;
uniform samplerExternalOES uOesTex;
uniform sampler3D uLutTex;
uniform float uHasLut;
uniform float uIntensity;
uniform float uLutSize;
uniform vec3 uDomainMin;
uniform vec3 uDomainSpan;
in vec2 vTexCoord;
out vec4 fragColor;
void main() {
    vec4 src = texture(uOesTex, vTexCoord);
    vec3 rgb = clamp(src.rgb, 0.0, 1.0);
    if (uHasLut > 0.5 && uIntensity > 0.001) {
        vec3 norm = clamp((rgb - uDomainMin) / uDomainSpan, 0.0, 1.0);
        vec3 coord = (norm * (uLutSize - 1.0) + 0.5) / uLutSize;
        vec3 graded = texture(uLutTex, coord).rgb;
        rgb = mix(rgb, graded, uIntensity);
    }
    fragColor = vec4(rgb, 1.0);
}
"""
    }
}
