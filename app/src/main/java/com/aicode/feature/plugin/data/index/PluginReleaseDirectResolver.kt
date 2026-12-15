package com.aicode.feature.plugin.data.index

import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder

/**
 * 不消耗 GitHub API 配额的 Release 资产解析器：
 * 优先按主流 tag 约定（`plugin/<短id>/<版本>`）与公开 `releases.atom` 拼出下载直链，
 * 通过 HEAD 请求读取 `Content-Length` 响应头校验资产存在性与大小；
 * 仅在直链解析失败时由调用方回退到带限流的 GitHub API。
 */
internal class PluginReleaseDirectResolver(
    private val http: OkHttpClient,
    private val assetName: (String, String) -> String,
    private val assetVersion: (String, String) -> String?,
    private val resolveUrl: suspend (String) -> String = { it }
) {
    suspend fun resolve(owner: String, repo: String, plugin: PluginIndexPlugin): PluginReleaseAsset {
        val expected = plugin.version?.let { assetName(plugin.id, it) }
        val shortId = plugin.id.substringAfterLast('.')
        val tagCandidates = buildList {
            // 先试主流命名约定 plugin/<短id>/<版本>，避免 releases.atom 只返回最近 10 条漏掉旧版。
            plugin.version?.let { add("plugin/$shortId/$it") }
            addAll(fetchReleaseTags(owner, repo))
            plugin.version?.let {
                add(it)
                add("v$it")
            }
        }.distinct()
        if (tagCandidates.isEmpty()) {
            throw NoMatchingReleaseException("未获取到 Release 列表: $owner/$repo")
        }
        val candidates: List<Pair<String, String>> = if (expected != null) {
            tagCandidates.map { tag -> tag to expected }
        } else {
            tagCandidates.flatMap { tag -> assetNamesOf(owner, repo, tag).map { name -> tag to name } }
        }
        for ((tag, name) in candidates) {
            if (!name.startsWith("${plugin.id}_") || !name.endsWith(".zip")) continue
            val version = plugin.version ?: assetVersion(plugin.id, name) ?: continue
            val url = "https://github.com/$owner/$repo/releases/download/$tag/$name"
            val size = probeAssetSize(resolveUrl(url)) ?: continue
            return PluginReleaseAsset(version = version, name = name, url = url, size = size)
        }
        throw NoMatchingReleaseException("未找到插件资产: ${expected ?: "${plugin.id}_*.zip"}")
    }

    /** 公开的 releases.atom：不消耗 API 配额，按时间倒序返回最近 10 个 Release 的 tag。 */
    private suspend fun fetchReleaseTags(owner: String, repo: String): List<String> = runCatching {
        val url = resolveUrl("https://github.com/$owner/$repo/releases.atom")
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "aicode-plugin-index")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use emptyList()
            val body = response.body?.string().orEmpty()
            Regex("""/releases/tag/([^"<]+)""")
                .findAll(body)
                .map { it.groupValues[1] }
                .map { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                .distinct()
                .toList()
        }
    }.getOrDefault(emptyList())

    /** Release 页面的资产文件名（HTML 展开列表），不经过 API。 */
    private suspend fun assetNamesOf(owner: String, repo: String, tag: String): List<String> = runCatching {
        val url = resolveUrl("https://github.com/$owner/$repo/releases/expanded_assets/$tag")
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "aicode-plugin-index")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use emptyList()
            val body = response.body?.string().orEmpty()
            Regex("""/releases/download/[^"]*/([^"/]+\.zip)""")
                .findAll(body)
                .map { it.groupValues[1] }
                .distinct()
                .toList()
        }
    }.getOrDefault(emptyList())

    /** 探测下载地址是否真实存在，顺便读出 Content-Length 响应头字节数；失败返回 null。 */
    private fun probeAssetSize(url: String): Long? = runCatching {
        val request = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", "aicode-plugin-index")
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            // OkHttp 对 HEAD 响应的 body.contentLength() 恒为 0，真实大小必须读 Content-Length 头。
            response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
        }
    }.getOrNull()
}
