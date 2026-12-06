# aiCamera（构图搭子）技术架构文档（v1.0.1）

> **版本基线**：`v1.0.1`（`versionCode = 2`，`versionName = "1.0.1"`）  
> **对照 PRD**：[PRD_v1.0.1.md](./PRD_v1.0.1.md) ｜ **上一版架构归档**：[ARCHITECTURE_v1.0.0.md](../v1.0.0/ARCHITECTURE_v1.0.0.md)  
> **架构原则**：零自建业务后端、去 GMS、端侧先验 0 Token 注入、实时 3D LUT 所见即所得与 AI 原始帧隔离、纯 Kotlin 核心算法可脱离 Android 独立单测与批测

---

## 1. 整体架构图

```mermaid
flowchart TB
    subgraph AndroidApp["android-app（Kotlin + Jetpack Compose + CameraX）"]
        UI["CameraScreen & CameraOverlay\n双方案分层卡 / 1.5s干扰框 / 4向自动旋正\nLutStyleDrawer / LutLibraryScreen（含分屏对比预览）"]
        CamGL["LutCameraPreviewView（OpenGL ES 3.0）\nGL_TEXTURE_3D 三线性插值 60fps 预览\n离屏 FBO (intensity=0) 读出无滤镜原始帧"]
        CamCtrl["CameraController（CameraX + Camera2Interop）\nPreview / ImageCapture / ImageAnalysis\n硬件人脸检测 + 蔡司焦段/EV/对焦控制"]
        BEngine["B 引擎（纯端侧 0 Token）\n• YuvExposureAnalyzer（3×3 分区测光）\n• LevelSensorMonitor（旋转矢量 + 加速度计）\n• FrameTracker（ZNCC 帧间位移 + 远峰抑制）"]
        LUTRepo["LutRepository & CubeLutParser / Processor\n6 款内置 + SAF 手动导入 + 12 厂牌 35 款在线库\n全像素图像 EXIF/朝向旋正 + 三线性 LUT 渲染"]
        Store["AppSettingsStore & 本机脱敏诊断\nEncryptedSharedPreferences\nfiles/last_ai_response.txt & last_ai_trace.txt"]
    end

    subgraph Core["photo-advisor-core（纯 JVM 模块 · 无 Android 依赖）"]
        Prompt["PromptBuilder v2.2\n0..1000 整数坐标 + action_type + 画幅防切头提示"]
        Client["OpenAiVisionClient\nOkHttp 直连 · max_tokens=560 · enable_thinking=false"]
        Parser["AdviceParser v2/v1 兼容解析\nrecommended_lut 白名单校验"]
        Geo["CompositionGeometryEngine\n主体/人脸占比安全焦段 + targetPanX/Y 解耦\n16:9 竖向防切头锁 + 2D 平移误分类纠偏"]
        Eval["BatchPhotoEvaluator（--ab 模式）\n同模型 v1.0.0 vs v1.0.1 批测与 ab_report.html"]
    end

    CDN["GitHub lut-catalog（zero-backend）\njsDelivr CDN + raw.githubusercontent.com 降级\nmanifest.json v2（12 厂牌 35 款 .cube）"]
    Cloud["国内视觉大模型 API（直连）\n阿里云百炼 qwen3-vl-plus（默认）\n火山方舟 Doubao / 智谱 GLM"]

    CamCtrl -- "SurfaceRequest" --> CamGL
    CamCtrl -- "硬件人脸 + YUV 3×3" --> BEngine
    CamGL -- "离屏无 LUT 原始帧" --> UI
    LUTRepo -- "CubeLut" --> CamGL
    LUTRepo -- "全像素后处理保存" --> CamCtrl
    LUTRepo -- "多镜像拉取 + 本地缓存" --> CDN
    UI -- "JPEG + FrameMeta(先验+已装LUT)" --> Prompt --> Client --> Cloud
    Cloud -- "Pure JSON" --> Parser --> Geo --> UI
    BEngine -- "ZNCC位移 + 3D角度锚定" --> UI
```

---

## 2. 工程目录结构

