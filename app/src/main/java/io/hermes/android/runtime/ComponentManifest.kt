package io.hermes.android.runtime

import io.hermes.android.BuildConfig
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
    const val DASHBOARD_PORT = 9119

    /** Ubuntu 24.04.5 最小根文件系统（官方 cdimage，arm64）。 */
    const val ROOTFS_URL =
        "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04.1/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
    const val ROOTFS_SHA256 = "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"
    const val ROOTFS_NAME = "ubuntu-base-24.04.5-base-arm64.tar.gz"
    const val ROOTFS_BYTES = 31_000_000L // 预估，仅用于空间检查；实际以下载为准

    /** Hermes 官方安装器（通用 Linux / glibc 版）。 */
    val HERMES_INSTALL_URL: String = BuildConfig.HERMES_INSTALL_URL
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
