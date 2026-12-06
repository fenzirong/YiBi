package com.autoledger.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.autoledger.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 轻量级 GitHub Releases 自动更新管理器。
 *
 * 刻意不引入任何新的 Gradle 依赖：HTTP 用 JDK 自带的 [HttpURLConnection]，JSON 用 Android
 * 平台内置的 [JSONObject]，安装包共享用 androidx 的 `FileProvider`（早已在依赖图里）。
 *
 * 分两层：
 *  1. 纯函数层 —— [compareVersions] / [selectBestAsset] / [parseReleaseJson] 只做字符串与
 *     JSON 解析，不碰 `Context`、不发请求，因此在 `app/src/test` 的 JVM 单测里可以直接跑。
 *  2. 运行时层 —— [checkLatestRelease] / [downloadApk] / [installApk] 才需要 `Context`，
 *     全部在自己的 IO 线程上完成，主线程只收进度回调。
 *
 * 安全性：只信任 `https://api.github.com` 的 Release 元数据，APK 通过系统安装器
 * （`ACTION_VIEW` 加 `application/vnd.android.package-archive`）交给用户确认，App 自身不会静默安装。
 */
class AppUpdateManager {

    /** Release 资产里的一条候选（一个可下载文件）。 */
    data class AssetCandidate(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long
    )

    // ------------------------------------------------------------------ 纯逻辑

    /**
     * 语义化版本比较，只比较「点分整数段」。
     *
     * 归一化规则：去掉前导 `v` / `V`，丢掉 `-debug`、`-beta`、`+build` 这类后缀，
     * 缺位补 `0`（`1.4` 与 `1.4.0` 相等）。
     *
     * @return `latest` 比 `current` 新时返回负数；相等返回 `0`；`current` 更新时返回正数
     */
    fun compareVersions(current: String, latest: String): Int {
        val currentParts = versionSegments(current)
        val latestParts = versionSegments(latest)
        val length = maxOf(currentParts.size, latestParts.size)
        for (index in 0 until length) {
            val left = currentParts.getOrElse(index) { 0 }
            val right = latestParts.getOrElse(index) { 0 }
            if (left != right) return if (left > right) 1 else -1
        }
        return 0
    }

    /**
     * 从 Release 的资产列表里挑出最适合本机的 APK。
     *
     * 选择顺序：
     *  1. 文件名里直接出现设备 ABI 字面量（`arm64-v8a` 优先于 `armeabi-v7a`，即
     *     [supportedAbis] 的顺序，也就是 `Build.SUPPORTED_ABIS` 的偏好顺序）；
     *  2. 退一步按 ABI 家族匹配（`aarch64` 认作 `arm64`、`v7a` 认作 `arm`…）；
     *  3. 再退到 universal / all-abi 通用包；
     *  4. 最后兜底取第一个 APK。
     *
     * @return 一个 APK 都没有时返回 `null`
     */
    fun selectBestAsset(
        assets: List<AssetCandidate>,
        supportedAbis: List<String>
    ): AssetCandidate? {
        val apks = assets.filter { candidate ->
            candidate.name.endsWith(APK_EXTENSION, ignoreCase = true) &&
                candidate.downloadUrl.isNotBlank()
        }
        if (apks.isEmpty()) return null

        // 1. ABI 字面量命中，按设备的偏好顺序
        for (abi in supportedAbis) {
            val token = abi.trim().lowercase()
            if (token.isEmpty()) continue
            val match = apks.firstOrNull { candidate ->
                candidate.name.lowercase().contains(token)
            }
            if (match != null) return match
        }

        // 2. ABI 家族命中
        for (abi in supportedAbis) {
            val family = abiFamilyOfToken(abi) ?: continue
            val match = apks.firstOrNull { candidate ->
                abiFamilyOfName(candidate.name) == family
            }
            if (match != null) return match
        }

        // 3. 通用包
        val universal = apks.firstOrNull { candidate ->
            val lower = candidate.name.lowercase()
            UNIVERSAL_MARKERS.any { marker -> lower.contains(marker) }
        }
        if (universal != null) return universal

        // 4. 兜底
        return apks.first()
    }

    /**
     * 把 GitHub `releases/latest` 的响应体解析成 [ReleaseInfo]。
     *
     * 容错策略：字段缺失就用空串 / `0`；没有 `tag_name` 也没有 `name`（例如 GitHub 的错误
     * 响应体 `{"message":"Not Found"}`）或整体不是合法 JSON 时返回 `null`。
     */
    fun parseReleaseJson(jsonText: String, supportedAbis: List<String>): ReleaseInfo? {
        if (jsonText.isBlank()) return null
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null

        val tagName = root.optString("tag_name").trim()
        val title = root.optString("name").trim()
        if (tagName.isEmpty() && title.isEmpty()) return null

        val versionName = normalizeVersionLabel(tagName.ifEmpty { title })
        if (versionName.isEmpty()) return null

        val notes = root.optString("body").trim()
        val htmlUrl = root.optString("html_url").trim()
        val bestAsset = selectBestAsset(readAssets(root), supportedAbis)

        return ReleaseInfo(
            versionName = versionName,
            tagName = tagName.ifEmpty { versionName },
            title = title.ifEmpty { tagName.ifEmpty { "一笔 $versionName" } },
            notes = notes,
            htmlUrl = htmlUrl,
            apkDownloadUrl = bestAsset?.downloadUrl,
            apkFileName = bestAsset?.name,
            apkSizeBytes = bestAsset?.sizeBytes ?: 0L
        )
    }

