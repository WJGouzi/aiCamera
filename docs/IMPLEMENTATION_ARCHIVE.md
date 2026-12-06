# aiCamera（构图搭子）全版本实现与 PRD 比对归档

> **更新日期**：2026-12-06  
> **版本覆盖**：基线 `v1.0.0`（[PRD_v1.0.0.md](./v1.0.0/PRD_v1.0.0.md)）＋ 当前 `v1.0.1`（[PRD_v1.0.1.md](./v1.0.1/PRD_v1.0.1.md) ｜ [ARCHITECTURE_v1.0.1.md](./v1.0.1/ARCHITECTURE_v1.0.1.md)）  
> **验证设备**：vivo X200 Pro mini（`V2419A` / Android 真机联调通过）

---

## 1. v1.0.0 基线功能实现对照（`F-01 ~ F-05`）

| 编号 | PRD 规划 | 实际工程实现 | 状态 |
| :--- | :--- | :--- | :---: |
| **品牌与入口** | 应用名与默认入口 | 更名 **「构图搭子」**（`strings.xml` + 5 套分辨率 `ic_launcher.png` / `ic_launcher_round.png`） | **已达成** |
| **F-01 相机基础** | 预览、焦段按钮、拍照保存 | 支持 `4:3 / 1:1 / 16:9 / 全屏`（`16:9` 与 `全屏` 沉浸透底）、`ZoomArcDial` 半圆弧形全倍率滚轮、按构图框裁切并按重力朝向旋正保存至 `DCIM/aiCamera` | **超越 PRD** |
| **F-02 离线辅助（B 引擎）** | 水平线 + YUV 曝光直方图 | `LevelSensorMonitor`（3D 旋转矢量 + 加速度计迟滞）+ `YuvExposureAnalyzer` + `FrameTracker`（纯本地 ZNCC 位移跟踪） | **超越 PRD** |
| **F-03 智能构图（A 引擎）** | 默认百炼模型 + 低 Token 协议 | 默认 `qwen3-vl-plus`、`GET /models` 动态拉取列表与 `ModelCatalogDescriber` 单次价格简介、百炼 `enable_thinking: false` | **超越 PRD** |
| **F-04 引导与自动调参** | 构图框叠层与参数调整 | 点击「帮我构图」自动生效 + `ALIGNING -> ZOOMING -> READY` 两阶段双圆点对位引导、翠绿涟漪与「撤销 / 还原默认」 | **超越 PRD** |
| **F-05 极简设置与主题** | 4 套主题 + 加密 Key + 账本 | `ZEISS_DARK` / `LEICA_RED` / `FUJI_GREEN` / `DAYLIGHT_WHITE`、`EncryptedSharedPreferences`、省流开关、`BackHandler` 返回、左下角实时相册缩略图 | **已达成** |

---

## 2. v1.0.1 新增能力实现对照（`F-06 ~ F-11`）

| 编号 | PRD v1.0.1 规划 | 实际工程实现 | 状态 |
| :--- | :--- | :--- | :---: |
| **F-06 3D LUT 渲染管线** | 实时预览 + 全像素成片 + AI 原始帧隔离 | `LutCameraPreviewView`（OpenGL ES 3.0 `GL_TEXTURE_3D` 三线性 60fps 预览 + 离屏 FBO `intensity=0` 抓帧给 AI 与跟踪）+ `CubeLutProcessor` 全像素三线性渲染 + 横屏 `-uiRotationDegrees` 物理像素旋正 | **已验收** |
| **F-07 风格入口与悬浮抽屉** | 固定入口 + 快捷强度抽屉 | 入口固定 `4:3` 右下角且无框无底（vivo 极简魔法棒矢量图标，激活高亮主题色）；`LutStyleDrawer` 无外框通透悬浮 + 极简圆形滑块（记忆每款强度）+ `1:1` 实景缩略卡片 + 右上角圆形 `+` 入口（移除底部箭头） | **已验收** |
| **F-08 二级页「色彩风格库」** | 导入 `.cube` + 在线库 | `LutLibraryScreen` + `LutRepository`：SAF 多选导入 `17³~65³` `.cube` 并支持厂牌编辑/置顶/删除（移除小隐藏开关）；在线库扩至 **12 厂牌 35 款**（`lut-catalog/`），支持 `online_catalog_cache.json` 本地缓存、多 CDN 选新版、原生下拉刷新、点击弹出 4 主题适配「原图 ｜ 效果」分屏对比预览（长按看全幅）与 1 秒自动移除悬浮胶囊 Toast | **已验收** |
| **F-09 端侧免费先验** | 人脸框 + 分区测光 | `CameraController` 接入 `Camera2Interop` 硬件人脸检测（`STATISTICS_FACE_DETECT_MODE_SIMPLE`）；`YuvExposureAnalyzer` 升级 `3×3` 九宫格测光摘要（逆光/顶亮/强侧光等），0 Token 注入 `FrameMeta` | **已验收** |
| **F-10 AI 构图 v2.2 内核与 UI** | 语义诊断 + 几何算框 + 分层卡 | `PromptBuilder`（`0~1000` 整数坐标 + `subject_name` + `action_type` + 四边避杂 + 16:9 防切头提醒）；`CompositionGeometryEngine`（占比安全焦段硬边界、竖向防切头锁、`targetPanX/Y` 解耦、2D 平移误标纠偏）；`CameraOverlay` 1.5s 干扰物虚线框与横屏 EV 避让；`CameraScreen` 原点 A 统一校验双方案切换、推荐 LUT 试色、`FrameTracker` 次高远峰抑制与 3D 陀螺仪锚定、施密特 `READY` 迟滞门限及本机脱敏 `files/last_ai_response.txt` / `last_ai_trace.txt` | **已验收** |
| **F-11 A/B 评测工具** | 同模型对比与 HTML 报表 | `BatchPhotoEvaluator` 新增 `--ab` 模式与 `AdvisorEngine.analyzeFrameV1()` 对照入口，输出 `eval_output/ab_compare/` 左右并排对比图与 `eval_output/ab_report.html` | **已验收** |

