# aiCamera 极简技术方案（B+A 双引擎独立版）

> **设计原则**：零自建后端、纯模块解耦、低 Token 硬约束、先在电脑端跑通核心效果再装进 Android 外壳。

---

## 1. 整体架构图

```mermaid
flowchart TB
    subgraph AndroidApp["Android App（Kotlin + Compose + CameraX）"]
        UI["Compose 取景界面 & Canvas 叠层"]
        Cam["CameraX 控制器\nPreview / ImageCapture / ImageAnalysis"]
        BEngine["B 引擎（纯端侧 0 Token）\n• 陀螺仪水平仪\n• YUV 亮度直方图\n• MediaPipe 离线主体检测(可选)"]
        Core["photo-advisor-core（纯 Kotlin JAR 模块）\n• 512px 图片压缩\n• Prompt 组装 & OpenAI 兼容客户端\n• Strict JSON 解析 & 参数安全校验"]
        Prefs["本地加密配置 & Token 账本\n(EncryptedSharedPreferences)"]
    end

    Cloud["国内视觉大模型 API（直连）\n阿里云百炼 Qwen-VL-Flash（默认）\n火山方舟 Doubao / 智谱 GLM"]

    Cam -- "实时预览帧(YUV)" --> BEngine
    BEngine -- "实时水平/曝光提示" --> UI
    UI -- "用户点击 AI 构图\n(1帧 + 端侧元数据)" --> Core
    Prefs -. "BaseURL / Key / Model" .-> Core
    Core -- "HTTPS 直连\n(~580 Tokens/次)" --> Cloud
    Cloud -- "极简 JSON" --> Core
    Core -- "PhotoAdvice" --> UI
    UI -- "一键应用 Zoom / EV / Focus" --> Cam
```

---

## 2. 极简工程目录结构

采用 **Gradle 多模块工程**，把核心 AI 与算法逻辑完全抽离成纯 JVM 模块 `photo-advisor-core`：
- **优势 1（对后端工程师极友好）**：`photo-advisor-core` 不依赖任何 Android SDK，可以直接在电脑上用 `./gradlew :photo-advisor-core:run` 批量跑本地相册照片、画框验证 Prompt 效果。
- **优势 2（真正独立进 App）**：Android App 直接 `implementation(project(":photo-advisor-core"))`（或打包为 `.jar` 引入），**完全脱离后端服务器独立运行**。

```text
aiCamera/
├── docs/
│   ├── PRD.md                        # 产品需求文档（含 UI 原型）
│   ├── ARCHITECTURE.md               # 本技术方案文档
│   └── assets/                       # UI 原型 SVG 图
├── photo-advisor-core/               # 【模块 1】纯 Kotlin/JVM 核心库（可独立打 JAR）
│   ├── build.gradle.kts
│   └── src/
│       ├── main/kotlin/com/aicamera/core/
│       │   ├── model/                # PhotoAdvice、FrameMeta、ProviderConfig
│       │   ├── prompt/               # 极简低 Token Prompt 模板
│       │   ├── client/               # OpenAI 兼容视觉 HTTP 客户端（OkHttp）
│       │   ├── parser/               # JSON 解析、坐标归一化与安全兜底
│       │   └── AdvisorEngine.kt      # 对外唯一入口
│       └── test/kotlin/              # 本地批测工具（输入照片目录 -> 输出画框效果图）
├── android-app/                      # 【模块 2】Android 原生 App（Kotlin + Compose + CameraX）
│   ├── build.gradle.kts
│   └── src/main/
│       ├── assets/                   # 离线 .tflite 检测模型（去 GMS，国产机通用）
│       └── kotlin/com/aicamera/app/
│           ├── camera/               # CameraX 封装（Zoom/EV/Focus/拍照保存）
│           ├── offline/              # B 引擎（陀螺仪水平仪 + YUV 曝光直方图 + 离线主体检测）
│           ├── theme/                # 预置 4 套去 AI 味主题（CameraThemeTokens + 即时切换）
│           ├── ui/                   # 取景页、Canvas 叠层、设置页、拍后预览页
│           └── storage/              # 加密 Key 存储 + 本地 Token 统计账本
├── settings.gradle.kts
└── build.gradle.kts
```

---

## 3. 核心接口契约与低 Token 协议设计

### 3.1 `photo-advisor-core` 对外接口
```kotlin
data class FrameMeta(
    val currentZoom: Float,        // 当前焦段，如 1.0f
    val minZoom: Float,            // 设备最小焦段，如 0.5f
    val maxZoom: Float,            // 设备最大焦段，如 10.0f
    val currentEv: Float,          // 当前曝光补偿，如 0.0f
    val highlightRatio: Float,     // B 引擎算出的高光过曝像素占比 (0.0~1.0)
    val shadowRatio: Float,        // B 引擎算出的暗部欠曝像素占比 (0.0~1.0)
    val rollDegrees: Float         // 陀螺仪倾角（度）
)

data class PhotoAdvice(
    val cropBox: List<Float>,      // 归一化取景框 [x1, y1, x2, y2]，范围 0.0~1.0
    val zoomRatio: Float,          // 建议焦段（已按设备上下限 clamp）
    val evDelta: Float,            // 建议曝光补偿调整量（如 -0.7f）
    val focusPoint: List<Float>,   // 建议对焦测光点 [x, y]，范围 0.0~1.0
    val moveHint: String,          // 1 句机位微调提示（<= 18 字）
    val usageTokens: Int,          // 本次消耗总 Token
    val latencyMs: Long            // 本次端到端耗时
)
```

