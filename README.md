# aiCamera

一款面向国内用户的 **vivo X200 Pro mini 专属适配** 极简 AI 拍照辅助 App（Android 原生独立运行，零自建后端、去 GMS）。

## 文档与原型导航
- 当前规划（`v1.0.1` · 待审核）：[docs/v1.0.1/PRD_v1.0.1.md](./docs/v1.0.1/PRD_v1.0.1.md)
- 已封版基线（`v1.0.0`）：[docs/v1.0.0/PRD_v1.0.0.md](./docs/v1.0.0/PRD_v1.0.0.md) | [docs/v1.0.0/ARCHITECTURE_v1.0.0.md](./docs/v1.0.0/ARCHITECTURE_v1.0.0.md)
- 分支与发布路线：[docs/ROADMAP.md](./docs/ROADMAP.md)

---

## Step 1：电脑端照片画框批测（验证 `Qwen-VL-Flash` 构图与 Token 消耗）

```bash
export JAVA_HOME=/Users/wangjun/Library/Java/JavaVirtualMachines/corretto-17.0.18/Contents/Home
export AICAMERA_API_KEY="sk-你的百炼Key"
./gradlew :photo-advisor-core:run --args="$HOME/Desktop/test_photos"
```

效果图会输出到 `eval_output/` 目录，终端会打印每张图的真实耗时与 Token 消耗。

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
1. 打开 App 授予相机权限后，**无需填任何密钥**，断网即可直接使用离线辅助（端平提醒、光线过亮/过暗提醒、九宫格、蔡司四焦段切换、拍照存相册）。
2. 点右上角 `···` 进入「相机设置」：
   - 顶部可一键实时切换 **4 套预置主题**（蔡司暗黑 / 徕卡赤红 / 富士森绿 / 日光极简白）。
   - 在「智能构图服务」填入阿里云百炼 / 豆包 / 智谱 API Key 后，回到取景页轻点右下角 **「帮我构图」**，即可体验暖金取景框与 **「按这样拍」** 一键调参。
