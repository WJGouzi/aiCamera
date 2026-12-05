package com.aicamera.core.prompt

import com.aicamera.core.model.FrameMeta
import java.util.Locale

/**
 * 极简低 Token Prompt 构造器：
 * 1. 严格禁止干预被拍者姿势或点评外貌
 * 2. 只输出 5 个结构化字段，压低 Output Token（目标 80~120 tokens）
 */
object PromptBuilder {

    const val SYSTEM_PROMPT: String =
        "你是极简手机摄影构图助手。尊重画面与被拍者的自然状态，严禁指导摆拍姿势或点评人物外貌。" +
            "仅根据当前照片给出更干净、完整且有美感的取景框与基础参数微调。" +
            "必须只输出纯JSON对象，禁止任何多余解释，字段严格如下：" +
            "{\"crop_box\":[x1,y1,x2,y2],\"aspect_ratio\":\"string\",\"zoom_ratio\":number,\"ev_delta\":number," +
            "\"focus_point\":[x,y],\"move_hint\":\"string\"}。" +
            "规则：1) 若用户指定了当前画幅比例，aspect_ratio必须严格保持该比例，禁止擅自改为4:3或其他比例；" +
            "2) 严禁截断主体！crop_box必须完整囊括主体的头部、轮廓与重心，上方和四周留出适度呼吸空间，宽高一般占画面0.62到0.94；" +
            "3) 构图灵活自然，可根据三分法/黄金分割将crop_box偏移布置，不必死板居中；" +
            "4) 若主体在画面中已占比较大(高度或宽度超过1/3)，zoom_ratio应保持当前倍率或略退，禁止随意放大导致主体被截断；" +
            "5) crop_box与focus_point为0到1归一化坐标(x1<x2,y1<y2)，ev_delta范围-2.0到2.0；" +
            "6) move_hint用14字以内大白话说明微调建议。"

    fun buildUserPrompt(meta: FrameMeta): String {
        val highlightPct = (meta.highlightRatio * 100f).toInt().coerceIn(0, 100)
        val shadowPct = (meta.shadowRatio * 100f).toInt().coerceIn(0, 100)
        val aspectPrefix = if (meta.lockedAspectLabel.isNotBlank()) {
            "当前画幅比例:${meta.lockedAspectLabel}(请严格按此比例构图，禁止擅自改为4:3或其他比例) "
        } else {
            ""
        }
        return aspectPrefix + String.format(
            Locale.US,
            "当前焦段:%.1fx(可用%.1f-%.1f) 高光过曝:%d%% 暗部欠曝:%d%% 倾角:%.1f度。请返回JSON。",
            meta.currentZoom,
            meta.minZoom,
            meta.maxZoom,
            highlightPct,
            shadowPct,
            meta.rollDegrees
        )
    }
}
