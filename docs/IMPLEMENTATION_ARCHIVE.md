# aiCamera（构图搭子）实现与 PRD v1.1 比对归档

> **归档日期**：2026-12-05  
> **对照基线**：[PRD_v1.0.0.md](./v1.0.0/PRD_v1.0.0.md)（v1.0.0 · vivo X200 Pro mini 专属版）  
> **当前版本状态**：已完成全量原生 Android 工程实现并多轮真机实测推送（vivo X200 Pro mini / `V2419A`）

---

## 1. 模块与功能比对总览

| 编号 | PRD v1.1 规划 | 当前实际实现 | 状态与差异说明 |
| :--- | :--- | :--- | :--- |
| **品牌与入口** | 应用名 `aiCamera`，默认占位入口 | 已更名为 **「构图搭子」**（`strings.xml` + 5 套分辨率 `ic_launcher.png` / `ic_launcher_round.png`），配置极简桌面图标 | **超越 PRD** |
| **F-01 相机基础** | 仅 `4:3` 预览；静态 `0.6x / 1x / 2x / 3x` 四档按钮；原图直出保存 | 支持 **`4:3` / `1:1` / `16:9` / `全屏`** 四档画幅切换（`16:9` 与 `全屏` 满宽沉浸无左右黑边、透明顶底栏）；接入 `zoomState.observe` 读取真实全倍率范围，新增仿 vivo 原生 **半圆弧形刻度滚轮**（`ZoomArcDial.kt`，支持横向滑动、双指捏合与等效焦距标注）；拍照按当前画幅与推荐构图框叠加坐标裁切保存至 `DCIM/aiCamera` | **超越 PRD** |
| **F-02 离线辅助（B 引擎）** | 端平水平线 + YUV 过曝/欠曝大白话提示 | 保留 `YuvExposureAnalyzer` 与迟滞水平检测，新增 **`LevelSensorMonitor`（3D 旋转矢量）** 与 **`FrameTracker`（纯本地 ZNCC 像素位移跟踪）**，断网下即可实时追踪构图偏移与防漂移 | **超越 PRD** |
| **F-03 智能构图（A 引擎）** | 默认直连 `qwen-vl-flash`，固定 `512px`，`25s` 超时 | 默认升级为 `qwen3-vl-plus`；支持 **`GET /models` 动态拉取视觉模型列表**并自动匹配单次估算价格与大白话简介（`ModelCatalogDescriber`）；针对百炼 `qwen3` / `omni` 自动下发 `enable_thinking: false` 加速响应，并将超时收敛至连接 `10s` / 读写 `16s`；「帮我构图」严格锁定用户当前所选画幅，提示词与 `AdviceParser` 内置防截断/防双重裁切保护与偏心三分法保留 | **超越 PRD** |
| **F-04 引导与自动调参** | 构图框叠层 + 手动点击「按这样拍」 | 升级为 **点击「帮我构图」后直接自动生效 + 两阶段实时引导**：阶段 1（`ALIGNING`）用双圆点 `●`/`○` 靶向引导对位、构图框随画面实时跟踪主体；阶段 2（`ZOOMING -> READY`）自动平滑变焦与调光（`1000~1400ms`），到位后触发 `1400ms` 翠绿同心涟漪并在 `READY` 态持续防漂移监测；底部支持「撤销」、顶部支持「还原默认」 | **交互重构升级** |
| **F-05 极简设置与主题** | 4 套主题 + 三段预设 + 加密 Key + 省流开关 + 月度统计 | 完整落地 `ZEISS_DARK` / `LEICA_RED` / `FUJI_GREEN` / `DAYLIGHT_WHITE` 4 套主题；`SettingsScreen.kt` 采用仅选择式模型下拉菜单（含价格与简介）、明文/密文切换密钥框（`EncryptedSharedPreferences`）、省流模式说明明确标注“仅压缩分析图，拍照保存全像素无损原图”、支持系统返回手势回主相机（`BackHandler`） | **完全达成并细化** |
| **页面 5 拍后回看页** | 独立应用内拍后回看页（展示 EXIF 文案、删除/继续拍） | 精简为 **主界面左下角实时缩略图预览**，点击直接调起系统相册查看刚拍摄的成片 | **合理简化** |

---

## 2. 核心源码目录归档

```text
aiCamera/
├── docs/
│   ├── PRD.md                      # 产品需求文档 v1.1
│   ├── ARCHITECTURE.md             # 架构设计文档
│   ├── IMPLEMENTATION_ARCHIVE.md   # 本实现与 PRD 比对归档文档
│   └── assets/                     # 原型 SVG 图
├── photo-advisor-core/             # 纯 Kotlin JVM 核心库（含单测）
│   └── src/main/kotlin/com/aicamera/core/
│       ├── AdvisorEngine.kt
│       ├── client/OpenAiVisionClient.kt
│       ├── eval/BatchPhotoEvaluator.kt
│       ├── model/{AdvisorModels.kt, VisionModelOption.kt}
│       ├── parser/AdviceParser.kt
│       └── prompt/PromptBuilder.kt
└── android-app/                    # Android 原生应用（构图搭子）
    └── src/main/kotlin/com/aicamera/app/
        ├── MainActivity.kt
        ├── camera/CameraController.kt
        ├── offline/{FrameTracker.kt, LevelSensorMonitor.kt, YuvExposureAnalyzer.kt}
        ├── storage/AppSettingsStore.kt
        ├── theme/CameraTheme.kt
        └── ui/{CameraScreen.kt, CameraOverlay.kt, SettingsScreen.kt, ZoomArcDial.kt}
```

---

## 3. 验证基线记录

- **核心单元测试**：`./gradlew :photo-advisor-core:test`（含 JSON 容错、0-1000 归一化、`9:16` 锁定画幅防偏回 `3:4`、防放大+裁切双重截断、竖长主体包络框不砍头尾等 6 项单测）全部通过。
- **Android Debug 构建与真机部署**：`./gradlew :android-app:assembleDebug` 成功生成 `android-app-debug.apk`，已在 `vivo X200 Pro mini (10AEBG0DLQ001F5)` 安装并冷启动验证。
