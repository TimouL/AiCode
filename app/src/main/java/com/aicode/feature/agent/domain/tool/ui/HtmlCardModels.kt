package com.aicode.feature.agent.domain.tool.ui

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

enum class HtmlCardSourceType(val wireValue: String) {
    INLINE("inline"),
    FILE("file");

    companion object {
        fun fromWire(value: String?): HtmlCardSourceType =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: INLINE
    }
}

enum class HtmlCardActionMode(val wireValue: String) {
    SEND("send"),
    DRAFT("draft");

    companion object {
        fun fromWire(value: String?): HtmlCardActionMode =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: SEND
    }
}

data class HtmlCardAction(
    val label: String,
    val message: String,
    val mode: HtmlCardActionMode = HtmlCardActionMode.SEND
)

data class HtmlCardSpec(
    val cardId: String,
    val title: String,
    val summary: String? = null,
    val localPath: String,
    val sourceType: HtmlCardSourceType = HtmlCardSourceType.INLINE,
    val sourcePath: String? = null,
    val sourceDir: String? = null,
    val preferredHeightDp: Int = DEFAULT_HEIGHT_DP,
    val actions: List<HtmlCardAction> = emptyList()
) {
    companion object {
        const val MIN_HEIGHT_DP = 140
        const val DEFAULT_HEIGHT_DP = 280
        const val MAX_HEIGHT_DP = 440
        const val MAX_ACTIONS = 3
    }
}

private val htmlCardJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * 从工具结果字符串解析 [HtmlCardSpec]。
 * 兼容标准 transport 包装（`{"status":"success","data":{...}}`）以及直接的 data 对象。
 */
fun parseHtmlCardSpec(rawToolResult: String): HtmlCardSpec? {
    val trimmed = rawToolResult.trim()
    if (trimmed.isEmpty()) return null
    val startIdx = trimmed.indexOf('{')
    if (startIdx < 0) return null
    val jsonText = trimmed.substring(startIdx)
    val root = runCatching { htmlCardJson.parseToJsonElement(jsonText) as? JsonObject }.getOrNull()
        ?: return null

    // 标准 transport 包装里若状态不是 success，不渲染卡片
    val status = root["status"]?.jsonPrimitive?.contentOrNull
    if (status != null && !status.equals("success", ignoreCase = true)) return null

    val data = (root["data"] as? JsonObject) ?: root
    val cardId = data["card_id"]?.stringValue()?.takeIf { it.isNotBlank() } ?: return null
    val localPath = data["local_path"]?.stringValue()?.takeIf { it.isNotBlank() } ?: return null
    val title = data["title"]?.stringValue()?.takeIf { it.isNotBlank() } ?: "HTML"
    val summary = data["summary"]?.stringValue()?.takeIf { it.isNotBlank() }
    val sourceType = HtmlCardSourceType.fromWire(data["source_type"]?.stringValue())
    val sourcePath = data["source_path"]?.stringValue()?.takeIf { it.isNotBlank() }
    val sourceDir = data["source_dir"]?.stringValue()?.takeIf { it.isNotBlank() }
    val preferredHeightDp = (data["height_dp"]?.intValue() ?: HtmlCardSpec.DEFAULT_HEIGHT_DP)
        .coerceIn(HtmlCardSpec.MIN_HEIGHT_DP, HtmlCardSpec.MAX_HEIGHT_DP)

    val actions = (data["actions"] as? JsonArray)
        ?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val label = obj["label"]?.stringValue()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val message = obj["message"]?.stringValue()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val mode = HtmlCardActionMode.fromWire(obj["mode"]?.stringValue())
            HtmlCardAction(label = label, message = message, mode = mode)
        }
        ?.take(HtmlCardSpec.MAX_ACTIONS)
        .orEmpty()

    return HtmlCardSpec(
        cardId = HtmlCardSandboxPolicy.sanitizeCardId(cardId),
        title = title,
        summary = summary,
        localPath = localPath,
        sourceType = sourceType,
        sourcePath = sourcePath,
        sourceDir = sourceDir,
        preferredHeightDp = preferredHeightDp,
        actions = actions
    )
}

private fun JsonElement.stringValue(): String? = (this as? JsonPrimitive)?.contentOrNull

private fun JsonElement.intValue(): Int? = (this as? JsonPrimitive)?.intOrNull

/**
 * 聊天内嵌 HTML 卡片的沙箱策略与注入逻辑（纯 Kotlin，可脱离 Android 完整单测）。
 *
 * 与插件页的 `PluginWebBridge` / `aicode.js` 物理隔离：
 * - 独立虚拟路径前缀 `/html-card/<cardId>/`
 * - 默认严格离线 CSP，拦截全部外部网络脚本、样式、图片与请求
 * - 仅暴露极简 `window.aicodeCard`（`send` / `draft` / `toast`），零宿主读写权限
 */
object HtmlCardSandboxPolicy {

