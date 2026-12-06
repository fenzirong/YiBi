package com.autoledger.app.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * [AppUpdateManager] 的纯 JVM 单测。
 *
 * 只覆盖不碰 `Context` 的那一层：版本比较、ABI 资产选择、Release JSON 解析。
 * 网络与安装链路（`HttpURLConnection` / `FileProvider` / 系统安装器）需要真机或 Robolectric，
 * 这里刻意不测，避免把单测拖成集成测试。
 */
class AppUpdateManagerTest {

    private val manager = AppUpdateManager()

    private val deviceAbis = listOf("arm64-v8a", "armeabi-v7a")

    // ------------------------------------------------------------------ 版本比较

    @Test
    fun `compareVersions reports a newer release as negative`() {
        assertTrue("1.2.0 应小于 v1.4.0", manager.compareVersions("1.2.0", "v1.4.0") < 0)
        assertTrue("v1.2.0 应小于 1.4.0", manager.compareVersions("v1.2.0", "1.4.0") < 0)
    }

    @Test
    fun `compareVersions ignores debug and beta suffixes`() {
        assertEquals(0, manager.compareVersions("1.4.0-debug", "v1.4.0"))
        assertEquals(0, manager.compareVersions("v1.4.0", "1.4.0"))
        assertEquals(0, manager.compareVersions("1.4.0-beta", "v1.4.0"))
    }

    @Test
    fun `compareVersions compares numeric segments not strings`() {
        assertTrue("1.10.0 必须大于 1.9.0", manager.compareVersions("1.10.0", "1.9.0") > 0)
        assertTrue("1.9.0 必须小于 1.10.0", manager.compareVersions("1.9.0", "1.10.0") < 0)
        assertTrue(manager.compareVersions("2.0.0", "1.99.99") > 0)
    }

    @Test
    fun `compareVersions pads missing segments with zero`() {
        assertEquals(0, manager.compareVersions("1.4", "1.4.0"))
        assertTrue(manager.compareVersions("1.4", "1.4.1") < 0)
    }

    // ------------------------------------------------------------------ 资产选择

    @Test
    fun `selectBestAsset prefers the primary abi`() {
        val best = manager.selectBestAsset(allApks(), deviceAbis)
        assertEquals("YiBi-1.4.0-arm64-v8a.apk", best?.name)
        assertEquals("https://example.com/arm64-v8a.apk", best?.downloadUrl)
        assertEquals(5_500_000L, best?.sizeBytes)
    }

    @Test
    fun `selectBestAsset matches the secondary abi when arm64 is absent`() {
        val onlyV7a = allApks().filter { it.name.contains("armeabi-v7a") }
        assertEquals(
            "YiBi-1.4.0-armeabi-v7a.apk",
            manager.selectBestAsset(onlyV7a, deviceAbis)?.name
        )
    }

    @Test
    fun `selectBestAsset falls back to the universal apk`() {
        val onlyUniversal = allApks().filter { it.name.contains("universal") }
        assertEquals(
            "YiBi-1.4.0-universal.apk",
            manager.selectBestAsset(onlyUniversal, deviceAbis)?.name
        )
        assertEquals(
            "YiBi-1.4.0-universal.apk",
            manager.selectBestAsset(onlyUniversal, emptyList())?.name
        )
    }

    @Test
    fun `selectBestAsset ignores assets that are not apks`() {
        val assets = listOf(
            AppUpdateManager.AssetCandidate(
                "YiBi-1.4.0-source.zip",
                "https://example.com/source.zip",
                1_024L
            ),
            AppUpdateManager.AssetCandidate(
                "checksums.txt",
                "https://example.com/checksums.txt",
                64L
            )
        )
        assertNull(manager.selectBestAsset(assets, deviceAbis))
        assertNull(manager.selectBestAsset(emptyList(), deviceAbis))
    }

    // ------------------------------------------------------------------ JSON 解析

    @Test
    fun `parseReleaseJson reads release fields and picks the abi apk`() {
        assumeTrue("纯 JVM 单测里 org.json 是 Android stub", orgJsonAvailable())

        val release = manager.parseReleaseJson(RELEASE_JSON, deviceAbis)
        assertTrue("合法 Release JSON 必须解析成功", release != null)
        val info = release ?: return

        assertEquals("1.4.0", info.versionName)
        assertEquals("v1.4.0", info.tagName)
        assertEquals("一笔 v1.4.0", info.title)
        assertTrue("更新说明应保留原始 markdown", info.notes.contains("长截图"))
        assertEquals(
            "https://github.com/fenzirong/YiBi/releases/tag/v1.4.0",
            info.htmlUrl
        )
        assertEquals("https://example.com/arm64-v8a.apk", info.apkDownloadUrl)
        assertEquals("YiBi-1.4.0-arm64-v8a.apk", info.apkFileName)
        assertEquals(5_500_000L, info.apkSizeBytes)
    }