### 3.2 低 Token 压榨策略（目标：单次总计 500~650 Tokens）
1. **图片侧**：上传前在端侧缩放至 **长边 512px、JPEG 质量 65%**（约 25~40 KB），实测构图与光影判断准确率无损，视觉 Input Token 压到约 250~400。
2. **输入侧**：把 B 引擎免费算出的 `highlightRatio` / `shadowRatio` / `currentZoom` 作为 1 行极短文本附带给模型，让模型无需猜测曝光状态。
3. **输出侧**：启用 `response_format: { type: "json_object" }`，System Prompt 强制要求**禁止废话、只返回 5 个字段、严禁点评人物长相或指导摆拍姿势**，输出压到约 80~120 Tokens。

### 3.3 默认国内模型配置（OpenAI 兼容格式）
| 预设名称 | Base URL | 默认 Model | 定位 |
| :--- | :--- | :--- | :--- |
| **阿里云百炼（首选）** | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `qwen-vl-flash` | 坐标最稳、国内直连极快、千次 < ¥1 |
| **火山方舟（备选）** | `https://ark.cn-beijing.volces.com/api/v3` | `doubao-1-5-vision-lite-250315` | 响应快、中文日常审美强 |
| **智谱开放平台（备选）** | `https://open.bigmodel.cn/api/paas/v4` | `glm-4v-flash` | 极低成本/测试对照 |

### 3.4 主题系统设计（Compose `CameraThemeTokens`）
所有 UI 颜色与材质**严禁硬编码**，统一通过 `CompositionLocalProvider(LocalCameraTheme provides currentTheme)` 注入，实现 4 套预置主题（`ZEISS_DARK` / `LEICA_RED` / `FUJI_GREEN` / `DAYLIGHT_WHITE`）零重启秒切：
- `chromeBg`（机身底色）、`surfaceBg`（胶囊/卡片底色）、`accent`（强调色：暖金/赤红/森绿/暖橘）、`onAccent`、`bracketColor`（取景框括号色）、`shutterInnerDot`（可选快门红点）。

---

## 4. B 引擎（纯端侧 0 Token）极简实现原理

1. **陀螺仪水平仪**：注册 `Sensor.TYPE_ROTATION_VECTOR`（或加速度计降级），计算屏幕横滚角 `rollDegrees`，每 100ms 刷新一次 UI，不耗电。
2. **YUV 亮度直方图（曝光体检）**：在 CameraX `ImageAnalysis` 回调中，**每 500ms 抽样 1 帧**，仅读取 `planes[0]`（Y 亮度通道，每隔 8 个像素步进采样，极快且零内存分配）：
   - `Y > 240` 的比例 > 15% → 提示“高光略过曝，建议降 EV”；
   - `Y < 30` 的比例 > 35% → 提示“画面偏暗，建议提 EV”。
3. **离线主体检测（P1 增强）**：将轻量 `efficientdet_lite0.tflite`（约 4.4 MB）打进 `android-app/src/main/assets/`，通过 MediaPipe Tasks Vision 纯本地推理，不依赖任何 GMS 服务。

---

## 5. 分步落实路线图（按顺序一步步推进）

| 阶段 | 核心交付 | 验收方式 |
| :--- | :--- | :--- |
| **Step 1：搭建 `photo-advisor-core` 核心库** | 完成 Gradle 工程初始化、OpenAI 兼容视觉客户端、低 Token Prompt、JSON 解析校验，以及**本地照片批测 + 自动画框脚本** | 在电脑上填好百炼 API Key，丢 5~10 张实拍图，自动生成带取景框与参数标签的效果图，肉眼验收构图和 Token 消耗 |
| **Step 2：搭建 Android CameraX 最小可运行外壳** | 单页 Jetpack Compose 相机界面：预览、拍照存相册、基础焦段切换、引入 `photo-advisor-core` | 真机安装 APK，流畅预览与拍照 |
| **Step 3：打通 B+A 双引擎与一键调参** | 接入陀螺仪水平仪 + YUV 曝光体检；接入“AI 构图”按钮 + Canvas 取景框叠层 + CameraX 一键应用 Zoom/EV/对焦 | 户外真机点击“AI 构图”→ 2 秒内出框 → 点“一键应用”画面自动变焦调光并出片 |
| **Step 4：设置页、Token 账本与打包内测** | 完成 BYOK 模型切换页、本地加密存 Key、Token 统计账本、打 Release APK | 发给身边朋友真机内测，收集反馈继续微调 Prompt |