    const val VIRTUAL_HOST = "appassets.androidplatform.net"
    const val INDEX_FILE = "index.html"
    const val NATIVE_BRIDGE_NAME = "__aicodeCardNative"

    private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")
    private val HEAD_OPEN_REGEX = Regex("(?i)<head(\\s[^>]*)?>")
    private val HTML_OPEN_REGEX = Regex("(?i)<html(\\s[^>]*)?>")
    private val VIEWPORT_META_REGEX = Regex("(?i)<meta\\s+[^>]*name\\s*=\\s*[\"']viewport[\"']")

    fun sanitizeCardId(raw: String): String {
        val cleaned = raw.replace(SAFE_ID_REGEX, "").take(64)
        return cleaned.ifEmpty { "card" }
    }

    fun cardBasePath(cardId: String): String = "/html-card/${sanitizeCardId(cardId)}/"

    fun cardIndexUrl(cardId: String): String =
        "https://$VIRTUAL_HOST${cardBasePath(cardId)}$INDEX_FILE"

    /**
     * 生成 HTML 响应的 Content-Security-Policy 头。
     * - 默认严格离线（[allowExternalResources] = false）：仅允许同源、内联脚本/样式与 data/blob 资源，禁止一切外网连接。
     * - 用户手动点击「允许外链并重载」后（[allowExternalResources] = true）：放行 `https:` 外部静态资源与接口请求，仍禁止 iframe / object / file。
     */
    fun cspHeader(allowExternalResources: Boolean): String = if (!allowExternalResources) {
        "default-src 'self' data: blob:; " +
            "script-src 'self' 'unsafe-inline'; " +
            "style-src 'self' 'unsafe-inline'; " +
            "img-src 'self' data: blob:; " +
            "font-src 'self' data:; " +
            "media-src 'self' data: blob:; " +
            "connect-src 'none'; " +
            "frame-src 'none'; " +
            "object-src 'none'; " +
            "base-uri 'none'; " +
            "form-action 'none'"
    } else {
        "default-src 'self' https: data: blob:; " +
            "script-src 'self' 'unsafe-inline' https:; " +
            "style-src 'self' 'unsafe-inline' https:; " +
            "img-src 'self' https: data: blob:; " +
            "font-src 'self' https: data:; " +
            "media-src 'self' https: data: blob:; " +
            "connect-src 'self' https:; " +
            "frame-src 'none'; " +
            "object-src 'none'; " +
            "base-uri 'none'; " +
            "form-action 'none'"
    }

