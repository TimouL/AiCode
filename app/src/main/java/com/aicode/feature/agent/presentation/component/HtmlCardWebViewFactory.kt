package com.aicode.feature.agent.presentation.component

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.tool.ui.HtmlCardSandboxPolicy
import com.aicode.feature.agent.domain.tool.ui.HtmlCardSpec
import com.aicode.feature.plugin.presentation.PluginThemeTokens
import com.aicode.feature.plugin.presentation.PluginWebViewFactory
import java.io.ByteArrayInputStream
import java.io.File

/**
 * 聊天内嵌 HTML 卡片的沙箱 WebView 工厂。
 *
 * 与插件页的 [com.aicode.feature.plugin.presentation.PluginWebBridge] / `aicode.js` 完全物理隔离：
 * - 独立虚拟路径 `/html-card/<cardId>/`
 * - 默认严格离线（CSP + `shouldInterceptRequest` 双重拦截外网请求）
 * - 仅向页面暴露极简的 `window.aicodeCard`（`send` / `draft` / `toast`）与自动测高回调
 * - 禁用文件访问、内容访问与外部跳转，并优雅处理渲染进程崩溃回收
 */
internal object HtmlCardWebViewFactory {

    private const val TAG = "HtmlCardWebView"
    private const val MAX_CALLBACK_TEXT_CHARS = 4000
    private const val MAX_TOAST_CHARS = 200

    @SuppressLint("SetJavaScriptEnabled")
    fun create(
        context: Context,
        spec: HtmlCardSpec,
        dark: Boolean,
        backgroundColor: Int,
        allowExternalResources: Boolean,
        lockInlineVerticalScroll: Boolean,
        themeVariables: () -> Map<String, String>,
        onHeightReported: (Int) -> Unit,
        onSendMessage: (String) -> Unit,
        onFillDraft: (String) -> Unit,
        onToast: (String) -> Unit,
        onMainFrameError: () -> Unit,
        onPageReady: () -> Unit
    ): WebView {
        val basePath = HtmlCardSandboxPolicy.cardBasePath(spec.cardId)
        val indexUrl = HtmlCardSandboxPolicy.cardIndexUrl(spec.cardId)
        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler(
                basePath,
                CardAssetPathHandler(
                    spec = spec,
                    isDark = dark,
                    allowExternalResources = allowExternalResources,
                    lockInlineVerticalScroll = lockInlineVerticalScroll,
                    themeVariables = themeVariables
                )
            )
            .build()

        val mainHandler = Handler(Looper.getMainLooper())
        val bridge = HtmlCardJsBridge(
            mainHandler = mainHandler,
            onHeightReported = onHeightReported,
            onSendMessage = onSendMessage,
            onFillDraft = onFillDraft,
            onToast = onToast
        )

        return WebView(ContextThemeWrapper(context, PluginWebViewFactory.webViewThemeRes(dark))).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.databaseEnabled = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = false
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            setBackgroundColor(backgroundColor)
            isHorizontalScrollBarEnabled = false
            if (lockInlineVerticalScroll) {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
            } else {
                isVerticalScrollBarEnabled = true
            }

            addJavascriptInterface(bridge, HtmlCardSandboxPolicy.NATIVE_BRIDGE_NAME)

            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    FileLogger.d(
                        TAG,
                        "[${spec.cardId}] ${message.message()} (${message.sourceId()}:${message.lineNumber()})"
                    )
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    val uri = request.url
                    val scheme = uri.scheme?.lowercase().orEmpty()
                    val host = uri.host?.lowercase().orEmpty()

                    // 1. 卡片虚拟域请求：走安全本地资源加载器
                    if (scheme == "https" && host == HtmlCardSandboxPolicy.VIRTUAL_HOST) {
                        return assetLoader.shouldInterceptRequest(uri)
                    }

                    // 2. 内联 data: / blob: 交由 WebView 内部处理
                    if (scheme == "data" || scheme == "blob") {
                        return null
                    }

                    // 3. 用户显式放行外链资源时，仅放行 https 静态资源
                    if (allowExternalResources && scheme == "https") {
                        return null
                    }

                    // 4. 其它全部拦截（默认离线沙箱阻断所有外网连接、明文 http 及 file/content 等 scheme）
                    return blockedResponse()
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val url = request.url?.toString()
                    return !HtmlCardSandboxPolicy.isAllowedNavigation(url, indexUrl)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    onPageReady()
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    if (request.isForMainFrame) {
                        onMainFrameError()
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    FileLogger.e(
                        TAG,
                        "[${spec.cardId}] 渲染进程异常退出: didCrash=${detail?.didCrash()}"
                    )
                    if (view != null) {
                        (view.parent as? ViewGroup)?.removeView(view)
                        runCatching {
                            view.stopLoading()
                            view.destroy()
                        }
                    }
                    onMainFrameError()
                    return true
                }
            }

