# aiCamera（构图搭子）

一款面向国内用户的 **vivo X200 Pro mini 专属适配** 极简 AI 拍照与 3D LUT 调色辅助 App（Android 原生独立运行，零自建后端、去 GMS）。

## 文档与原型导航
- 当前版本（`v1.0.1` · 已完成开发与真机验收）：[PRD_v1.0.1.md](./docs/v1.0.1/PRD_v1.0.1.md) ｜ [ARCHITECTURE_v1.0.1.md](./docs/v1.0.1/ARCHITECTURE_v1.0.1.md)
- 已封版基线（`v1.0.0`）：[PRD_v1.0.0.md](./docs/v1.0.0/PRD_v1.0.0.md) ｜ [ARCHITECTURE_v1.0.0.md](./docs/v1.0.0/ARCHITECTURE_v1.0.0.md)
- 版本比对归档与目录索引：[IMPLEMENTATION_ARCHIVE.md](./docs/IMPLEMENTATION_ARCHIVE.md)
- 分支与发布路线：[ROADMAP.md](./docs/ROADMAP.md)
- 在线 LUT 资产库（12 厂牌 · 35 款 Rec.709 `.cube`）：[manifest.json](./lut-catalog/manifest.json)

---

## Step 1：电脑端照片批测与 v1.0.0 / v1.0.1 A/B 对照验证

```bash
export JAVA_HOME=/Users/wangjun/Library/Java/JavaVirtualMachines/corretto-17.0.18/Contents/Home
export AICAMERA_API_KEY="sk-你的百炼Key"

# 单轮批测（默认 qwen3-vl-plus，v1.0.1 几何引擎内核）
./gradlew :photo-advisor-core:run --args="$HOME/Desktop/test_photos"

# 同模型 v1.0.0 vs v1.0.1 并排 A/B 对照评测（生成 ab_compare/ 与 ab_report.html）
./gradlew :photo-advisor-core:run --args="--ab $HOME/Desktop/test_photos"
```

效果图会输出到 `eval_output/` 目录（`--ab` 模式下同时产出 `eval_output/ab_report.html`），终端会打印每张图的真实耗时与 Token 消耗。

---

## Step 2：编译安装 Android App 到 vivo X200 Pro mini

### 方式一：Android Studio（最推荐，自动配好 Android SDK）
1. 用 **Android Studio** 打开 `/Users/wangjun/Desktop/work/my/aiCamera`。
2. 等待 Gradle Sync 完成（已预配阿里云 Maven 镜像）。
3. 用数据线连接 **vivo X200 Pro mini**（在手机「开发者选项」开启 USB 调试），点击顶部 ▶ **Run `android-app`** 即可直接安装运行。

### 方式二：纯命令行打包 APK（需本机已装 Android SDK）
```bash
export JAVA_HOME=/Users/wangjun/Library/Java/JavaVirtualMachines/corretto-17.0.18/Contents/Home
export ANDROID_HOME=~/Library/Android/sdk
./gradlew :android-app:assembleDebug
```
安装包路径：`android-app/build/outputs/apk/debug/android-app-debug.apk`。

### 真机使用说明
1. **断网纯离线可用**：授予相机权限后无需任何 API Key，即可使用全倍率半圆弧形滚轮焦段条（`0.6x ~ 10x+`）、`4:3 / 1:1 / 16:9 / 全屏` 画幅切换、陀螺仪水平仪、YUV 曝光体检、**6 款内置 Rec.709 3D LUT 实时调色**与横竖屏自适应拍照保存（`DCIM/aiCamera`）。
2. **3D LUT 色彩风格与扩展风格库**：
   - 点击固定在 `4:3` 取景画面右下角的极简「魔法棒」图标，可在快门上方展开通透风格抽屉，滑动调节强度（按风格独立记忆）并切换 `1:1` 实景图卡，选中后直接按快门即可所见即所得成片；
   - 点击抽屉右上角 `+` 进入二级页「色彩风格库」，支持多选导入本机 `.cube` 文件（`17³~65³`）并编辑厂牌标签，或在「联网获取」浏览 12 厂牌 35 款精选 Rec.709 风格（支持本机缓存、下拉刷新与分屏对照预览）。
3. **AI 智能构图 v2（BYOK）**：
   - 点击右上角齿轮进入「相机设置」，可一键切换 **4 套主题**（蔡司暗黑 / 徕卡赤红 / 富士森绿 / 日光极简白），填入阿里云百炼 / 豆包 / 智谱 API Key（默认推荐 `qwen3-vl-plus`）；
   - 回到取景页轻点右下角「帮我构图」，端侧将抓取**未套用 LUT 的原始帧**并叠加免费人脸框与九宫格分区测光发送给模型；返回后支持 **1.5 秒干扰物避坑框、`方案1·经典 / 方案2·进阶` 无缝切换、推荐风格一键试色、双圆点对位引导与自动平滑变焦调光**。
