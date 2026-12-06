package com.autoledger.app.update

/**
 * 一个 GitHub Release 在 App 内部的投影。
 *
 * 只保留自动更新真正要用的字段：
 *  - [versionName] 已经剥掉 `v` 前缀与 `-debug` / `-beta` 这类后缀，可以直接和
 *    `BuildConfig.VERSION_NAME` 比较（见 `AppUpdateManager.compareVersions`）；
 *  - [apkDownloadUrl] / [apkFileName] / [apkSizeBytes] 是「挑出来的那个 APK」，
 *    设备 ABI 不匹配（例如 arm64 手机只有 armeabi-v7a 包）时三者可能为 `null` / `0`；
 *  - [htmlUrl] 是浏览器兜底入口，`apkDownloadUrl` 为 `null` 时 UI 让用户手动下载。
 */
data class ReleaseInfo(
    val versionName: String,
    val tagName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long
)

/**
 * 自动更新的状态机。
 *
 * 迁移路径是单向的：
 * `Idle -> Checking -> UpToDate | Available -> Downloading -> ReadyToInstall`，
 * 任何一步出错都落到 [Error]，用户关掉弹窗后回到 [Idle]。
 */
sealed interface UpdateState {

    /** 还没检查过，或者用户关掉了弹窗。 */
    data object Idle : UpdateState

    /** 正在请求 GitHub Releases API。 */
    data object Checking : UpdateState

    /** 服务器上的版本不比当前版本新。 */
    data object UpToDate : UpdateState

    /** 发现新版本，等用户决定是否下载。 */
    data class Available(val release: ReleaseInfo) : UpdateState

    /** 正在下载 APK，[progress] 取值 `0f..1f`。 */
    data class Downloading(val release: ReleaseInfo, val progress: Float) : UpdateState

    /** 安装包已经落地到缓存目录，等系统安装器接手。 */
    data class ReadyToInstall(val release: ReleaseInfo, val apkPath: String) : UpdateState

    /** 网络、磁盘或安装器出错，[message] 直接显示给用户。 */
    data class Error(val message: String) : UpdateState
}