    // ------------------------------------------------------------------ 运行时

    /**
     * 请求 GitHub Releases API，判断是否有比 [currentVersion] 更新的版本。
     *
     * @return 成功且有新版本时 `Result.success(ReleaseInfo)`；已是最新（或仓库还没有 Release）
     *   时 `Result.success(null)`；网络 / HTTP / 解析错误时 `Result.failure`
     */
    suspend fun checkLatestRelease(
        currentVersion: String = BuildConfig.VERSION_NAME
    ): Result<ReleaseInfo?> = withContext(Dispatchers.IO) {
        try {
            val json = fetchLatestReleaseJson()
            val release = parseReleaseJson(json, deviceAbis())
            val isNewer = release != null &&
                compareVersions(currentVersion, release.versionName) < 0
            Result.success(if (isNewer) release else null)
        } catch (notFound: UpdateRequestException) {
            if (notFound.statusCode == HTTP_NOT_FOUND) {
                Result.success(null)
            } else {
                Result.failure(notFound)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /**
     * 下载 [release] 的 APK 到 `cacheDir/updates/`。
     *
     * 细节：
     *  - 先清掉上一版本残留的 `.apk` / `.part`（同名目标除外），避免缓存无限增长；
     *  - 先写 `.part` 再重命名，中途失败不会留下一个「看起来完整」的坏包；
     *  - 若同名文件已存在且大小与 Release 声明一致，直接复用、不再下载；
     *  - 16KB 缓冲流式写盘，进度回调取值 `0f..1f`。
     */
    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val downloadUrl = release.apkDownloadUrl
                ?: throw IOException("该版本没有可下载的安装包")

            val directory = File(context.cacheDir, UPDATES_DIR_NAME)
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("无法创建更新缓存目录")
            }

            val fileName = release.apkFileName?.takeIf { it.isNotBlank() } ?: DEFAULT_APK_FILE_NAME
            val target = File(directory, fileName)

            cleanOldApks(directory, keepName = target.name)

            val reusable = target.exists() &&
                target.length() > 0L &&
                release.apkSizeBytes > 0L &&
                target.length() == release.apkSizeBytes
            if (reusable) {
                onProgress(1f)
                return@withContext Result.success(target)
            }

            val partial = File(directory, target.name + PARTIAL_SUFFIX)
            if (partial.exists()) runCatching { partial.delete() }

            val connection = openConnection(downloadUrl, DOWNLOAD_READ_TIMEOUT_MILLIS)
            try {
                val status = connection.responseCode
                if (status !in HTTP_OK_RANGE) throw UpdateRequestException(status)

                val declaredBytes = connection.contentLengthLong.takeIf { it > 0L }
                    ?: release.apkSizeBytes
                var copiedBytes = 0L

                connection.inputStream.use { input ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            copiedBytes += read.toLong()
                            val ratio = if (declaredBytes > 0L) {
                                copiedBytes.toFloat() / declaredBytes.toFloat()
                            } else {
                                0f
                            }
                            onProgress(ratio.coerceIn(0f, 1f))
                        }
                        output.flush()
                    }
                }
            } finally {
                runCatching { connection.disconnect() }
            }

            if (partial.length() <= 0L) throw IOException("下载到的安装包为空")

