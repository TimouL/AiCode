package com.aicode.feature.settings.data.remote

import android.content.Context
import android.os.Build
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.core.util.compareVersions
import com.aicode.core.util.parseVersionTag
import com.aicode.feature.settings.data.repository.UpdateChannel
import com.aicode.feature.settings.data.repository.buildDownloadUrl
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Release 里的一个更新包资产。 */
data class UpdateAsset(
    val name: String,
    val url: String,
    val size: Long,
    /**
     * GitHub API 的 `digest` 字段（形如 `sha256:...`）。较早的 release 可能没有该字段，
     * 缺失时不阻断下载，只跳过摘要校验（签名校验才是安全锚，见 [ApkVerifier]）。
     */
    val sha256: String?
)

/** 单个版本的更新日志与更新包。 */
data class VersionUpdate(
    val tag: String,
    val changelog: String,
    val asset: UpdateAsset? = null
)

/** 拉取到的更新信息：最新版本号 + 从当前版本到最新的更新日志。 */
data class UpdateInfo(
    val latestTag: String,
    val changelog: String,
    val updates: List<VersionUpdate>
) {
    /** 最新版本的更新包（应用内下载用）；该 Release 没挂 APK 资产时为 null。 */
    val latestAsset: UpdateAsset? get() = updates.firstOrNull()?.asset
}

/** 检查更新结果。 */
sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class NewVersion(val info: UpdateInfo) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

/**
 * 从 GitHub Releases 拉取版本信息并生成更新日志。
 *
 * 稳定版通道过滤预发布（RC），最新版通道包含预发布；只统计严格高于当前版本的 release，
 * 更新日志按版本从高到低拼接（版本号 + 正文，轻量清理 markdown 标题/粗体）。
 * 结果不落盘，由调用方按需展示。
 */