            loadUrl(indexUrl)
        }
    }

    private fun blockedResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Blocked by HTML card sandbox",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )

    private class CardAssetPathHandler(
        private val spec: HtmlCardSpec,
        private val isDark: Boolean,
        private val allowExternalResources: Boolean,
        private val lockInlineVerticalScroll: Boolean,
        private val themeVariables: () -> Map<String, String>
    ) : WebViewAssetLoader.PathHandler {

        override fun handle(path: String): WebResourceResponse? {
            val cleanPath = path.trimStart('/')
            if (cleanPath.isEmpty() || cleanPath == HtmlCardSandboxPolicy.INDEX_FILE) {
                val htmlFile = File(spec.localPath)
                if (!htmlFile.isFile) return null
                val rawHtml = runCatching { htmlFile.readText(Charsets.UTF_8) }.getOrNull()
                    ?: return null
                val themeCss = PluginThemeTokens.css(themeVariables())
                val injected = HtmlCardSandboxPolicy.injectHtmlPreamble(
                    rawHtml = rawHtml,
                    themeCss = themeCss,
                    isDark = isDark,
                    lockInlineVerticalScroll = lockInlineVerticalScroll
                )
                return WebResourceResponse(
                    "text/html",
                    "utf-8",
                    ByteArrayInputStream(injected.toByteArray(Charsets.UTF_8))
                ).apply {
                    setResponseHeaders(
                        mapOf(
                            "Cache-Control" to "no-store",
                            "Content-Security-Policy" to HtmlCardSandboxPolicy.cspHeader(allowExternalResources)
                        )
                    )
                }
            }

            // 本地文件模式下，允许加载同目录及其子目录内的相对静态资源（严格防 ../ 路径穿越）
            val dirPath = spec.sourceDir ?: return null
            val assetFile = HtmlCardSandboxPolicy.resolveSafeAssetFile(File(dirPath), cleanPath)
                ?: return null
            val bytes = runCatching { assetFile.readBytes() }.getOrNull() ?: return null
            val mime = HtmlCardSandboxPolicy.guessMimeType(cleanPath)
            val headers = buildMap {
                put("Cache-Control", "no-store")
                if (mime == "text/html") {
                    put("Content-Security-Policy", HtmlCardSandboxPolicy.cspHeader(allowExternalResources))
                }
            }
            return WebResourceResponse(
                mime,
                "utf-8",
                ByteArrayInputStream(bytes)
            ).apply {
                setResponseHeaders(headers)
            }
        }
    }

    private class HtmlCardJsBridge(
        private val mainHandler: Handler,
        private val onHeightReported: (Int) -> Unit,
        private val onSendMessage: (String) -> Unit,
        private val onFillDraft: (String) -> Unit,
        private val onToast: (String) -> Unit
    ) {
        @JavascriptInterface
        fun reportHeight(heightCssPx: Int) {
            if (heightCssPx <= 0) return
            mainHandler.post { onHeightReported(heightCssPx) }
        }

        @JavascriptInterface
        fun send(text: String?) {
            val cleaned = text?.trim()?.take(MAX_CALLBACK_TEXT_CHARS).orEmpty()
            if (cleaned.isEmpty()) return
            mainHandler.post { onSendMessage(cleaned) }
        }

        @JavascriptInterface
        fun draft(text: String?) {
            val cleaned = text?.trim()?.take(MAX_CALLBACK_TEXT_CHARS).orEmpty()
            if (cleaned.isEmpty()) return
            mainHandler.post { onFillDraft(cleaned) }
        }

        @JavascriptInterface
        fun toast(message: String?) {
            val cleaned = message?.trim()?.take(MAX_TOAST_CHARS).orEmpty()
            if (cleaned.isEmpty()) return
            mainHandler.post { onToast(cleaned) }
        }
    }
}
