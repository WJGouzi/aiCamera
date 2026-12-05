package com.aicamera.app.offline

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

data class DeviceMotionState(
    val rollDegrees: Float = 0f,
    val relativeRollDegrees: Float = 0f,
    val uiRotationDegrees: Float = 0f,
    val pitchDegrees: Float = 0f,
    val yawDegrees: Float = 0f,
    val isSteady: Boolean = false
)

/**
 * 传感器姿态与手持稳定性监听：
 * - 加速度计：计算横向水平倾角（rollDegrees）与防抖稳定状态（带迟滞区间）
 * - 旋转矢量（优先使用无磁力计漂移的 GAME_ROTATION_VECTOR）：实时跟踪相机朝向的偏航角（yawDegrees）与俯仰角（pitchDegrees）
 */
class LevelSensorMonitor(
    context: Context,
    private val onSensorUpdate: (DeviceMotionState) -> Unit
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private var smoothedRoll = 0f
    private var discreteUiRotation = 0f
    private var smoothedPitch = 0f
    private var smoothedYaw = 0f
    private var hasRotationSample = false
    private var smoothedMotion = 1.5f
    private var steadySinceMs = 0L
    private var currentSteady = false
    private var lastEmitMs = 0L

    private val rotationMatrix = FloatArray(9)

    fun start() {
        steadySinceMs = 0L
        currentSteady = false
        hasRotationSample = false
        discreteUiRotation = 0f
        accelerometer?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val now = System.currentTimeMillis()
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]

                val mag = sqrt((x * x + y * y + z * z).toDouble()).toFloat()
                val motionDelta = abs(mag - SensorManager.GRAVITY_EARTH)
                smoothedMotion = smoothedMotion * 0.85f + motionDelta * 0.15f

                if (currentSteady) {
                    if (smoothedMotion > 1.05f) {
                        currentSteady = false
                        steadySinceMs = 0L
                    }
                } else {
                    if (smoothedMotion < 0.35f) {
                        if (steadySinceMs == 0L) {
                            steadySinceMs = now
                        } else if (now - steadySinceMs >= 900L) {
                            currentSteady = true
                        }
                    } else {
                        steadySinceMs = 0L
                    }
                }

                // 仅当手机接近竖屏/横屏握持时计算水平倾角与 4 向握持朝向（带迟滞防抖）
                val xyMag = sqrt((x * x + y * y).toDouble()).toFloat()
                if (xyMag > 3.2f) {
                    val rawDegrees = Math.toDegrees(atan2(-x.toDouble(), y.toDouble())).toFloat()
                    val rollDiff = normalizeAngleDelta(rawDegrees - smoothedRoll)
                    smoothedRoll = normalizeAngle(smoothedRoll + rollDiff * 0.20f)

                    val candidate = when {
                        abs(normalizeAngleDelta(rawDegrees - 0f)) <= 28f -> 0f
                        abs(normalizeAngleDelta(rawDegrees - (-90f))) <= 28f -> 90f
                        abs(normalizeAngleDelta(rawDegrees - 90f)) <= 28f -> -90f
                        abs(normalizeAngleDelta(rawDegrees - 180f)) <= 28f -> 180f
                        else -> discreteUiRotation
                    }
                    discreteUiRotation = candidate
                }
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                // 后置相机光轴为设备 -Z：F_world = (-R[2], -R[5], -R[8])
                val fx = -rotationMatrix[2]
                val fy = -rotationMatrix[5]
                val fz = (-rotationMatrix[8]).coerceIn(-1f, 1f)

                val rawPitch = Math.toDegrees(asin(fz.toDouble())).toFloat()
                val rawYaw = Math.toDegrees(atan2(fx.toDouble(), fy.toDouble())).toFloat()

                if (!hasRotationSample) {
                    smoothedPitch = rawPitch
                    smoothedYaw = rawYaw
                    hasRotationSample = true
                } else {
                    smoothedPitch = smoothedPitch * 0.72f + rawPitch * 0.28f
                    val yawDiff = normalizeAngleDelta(rawYaw - smoothedYaw)
                    smoothedYaw = normalizeAngle(smoothedYaw + yawDiff * 0.28f)
                }
            }
        }

        if (now - lastEmitMs >= 33L) {
            lastEmitMs = now
            onSensorUpdate(
                DeviceMotionState(
                    rollDegrees = smoothedRoll,
                    relativeRollDegrees = normalizeAngleDelta(smoothedRoll + discreteUiRotation),
                    uiRotationDegrees = discreteUiRotation,
                    pitchDegrees = smoothedPitch,
                    yawDegrees = smoothedYaw,
                    isSteady = currentSteady
                )
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        fun normalizeAngleDelta(delta: Float): Float {
            var d = delta % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return d
        }

        private fun normalizeAngle(angle: Float): Float {
            var a = angle % 360f
            if (a > 180f) a -= 360f
            if (a < -180f) a += 360f
            return a
        }
    }
}
