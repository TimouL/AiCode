package com.aicode.feature.settings.data.remote

import com.aicode.feature.settings.data.repository.UpdateChannel
import com.aicode.feature.settings.data.repository.autoCheckIntervalMillis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateAssetSelectorTest {

    // ---- preferredAbiToken ----

    @Test
    fun preferredAbiToken_arm64() {
        assertEquals("arm64", preferredAbiToken(listOf("arm64-v8a", "armeabi-v7a", "armeabi")))
    }

    @Test
    fun preferredAbiToken_x86_64() {
        assertEquals("x86_64", preferredAbiToken(listOf("x86_64", "x86")))
    }

    @Test
    fun preferredAbiToken_followsDevicePreferenceOrder() {
        // Build.SUPPORTED_ABIS 按优先级排序，取第一个认识的架构
        assertEquals("arm64", preferredAbiToken(listOf("arm64-v8a", "x86_64")))
        assertEquals("x86_64", preferredAbiToken(listOf("x86_64", "arm64-v8a")))
    }

    @Test
    fun preferredAbiToken_unknownOrEmpty() {
        assertNull(preferredAbiToken(listOf("armeabi-v7a", "mips")))
        assertNull(preferredAbiToken(emptyList()))
    }

    // ---- selectUpdateAsset ----

    private fun asset(name: String) = UpdateAsset(
        name = name,
        url = "https://example.com/$name",
        size = 1L,
        sha256 = null
    )

    @Test
    fun selectUpdateAsset_exactAbiMatch() {
        val assets = listOf(
            asset("aicode-arm64-v1.12.0-rc4.apk"),
            asset("aicode-universal-v1.12.0-rc4.apk"),
            asset("aicode-x86_64-v1.12.0-rc4.apk")
        )
        assertEquals(
            "aicode-arm64-v1.12.0-rc4.apk",
            selectUpdateAsset(assets, "v1.12.0-rc4", "arm64")?.name
        )
        assertEquals(
            "aicode-x86_64-v1.12.0-rc4.apk",
            selectUpdateAsset(assets, "v1.12.0-rc4", "x86_64")?.name
        )
    }

    @Test
    fun selectUpdateAsset_fallsBackToUniversal() {
        val assets = listOf(
            asset("aicode-arm64-v1.12.0-rc4.apk"),
            asset("aicode-universal-v1.12.0-rc4.apk")
        )
        // 目标架构的包缺失时退到 universal，而不是直接放弃应用内更新
        assertEquals(
            "aicode-universal-v1.12.0-rc4.apk",
            selectUpdateAsset(assets, "v1.12.0-rc4", "x86_64")?.name
        )
        // 设备架构认不出来（null）同样退 universal
        assertEquals(
            "aicode-universal-v1.12.0-rc4.apk",
            selectUpdateAsset(assets, "v1.12.0-rc4", null)?.name
        )
    }

    @Test
    fun selectUpdateAsset_ignoresMappingAndNonApk() {
        val assets = listOf(
            asset("aicode-universal-v1.12.0-rc4-mapping.txt.gz"),
            asset("aicode-universal-v1.12.0-rc4.apk")
        )
        assertEquals(
            "aicode-universal-v1.12.0-rc4.apk",
            selectUpdateAsset(assets, "v1.12.0-rc4", "arm64")?.name
        )
    }

    @Test
    fun selectUpdateAsset_toleratesNameVariation() {
        // 精确名没命中（例如 CI 改了资产命名）时按「含架构段」退让
        val assets = listOf(
            asset("aicode-arm64-1.12.0-rc4.apk"),
            asset("aicode-universal-1.12.0-rc4.apk")
        )
        assertEquals(
            "aicode-arm64-1.12.0-rc4.apk",
            selectUpdateAsset(assets, "v1.12.0-rc4", "arm64")?.name
        )
    }

    @Test
    fun selectUpdateAsset_nullWhenNoApk() {
        assertNull(
            selectUpdateAsset(
                listOf(asset("aicode-universal-v1.12.0-rc4-mapping.txt.gz")),
                "v1.12.0-rc4",
                "arm64"
            )
        )
        assertNull(selectUpdateAsset(emptyList(), "v1.12.0-rc4", "arm64"))
    }

    // ---- Beta rolling update helpers ----

    @Test
    fun selectUpdateAsset_matchesBetaUniversalApk() {
        val assets = listOf(
            asset("aicode-universal-beta-f79dbca-mapping.txt"),
            asset("aicode-universal-beta-f79dbca.apk")
        )
        assertEquals(
            "aicode-universal-beta-f79dbca.apk",
            selectUpdateAsset(assets, BETA_ROLLING_TAG, "arm64")?.name
        )
    }

    @Test
    fun extractVersionCommitHash_parsesDevAndDirtyFormats() {
        assertEquals("f79dbca", extractVersionCommitHash("1.14.0-dev.5+f79dbca"))
        assertEquals("04bc2fa", extractVersionCommitHash("1.14.0-dev.2+g04bc2fa-dirty"))
        assertEquals("abcdef1", extractVersionCommitHash("1.7.0-dev+abcdef1"))
        assertNull(extractVersionCommitHash("1.14.0"))
        assertNull(extractVersionCommitHash("1.14.0-rc1"))
    }

    @Test
    fun extractBetaReleaseHash_prefersAssetThenBodyThenTitle() {
        assertEquals(
            "f79dbca",
            extractBetaReleaseHash(
                assetName = "aicode-universal-beta-f79dbca.apk",
                title = "Beta Latest (1111111)",
                body = "- Commit: `2222222`"
            )
        )
        assertEquals(
            "f79dbcae51a5bb0adf75d6779ac4c223df6fba7a",
            extractBetaReleaseHash(
                assetName = null,
                title = "Beta Latest",
                body = "- Commit: `f79dbcae51a5bb0adf75d6779ac4c223df6fba7a`"
            )
        )
        assertEquals(
            "3c979ef",
            extractBetaReleaseHash(
                assetName = null,
                title = "Beta Latest (3c979ef)",
                body = ""
            )
        )
    }

    @Test
    fun isSameCommitHash_matchesPrefixAcrossLengths() {
        assertTrue(isSameCommitHash("f79dbca", "f79dbcae51a5bb0adf75d6779ac4c223df6fba7a"))
        assertTrue(isSameCommitHash("F79DBCAE", "f79dbca"))
        assertFalse(isSameCommitHash("3c979ef", "f79dbca"))
        assertFalse(isSameCommitHash("short", "short123"))
    }

    @Test
    fun parseExpandedBetaAssetsHtml_extractsUniqueApkAssets() {
        val html = """
            <ul>
              <li><a href="/TimouL/AiCode/releases/download/beta-latest/aicode-universal-beta-f91db86-mapping.txt" rel="nofollow">mapping</a></li>
              <li><a href="/TimouL/AiCode/releases/download/beta-latest/aicode-universal-beta-f91db86.apk" rel="nofollow">apk</a></li>
              <li><a href="/TimouL/AiCode/releases/download/beta-latest/aicode-universal-beta-f91db86.apk?download=1" rel="nofollow">dup</a></li>
              <li><a href='https://github.com/TimouL/AiCode/releases/download/beta-latest/aicode-arm64-beta-f91db86.apk'>arm64</a></li>
            </ul>
        """.trimIndent()

        val assets = parseExpandedBetaAssetsHtml(html)
        assertEquals(2, assets.size)
        assertEquals("aicode-universal-beta-f91db86.apk", assets[0].name)
        assertEquals(
            "https://github.com/TimouL/AiCode/releases/download/beta-latest/aicode-universal-beta-f91db86.apk",
            assets[0].url
        )
        assertEquals("aicode-arm64-beta-f91db86.apk", assets[1].name)
        assertEquals(
            "https://github.com/TimouL/AiCode/releases/download/beta-latest/aicode-arm64-beta-f91db86.apk",
            assets[1].url
        )
        assertEquals("f91db86", extractBetaReleaseHash(assets[0].name, "", ""))
    }

    @Test
    fun parseExpandedBetaAssetsHtml_returnsEmptyForBlankOrNoApk() {
        assertTrue(parseExpandedBetaAssetsHtml("").isEmpty())
        assertTrue(
            parseExpandedBetaAssetsHtml(
                """<a href="/TimouL/AiCode/releases/download/beta-latest/mapping.txt">mapping</a>"""
            ).isEmpty()
        )
    }

    @Test
    fun autoCheckIntervalMillis_betaIs10MinutesAndOthersAre12Hours() {
        assertEquals(10L * 60 * 1000, autoCheckIntervalMillis(UpdateChannel.BETA))
        assertEquals(12L * 60 * 60 * 1000, autoCheckIntervalMillis(UpdateChannel.STABLE))
        assertEquals(12L * 60 * 60 * 1000, autoCheckIntervalMillis(UpdateChannel.LATEST))
    }
}
