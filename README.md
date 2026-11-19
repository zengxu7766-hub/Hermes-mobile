# Hermes Mobile

<p align="center">
  <strong>在 Android 手机上本地运行 Hermes Agent 的宿主外壳</strong>
</p>

Hermes Mobile 是一个 Android 应用外壳：它本身**不内置任何运行环境或模型**，而是在首次启动时引导安装 [Hermes Agent](https://github.com/NousResearch/hermes-agent) 官方发行版（通用 Linux / glibc 版），并在手机上提供本地管理界面。

> 本项目是从 [astrbot-for-android](https://github.com/JunWan666/astrbot-for-android) 提取的派生外壳（MIT），已移除原 AstrBot 环境与业务逻辑。原作者版权声明按 MIT 许可要求保留在 [LICENSE](LICENSE) 与源码文件头中。

## 特性

- **纯外壳，按需安装**：APK 不含运行时/镜像/软件包，首启引导安装 Hermes 官方发行版
- **完整管理界面**：沿用原项目的 Jetpack Compose 界面——首页、终端、备份、日志、WebView、前台服务保活
- **通用 Linux 版路线**：官方 `install.sh`（glibc），与 PRoot Ubuntu 生态一致，不依赖 Termux 的 bionic 包
- **后台保活**：前台服务 + Shizuku + 电池优化豁免引导

## 当前状态（alpha）

- UI 外壳已提取，品牌与包名（`io.hermes.android`）已切换为 Hermes
- 首启引导为**骨架**：官方安装源 `https://hermes-agent.nousresearch.com/install.sh`、dashboard 端口 `9119` 已定义，但**实际安装流程（最小 glibc rootfs 种子 + 执行 install.sh + 进度回传）尚未接入**
- 由于本机无 JDK/Android SDK，尚未做编译验证；详见 [SHELL-ONLY.md](SHELL-ONLY.md)

## 构建

```bash
./gradlew :app:assembleBootstrapDebug
```

需要 JDK 17 + Android SDK 35。

## 运行前置条件

- ARM64 Android 8+（API 26+）
- 首次启动需联网下载 Hermes 官方发行版（Python 3.14 + uv + Node + wheels）
- 推理需配置模型 provider（Hermes 不自带模型，要求上下文 ≥ 64K tokens）

## 致谢

[Hermes Agent](https://github.com/NousResearch/hermes-agent)（MIT）· [astrbot-for-android](https://github.com/JunWan666/astrbot-for-android)（MIT，本项目外壳来源）· [PRoot](https://github.com/proot-me/proot) · Ubuntu

## 许可

本项目为 MIT 许可的派生作品；第三方组件遵循各自许可，详见 [SHELL-ONLY.md](SHELL-ONLY.md)。