@Singleton
class UpdateCheckService @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    suspend fun checkForUpdate(
        currentVersion: String,
        channel: UpdateChannel,
        downloadMirror: String = ""
    ): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            if (channel == UpdateChannel.BETA) {
                return@withContext checkBetaUpdate(currentVersion, downloadMirror)
            }
            runCatching {
                val req = okhttp3.Request.Builder()
                    .url("$GITHUB_RELEASES_API?per_page=50")
                    .header("Accept", "application/vnd.github+json")
                    .build()
                SHARED_CLIENT.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@use UpdateCheckResult.Error("HTTP ${resp.code}")
                    }
                    val body = resp.body?.string().orEmpty()
                    val array = runCatching { JsonParser.parseString(body).asJsonArray }
                        .getOrNull()
                        ?: return@use UpdateCheckResult.Error(context.getString(R.string.about_parse_version_failed))

                    val releases = array.mapNotNull { el ->
                        val obj = el.asJsonObject
                        val tag = obj.get("tag_name")?.asString ?: return@mapNotNull null
                        val version = parseVersionTag(tag) ?: return@mapNotNull null
                        ReleaseInfo(
                            version = version,
                            rawTag = tag,
                            notes = obj.get("body")?.asString.orEmpty(),
                            prerelease = obj.get("prerelease")?.asBoolean ?: false,
                            assets = parseAssets(obj)
                        )
                    }

                    val updates = releases
                        .filter { if (channel == UpdateChannel.STABLE) !it.prerelease else true }
                        .filter { compareVersions(it.version, currentVersion) > 0 }
                        .sortedWith { a, b -> compareVersions(b.version, a.version) }

                    if (updates.isEmpty()) {
                        UpdateCheckResult.UpToDate
                    } else {
                        val versionUpdates = updates.map { toVersionUpdate(it) }
                        UpdateCheckResult.NewVersion(
                            UpdateInfo(
                                latestTag = versionUpdates.first().tag,
                                changelog = versionUpdates.joinToString("\n\n") { "${it.tag}\n${it.changelog}" },
                                updates = versionUpdates
                            )
                        )
                    }
                }
            }.getOrElse { UpdateCheckResult.Error(it.message ?: context.getString(R.string.about_network_error)) }
        }

    /**
     * 检查 `beta-latest` 滚动预发布：
     * 1. 优先直查 `/releases/tags/beta-latest`（单条 Release，不会被历史 release 挤出翻页，且含完整日志与 sha256）；
     * 2. 若 GitHub REST API 触发 403/429 限流或网络失败，自动降级拉取不限流的 `expanded_assets/beta-latest`
     *    页面解析 APK 资产与 commit hash，保证冷启动与手动检查稳定可用。
     */
    private fun checkBetaUpdate(
        currentVersion: String,
        downloadMirror: String
    ): UpdateCheckResult {
        var apiError: String? = null
        val apiResult = runCatching {
            val req = okhttp3.Request.Builder()
                .url("$GITHUB_RELEASES_API/tags/$BETA_ROLLING_TAG")
                .header("Accept", "application/vnd.github+json")
                .build()
            SHARED_CLIENT.newCall(req).execute().use { resp ->
                when {
                    resp.code == 404 -> UpdateCheckResult.UpToDate
                    !resp.isSuccessful -> {
                        apiError = "HTTP ${resp.code}"
                        null
                    }
                    else -> {
                        val body = resp.body?.string().orEmpty()
                        val betaObj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                        if (betaObj == null) {
                            apiError = context.getString(R.string.about_parse_version_failed)
                            null
                        } else {
                            buildBetaUpdateResult(
                                assets = parseAssets(betaObj),
                                title = betaObj.get("name")?.asString.orEmpty(),
                                notes = betaObj.get("body")?.asString.orEmpty(),
                                currentVersion = currentVersion
                            )
                        }
                    }
                }
            }
        }.onFailure { err ->
            apiError = err.message ?: context.getString(R.string.about_network_error)
        }.getOrNull()

        if (apiResult != null) return apiResult

        FileLogger.w(
            TAG,
            "GitHub API 查询 $BETA_ROLLING_TAG 失败（${apiError ?: "unknown"}），尝试 expanded_assets 兜底"
        )
        return fetchBetaFromExpandedAssets(currentVersion, downloadMirror)
            ?: UpdateCheckResult.Error(apiError ?: context.getString(R.string.about_network_error))
    }

    /** 从 GitHub 网页的 `expanded_assets/beta-latest` 片段解析 APK 资产（不受 REST API 60次/小时限流）。 */
    private fun fetchBetaFromExpandedAssets(
        currentVersion: String,
        downloadMirror: String
    ): UpdateCheckResult? {
        val candidateUrls = buildList {
            add(GITHUB_BETA_EXPANDED_ASSETS_URL)
            val mirrored = buildDownloadUrl(GITHUB_BETA_EXPANDED_ASSETS_URL, downloadMirror)
            if (mirrored != GITHUB_BETA_EXPANDED_ASSETS_URL) add(mirrored)
        }
        for (url in candidateUrls) {
            val assets = runCatching {
                val req = okhttp3.Request.Builder()
                    .url(url)
                    .header("Accept", "text/html")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .build()
                SHARED_CLIENT.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        FileLogger.w(TAG, "expanded_assets 请求失败 ($url): HTTP ${resp.code}")
                        return@use null
                    }
                    parseExpandedBetaAssetsHtml(resp.body?.string().orEmpty())
                        .takeIf { it.isNotEmpty() }
                }
            }.onFailure { err ->
                FileLogger.w(TAG, "expanded_assets 请求异常 ($url): ${err.message}")
            }.getOrNull()
            if (assets != null) {
                return buildBetaUpdateResult(
                    assets = assets,
                    title = "",
                    notes = "",
                    currentVersion = currentVersion
                )
            }
        }
        return null
    }

    /**
     * 通过提交短 hash 判断远端 `beta-latest` 包是否不同于当前版本。
     *
     * 滚动预发布的 tag 固定为 `beta-latest`（非语义版本号），每次 `main` 推送都会原地覆盖
     * APK 资产（`aicode-universal-beta-<sha7>.apk`）与 Release 说明里的 commit SHA。
     */
    private fun buildBetaUpdateResult(
        assets: List<UpdateAsset>,
        title: String,
        notes: String,
        currentVersion: String
    ): UpdateCheckResult {
        val abiToken = preferredAbiToken(Build.SUPPORTED_ABIS.toList())
        val selectedAsset = selectUpdateAsset(assets, BETA_ROLLING_TAG, abiToken)
            ?: assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

        val remoteHash = extractBetaReleaseHash(selectedAsset?.name, title, notes)
        val localHash = extractVersionCommitHash(currentVersion)
        if (remoteHash != null && localHash != null && isSameCommitHash(localHash, remoteHash)) {
            return UpdateCheckResult.UpToDate
        }
        // 没有可用 APK 且也没法识别出 commit 时不误报新版本
        if (selectedAsset == null && remoteHash == null) {
            return UpdateCheckResult.UpToDate
        }

        val displayTitle = if (remoteHash != null) "$BETA_ROLLING_TAG ($remoteHash)" else BETA_ROLLING_TAG
        val changelogBody = if (notes.isBlank()) {
            context.getString(R.string.about_no_changelog)
        } else {
            cleanMarkdown(notes.trim())
        }
        val update = VersionUpdate(
            tag = BETA_ROLLING_TAG,
            changelog = changelogBody,
            asset = selectedAsset
        )
        return UpdateCheckResult.NewVersion(
            UpdateInfo(
                latestTag = BETA_ROLLING_TAG,
                changelog = "$displayTitle\n$changelogBody",
                updates = listOf(update)
            )
        )
    }

    private fun toVersionUpdate(release: ReleaseInfo): VersionUpdate {
        val notes = release.notes.trim()
        return VersionUpdate(
            tag = release.rawTag,
            changelog = if (notes.isEmpty()) {
                context.getString(R.string.about_no_changelog)
            } else {
                cleanMarkdown(notes)
            },
            asset = selectUpdateAsset(release.assets, release.rawTag, preferredAbiToken(Build.SUPPORTED_ABIS.toList()))
        )
    }

    /** 轻量清理 markdown：去掉行首标题符与粗体标记，并删除 GitHub 自动生成的标题/链接行，保留纯文本便于直接阅读。 */
    private fun cleanMarkdown(text: String): String = text
        .lines()
        .map { it.trimEnd().replace("**", "") }
        .map { it.replace(Regex("^#{1,6}\\s+"), "") }
        .filterNot { line ->
            val t = line.trim()
            t.startsWith("What's Changed") ||
                t.startsWith("What's New") ||
                t.startsWith("Full Changelog:")
        }
        .joinToString("\n")

    private data class ReleaseInfo(
        val version: String,
        val rawTag: String,
        val notes: String,
        val prerelease: Boolean,
        val assets: List<UpdateAsset>
    )

    /** 解析 Release 的资产列表；`digest` 只认 sha256，其它算法（或缺失）一律置 null。 */
    private fun parseAssets(obj: com.google.gson.JsonObject): List<UpdateAsset> =
        obj.getAsJsonArray("assets")?.mapNotNull { el ->
            val asset = runCatching { el.asJsonObject }.getOrNull() ?: return@mapNotNull null
            val name = asset.get("name")?.asString ?: return@mapNotNull null
            val url = asset.get("browser_download_url")?.asString ?: return@mapNotNull null
            UpdateAsset(
                name = name,
                url = url,
                size = asset.get("size")?.asLong ?: 0L,
                sha256 = asset.get("digest")?.asString
                    ?.takeIf { it.startsWith(SHA256_PREFIX, ignoreCase = true) }
                    ?.substring(SHA256_PREFIX.length)
                    ?.takeIf { it.isNotBlank() }
            )
        } ?: emptyList()

    private companion object {
        const val TAG = "UpdateCheckService"
        const val GITHUB_RELEASES_API = "https://api.github.com/repos/TimouL/AiCode/releases"
        const val GITHUB_BETA_EXPANDED_ASSETS_URL =
            "https://github.com/TimouL/AiCode/releases/expanded_assets/$BETA_ROLLING_TAG"
        const val SHA256_PREFIX = "sha256:"
        val SHARED_CLIENT by lazy {
            okhttp3.OkHttpClient.Builder()
                .proxyAuthenticator(com.aicode.core.net.AppProxy.okHttpAuthenticator)
                .build()
        }
    }
}

