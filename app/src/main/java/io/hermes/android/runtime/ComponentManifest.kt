package io.hermes.android.runtime

import io.hermes.android.BuildConfig
import io.hermes.android.core.ServiceId
import java.io.File

/**
 * 可更新组件清单（Hermes Mobile 首启安装与应用内更新的单一事实来源）。
 *
 * 组件分层：
 *  - [NATIVE]  PRoot 原生库，随 APK 打包，极少更新（需重新构建 APK）
 *  - [ROOTFS]  glibc 最小根文件系统，应用内可下载/更新
 *  - [HERMES]  Hermes 核心，由官方 install.sh 安装，应用内可更新
 *
 * 所有 SHA256 均为官方来源，下载后强制校验；校验失败即中止，保证供应链安全。
 */
object ComponentManifest {
    /** 从 [ServiceId.HERMES] 取值，不再独立硬编码，避免出现第三个端口事实来源。 */
    val DASHBOARD_PORT: Int = ServiceId.HERMES.defaultPort

    /**
     * Ubuntu 26.04.1 LTS 最小根文件系统（官方 cdimage，arm64）。
     * 26.04.1 是 26.04 LTS 系列的最新维护版（2026-08 发布，含安全更新），跟随官方当前发行版。
     * URL/SHA256/BYTES 均取自官方 cdimage 的 SHA256SUMS 与 Content-Length。
     */
    const val ROOTFS_URL =
        "https://cdimage.ubuntu.com/ubuntu-base/releases/26.04/release/ubuntu-base-26.04.1-base-arm64.tar.gz"
    const val ROOTFS_SHA256 = "5a1906794ced63a71a8119c3f211ef5f0bbe0a243001b4bbd41fdf80c5b219fd"
    const val ROOTFS_NAME = "ubuntu-base-26.04.1-base-arm64.tar.gz"
    const val ROOTFS_BYTES = 35_092_106L // 官方 Content-Length

    /** apt 源 codename（Ubuntu 26.04 = resolute），ARM 用 ports 源。 */
    const val APT_CODENAME = "resolute"
    const val APT_REPO_ARM = "http://ports.ubuntu.com/ubuntu-ports"
    const val APT_REPO_X86 = "http://archive.ubuntu.com/ubuntu"
    /** apt 备用镜像（不同 CDN，规避单一出口节点被劫持/返回 400）。用 http 以免空 rootfs 缺 CA 证书。 */
    const val APT_REPO_MIRROR = "http://mirrors.aliyun.com/ubuntu-ports"

    /** Hermes 官方安装器（通用 Linux / glibc 版）。 */
    val HERMES_INSTALL_URL: String = BuildConfig.HERMES_INSTALL_URL
    /** 官方安装脚本备用地址（与 HERMES_INSTALL_URL 内容一致，SHA256 校验相同），主源失败时轮换。 */
    const val HERMES_INSTALL_URL_FALLBACK = "https://raw.githubusercontent.com/NousResearch/hermes-agent/main/scripts/install.sh"
    val HERMES_CHANNEL: String = BuildConfig.HERMES_INSTALL_CHANNEL

    enum class Component(val id: String) {
        ROOTFS("rootfs"),
        HERMES("hermes"),
    }

    data class InstalledComponent(val id: String, val version: String, val installedAt: Long)

    /** 组件安装状态记录（写入 filesDir/manager/components/）。 */
    object Installed {
        fun recordFile(filesDir: File, id: String) = File(filesDir, "manager/components/$id.json")
    }
}
