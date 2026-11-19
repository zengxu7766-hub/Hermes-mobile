package io.hermes.android.runtime

import android.content.Context
import io.hermes.android.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * 首启引导安装框架（骨架）。
 *
 * 空壳 APK 不包含任何运行时、镜像或软件包。首次启动时由本框架引导用户
 * 安装 Hermes 官方发行版（通用 Linux / glibc 版）：
 *   https://hermes-agent.nousresearch.com/install.sh
 *
 * 真实安装需要在 PRoot 内准备一个最小 glibc 根文件系统种子后再执行 install.sh；
 * 该步骤尚未接入（见 installCommand 的 TODO），当前仅提供状态与契约，避免空壳
 * 在未提供运行时时误以为环境已就绪。
 */
object HermesInstaller {
    const val INSTALL_URL: String = BuildConfig.HERMES_INSTALL_URL
    const val CHANNEL: String = BuildConfig.HERMES_INSTALL_CHANNEL

    /** dashboard 默认端口，供 WebView 入口复用。 */
    const val DASHBOARD_PORT = 9119

    data class InstallState(
        val available: Boolean = false,
        val busy: Boolean = false,
        val stage: String = "",
        val error: String? = null,
    )

    val state = MutableStateFlow(InstallState())

    /**
     * 生成在 PRoot glibc 根文件系统内执行的安装命令。
     * 使用官方 install.sh，裁剪浏览器/computer-use 与交互步骤；
     * --non-interactive 使安装可由 App 自动化驱动。
     */
    fun installCommand(rootfs: File): List<String> = listOf(
        "/bin/sh", "-c",
        "curl -fsSL $INSTALL_URL | sh -s -- --channel $CHANNEL " +
            "--skip-browser --skip-computer-use --non-interactive",
    )

    /** 占位：真实安装逻辑（最小 rootfs 种子 + 执行 install.sh + 进度回传）尚待实现。 */
    fun describe(): String = "Hermes 官方发行版首启引导（骨架，未接入实际安装）"
}