```text
aiCamera/
├── lut-catalog/                              # 零后端在线 LUT 仓库（GitHub + jsDelivr 分发）
│   ├── manifest.json                         # v2 清单：12 厂牌、35 款 Rec.709 风格元数据
│   └── luts/*.cube                           # 35 个工业标准 17³ Rec.709 .cube 文件
├── docs/
│   ├── ROADMAP.md                            # 分支模型、SemVer 与发布流程
│   ├── IMPLEMENTATION_ARCHIVE.md             # 需求对照与工程实现归档
│   ├── v1.0.0/                               # v1.0.0 封版基线文档与原型 SVG
│   └── v1.0.1/
│       ├── PRD_v1.0.1.md                     # v1.0.1 产品需求文档（含 Changelog）
│       ├── ARCHITECTURE_v1.0.1.md            # 本技术架构文档
│       └── assets/                           # ui_lut_style_flow.svg / ui_ai_v2_flow.svg
├── photo-advisor-core/                       # 纯 Kotlin JVM 核心库与离线评测 CLI
│   └── src/
│       ├── main/kotlin/com/aicamera/core/
│       │   ├── AdvisorEngine.kt              # v2（analyzeFrame）与 v1 对照（analyzeFrameV1）入口
│       │   ├── client/OpenAiVisionClient.kt  # OpenAI Chat Completions 直连客户端
│       │   ├── eval/BatchPhotoEvaluator.kt   # 批测与 --ab 对比可视化 + HTML 报表生成
│       │   ├── geometry/CompositionGeometryEngine.kt  # 确定性摄影几何引擎
│       │   ├── model/{AdvisorModels.kt, VisionModelOption.kt}
│       │   ├── parser/AdviceParser.kt        # v2/v1 双协议 JSON 解析与白名单校验
│       │   └── prompt/PromptBuilder.kt       # v2.2 与 v1 Prompt 构造器
│       └── test/kotlin/com/aicamera/core/parser/
│           ├── AdviceParserTest.kt           # v1 协议及基础防截断 6 项单测
│           └── AdviceParserV2Test.kt         # v2/v2.2 双方案、16:9防切头、纠偏等 8 项单测
└── android-app/                              # 原生 Android 应用（构图搭子）
    └── src/main/
        ├── assets/luts/*.cube                # 6 款预置 Rec.709 17³ .cube（断网离线兜底）
        └── kotlin/com/aicamera/app/
            ├── MainActivity.kt
            ├── camera/{CameraController.kt, LutCameraPreviewView.kt}
            ├── lut/{CubeLutParser.kt, CubeLutProcessor.kt, LutModels.kt, LutRepository.kt}
            ├── offline/{FrameTracker.kt, LevelSensorMonitor.kt, YuvExposureAnalyzer.kt}
            ├── storage/AppSettingsStore.kt
            ├── theme/CameraTheme.kt
            └── ui/{CameraIcons.kt, CameraOverlay.kt, CameraScreen.kt, LutLibraryScreen.kt, LutStyleDrawer.kt, SettingsScreen.kt, ZoomArcDial.kt}
```

---

## 3. 模块一架构：3D LUT 实时渲染与成片隔离管线

1. **取景器 60fps OpenGL ES 3.0 实时预览（`LutCameraPreviewView`）**
   - 继承 `TextureView` 并实现 `Preview.SurfaceProvider`，独立维护 EGL14 + GLES30 渲染线程（`LutGlRenderer`）。
   - 将 CameraX `SurfaceTexture` 绑定至 `GL_TEXTURE_EXTERNAL_OES`，将解析后的 3D LUT（RGB 字节流）上传为 `GL_TEXTURE_3D` 并启用 `GL_LINEAR` 硬件三线性插值。
   - 顶点着色器按视图宽比动态计算 `uCropScale`，实现与 `4:3 / 1:1 / 16:9 / 全屏` 严格一致的 `FILL_CENTER` 裁切；片段着色器执行 `mix(rgb, graded, uIntensity)`。
2. **AI 与追踪帧输入隔离（离屏 FBO 无滤镜读帧）**
   - `captureOriginalBitmap(maxEdgePx)` 在离屏 FBO 上将 `uHasLut = 0.0` 渲染并 `glReadPixels`，同时服务：
     - **AI 构图上传帧**（`maxEdgePx = 720` 后按设置压缩至 `512px/768px` JPEG）：保证黑白/复古/高反差 LUT 不干扰大模型判断曝光与主体；
     - **实时跟踪基准帧与对比帧**（`maxEdgePx = 160`）：`FrameTracker` 使用同一无 LUT 原始帧计算 ZNCC 位移，避免用户中途开启或试用推荐 LUT 导致跟踪失效。
3. **拍照成片全像素渲染与横屏像素旋正（`CubeLutProcessor` + `CameraController`）**
   - `ImageCapture` 抓拍全像素 JPEG 后，后台线程按 `EXIF 旋正 -> visibleSensorBox / liveCropBox 居中裁切 -> CubeLutProcessor 三线性 3D LUT 渲染（含强度混合）-> 按重力朝向 `-capturedUiRotation` 旋正物理像素 -> 写入 MediaStore DCIM/aiCamera`。
4. **混合零后端风格库管理（`LutRepository`）**
   - **本地预置**：APK 内置 `6` 款 17³ `.cube`（断网 100% 可用）。
   - **SAF 手动导入**：系统文档选择器多选导入工业标准 `17³ ~ 65³` `.cube` 文件，支持 `TITLE` / `DOMAIN_MIN` / `DOMAIN_MAX` / `LUT_3D_SIZE` 校验与厂牌编辑。
   - **GitHub + 多 CDN 在线获取**：并发竞速/降级拉取 `gcore.jsdelivr.net`、`raw.githubusercontent.com`、`cdn.jsdelivr.net`、`fastly.jsdelivr.net` 上的 `lut-catalog/manifest.json`（按 `version` 选最新清单），缓存于 `files/online_catalog_cache.json`，支持原生 `PullToRefreshBox` 下拉刷新与分屏对比预览内存复用。