---

## 3. 核心源码与资产目录归档

```text
aiCamera/
├── lut-catalog/
│   ├── manifest.json                         # 在线清单 v2（12 厂牌 · 35 款 Rec.709）
│   └── luts/*.cube                           # 35 款 17³ .cube 调色资产
├── docs/
│   ├── ROADMAP.md                            # 分支模型、SemVer 与发布流程
│   ├── IMPLEMENTATION_ARCHIVE.md             # 本全版本实现比对归档
│   ├── v1.0.0/                               # v1.0.0 封版 PRD、架构与原型图
│   └── v1.0.1/                               # v1.0.1 PRD、架构与阶段原型 SVG
├── photo-advisor-core/                       # 纯 Kotlin JVM 核心库与 A/B 批测工具
│   └── src/
│       ├── main/kotlin/com/aicamera/core/
│       │   ├── AdvisorEngine.kt
│       │   ├── client/OpenAiVisionClient.kt
│       │   ├── eval/BatchPhotoEvaluator.kt
│       │   ├── geometry/CompositionGeometryEngine.kt
│       │   ├── model/{AdvisorModels.kt, VisionModelOption.kt}
│       │   ├── parser/AdviceParser.kt
│       │   └── prompt/PromptBuilder.kt
│       └── test/kotlin/com/aicamera/core/parser/
│           ├── AdviceParserTest.kt           # 6 项 v1 回归单测
│           └── AdviceParserV2Test.kt         # 8 项 v2/v2.2 回归单测
└── android-app/                              # Android 原生应用（构图搭子）
    └── src/main/
        ├── assets/luts/*.cube                # 6 款内置 17³ Rec.709 离线风格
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

## 4. 自动化与真机验证基线（v1.0.1）

- **核心单元测试**：`./gradlew :photo-advisor-core:test --rerun-tasks --offline` —— **14/14 全部通过，0 失败，0 跳过**（`AdviceParserTest` 6 项 + `AdviceParserV2Test` 8 项，覆盖 `0..1000` 归一化、`9:16`/`16:9` 防切头、固定 `2.5x` 移除、大主体占屏禁放大、居中三分偏置、`target_box` 紧致裁切、`reposition` 识别与二维平移误标纠偏、白名单 LUT 校验）。
- **LUT 资产完整性校验**：内置 `6` 款与 `lut-catalog` `12` 厂牌 `35` 款 `.cube`（`version = 2`）全部校验通过，均为标准 `17³`（`4913` 组有效 RGB 浮点数据）。
- **批测工具验证**：`./gradlew :photo-advisor-core:run --offline` 正常编译并输出包含 `--ab` 参数的标准 CLI 用法提示。
- **Android 打包与真机验证**：`./gradlew :android-app:assembleDebug --offline` 构建成功，并在 `vivo X200 Pro mini (10AEBG0DLQ001F5)` 完成多轮阶段 1（3D LUT / 风格库 / 横屏成片）与阶段 2（AI 构图 v2.2 / 双方案切换 / 到位动效 / 本机日志回读）实测闭环。