    @Test
    fun `parseReleaseJson tolerates a release without apk assets`() {
        assumeTrue("纯 JVM 单测里 org.json 是 Android stub", orgJsonAvailable())

        val release = manager.parseReleaseJson(RELEASE_WITHOUT_ASSETS_JSON, deviceAbis)
        assertTrue("只有 tag 与 html_url 也要能解析", release != null)
        val info = release ?: return

        assertEquals("1.5.0", info.versionName)
        assertEquals("1.5.0", info.tagName)
        assertNull(info.apkDownloadUrl)
        assertNull(info.apkFileName)
        assertEquals(0L, info.apkSizeBytes)
    }

    @Test
    fun `parseReleaseJson rejects payloads that are not releases`() {
        // 空串 / 全空白在碰 org.json 之前就 return null，任何环境都必须成立
        assertNull(manager.parseReleaseJson("", deviceAbis))
        assertNull(manager.parseReleaseJson("   ", deviceAbis))
        // 非法 JSON 要走到 JSONObject 构造，纯 JVM 单测里 org.json 是 Android stub，需先确认可用
        assumeTrue("纯 JVM 单测里 org.json 是 Android stub", orgJsonAvailable())
        assertNull(manager.parseReleaseJson("not-json-at-all", deviceAbis))
    }

    @Test
    fun `parseReleaseJson rejects a github error payload`() {
        assumeTrue("纯 JVM 单测里 org.json 是 Android stub", orgJsonAvailable())
        assertNull(manager.parseReleaseJson("{\"message\":\"Not Found\"}", deviceAbis))
    }

    // ------------------------------------------------------------------ 夹具

    /** 三个 APK：通用包 + 两个 ABI 包，顺序刻意打乱，验证选择逻辑不依赖入参顺序。 */
    private fun allApks(): List<AppUpdateManager.AssetCandidate> = listOf(
        AppUpdateManager.AssetCandidate(
            "YiBi-1.4.0-universal.apk",
            "https://example.com/universal.apk",
            6_000_000L
        ),
        AppUpdateManager.AssetCandidate(
            "YiBi-1.4.0-armeabi-v7a.apk",
            "https://example.com/armeabi-v7a.apk",
            5_000_000L
        ),
        AppUpdateManager.AssetCandidate(
            "YiBi-1.4.0-arm64-v8a.apk",
            "https://example.com/arm64-v8a.apk",
            5_500_000L
        )
    )

    /**
     * `org.json` 在 Android 单测里是 stub（调用即抛 "not mocked"），没有额外测试依赖时不可用。
     *
     * 用一次真实解析探测，探测失败就让相关用例 skip，而不是伪造一个假通过。
     */
    private fun orgJsonAvailable(): Boolean = runCatching {
        JSONObject("""{"version":1}""").optInt("version", -1) == 1
    }.getOrDefault(false)

    companion object {

        private val RELEASE_JSON = """
            {
              "tag_name": "v1.4.0",
              "name": "一笔 v1.4.0",
              "body": "- 长截图批量识别：一张图拆多笔\n- 应用内自动更新",
              "html_url": "https://github.com/fenzirong/YiBi/releases/tag/v1.4.0",
              "prerelease": false,
              "assets": [
                {
                  "name": "YiBi-1.4.0-universal.apk",
                  "browser_download_url": "https://example.com/universal.apk",
                  "size": 6000000
                },
                {
                  "name": "YiBi-1.4.0-armeabi-v7a.apk",
                  "browser_download_url": "https://example.com/armeabi-v7a.apk",
                  "size": 5000000
                },
                {
                  "name": "YiBi-1.4.0-arm64-v8a.apk",
                  "browser_download_url": "https://example.com/arm64-v8a.apk",
                  "size": 5500000
                }
              ]
            }
        """.trimIndent()

        private val RELEASE_WITHOUT_ASSETS_JSON = """
            {
              "tag_name": "1.5.0",
              "name": "",
              "body": "",
              "html_url": "https://github.com/fenzirong/YiBi/releases/tag/1.5.0",
              "assets": []
            }
        """.trimIndent()
    }
}
