# Hermes Mobile

<p align="center">
  <strong>A host shell for running Hermes Agent locally on Android</strong>
</p>

Hermes Mobile is an Android host shell. It bundles **no runtime and no model**: on first launch it guides the installation of the official [Hermes Agent](https://github.com/NousResearch/hermes-agent) distribution (generic Linux / glibc build), and provides a local management UI on the phone.

> This is a derived shell of [astrbot-for-android](https://github.com/JunWan666/astrbot-for-android) (MIT). The original AstrBot environment and business logic have been removed. The original author's copyright notice is retained in [LICENSE](../LICENSE) and source headers as MIT requires.

## Features

- **Pure shell, install on demand**: the APK ships no runtime/images/packages; the first launch guides installation of the official Hermes distribution
- **Full management UI**: the original Jetpack Compose interface is preserved — home, terminal, backup, logs, WebView, foreground-service keepalive
- **Generic Linux route**: the official `install.sh` (glibc), consistent with the PRoot Ubuntu ecosystem — no dependency on Termux's bionic packages
- **Background keepalive**: foreground service + Shizuku + battery-optimization exemption guidance

## Status (alpha)

- The shell UI has been extracted; branding and package name (`io.hermes.android`) switched to Hermes
- The first-launch guide is a **skeleton**: the official install source `https://hermes-agent.nousresearch.com/install.sh` and dashboard port `9119` are defined, but the **actual install flow (minimal glibc rootfs seed + running install.sh + progress reporting) is not wired up yet**
- No build verification on the host (no JDK/Android SDK); see [SHELL-ONLY.md](../SHELL-ONLY.md)

## Build

```bash
./gradlew :app:assembleBootstrapDebug
```

Requires JDK 17 + Android SDK 35.

## Requirements

- ARM64 Android 8+ (API 26+)
- Internet on first launch to fetch the official Hermes distribution (Python 3.14 + uv + Node + wheels)
- A model provider must be configured (Hermes ships no model; requires a ≥64K-token context)

## Credits

[Hermes Agent](https://github.com/NousResearch/hermes-agent) (MIT) · [astrbot-for-android](https://github.com/JunWan666/astrbot-for-android) (MIT, shell origin) · [PRoot](https://github.com/proot-me/proot) · Ubuntu

## License

This project is a derivative of MIT-licensed work; third-party components follow their own licenses. See [SHELL-ONLY.md](../SHELL-ONLY.md).
