# 构图搭子（aiCamera）Git 版本与分支管理路线

> **当前基线**：已封版 **`v1.0.0`**，当前开发版本号 **`1.0.1`**  
> **适用范围**：`main` 主干保护、特性开发、真机热修、版本封版与 Tag 发布

---

## 1. 整体分支模型

采用 **「稳定主干 `main` + 短生命周期开发分支 + 语义化版本 Tag」** 的轻量 Git 工作流：

```text
main        ──●────────────────────●──────────────●────────▶  (始终可编、可推真机)
              │ (tag: v1.0.0)      ▲              ▲ (tag: v1.0.1 / v1.1.0)
              │                    │              │
feat/*        └──●──●──●───────────┘              │
                                                  │
hotfix/*      ────────────────────────────────────┘  (针对已封版 v1.0.0 的紧急修复)
```

| 分支 / 标签 | 命名规范 | 生命周期 | 职责与规则 |
| :--- | :--- | :--- | :--- |
| **主干分支** | `main` | 永久 | 永远保持可编译、单测通过、可直推真机运行；不直接在 `main` 上做未验证的实验性提交。 |
| **功能分支** | `feat/<简短主题>` | 短期（用完即删） | 从 `main` 切出，用于日常功能迭代；真机验证通过后合并回 `main` 并删除分支。 |
| **修复分支** | `fix/<简短主题>` | 短期（用完即删） | 从 `main` 切出，用于日常 Bug 修复；验证通过后合并回 `main` 并删除分支。 |
| **紧急热修分支** | `hotfix/v1.0.x-<问题>` | 短期（用完即删） | 当 `main` 已向前推进到 V1.1、但需要单独给 V1.0 修 Bug 时，从 `v1.0.0` Tag 切出，修完合回 `main` 并打 `v1.0.1`。 |
| **发布标签** | `v<主>.<次>.<修订>` | 永久不可变 | 每次封版或发包时在 `main`（或热修节点）上打附注 Tag，作为回滚和 APK 构建的唯一基准。 |

---

## 2. 语义化版本号规则（SemVer）

- **`v1.0.0`（主版本.次版本.修订号）**：
  - **主版本（Major，`X.0.0`）**：架构级调整或重大里程碑升级。
  - **次版本（Minor，`1.X.0`）**：常规迭代封版（如 `v1.1.0`、`v1.2.0`）。
  - **修订号（Patch，`1.0.X`）**：仅针对已封版版本的 Bug 修复或小修小补（如 `v1.0.1`）。

---

## 3. 各阶段 Git 标准操作流程

### 阶段 A：V1.0 封版（当前节点）
```bash
# 1. 检查工作区状态，确认无需追踪的构建产物未被纳入
git status

# 2. 提交 V1.0 最终收口改动到 main
git add -A
git commit -m "chore(release): finalize v1.0.0"

# 3. 在 main 当前提交上打 V1.0 封版 Tag
git tag -a v1.0.0 -m "Release v1.0.0"

# 4. 如有远程仓库，同步推送主干与 Tag
git push origin main --tags
```

### 阶段 B：日常迭代开发（V1.0 之后）
每次开始新改动前，不直接在 `main` 上提交，统一从最新 `main` 切分支：
```bash
# 1. 确保 main 在最新基线
git checkout main
git pull origin main   # 若有远程

# 2. 切出功能/修复分支
git checkout -b feat/xxx   # 或 fix/xxx

# 3. 分步小粒度提交，真机验证通过后合并回 main
git add <相关文件>
git commit -m "feat: ..."

# 4. 合并回 main（推荐 --no-ff 保留清晰分支节点，或 squash 保持线性）
git checkout main
git merge --no-ff feat/xxx
git branch -d feat/xxx
```

### 阶段 C：下一个版本封版（如 `v1.1.0`）
```bash
git checkout main
# 更新版本号（android-app/build.gradle.kts 中的 versionCode / versionName）后提交
git commit -am "chore(release): bump version to 1.1.0"
git tag -a v1.1.0 -m "Release v1.1.0"
git push origin main --tags
```

### 阶段 D：针对已封版 V1.0 的紧急热修（不影响新版本开发）
```bash
# 1. 基于 v1.0.0 标签切出热修分支
git checkout -b hotfix/v1.0.1 v1.0.0

# 2. 修复并真机验证后提交、打补丁 Tag
git commit -am "fix: ..."
git tag -a v1.0.1 -m "Hotfix v1.0.1"

# 3. 将修复合并回 main，避免后续版本丢失该修复
git checkout main
git merge --no-ff hotfix/v1.0.1
git branch -d hotfix/v1.0.1
```

---

## 4. Commit 规范与仓库卫生
- **Commit 前缀**：
  - `feat:` 新增功能
  - `fix:` Bug 修复
  - `ui:` 界面/图标/样式调整
  - `refactor:` 代码重构
  - `docs:` 文档改动
  - `chore:` 版本号、构建脚本、封版操作
- **禁止入库文件**（已在 `.gitignore` 中配置）：`build/`、`.gradle/`、`.kotlin/`、`local.properties`、`.env`、`eval_output/`、`*.keystore` / `*.jks`（后续签名文件需单独加入 `.gitignore`，严禁提交密钥）。