/** 滚动 Beta 预发布的固定 Tag 名（与 `.github/workflows/beta.yml` 保持一致）。 */
const val BETA_ROLLING_TAG = "beta-latest"

private const val GITHUB_HOST = "https://github.com"
private val EXPANDED_BETA_APK_HREF_REGEX = Regex(
    """href=["']((?:https://github\.com)?/TimouL/AiCode/releases/download/[^"'?#]+\.apk)(?:[?#][^"']*)?["']""",
    RegexOption.IGNORE_CASE
)

/**
 * 从 GitHub `releases/expanded_assets/beta-latest` HTML 片段中提取 APK 资产列表。
 *
 * 返回的 `url` 一律规范为原始 `https://github.com/...` 下载地址（由下载器按需拼接加速镜像）。
 */
internal fun parseExpandedBetaAssetsHtml(html: String): List<UpdateAsset> {
    if (html.isBlank()) return emptyList()
    val seen = LinkedHashSet<String>()
    val result = ArrayList<UpdateAsset>()
    for (match in EXPANDED_BETA_APK_HREF_REGEX.findAll(html)) {
        val rawHref = match.groupValues[1]
        val fullUrl = if (rawHref.startsWith("http://", ignoreCase = true) ||
            rawHref.startsWith("https://", ignoreCase = true)
        ) {
            rawHref
        } else {
            GITHUB_HOST + rawHref
        }
        val name = rawHref.substringAfterLast('/')
        if (name.isBlank() || !seen.add(name.lowercase())) continue
        result.add(
            UpdateAsset(
                name = name,
                url = fullUrl,
                size = 0L,
                sha256 = null
            )
        )
    }
    return result
}

