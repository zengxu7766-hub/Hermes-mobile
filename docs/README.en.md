<p align="center">
  <img src="poster.png" alt="Hermes for Android poster" width="360">
</p>

<h1 align="center">Hermes for Android — the AI gateway in your pocket</h1>

<p align="center">
  <strong>No cloud dependency — everything runs locally. One app, your own private AI hub.</strong>
</p>

- ▫️ **Local terminal**: a built-in terminal environment, always connected locally — debug, deploy and hot-update in one place
- ▫️ **All-platform messaging**: one-tap setup for QQ, WeChat and Feishu — summon your AI from the chat apps you already use
- ▫️ **Cron scheduling**: periodic jobs run in the background even with the app closed — log cleanup, heartbeat checks and reminders on autopilot
- ▫️ **Memory + semantic search**: a Python model runs locally and independently, remembering events, people and tags; all data stays on your device
- ▫️ **Freeform personas & skills**: freely compose memory, persona, model config and skills to build your own AI companion

**Your data belongs to you.**

---

Hermes Mobile is an Android host shell. It bundles **no runtime and no model**: on first launch it guides the installation of the official [Hermes Agent](https://github.com/NousResearch/hermes-agent) distribution (generic Linux / glibc build), and provides a local management UI on the phone.

> This is a derived shell of [hermes-for-android](https://github.com/JunWan666/hermes-for-android) (MIT). The original Hermes environment and business logic have been removed. The original author's copyright notice is retained in [LICENSE](../LICENSE) and source headers as MIT requires.

## Features

- **Pure shell, install on demand**: the APK ships no runtime/images/packages; the first launch guides installation of the official Hermes distribution
- **Full management UI**: Jetpack Compose interface — home, terminal, file manager, scheduled tasks, backups, logs, memory library, WebView, foreground-service keepalive
- **Generic Linux route**: the official `install.sh` (glibc), consistent with the PRoot Ubuntu ecosystem — no dependency on Termux's bionic packages
- **Background keepalive**: foreground service + battery-optimization exemption guidance
- **External memory (mnemo)**: the bottom-bar "Memory" page manages an event log — list/search/detail/import; keyword search plus optional semantic search in an isolated environment that never touches Hermes; checkbox-style skeleton repair and vocabulary settings

## External memory (mnemo)

The agent's episodic memory of daily life, stored separately from Hermes' own memory and the journal app — neither rewrites the other.

- Data: `~/.hermes/mnemo/events.jsonl` (append-only, one JSON object per line)
- CLI: `mnemo add/search/get/update/delete/recent/export/import/embed/similar/status`, invoked by the agent through its own shell — zero configuration, no `config.yaml` changes
- Usage guide: `~/.hermes/skills/mnemo/SKILL.md` (maintained by the Hermes agent)
- Semantic search (optional): model `bge-small-zh-int8` (512 dimensions), with an isolated Python environment installed inside `~/.hermes/mnemo/` — **not in the APK, never touching Hermes**; install/uninstall from the app's memory page; falls back to keyword search offline or when the environment is missing, and no failure ever blocks normal logging

## Build

```bash
./gradlew :app:assembleRelease
```

Requires JDK 17 + Android SDK 35. Pushing to `main` triggers GitHub Actions to build the release APK.

## Requirements

- ARM64 Android 8+ (API 26+)
- Internet on first launch to fetch the official Hermes distribution (Python 3.14 + uv + Node + wheels)
- A model provider must be configured (Hermes ships no model; requires a ≥64K-token context)
- Enabling semantic search for the first time requires downloading an isolated Python environment and model (~244 MB); it only writes to the memory directory and does not affect Hermes

## Credits

[Hermes Agent](https://github.com/NousResearch/hermes-agent) (MIT) · [astrbot-for-android](https://github.com/JunWan666/astrbot-for-android) (MIT, shell origin) · [PRoot](https://github.com/proot-me/proot) · Ubuntu

## License

This project is a derivative of MIT-licensed work; third-party components follow their own licenses. See [SHELL-ONLY.md](../SHELL-ONLY.md).
