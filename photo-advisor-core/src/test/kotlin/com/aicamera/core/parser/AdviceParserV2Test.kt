package com.aicamera.core.parser

import com.aicamera.core.geometry.CompositionGeometryEngine
import com.aicamera.core.model.FrameMeta
import com.aicamera.core.model.NormalizedBox
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdviceParserV2Test {

    @Test
    fun `parses v2 response with dual plans, distractor and whitelisted recommended lut`() {
        val raw = """
            {
              "scene_type": "portrait",
              "subject_box": [0.28, 0.20, 0.64, 0.85],
              "subject_facing": "right",
              "distractor": {"box": [0.80, 0.68, 0.98, 0.96], "label": "右下杂物"},
              "diagnosis": "右下杂物穿帮",
              "lighting_tip": "略低机位",
              "recommended_lut": "fuji_classic_neg",
              "plans": {
                "primary": {
                  "rule": "rule_of_thirds_left",
                  "zoom_ratio": 1.0,
                  "ev_delta": -0.3,
                  "move_hint": "向左微移避开右下杂物"
                },
                "alt": {
                  "rule": "telephoto_close",
                  "zoom_ratio": 2.0,
                  "ev_delta": 0.3,
                  "move_hint": "切2x拍半身特写"
                }
              }
            }
        """.trimIndent()

        val meta = FrameMeta(
            currentZoom = 1.0f,
            minZoom = 0.6f,
            maxZoom = 10.0f,
            detectedFaces = listOf(NormalizedBox(0.36f, 0.16f, 0.50f, 0.34f)),
            lightingSummary = "逆光主体偏暗",
            installedLutTags = listOf("fuji_classic_neg:富士·经典负片", "kodak_portra_400:柯达·Portra 400")
        )

        val advice = AdviceParser.parse(raw, meta, usageTokens = 640, latencyMs = 1500L, modelUsed = "qwen3-vl-plus")

        assertEquals("portrait", advice.sceneType)
        assertEquals("右下杂物穿帮", advice.diagnosis)
        assertEquals("右下杂物", advice.distractor?.label)
        assertEquals("fuji_classic_neg", advice.recommendedLutId)
        assertNotNull(advice.primaryPlan)
        assertNotNull(advice.altPlan)
        assertEquals(1.0f, advice.zoomRatio)
        assertEquals(2.0f, advice.altPlan?.zoomRatio)
        // 硬件人脸框顶部为 0.16，几何引擎必须留出充足 headroom 不可切头
        assertTrue(advice.cropBox.y1 <= 0.12f, "Headroom must protect face top, y1=${advice.cropBox.y1}")
        // 切换方案 2 后顶层参数同步切换
        val switched = advice.withActivePlan(useAlt = true)
        assertEquals(2.0f, switched.zoomRatio)
        assertTrue("切2x" in switched.plainParamSummary)
    }

    @Test
    fun `rejects hallucinated lut id not in user installed catalog`() {
        val raw = """
            {
              "scene_type": "street",
              "subject_box": [0.25, 0.22, 0.70, 0.80],
              "subject_facing": "center",
              "distractor": null,
              "diagnosis": "光影层次干净",
              "lighting_tip": "",
              "recommended_lut": "non_existent_sony_lut",
              "plans": {
                "primary": {"rule": "center", "zoom_ratio": 1.0, "ev_delta": 0.0, "move_hint": "保持当前机位"},
                "alt": {"rule": "telephoto_close", "zoom_ratio": 2.0, "ev_delta": 0.0, "move_hint": "切2x拍细节"}
              }
            }
        """.trimIndent()

        val meta = FrameMeta(installedLutTags = listOf("fuji_classic_neg:富士·经典负片"))
        val advice = AdviceParser.parse(raw, meta, usageTokens = 500, latencyMs = 1000L, modelUsed = "qwen3-vl-plus")

        assertNull(advice.recommendedLutId)
        assertTrue(CompositionGeometryEngine.isDirectionConsistent(advice.cropBox, advice.moveHint))
    }

    @Test
    fun `prevents fixed 2_5x zoom in 16-9 and 9-16 when subject already occupies large frame`() {
        val raw = """
            {
              "scene_type": "landscape",
              "subject_box": [0.14, 0.16, 0.86, 0.84],
              "subject_facing": "center",
              "distractor": null,
              "diagnosis": "主体占比已较大",
              "lighting_tip": "",
              "recommended_lut": null,
              "plans": {
                "primary": {"rule": "rule_of_thirds_left", "zoom_ratio": 1.0, "ev_delta": 0.0, "move_hint": "向左微调留出前景"},
                "alt": {"rule": "telephoto_close", "zoom_ratio": 2.8, "ev_delta": 0.0, "move_hint": "略微拉近聚焦局部"}
              }
            }
        """.trimIndent()

        val meta16x9 = FrameMeta(
            currentZoom = 1.0f,
            minZoom = 0.6f,
            maxZoom = 10.0f,
            viewfinderAspect = 16f / 9f,
            lockedAspectLabel = "16:9"
        )
        val advice16x9 = AdviceParser.parse(raw, meta16x9, usageTokens = 520, latencyMs = 1100L, modelUsed = "qwen3-vl-plus")
        assertNotNull(advice16x9.altPlan)
        assertTrue((advice16x9.altPlan?.zoomRatio ?: 9f) <= 1.5f, "16:9 large subject must not clamp to 2.5x, was ${advice16x9.altPlan?.zoomRatio}")
        val rendered16x9 = ((advice16x9.cropBox.x2 - advice16x9.cropBox.x1) * (16f / 9f)) / (advice16x9.cropBox.y2 - advice16x9.cropBox.y1)
        assertEquals(16f / 9f, rendered16x9, 0.08f)

        val meta9x16 = meta16x9.copy(viewfinderAspect = 9f / 16f, lockedAspectLabel = "9:16")
        val advice9x16 = AdviceParser.parse(raw, meta9x16, usageTokens = 520, latencyMs = 1100L, modelUsed = "qwen3-vl-plus")
        assertTrue((advice9x16.altPlan?.zoomRatio ?: 9f) <= 1.5f, "9:16 large subject must not clamp to 2.5x, was ${advice9x16.altPlan?.zoomRatio}")
        val rendered9x16 = ((advice9x16.cropBox.x2 - advice9x16.cropBox.x1) * (9f / 16f)) / (advice9x16.cropBox.y2 - advice9x16.cropBox.y1)
        assertEquals(9f / 16f, rendered9x16, 0.08f)
    }

    @Test
    fun `preserves off-center crop box for telephoto alt plan and allows 0_6x minimal_space`() {
        val rawTele = """
            {
              "scene_type": "still_life",
              "subject_box": [0.16, 0.28, 0.38, 0.62],
              "subject_facing": "right",
              "distractor": null,
              "diagnosis": "主体偏左可拉近特写",
              "lighting_tip": "",
              "recommended_lut": null,
              "plans": {
                "primary": {"rule": "rule_of_thirds_left", "zoom_ratio": 1.0, "ev_delta": 0.0, "move_hint": "往左移动稳住构图"},
                "alt": {"rule": "telephoto_close", "zoom_ratio": 2.0, "ev_delta": 0.0, "move_hint": "往左对准主体拍2x特写"}
              }
            }
        """.trimIndent()
        val meta = FrameMeta(currentZoom = 1.0f, minZoom = 0.6f, maxZoom = 10.0f)
        val teleAdvice = AdviceParser.parse(rawTele, meta, usageTokens = 480, latencyMs = 1000L, modelUsed = "qwen3-vl-plus")
        val altBox = teleAdvice.altPlan?.cropBox
        assertNotNull(altBox)
        val altCx = (altBox!!.x1 + altBox.x2) * 0.5f
        assertTrue(altCx < 0.42f, "Off-center telephoto alt cropBox should preserve left offset for movement guide, cx=$altCx")

        val rawWide = """
            {
              "scene_type": "architecture",
              "subject_box": [0.35, 0.30, 0.65, 0.72],
              "subject_facing": "center",
              "distractor": null,
              "diagnosis": "建筑对称感强",
              "lighting_tip": "",
              "recommended_lut": null,
              "plans": {
                "primary": {"rule": "center", "zoom_ratio": 1.0, "ev_delta": 0.0, "move_hint": "保持水平居中拍建筑"},
                "alt": {"rule": "minimal_space", "zoom_ratio": 0.6, "ev_delta": 0.0, "move_hint": "切超广角收全建筑与天空"}
              }
            }
        """.trimIndent()
        val wideAdvice = AdviceParser.parse(rawWide, meta, usageTokens = 480, latencyMs = 1000L, modelUsed = "qwen3-vl-plus")
        assertEquals(0.6f, wideAdvice.altPlan?.zoomRatio)
    }

    @Test
    fun `generates real pan vector for centered subject under thirds and distractor avoidance`() {
        val rawCentered = """
            {
              "scene_type": "still_life",
              "subject_box": [0.26, 0.28, 0.74, 0.76],
              "subject_facing": "right",
              "distractor": null,
              "diagnosis": "主体过于居中",
              "lighting_tip": "",
              "recommended_lut": null,
              "plans": {
                "primary": {"rule": "rule_of_thirds_left", "zoom_ratio": 1.0, "ev_delta": 0.0, "move_hint": "向右微移把主体放在左三分线"},
                "alt": {"rule": "minimal_space", "zoom_ratio": 0.6, "ev_delta": 0.0, "move_hint": "切0.6x并留出上方呼吸感"}
              }
            }
        """.trimIndent()

        val meta = FrameMeta(currentZoom = 1.0f, minZoom = 0.6f, maxZoom = 10.0f)
        val advice = AdviceParser.parse(rawCentered, meta, usageTokens = 510, latencyMs = 980L, modelUsed = "qwen3-vl-plus")
        assertTrue(advice.targetPanX >= 0.08f, "Centered subject in rule_of_thirds_left should pan right, was ${advice.targetPanX}")
        assertTrue(advice.altPlan != null && kotlin.math.abs(advice.altPlan!!.targetPanY) >= 0.05f, "minimal_space alt plan should pan vertically too")

        val switched = advice.withActivePlan(useAlt = true)
        assertEquals(advice.altPlan!!.targetPanX, switched.targetPanX)
        assertEquals(advice.altPlan!!.targetPanY, switched.targetPanY)

        // 右侧出现干扰物：即便模型没给明确方向，也会往左推送避开右侧杂物并保持方向一致
        val rawDistractor = """
            {
              "scene_type": "portrait",
              "subject_box": [0.30, 0.24, 0.56, 0.80],
              "subject_facing": "center",
              "distractor": {"box": [0.78, 0.45, 0.96, 0.92], "label": "右侧杂物"},
              "diagnosis": "右侧杂物入镜",
              "lighting_tip": "",
              "recommended_lut": null,
              "plans": {
                "primary": {"rule": "center", "zoom_ratio": 1.0, "ev_delta": 0.0, "move_hint": "向左避开右侧杂物"},
                "alt": {"rule": "rule_of_thirds_left", "zoom_ratio": 1.5, "ev_delta": 0.0, "move_hint": "向右调整到左三分位"}
              }
            }
        """.trimIndent()
        val distAdvice = AdviceParser.parse(rawDistractor, meta, usageTokens = 510, latencyMs = 980L, modelUsed = "qwen3-vl-plus")
        assertTrue(distAdvice.targetPanX < -0.05f, "Right distractor must bias pan leftward, was ${distAdvice.targetPanX}")
        assertTrue(CompositionGeometryEngine.isDirectionConsistent(distAdvice.cropBox, distAdvice.moveHint))
    }

    @Test
    fun `honors vlm target_box to crop out left clutter instead of inflating to full frame`() {
        val rawDesk = """
            {
              "scene_type": "still_life",
              "subject_box": [0.38, 0.30, 0.72, 0.65],
              "subject_facing": "center",
              "distractor": {"box": [0.02, 0.04, 0.45, 0.62], "label": "左侧支架"},
              "diagnosis": "左侧支架杂乱抢镜",
              "lighting_tip": "借窗侧光",
              "recommended_lut": null,
              "plans": {
                "primary": {
                  "rule": "rule_of_thirds_right",
                  "target_box": [0.34, 0.26, 0.84, 0.74],
                  "zoom_ratio": 1.5,
                  "ev_delta": 0.4,
                  "move_hint": "右移避开左侧支架并切1.5x"
                },
                "alt": {
                  "rule": "telephoto_close",
                  "target_box": [0.40, 0.28, 0.82, 0.68],
                  "zoom_ratio": 2.0,
                  "ev_delta": 0.5,
                  "move_hint": "右移拉近2x只拍摆件特写"
                }
              }
            }
        """.trimIndent()

        val meta = FrameMeta(currentZoom = 1.0f, minZoom = 0.6f, maxZoom = 10.0f)
        val advice = AdviceParser.parse(rawDesk, meta, usageTokens = 590, latencyMs = 1100L, modelUsed = "qwen3-vl-plus")

        assertTrue(advice.cropBox.x1 >= 0.20f, "Must exclude left arm clutter instead of inflating to full frame, x1=${advice.cropBox.x1}")
        assertTrue(advice.targetPanX > 0.055f, "targetPanX must shift right with target_box, was ${advice.targetPanX}")
        assertEquals(1.5f, advice.zoomRatio)
        assertNotNull(advice.altPlan)
        assertEquals(2.0f, advice.altPlan?.zoomRatio)
        assertTrue((advice.altPlan?.cropBox?.x1 ?: 0f) >= 0.24f)
        assertTrue(advice.debugRawJson.isNotBlank())
    }

    @Test
    fun `enforces 16-9 tall subject integrity without head chop and honors reposition action_type`() {
        val raw16x9Tall = """
            {
              "scene_type": "still_life",
              "subject_name": "宇航员摆件",
              "subject_box": [340, 120, 660, 880],
              "subject_facing": "center",
              "distractor": {"box": [10, 40, 320, 640], "label": "左侧支架"},
              "diagnosis": "横屏上下紧需保留完整轮廓",
              "lighting_tip": "下蹲仰拍",
              "recommended_lut": null,
              "plans": {
                "primary": {
                  "strategy": "thirds_right",
                  "crop_box": [280, 180, 760, 920],
                  "zoom_ratio": 1.5,
                  "ev_delta": 0.4,
                  "action_type": "pan",
                  "move_hint": "右移避开支架同时压低镜头"
                },
                "alt": {
                  "strategy": "wide_space",
                  "crop_box": [160, 80, 840, 920],
                  "zoom_ratio": 0.6,
                  "ev_delta": 0.3,
                  "action_type": "reposition",
                  "move_hint": "下蹲略退用0.6x留白"
                }
              }
            }
        """.trimIndent()

        val meta16x9 = FrameMeta(
            currentZoom = 1.0f,
            minZoom = 0.6f,
            maxZoom = 10.0f,
            viewfinderAspect = 16f / 9f,
            lockedAspectLabel = "16:9"
        )
        val advice = AdviceParser.parse(raw16x9Tall, meta16x9, usageTokens = 620, latencyMs = 1100L, modelUsed = "qwen3-vl-plus")

        assertEquals("宇航员摆件", advice.subjectName)
        assertEquals(1.0f, advice.zoomRatio, "Tall 76% subject in 16:9 must block 1.5x zoom-in")
        assertTrue(advice.cropBox.y1 <= 0.10f, "Must protect subject top without slicing head, y1=${advice.cropBox.y1}")
        assertTrue(advice.cropBox.y2 >= 0.88f, "Must protect subject bottom, y2=${advice.cropBox.y2}")
        assertEquals(0f, advice.targetPanY, 0.001f, "Tall subject in 16:9 must never pan down to chop top")

        val altSwitched = advice.withActivePlan(useAlt = true)
        assertEquals("reposition", altSwitched.actionType)
        assertEquals(0.6f, altSwitched.zoomRatio)
        assertEquals(0f, altSwitched.targetPanX, 0.001f)
        assertEquals(0f, altSwitched.targetPanY, 0.001f)
    }

    @Test
    fun `promotes misclassified 2d directional reposition alt plan to pan with real dual-dot guidance`() {
        val rawMisclassified = """
            {
              "scene_type": "still_life",
              "subject_name": "托盘宇航员摆件",
              "subject_box": [370, 185, 860, 755],
              "subject_facing": "right",
              "distractor": {"box": [880, 240, 1000, 900], "label": "右侧亮屏电脑"},
              "diagnosis": "右侧屏幕抢镜，背景杂乱",
              "lighting_tip": "逆光环境需增加曝光提亮暗部",
              "recommended_lut": null,
              "plans": {
                "primary": {
                  "strategy": "tight_clean",
                  "crop_box": [350, 150, 880, 780],
                  "zoom_ratio": 1.5,
                  "ev_delta": 0.5,
                  "action_type": "zoom_only",
                  "move_hint": "放大裁切避开右侧屏幕"
                },
                "alt": {
                  "strategy": "reposition",
                  "crop_box": [200, 100, 850, 900],
                  "zoom_ratio": 1.0,
                  "ev_delta": 0.5,
                  "action_type": "reposition",
                  "move_hint": "向左移动机身以避开屏幕"
                }
              }
            }
        """.trimIndent()

        val meta = FrameMeta(currentZoom = 1.0f, minZoom = 0.6f, maxZoom = 10.0f)
        val advice = AdviceParser.parse(rawMisclassified, meta, usageTokens = 620, latencyMs = 1100L, modelUsed = "qwen3-vl-plus")
        val alt = advice.altPlan
        assertNotNull(alt)
        assertEquals("pan", alt!!.actionType)
        assertTrue(alt.targetPanX < -0.055f, "Expected leftward pan guidance when move_hint says 向左移动机身, was ${alt.targetPanX}")
    }
}