private val VERSION_COMMIT_REGEX = Regex("""\+(?:g)?([0-9a-fA-F]{7,40})""")
private val BETA_APK_HASH_REGEX = Regex("""beta-([0-9a-fA-F]{7,40})\.apk$""", RegexOption.IGNORE_CASE)
private val BETA_COMMIT_BODY_REGEX = Regex("""Commit:\s*`?([0-9a-fA-F]{7,40})`?""", RegexOption.IGNORE_CASE)
private val BETA_TITLE_HASH_REGEX = Regex("""\(([0-9a-fA-F]{7,40})\)""")

/** 从 `versionName`（如 `1.14.0-dev.3+f79dbca` 或 `1.14.0-dev.3+gf79dbca-dirty`）提取提交 hash。 */
internal fun extractVersionCommitHash(versionName: String): String? =
    VERSION_COMMIT_REGEX.find(versionName)?.groupValues?.get(1)?.lowercase()

/** 从 `beta-latest` Release 的 APK 名、标题或正文中提取远端提交 hash。 */
internal fun extractBetaReleaseHash(assetName: String?, title: String, body: String): String? {
    if (!assetName.isNullOrBlank()) {
        BETA_APK_HASH_REGEX.find(assetName)?.groupValues?.get(1)?.let { return it.lowercase() }
    }
    BETA_COMMIT_BODY_REGEX.find(body)?.groupValues?.get(1)?.let { return it.lowercase() }
    BETA_TITLE_HASH_REGEX.find(title)?.groupValues?.get(1)?.let { return it.lowercase() }
    return null
}

/** 按共同前缀比较两个 git commit hash（兼容 7 位短 sha 与 40 位完整 sha）。 */
internal fun isSameCommitHash(localHash: String, remoteHash: String): Boolean {
    val a = localHash.trim().lowercase()
    val b = remoteHash.trim().lowercase()
    if (a.length < 7 || b.length < 7) return false
    val minLen = minOf(a.length, b.length)
    return a.substring(0, minLen) == b.substring(0, minLen)
}

/**
 * 设备主 ABI 对应的资产名架构段：按 [supportedAbis] 的优先顺序取第一个支持的架构
 * （`arm64-v8a` → `arm64`，`x86_64` → `x86_64`）。都不支持时返回 null，调用方退回 universal 包。
 */
internal fun preferredAbiToken(supportedAbis: List<String>): String? =
    supportedAbis.firstNotNullOfOrNull { abi ->
        when (abi.lowercase()) {
            "arm64-v8a" -> "arm64"
            "x86_64" -> "x86_64"
            else -> null
        }
    }

/**
 * 从 Release 资产里挑出更新包。
 *
 * 资产命名由 CI 决定（`aicode-<架构>-<版本>.apk`，见 `.github/workflows/android-release.yml`）。
 * 同一 Release 里还混着 `mapping.txt.gz`，所以只认 `.apk` 结尾；精确名没命中时依次退让为
 * 「含架构段」→ `universal`，都不命中返回 null（该版本没有可用安装包，只能去浏览器下载）。
 * 一律按 API 返回的资产名匹配，不自己拼下载 URL——CI 曾因段序拼错导致资产匹配不上。
 */
internal fun selectUpdateAsset(assets: List<UpdateAsset>, rawTag: String, abiToken: String?): UpdateAsset? {
    val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
    if (abiToken != null) {
        apks.firstOrNull { it.name.equals("aicode-$abiToken-$rawTag.apk", ignoreCase = true) }?.let { return it }
        apks.firstOrNull { it.name.startsWith("aicode-$abiToken-", ignoreCase = true) }?.let { return it }
    }
    return apks.firstOrNull { it.name.startsWith("aicode-universal-", ignoreCase = true) }
}
