# Hermes · 空壳版（shell-only）

从 `astrbot-for-android` 提取的**纯外壳**：保留全部 UI 与通用外壳能力，删除所有内置环境、镜像、软件包与业务逻辑实现。运行时（Hermes 官方发行版）改为**首启引导安装**。

> 本分支由原仓库 `main`（commit `88023a7`）克隆而来，原仓库未做任何改动。

## 本次改动

### 品牌 / 身份
- 应用名：`Hermes`（原「AstrBot 运行管理器」，中英文 strings 均已改）
- 包名 / namespace：`io.hermes.android`（原 `io.astrbot.android`），143 个源文件、AIDL、Gradle 全部迁移
- 根项目名：`HermesAndroid`
- Kotlin 类名（如 `AstrBotHome`）**有意保留**——UI 深度引用，改名会破坏界面；仅显示文案改为 Hermes

### 已删除（191 个文件，-45499 行）
- `app/src/main/assets/runtime/`：AstrBot / Harness / desktop 全部安装与运行脚本
- `app/src/main/assets/observer/`：OneBot 观察器
- `runtime/*.lock.json`、`*.lock.txt`、`provision-*.sh`、`export-runtime.sh`、`update-public-key.der`、许可清单等离线镜像供应链文件
- `app/build.gradle.kts` 中：bundled 离线镜像 flavor、lock 文件强校验、第三方通知归档校验、更新公钥读取

### 已保留（UI 100% 完整）
- 全部 144 个 Kotlin 文件（UI / 状态类型 / 进程管理）
- `core/`（ProcessSupervisor 等纯能力）、`native/`（process_runner.c / terminal_runner.c）
- `assets/terminal/`、`assets/webui/`、`res/`（含全部 1845 个字符串资源，0 引用缺失）
- 前台服务、保活、WebView、终端、备份、Shizuku 等外壳能力

### 新增
- `runtime/HermesInstaller.kt`：首启引导骨架——官方源 `https://hermes-agent.nousresearch.com/install.sh`、stable 通道、dashboard 端口 9119、`installCommand()` 含 `--skip-browser --skip-computer-use --non-interactive`
- `HermesFirstLaunchGuide.kt`：Compose 覆盖层，无运行时时显示引导界面
- `MainActivity.kt` setContent 用 `HermesFirstLaunchGuide { ManagerScreen() }` 包裹，**未改动原 UI 结构**

## 构建方式
```bash
./gradlew :app:assembleBootstrapDebug
```
仅 arm64-v8a / x86_64，无离线镜像依赖。

## ⚠️ 已知边界（下一步待做）
1. **引导骨架未接实际安装**：最小 glibc rootfs 种子 + 执行 install.sh + 进度回传尚未实现，按钮为占位
2. **无法编译验证**：本机无 JDK / Android SDK / Gradle；已做静态校验（包名 0 残留、资源引用 0 缺失、BuildConfig 字段一致、Gradle 括号配对），但首次在有工具链的机器上构建仍可能暴露编译错误
3. **业务代码仍在但已断粮**：AstrBot / Harness / cpolar / QQ 等 .kt 保留以维持 UI 可编译，其依赖的资产已删除；这些功能点进去会报错，属预期（后续按「极简白纸」目标逐步清理）
4. `tools/` 与 `docs/` 中的旧构建脚本/指南仍指向已删除的供应链流程，未清理（不参与 APK 构建，仅文档参考）
