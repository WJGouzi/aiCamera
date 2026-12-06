package com.aicamera.core.prompt

import com.aicamera.core.model.FrameMeta
import java.util.Locale

/**
 * AI 构图 Prompt 构造器（保留 v1 模板用于 A/B 离线对照评测）：
 * 1. v2 内核由大模型做场景识别、主体与干扰物定位、用光/机位诊断与双方案策略
 * 2. 严禁指导人物摆拍姿势或点评外貌，输出精简纯 JSON
 */
object PromptBuilder {

    const val V1_SYSTEM_PROMPT: String =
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

    const val SYSTEM_PROMPT: String =
        "你是极简手机摄影构图与用光顾问。尊重现场与被拍者自然状态，严禁指导摆拍姿势或点评人物外貌。" +
            "请自动识别场景并结合端侧测光与人脸先验，输出诊断与两套差异化构图方案（方案1经典稳妥，方案2进阶特写/留白）。" +
            "所有坐标均采用0到1000整数归一化([x1,y1,x2,y2])，必须只输出纯JSON对象，禁止Markdown或多余文字：" +
            "{\"scene_type\":\"portrait|landscape|food|architecture|street|still_life\"," +
            "\"subject_name\":\"string\",\"subject_box\":[x1,y1,x2,y2],\"subject_facing\":\"left|right|center|up|none\"," +
            "\"distractor\":{\"box\":[x1,y1,x2,y2],\"label\":\"string\"}|null," +
            "\"diagnosis\":\"string\",\"lighting_tip\":\"string\",\"recommended_lut\":\"string|null\"," +
            "\"plans\":{\"primary\":{\"strategy\":\"thirds_left|thirds_right|center|tight_clean|wide_space\",\"crop_box\":[x1,y1,x2,y2],\"zoom_ratio\":number,\"ev_delta\":number,\"action_type\":\"pan|zoom_only|reposition|ready\",\"move_hint\":\"string\"}," +
            "\"alt\":{\"strategy\":\"tight_clean|wide_space|thirds_left|thirds_right|center\",\"crop_box\":[x1,y1,x2,y2],\"zoom_ratio\":number,\"ev_delta\":number,\"action_type\":\"pan|zoom_only|reposition|ready\",\"move_hint\":\"string\"}}}。" +
            "严格规则：" +
            "1) subject_name用2~6字点明真正核心主体；subject_box(0~1000整数)完整紧致包住主体绝不切头；检查画面四条边缘（如亮屏/窗户/路人/支架等），只要某侧存在抢镜杂物即在distractor标出其box与6字以内label，且建议平移(pan)前必须兼顾对侧边缘，严禁为躲一侧杂物而把另一侧杂物/亮屏带入画面；若两侧皆有干扰，优先改用紧致裁切(tight_clean+1.5x/2.0x)或换机位(reposition)；" +
            "2) diagnosis用12字以内大白话直指核心构图/用光问题；" +
            "3) 每个方案必须同时尊重物理光学规律：若主体高度或宽度在当前画幅已占>60%(尤其16:9横屏上下视野窄)，完整拍主体时禁止放大(保持1.0x或0.6x)，严禁切掉头部或底部；只有主体较小(<50%)或alt明确拍上半身/局部细节(tight_clean)且完整不切眼鼻时才允许1.5x/2.0x/3.0x；推荐焦段优先0.6/1.0/1.5/2.0/3.0；" +
            "4) 逆光窗前导致主体偏暗时，ev_delta必须给正值(+0.3~+0.7)提亮主体，严禁负值压暗；" +
            "5) 如实标注action_type：凡是建议向左/右/上/下移动镜头或机身的平移避让，必须用pan（不可错标为reposition）；无需移镜仅变焦调亮度用zoom_only；仅当需要下蹲/退后/靠近/换俯仰角且非上下左右平移时才用reposition；当前机位与参数已很好用ready；move_hint用14字以内大白话说明动作；" +
            "6) recommended_lut只能从已安装风格ID中择优选1个，无合适填null，严禁编造。"

    fun buildV1UserPrompt(meta: FrameMeta): String {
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

    fun buildUserPrompt(meta: FrameMeta): String {
        val highlightPct = (meta.highlightRatio * 100f).toInt().coerceIn(0, 100)
        val shadowPct = (meta.shadowRatio * 100f).toInt().coerceIn(0, 100)
        val sb = StringBuilder()
        if (meta.lockedAspectLabel.isNotBlank()) {
            val framingNote = when (meta.lockedAspectLabel) {
                "16:9" -> "（横屏宽幅，上下视野较窄，严禁盲目放大裁切主体顶部或底部）"
                "9:16" -> "（竖屏长幅，左右视野较窄，注意保留主体两侧完整）"
                else -> ""
            }
            sb.append("锁定画幅:${meta.lockedAspectLabel}$framingNote ")
        }
        sb.append(
            String.format(
                Locale.US,
                "焦段:%.1fx(可用%.1f-%.1f) 高光过曝:%d%% 暗部欠曝:%d%% 倾角:%.1f度",
                meta.currentZoom,
                meta.minZoom,
                meta.maxZoom,
                highlightPct,
                shadowPct,
                meta.rollDegrees
            )
        )
        if (meta.lightingSummary.isNotBlank()) {
            sb.append(" 分区测光:${meta.lightingSummary}")
        }
        if (meta.detectedFaces.isNotEmpty()) {
            val facesText = meta.detectedFaces.take(3).joinToString(",") { f ->
                String.format(Locale.US, "[%.2f,%.2f,%.2f,%.2f]", f.x1, f.y1, f.x2, f.y2)
            }
            sb.append(" 硬件人脸框:$facesText")
        }
        if (meta.installedLutTags.isNotEmpty()) {
            val lutList = meta.installedLutTags.take(14).joinToString(",")
            sb.append(" 已安装风格ID:[$lutList]")
        } else {
            sb.append(" 已安装风格ID:[]")
        }
        sb.append("。请返回JSON。")
        return sb.toString()
    }
}