            if (target.exists() && !target.delete()) {
                throw IOException("无法覆盖旧的安装包缓存")
            }
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                runCatching { partial.delete() }
            }

            onProgress(1f)
            Result.success(target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /** 「安装未知来源应用」是否已对本 App 授权；API 26 以下无需该权限。 */
    fun canInstallPackages(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return context.packageManager.canRequestPackageInstalls()
    }

    /** 跳到本 App 的「安装未知应用」授权页；失败时退回应用详情设置页。 */
    fun openInstallUnknownAppsSettings(context: Context) {
        val direct = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            .setData(Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(direct) }.isSuccess) return

        val fallback = Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(fallback) }
    }

    /**
     * 唤起系统安装器。
     *
     * APK 位于 `cacheDir`，必须经 `FileProvider` 换成 `content://` URI 并授予读权限，
     * 否则 Android 7+ 会直接抛 `FileUriExposedException`。
     *
     * @return `false` 表示文件不可用、Provider 未配置或系统里没有安装器
     */
    fun installApk(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists() || apkFile.length() <= 0L) return false

        val uri: Uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
        }.getOrNull() ?: return false

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    // ------------------------------------------------------------------ 内部实现

    /** GET [GITHUB_LATEST_RELEASE_API]，返回原始 JSON 文本。 */
    private fun fetchLatestReleaseJson(): String {
        val connection = openConnection(GITHUB_LATEST_RELEASE_API, TIMEOUT_MILLIS)
        try {
            val status = connection.responseCode
            if (status !in HTTP_OK_RANGE) throw UpdateRequestException(status)
            return connection.inputStream
                .bufferedReader(Charsets.UTF_8)
                .use { reader -> reader.readText() }
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** 统一超时、User-Agent 与重定向设置；GitHub API 会拒绝没有 User-Agent 的请求。 */
    private fun openConnection(url: String, readTimeoutMillis: Int): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = TIMEOUT_MILLIS
        connection.readTimeout = readTimeoutMillis
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        return connection
    }

    /** 读 `assets` 数组；元素缺字段的直接跳过。 */
    private fun readAssets(root: JSONObject): List<AssetCandidate> {
        val array = root.optJSONArray("assets") ?: return emptyList()
        val assets = ArrayList<AssetCandidate>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val name = item.optString("name").trim()
            val url = item.optString("browser_download_url").trim()
            if (name.isEmpty() || url.isEmpty()) continue
            assets += AssetCandidate(
                name = name,
                downloadUrl = url,
                sizeBytes = item.optLong("size", 0L)
            )
        }
        return assets
    }

    /** 本机 ABI 偏好顺序（`Build.SUPPORTED_ABIS` 已按优先队列排序）。 */
    private fun deviceAbis(): List<String> = Build.SUPPORTED_ABIS.toList()

    /** 清掉缓存目录里上一版本的安装包，只留下 [keepName]。 */
    private fun cleanOldApks(directory: File, keepName: String) {
        val files = directory.listFiles() ?: return
        for (file in files) {
            if (!file.isFile || file.name == keepName) continue
            val lower = file.name.lowercase()
            if (lower.endsWith(APK_EXTENSION) || lower.endsWith(PARTIAL_SUFFIX)) {
                runCatching { file.delete() }
            }
        }
    }

    /** `v1.4.0` 归一化为 `1.4.0`；`1.4.0-debug` 归一化为 `1.4.0`。 */
    private fun normalizeVersionLabel(raw: String): String = raw.trim()
        .removePrefix("v")
        .removePrefix("V")
        .substringBefore('-')
        .substringBefore('+')
        .trim()

    /** 归一化后按 `.` 切段，每段只取数字前缀；非数字段记 `0`。 */
    private fun versionSegments(raw: String): List<Int> {
        val cleaned = normalizeVersionLabel(raw)
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    private fun abiFamilyOfToken(abi: String): String? {
        val token = abi.trim().lowercase()
        if (token.isEmpty()) return null
        return ABI_FAMILIES.entries
            .firstOrNull { entry -> entry.value.any { marker -> token.contains(marker) } }
            ?.key
    }

    private fun abiFamilyOfName(fileName: String): String? {
        val lower = fileName.lowercase()
        return ABI_FAMILIES.entries
            .firstOrNull { entry -> entry.value.any { marker -> lower.contains(marker) } }
            ?.key
    }

    companion object {

        /** 本 App 的 Releases 最新版本接口。 */
        const val GITHUB_LATEST_RELEASE_API: String =
            "https://api.github.com/repos/fenzirong/YiBi/releases/latest"

        /** 安装包缓存子目录（与 `res/xml/file_paths.xml` 里的 `path="updates/"` 对应）。 */
        const val UPDATES_DIR_NAME: String = "updates"

        /** GitHub 要求带 User-Agent，否则返回 403。 */
        private const val USER_AGENT = "YiBi-Android"

        private const val TIMEOUT_MILLIS = 10_000
        private const val DOWNLOAD_READ_TIMEOUT_MILLIS = 30_000
        private const val BUFFER_SIZE = 16 * 1024
        private const val HTTP_NOT_FOUND = 404
        private val HTTP_OK_RANGE = 200..299

        private const val APK_EXTENSION = ".apk"
        private const val PARTIAL_SUFFIX = ".part"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val DEFAULT_APK_FILE_NAME = "YiBi-update.apk"

        /** 通用包文件名里常见的标记。 */
        private val UNIVERSAL_MARKERS = listOf("universal", "all-abi", "noabi", "-all-")

        /**
         * ABI 家族 -> 文件名 / ABI 名里可能出现的标记。
         *
         * 顺序有意义：`arm64` 必须排在 `arm` 前面，`x86_64` 必须排在 `x86` 前面，
         * 否则 `arm64-v8a` 会被误判成 `arm`。
         */
        private val ABI_FAMILIES: Map<String, List<String>> = mapOf(
            "arm64" to listOf("arm64", "aarch64"),
            "arm" to listOf("armeabi-v7a", "armeabi", "armv7", "v7a"),
            "x86_64" to listOf("x86_64", "x64"),
            "x86" to listOf("x86", "i686"),
            "mips" to listOf("mips")
        )
    }
}

/** GitHub API 返回了非 2xx 状态码。 */
private class UpdateRequestException(val statusCode: Int) :
    IOException("GitHub Releases 接口返回 HTTP $statusCode")
