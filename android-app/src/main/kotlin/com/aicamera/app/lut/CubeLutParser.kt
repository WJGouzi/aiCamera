package com.aicamera.app.lut

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.roundToInt

/**
 * 标准 Adobe .cube 3D LUT 解析器：
 * - 兼容 17³ / 33³ / 64³ / 65³ 网格尺寸
 * - 支持 TITLE / DOMAIN_MIN / DOMAIN_MAX 与注释行
 * - 输出紧凑 RGBA8 字节数组，同时服务 OpenGL ES 3.0 3D 纹理与 CPU 成片插值
 */
object CubeLutParser {

    fun parse(inputStream: InputStream, fallbackTitle: String = "LUT"): CubeLut {
        val reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8))
        var title = fallbackTitle
        var size = -1
        var has1D = false
        val domainMin = floatArrayOf(0f, 0f, 0f)
        val domainMax = floatArrayOf(1f, 1f, 1f)
        var rgbaBytes: ByteArray? = null
        var pointIndex = 0
        var totalPoints = 0

        reader.useLines { lines ->
            for (rawLine in lines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue

                if (line.startsWith("TITLE", ignoreCase = true)) {
                    val parsedTitle = line.substringAfter(' ', "").trim().trim('"')
                    if (parsedTitle.isNotBlank()) title = parsedTitle
                    continue
                }
                if (line.startsWith("LUT_1D_SIZE", ignoreCase = true)) {
                    has1D = true
                    continue
                }
                if (line.startsWith("LUT_3D_SIZE", ignoreCase = true)) {
                    val tokens = line.split(Regex("\\s+"))
                    val parsedSize = tokens.getOrNull(1)?.toIntOrNull()
                        ?: throw IllegalArgumentException("无法识别的 LUT 网格尺寸")
                    require(parsedSize in 2..65) { "暂不支持 ${parsedSize}³ 网格尺寸（支持 2~65）" }
                    size = parsedSize
                    totalPoints = parsedSize * parsedSize * parsedSize
                    rgbaBytes = ByteArray(totalPoints * 4)
                    continue
                }
                if (line.startsWith("DOMAIN_MIN", ignoreCase = true)) {
                    parseTriplet(line.substringAfter(' ', ""))?.let {
                        domainMin[0] = it[0]
                        domainMin[1] = it[1]
                        domainMin[2] = it[2]
                    }
                    continue
                }
                if (line.startsWith("DOMAIN_MAX", ignoreCase = true)) {
                    parseTriplet(line.substringAfter(' ', ""))?.let {
                        domainMax[0] = it[0]
                        domainMax[1] = it[1]
                        domainMax[2] = it[2]
                    }
                    continue
                }
                if (line.startsWith("LUT_1D_INPUT_RANGE", ignoreCase = true) ||
                    line.startsWith("LUT_3D_INPUT_RANGE", ignoreCase = true)
                ) {
                    continue
                }

                // 数据行：r g b
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 3) continue
                val r = parts[0].toFloatOrNull() ?: continue
                val g = parts[1].toFloatOrNull() ?: continue
                val b = parts[2].toFloatOrNull() ?: continue

                val buffer = rgbaBytes
                    ?: throw IllegalArgumentException("缺少 LUT_3D_SIZE 声明，无法解析")
                if (pointIndex >= totalPoints) {
                    throw IllegalArgumentException("LUT 数据行数超出 ${size}³ 声明")
                }

                val base = pointIndex * 4
                buffer[base] = (r.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                buffer[base + 1] = (g.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                buffer[base + 2] = (b.coerceIn(0f, 1f) * 255f).roundToInt().toByte()
                buffer[base + 3] = 255.toByte()
                pointIndex++
            }
        }

        if (size <= 0) {
            if (has1D) {
                throw IllegalArgumentException("暂仅支持标准 3D LUT (.cube)，不支持纯 1D LUT")
            }
            throw IllegalArgumentException("文件不是有效的 3D LUT (.cube)")
        }
        val finalBuffer = rgbaBytes ?: throw IllegalArgumentException("LUT 数据为空")
        if (pointIndex != totalPoints) {
            throw IllegalArgumentException("LUT 数据不完整：期望 $totalPoints 行，实际 $pointIndex 行")
        }

        return CubeLut(
            title = title,
            size = size,
            domainMin = domainMin,
            domainMax = domainMax,
            rgbaBytes = finalBuffer
        )
    }

    private fun parseTriplet(raw: String): FloatArray? {
        val parts = raw.trim().split(Regex("\\s+"))
        if (parts.size < 3) return null
        val x = parts[0].toFloatOrNull() ?: return null
        val y = parts[1].toFloatOrNull() ?: return null
        val z = parts[2].toFloatOrNull() ?: return null
        return floatArrayOf(x, y, z)
    }
}