    /**
     * 仅允许卡片主页面自身及其页内 `#anchor` 跳转；
     * 一律拦截外链、`file://`、`content://`、`intent://`、`javascript:` 等危险或跳离卡片的导航。
     */
    fun isAllowedNavigation(url: String?, cardIndexUrl: String): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        if (trimmed == cardIndexUrl) return true
        if (trimmed.startsWith("$cardIndexUrl#")) return true
        return false
    }

    /**
     * 解析同目录下的相对静态资源文件（如 `./style.css`、`./assets/demo.png`）。
     * 经规范路径前缀校验，彻底防止 `../` 路径穿越或符号链接逃逸。
     */
    fun resolveSafeAssetFile(rootDir: File, relativePath: String): File? {
        if (relativePath.isBlank()) return null
        val normalized = relativePath.trimStart('/')
        if (normalized.isEmpty() || normalized.contains('\u0000')) return null
        val canonicalRoot = runCatching { rootDir.canonicalFile }.getOrNull() ?: return null
        if (!canonicalRoot.isDirectory) return null
        val candidate = runCatching { File(canonicalRoot, normalized).canonicalFile }.getOrNull()
            ?: return null
        val prefix = canonicalRoot.path + File.separator
        if (!candidate.path.startsWith(prefix)) return null
        if (!candidate.isFile) return null
        return candidate
    }

    /** 根据文件后缀推断常见静态资源 MIME 类型。 */
    fun guessMimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "application/javascript"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "ico" -> "image/x-icon"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        else -> "application/octet-stream"
    }

    /**
     * 向 HTML 注入主题 CSS 变量、移动端 viewport、极简安全桥 `window.aicodeCard` 以及自动测高观察器。
     */
    fun injectHtmlPreamble(
        rawHtml: String,
        themeCss: String,
        isDark: Boolean,
        lockInlineVerticalScroll: Boolean
    ): String {
        val colorScheme = if (isDark) "dark" else "light"
        val scrollCss = if (lockInlineVerticalScroll) {
            "html,body{margin:0;padding:0;overflow-x:hidden;overflow-y:hidden;height:auto!important;min-height:0!important;}"
        } else {
            "html,body{margin:0;padding:0;overflow-x:hidden;}"
        }
        val viewportMeta = if (VIEWPORT_META_REGEX.containsMatchIn(rawHtml)) {
            ""
        } else {
            "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no\">"
        }

        val preamble = buildString {
            append("\n<meta charset=\"utf-8\">")
            if (viewportMeta.isNotEmpty()) {
                append('\n')
                append(viewportMeta)
            }
            append("\n<style id=\"__aicode_card_theme__\">")
            append(themeCss)
            append(":root{color-scheme:")
            append(colorScheme)
            append(";}")
            append(scrollCss)
            append("body{background:var(--aicode-card-surface,transparent);color:var(--aicode-on-surface,inherit);font-family:var(--aicode-font-sans,system-ui,-apple-system,sans-serif);-webkit-tap-highlight-color:transparent;}")
            append("</style>")
            append("\n<script id=\"__aicode_card_bridge__\">")
            append(BRIDGE_BOOTSTRAP_JS)
            append("</script>\n")
        }

        val headMatch = HEAD_OPEN_REGEX.find(rawHtml)
        if (headMatch != null) {
            val insertPos = headMatch.range.last + 1
            return rawHtml.substring(0, insertPos) + preamble + rawHtml.substring(insertPos)
        }
        val htmlMatch = HTML_OPEN_REGEX.find(rawHtml)
        if (htmlMatch != null) {
            val insertPos = htmlMatch.range.last + 1
            return rawHtml.substring(0, insertPos) + "<head>" + preamble + "</head>" + rawHtml.substring(insertPos)
        }
        return "<!DOCTYPE html><html><head>$preamble</head><body>$rawHtml</body></html>"
    }

    /** 主题动态变更时注入执行，无需刷新整个 WebView。 */
    fun buildApplyThemeScript(variables: Map<String, String>, isDark: Boolean): String {
        val obj = variables.entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
            "\"$key\":\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        }
        return "window.aicodeCard&&window.aicodeCard._applyTheme($obj,$isDark)"
    }

    private const val BRIDGE_BOOTSTRAP_JS = """(function(){
  if (window.aicodeCard) return;
  var nativeBridge = window.__aicodeCardNative;
  function formatPayload(text, data) {
    var msg = (text == null ? '' : String(text)).trim();
    if (data !== undefined && data !== null) {
      try {
        var json = typeof data === 'string' ? data : JSON.stringify(data);
        if (json && json !== '{}') {
          msg = msg ? (msg + '\n```json\n' + json + '\n```') : json;
        }
      } catch (e) {}
    }
    return msg;
  }
  window.aicodeCard = Object.freeze({
    version: '1.0',
    send: function(text, data) {
      var msg = formatPayload(text, data);
      if (msg && nativeBridge && typeof nativeBridge.send === 'function') {
        nativeBridge.send(msg);
      }
    },
    draft: function(text) {
      var msg = (text == null ? '' : String(text)).trim();
      if (msg && nativeBridge && typeof nativeBridge.draft === 'function') {
        nativeBridge.draft(msg);
      }
    },
    toast: function(message) {
      var msg = (message == null ? '' : String(message)).trim();
      if (msg && nativeBridge && typeof nativeBridge.toast === 'function') {
        nativeBridge.toast(msg);
      }
    },
    _applyTheme: function(vars, isDark) {
      try {
        var root = document.documentElement;
        if (!root) return;
        for (var k in vars) {
          if (Object.prototype.hasOwnProperty.call(vars, k)) {
            root.style.setProperty(k, vars[k]);
          }
        }
        root.style.colorScheme = isDark ? 'dark' : 'light';
      } catch (e) {}
    }
  });

  var lastReported = 0;
  var timer = null;
  function measureAndReport() {
    if (!nativeBridge || typeof nativeBridge.reportHeight !== 'function') return;
    var body = document.body;
    var docEl = document.documentElement;
    if (!body || !docEl) return;
    var h = Math.max(
      body.scrollHeight || 0,
      body.offsetHeight || 0,
      docEl.scrollHeight || 0
    );
    var rounded = Math.ceil(h);
    if (rounded > 0 && Math.abs(rounded - lastReported) >= 2) {
      lastReported = rounded;
      try { nativeBridge.reportHeight(rounded); } catch (e) {}
    }
  }
  function scheduleMeasure() {
    if (timer) clearTimeout(timer);
    timer = setTimeout(measureAndReport, 50);
  }
  function startObservers() {
    measureAndReport();
    setTimeout(measureAndReport, 180);
    if (typeof ResizeObserver !== 'undefined' && document.body) {
      try {
        var ro = new ResizeObserver(scheduleMeasure);
        ro.observe(document.body);
      } catch (e) {}
    }
    if (typeof MutationObserver !== 'undefined' && document.body) {
      try {
        var mo = new MutationObserver(scheduleMeasure);
        mo.observe(document.body, { childList: true, subtree: true, attributes: true });
      } catch (e) {}
    }
  }
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', startObservers, { once: true });
  } else {
    startObservers();
  }
  window.addEventListener('load', scheduleMeasure);
})();"""
}
