# Hermes Mobile · 空壳 + 分步安装

从 `astrbot-for-android` 提取的**外壳**：保留全部 UI，删除原 AstrBot 内置环境/业务资产。运行时改为**首启分步安装**，借鉴 [Complete Linux Installer](https://github.com/devwithzachary/LinuxOnAndroid) 在同设备上验证过的 Ubuntu + PRoot 方案。

> 本分支由原仓库 `main`（commit `88023a7`）克隆而来，原仓库未改动。主项目 MIT；native 库许可见 [NATIVE-LICENSES.md](NATIVE-LICENSES.md)。

## 首启分步安装（6+1 步）

未安装完成前用不透明覆盖层**锁定首页**，必须完成安装才能进入主界面：

1. **PREPARE** — 检查 ARM64 / 2.5GB 空间
2. **ROOTFS** — 下载 Ubuntu 26.04 base arm64 官方 tarball，断点续传 + SHA256 校验
3. **EXTRACT** — Java 层 `TarArchiveInputStream` 解压（symlink/hardlink/权限处理），避免空 rootfs 无 tar
4. **BOOTSTRAP** — PRoot 内 apt 配置（resolute 源、权限修复、沙箱配置）+ 安装 curl/git/python3 等基础包
5. **HERMES** — PRoot 内执行官方 `install.sh --skip-browser --skip-computer-use --non-interactive`
6. **VERIFY** — 确认 hermes 命令，落盘组件记录

- 每步状态/进度/日志/错误重试由 `HermesFirstLaunchGuide.kt` 渲染
- 引擎 `runtime/HermesInstaller.kt`；组件清单（URL/SHA/端口 9119）`runtime/ComponentManifest.kt`

## 应用内更新（关于页）

`ProjectAboutDialog` 增加"应用内更新"：显示已装组件版本，提供"更新 Hermes 核心"（PRoot 内跑 `hermes update`，保留配置/技能/记忆），实现在 `runtime/HermesUpdater.kt`。

## native 库（PRoot）

`app/src/main/jniLibs/arm64-v8a/*.so` 来自 Complete Linux Installer 的预编译库（GPL-2.0/LGPL/BSD，见 NATIVE-LICENSES.md），已验证在同内核 Android 14 设备可用。`tools/prepare_native_libs.py` 用 NDK 编译本项目自己的 process/terminal runner，CI 中调用。

## 构建与验证

- GitHub Actions `.github/workflows/build-apk.yml`：push main 触发，准备 native + `assembleBootstrapDebug`，产物上传 artifact（retention 30 天）
- 本机无 JDK/SDK，靠静态校验 + CI 编译；每次推送均经 CI 编译通过
- debug APK 已验证打包全部 6 个 native .so

## 边界

1. 真实安装流程尚未在**设备端实机跑通**（本机无法运行 Android APK）；SHA/URL/apt 源已联网验证可用，但 PRoot 内 apt 与 install.sh 的完整执行需实机确认
2. 业务 .kt（AstrBot/cpolar/QQ 等）保留以维持 UI 可编译，其依赖资产已删，点开报错属预期过渡态
3. Hermes dashboard（9119）与 gateway 的启动/WebView 接入尚未实现（当前装完只到可用 hermes 命令）
