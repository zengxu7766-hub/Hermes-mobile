<p align="center">
  <img src="docs/poster.png" alt="Hermes for Android 宣传海报" width="360">
</p>

<h1 align="center">Hermes for Android —— 把 AI 网关装进你的手机</h1>

<p align="center">
  <strong>无需依赖云端，所有运算本地运行。一款 App，就是专属于你的私有 AI 智能中枢。</strong>
</p>

- ▫️ **本地终端**：内置终端环境，随时直连本地，调试、部署、热更新一站式完成
- ▫️ **全平台消息接入**：QQ、微信、飞书一键对接，在常用聊天软件里随时唤起 AI
- ▫️ **Cron 定时任务调度**：后台周期执行，关闭 App 也能自动运行，日志清理、心跳巡检、周期提醒全自动
- ▫️ **记忆库 + 语义检索**：Python 模型本地独立运行，记住事件、人物、标签；所有数据仅保存在本机
- ▫️ **人设 & 技能自由扩展**：记忆、人设、模型配置、技能四大模块自由编排，打造懂你的专属 AI 分身

**你的数据，只属于你。**

---

Hermes Mobile 是一个 Android 应用外壳：它本身**不内置任何运行环境或模型**，而是在首次启动时引导安装 [Hermes Agent](https://github.com/NousResearch/hermes-agent) 官方发行版（通用 Linux / glibc 版），并在手机上提供本地管理界面。

> 本项目是从 [hermes-for-android](https://github.com/JunWan666/hermes-for-android) 提取的派生外壳（MIT），已移除原 Hermes 环境与业务逻辑。原作者版权声明按 MIT 许可要求保留在 [LICENSE](LICENSE) 与源码文件头中。

## 特性

- **纯外壳，按需安装**：APK 不含运行时/镜像/软件包，首启引导安装 Hermes 官方发行版
- **完整管理界面**：Jetpack Compose 界面——首页、终端、文件管理、定时任务、备份、日志、记忆库、WebView、前台服务保活
- **通用 Linux 版路线**：官方 `install.sh`（glibc），与 PRoot Ubuntu 生态一致，不依赖 Termux 的 bionic 包
- **后台保活**：前台服务 + 电池优化豁免引导
- **外接记忆 mnemo**：底栏「记忆库」页管理事件流水——统一走 CLI 检索（关键词/语义一键切换）、详情、导入/导出备份；支持中文切词与语义零结果自动回退；勾选式骨架修复、词表设置

## 外接记忆 mnemo

Agent 的生活叙事情景记忆，与 Hermes 自带记忆、日记应用分开存放，互不改写。

- 数据：`~/.hermes/mnemo/events.jsonl`（append-only，一行一条 JSON）
- CLI：`mnemo add/search/get/update/delete/recent/export/import/embed/similar/status`，agent 通过自带 shell 调用，零配置、不碰 `config.yaml`
- 检索统一走 CLI：App 记忆页不再直读 events.jsonl，`search` 由 CLI 完成中文切词、结构化过滤、语义打分与 archived 过滤；检索通道标记走 stderr，不污染 JSONL 输出
- 用法说明：`~/.hermes/skills/mnemo/SKILL.md`（由 Hermes agent 维护）
- 语义检索（可选）：模型 `bge-small-zh-int8`（512 维），独立 python + 依赖装在 `~/.hermes/mnemo/` 内，**不进 APK、不碰 Hermes**，在 App 记忆页手动安装/卸载，搜索框下方可一键切换语义/关键词；语义打分走 venv 内 numpy 批量计算（一次载入、TopK 回传），中文 query 无需空格；离线、环境缺失或语义零结果时自动回退关键词，任何失败都不阻塞正常记录
- 备份：App 记忆页支持 SAF 导入/导出 zip；CLI `export [--out 路径]` 默认写跟随环境的下载目录（不写死项目名）

## 构建

```bash
./gradlew :app:assembleRelease
```

需要 JDK 17 + Android SDK 35。推送到 `main` 会触发 GitHub Actions 构建 release APK。

## 运行前置条件

- ARM64 Android 8+（API 26+）
- 首次启动需联网下载 Hermes 官方发行版（Python 3.14 + uv + Node + wheels）
- 推理需配置模型 provider（Hermes 不自带模型，要求上下文 ≥ 64K tokens）
- 语义检索首次启用需联网下载独立 python 与模型（约 244MB）；仅写记忆目录，不影响 Hermes

## 致谢

[Hermes Agent](https://github.com/NousResearch/hermes-agent)（MIT）· [astrbot-for-android](https://github.com/JunWan666/astrbot-for-android)（MIT，本项目外壳来源）· [PRoot](https://github.com/proot-me/proot) · Ubuntu

## 许可

本项目为 MIT 许可的派生作品；第三方组件遵循各自许可，详见 [SHELL-ONLY.md](SHELL-ONLY.md)。
