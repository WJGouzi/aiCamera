package com.aicamera.core.parser

import com.aicamera.core.model.FrameMeta
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdviceParserTest {

    @Test
    fun `parses fenced json and snaps zoom to vivo preferred step`() {
        val raw = """
            ```json
            {
              "crop_box": [0.18, 0.12, 0.82, 0.88],
              "zoom_ratio": 1.95,
              "ev_delta": -0.7,
              "focus_point": [0.5, 0.42],
              "move_hint": "往右挪一点，避开左侧杂物"
            }
            ```
        """.trimIndent()

        val meta = FrameMeta(currentZoom = 1.0f, minZoom = 0.6f, maxZoom = 10.0f)
        val advice = AdviceParser.parse(raw, meta, usageTokens = 580, latencyMs = 1400L, modelUsed = "qwen-vl-flash")

        assertEquals(2.0f, advice.zoomRatio)
        assertEquals("3:4", advice.aspectRatio)
        assertEquals(-0.7f, advice.evDelta)
        assertEquals("往右挪一点，避开左侧杂物", advice.moveHint)
        assertEquals("3:4构图 · 切2x · 稍微压暗", advice.plainParamSummary)
        assertEquals(580, advice.usageTokens)
    }

    @Test
    fun `normalizes 0-to-1000 bounding box coordinates automatically`() {
        val raw = """
            {"crop_box":[150, 100, 850, 900], "aspect_ratio":"16:9", "zoom_ratio": 1.0, "ev_delta": 0.0, "focus_point":[500, 450], "move_hint":"画面很好"}
        """.trimIndent()

        val advice = AdviceParser.parse(raw, FrameMeta(), usageTokens = 500, latencyMs = 900L, modelUsed = "qwen-vl-flash")

        assertEquals("16:9", advice.aspectRatio)
        val renderedAspect = ((advice.cropBox.x2 - advice.cropBox.x1) * 3f) / ((advice.cropBox.y2 - advice.cropBox.y1) * 4f)
        assertEquals(16f / 9f, renderedAspect, 0.05f)
        assertEquals(0.50f, advice.focusPoint.x, 0.001f)
        assertEquals("16:9构图", advice.plainParamSummary)
    }

    @Test
    fun `clamps out-of-range zoom and ev values safely`() {
        val raw = """
            {"crop_box":[-0.2, 0.0, 1.5, 1.2], "zoom_ratio": 99.0, "ev_delta": -9.0, "move_hint":""}
        """.trimIndent()

        val meta = FrameMeta(currentZoom = 1.0f, minZoom = 0.6f, maxZoom = 5.0f)
        val advice = AdviceParser.parse(raw, meta, usageTokens = 400, latencyMs = 800L, modelUsed = "qwen-vl-flash")

        assertEquals(5.0f, advice.zoomRatio)
        assertEquals(-2.0f, advice.evDelta)
        assertTrue(advice.cropBox.x1 >= 0.0f && advice.cropBox.x2 <= 1.0f)
        assertTrue(advice.moveHint.isNotBlank())
    }

    @Test
    fun `locks aspect ratio to user viewfinder selection even if model returns 3-4`() {
        val raw = """
            {"crop_box":[0.15, 0.1, 0.85, 0.9], "aspect_ratio":"3:4", "zoom_ratio": 1.0, "ev_delta": -0.3, "focus_point":[0.5, 0.45], "move_hint":"稍左移"}
        """.trimIndent()

        val meta = FrameMeta(
            currentZoom = 1.0f,
            minZoom = 0.6f,
            maxZoom = 100.0f,
            viewfinderAspect = 9f / 16f,
            lockedAspectLabel = "9:16"
        )
        val advice = AdviceParser.parse(raw, meta, usageTokens = 450, latencyMs = 900L, modelUsed = "qwen-vl-flash")

        assertEquals("9:16", advice.aspectRatio)
        val renderedAspect = ((advice.cropBox.x2 - advice.cropBox.x1) * 9f) / ((advice.cropBox.y2 - advice.cropBox.y1) * 16f)
        assertEquals(9f / 16f, renderedAspect, 0.05f)
        assertEquals("16:9构图 · 稍微压暗", advice.plainParamSummary)
    }

    @Test
    fun `prevents double-cropping when zoom increases and preserves off-center framing`() {
        val raw = """
            {"crop_box":[0.35, 0.25, 0.75, 0.75], "aspect_ratio":"9:16", "zoom_ratio": 1.4, "ev_delta": 0.0, "move_hint":"稍右构图留白"}
        """.trimIndent()

        val meta = FrameMeta(
            currentZoom = 1.0f,
            minZoom = 0.6f,
            maxZoom = 100.0f,
            viewfinderAspect = 9f / 16f,
            lockedAspectLabel = "9:16"
        )
        val advice = AdviceParser.parse(raw, meta, usageTokens = 420, latencyMs = 800L, modelUsed = "qwen-vl-flash")

        val boxW = advice.cropBox.x2 - advice.cropBox.x1
        val boxH = advice.cropBox.y2 - advice.cropBox.y1
        assertTrue(boxW >= 0.80f && boxH >= 0.80f)
        assertTrue(((advice.cropBox.x1 + advice.cropBox.x2) * 0.5f) > 0.50f)
    }

    @Test
    fun `encloses full tall subject height without slicing top or bottom in 9-16 mode`() {
        val raw = """
            {"crop_box":[0.28, 0.14, 0.78, 0.78], "aspect_ratio":"9:16", "zoom_ratio": 1.0, "ev_delta": 0.0, "move_hint":"微调左下"}
        """.trimIndent()

        val meta = FrameMeta(
            currentZoom = 1.0f,
            minZoom = 0.6f,
            maxZoom = 100.0f,
            viewfinderAspect = 9f / 16f,
            lockedAspectLabel = "9:16"
        )
        val advice = AdviceParser.parse(raw, meta, usageTokens = 400, latencyMs = 700L, modelUsed = "qwen-vl-flash")

        assertTrue(advice.cropBox.y1 <= 0.15f, "Top should not be sliced off, was ${advice.cropBox.y1}")
        assertTrue(advice.cropBox.y2 >= 0.77f, "Bottom should not be sliced off, was ${advice.cropBox.y2}")
    }
}