---

## 4. 模块二架构：AI 构图 v2.2（端云职责解耦与稳态引导）

### 4.1 端侧 0-Token 硬件先验注入
- **Camera2 硬件人脸**：`CameraController` 通过 `Camera2Interop.Extender` 开启 `STATISTICS_FACE_DETECT_MODE_SIMPLE`，将 `STATISTICS_FACE_RECTANGLES` 从传感器有效区映射到取景归一化坐标系，再结合 `uiRotationDegrees` 旋正为大模型视图坐标 `FrameMeta.detectedFaces`。
- **YUV 九宫格分区测光**：`YuvExposureAnalyzer` 将中心 `3×3` 网格按局部均值对比提取 `lightingSummary`（如逆光主体偏暗、顶亮逆光、强侧光比、主体偏暗、高光过曝、光比均衡）。

### 4.2 视觉语义识别 × 端侧确定性几何引擎
1. **Prompt v2.2 协议（`PromptBuilder`）**：
   - 全坐标采用视觉模型最精准的 **`0~1000` 整数**（`AdviceParser.sanitizeCropBox` 自动兼容 `0..1` 与 `0..1000`）。
   - 大模型输出语义对象：`subject_name`、`subject_box`、`subject_facing`、`distractor`（四边双向检查）、`diagnosis`、`lighting_tip`、`recommended_lut`，以及双方案 `plans.primary` / `plans.alt`（含 `strategy`、`crop_box`、`zoom_ratio`、`ev_delta`、`action_type`、`move_hint`）。
2. **`CompositionGeometryEngine` 核心硬约束**：
   - **占比安全焦段（Anti-Decapitation Zoom Law）**：非局部特写下 `hardSafeZoom = min(curZoom * 0.84 / subjH, curZoom * 0.84 / subjW)`；主体高或宽 `>= 62%` 时数学禁止放大裁头（解决 `16:9` 切头与旧版固定 `2.5x` 锁死问题）。
   - **竖向防切头锁 & 主体全包铁律**：高跨度主体（`subjH >= 0.58`）竖向基准锁 `0.50`；非特写模式必全包 `mergedSubject`；Camera2 人脸框顶部保留至少 `0.05` headroom。
   - **二维平移目标解耦（`targetPanX / targetPanY`）**：独立于视觉框跨度计算物理移镜向量，消除大框被边界夹回 `(0.5, 0.5)` 导致误报到位；对将「向左/右/上/下移动机身」错标为 `action_type="reposition"` 的响应自动提升为 `pan`。

### 4.3 引导闭环与稳态保障（`CameraScreen` + `FrameTracker` + `LevelSensorMonitor`）
- **原点 A 统一校准（`switchPlan`）**：切到任何非 `reposition` 方案时，先将镜头平滑退回采集 `refLuma` 时的 `refZoom` 并实测 `liveShift = FrameTracker.estimateShift(refLuma, cur)`，用 `rem = plan.targetPan + liveShift` 计算真正剩余位移，彻底消除多方案切换产生的空间原点漂移。
- **单峰唯一性视觉跟踪（`FrameTracker`）**：搜索上限 `0.44`、最小重叠度 `48%`、置信门槛 `ZNCC >= 0.60`，且在分数 `< 0.78` 时要求粗搜索主峰与远峰（间距 `>= 5` 粗像素）差值 `>= 0.08`，抑制重复纹理伪峰；同时叠加 `LevelSensorMonitor` 的 `ALIGNING` 3D 朝向锚定（偏航/俯仰飘离 `> 22°` 或 `READY > 9°` 即判定偏离）。
- **两级滞回与收敛等待**：
  - `ALIGNING -> ZOOMING` 需目标圆环对齐（`remainingDist <= 0.038`）且握持端平连续停留 `350ms`；
  - `enterReadyWithBaseline()` 在变焦/调光完成后等待 `350ms` 让硬件镜头与 AE 收敛后再抓 `readyRefLuma`；
  - `READY` 阶段采用 **施密特双门限**（`> 0.095` 退出、`<= 0.050` 重锁），每个方案仅轻震 1 次并触发 `1400ms` 翠绿同心涟漪。
- **本机脱敏自诊断**：每次分析写入 `files/last_ai_response.txt`，状态关键跃迁写入 `files/last_ai_trace.txt`（不含任何 API Key），在禁用第三方 App `Log.d/i` 的深度定制 ROM 上亦可直接通过 `adb run-as` 精准排查。

---

## 5. 离线 A/B 评测闭环（`BatchPhotoEvaluator`）

- 保留 `PromptBuilder.V1_SYSTEM_PROMPT` 与 `AdvisorEngine.analyzeFrameV1()` 作为对照基线。
- 执行 `--ab` 命令后，针对同目录照片与同一视觉模型依次运行 `v1.0.0` 与 `v1.0.1`，输出左右并排画框图至 `eval_output/ab_compare/` 与汇总报告 `eval_output/ab_report.html`，对比防切头率、框文方向自洽率、双方案差异度、平均耗时与 Token 消耗。
