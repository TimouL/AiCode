package com.aicode.feature.agent.presentation.component

import android.content.ClipData
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.feature.agent.domain.tool.ui.HtmlCardAction
import com.aicode.feature.agent.domain.tool.ui.HtmlCardActionMode
import com.aicode.feature.agent.domain.tool.ui.HtmlCardSandboxPolicy
import com.aicode.feature.agent.domain.tool.ui.HtmlCardSpec
import com.aicode.feature.plugin.presentation.PluginThemeTokens
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Code
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Layers
import compose.icons.feathericons.Maximize
import compose.icons.feathericons.Monitor
import compose.icons.feathericons.Play
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.Smartphone
import compose.icons.feathericons.X
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 聊天流内嵌 HTML 卡片的 LRU 活跃池与共享状态。
 *
 * - 同时最多保持 [maxActiveCards] 张活跃的内嵌 WebView，控制内存与滑动流畅度。
 * - 首次出现的新卡片自动激活；因更晚卡片挤出池子的旧卡片退为轻量占位态，点击后可随时重新激活。
 * - 卡片级「允许外链资源」开关由本状态统一托管，内嵌与全屏视图共享同一状态。
 */
@Stable
internal class HtmlCardPoolState(
    private val maxActiveCards: Int = DEFAULT_MAX_ACTIVE_CARDS
) {
    private val activeOrder = mutableStateListOf<String>()
    private val seenIds = mutableSetOf<String>()
    private val externalResourcesAllowed = mutableStateMapOf<String, Boolean>()

    var fullscreenCard by mutableStateOf<HtmlCardSpec?>(null)
        private set

    fun isActive(cardId: String): Boolean = activeOrder.contains(cardId)

    fun isExternalAllowed(cardId: String): Boolean = externalResourcesAllowed[cardId] == true

    fun toggleExternalAllowed(cardId: String): Boolean {
        val next = !(externalResourcesAllowed[cardId] == true)
        externalResourcesAllowed[cardId] = next
        return next
    }

    /** 仅在卡片首次出现时自动激活；避免来回滚动历史记录时频繁销毁重建 WebView。 */
    fun registerAutoActivate(cardId: String) {
        if (seenIds.add(cardId)) {
            activate(cardId)
        }
    }

    fun activate(cardId: String) {
        activeOrder.remove(cardId)
        activeOrder.add(cardId)
        while (activeOrder.size > maxActiveCards) {
            activeOrder.removeAt(0)
        }
    }

    fun openFullscreen(spec: HtmlCardSpec) {
        fullscreenCard = spec
    }

    fun closeFullscreen() {
        fullscreenCard = null
    }

    companion object {
        const val DEFAULT_MAX_ACTIVE_CARDS = 2
    }
}

internal data class HtmlCardHost(
    val pool: HtmlCardPoolState,
    val onSendMessage: (String) -> Unit,
    val onFillDraft: (String) -> Unit
)

internal val LocalHtmlCardHost = compositionLocalOf<HtmlCardHost?> { null }

/**
 * 聊天气泡内嵌的可交互 HTML 预览卡片。
 */
@Composable
internal fun HtmlPreviewCard(
    spec: HtmlCardSpec,
    modifier: Modifier = Modifier
) {
    val host = LocalHtmlCardHost.current
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val copyScope = rememberCoroutineScope()

    val pool = host?.pool
    LaunchedEffect(spec.cardId, pool) {
        pool?.registerAutoActivate(spec.cardId)
    }

    val isActive = pool?.isActive(spec.cardId) ?: true
    val allowExternal = pool?.isExternalAllowed(spec.cardId) ?: false

    var showSource by remember(spec.cardId) { mutableStateOf(false) }
    var reportedHeightDp by remember(spec.cardId) { mutableIntStateOf(spec.preferredHeightDp) }
    var isOverflowing by remember(spec.cardId) { mutableStateOf(false) }
    var hasError by remember(spec.cardId) { mutableStateOf(false) }
    var isLoading by remember(spec.cardId) { mutableStateOf(true) }
    var reloadNonce by remember(spec.cardId) { mutableIntStateOf(0) }

    val fileExists by produceState<Boolean?>(initialValue = null, key1 = spec.localPath) {
        value = withContext(Dispatchers.IO) { File(spec.localPath).isFile }
    }

    val animatedHeight by animateDpAsState(
        targetValue = reportedHeightDp
            .coerceIn(HtmlCardSpec.MIN_HEIGHT_DP, HtmlCardSpec.MAX_HEIGHT_DP)
            .dp,
        animationSpec = tween(durationMillis = 160),
        label = "htmlCardHeight"
    )

    val cardSurface = MaterialTheme.semanticColors.cardSurface
    val subtleBorder = MaterialTheme.semanticColors.subtleBorder

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.mdLarge),
        color = cardSurface,
        border = BorderStroke(1.dp, subtleBorder)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 顶部工具栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.md, end = Spacing.xs, top = Spacing.xs, bottom = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = FeatherIcons.Layers,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = spec.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (allowExternal) {
                    Surface(
                        shape = RoundedCornerShape(Radius.xs),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.padding(end = Spacing.xs)
                    ) {
                        Text(
                            text = stringResource(R.string.html_card_external_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = Spacing.xs, vertical = 2.dp)
                        )
                    }
                }
                IconButton(
                    onClick = {
                        val enabled = pool?.toggleExternalAllowed(spec.cardId) ?: !allowExternal
                        hasError = false
                        isLoading = true
                        reloadNonce++
                        val toastRes = if (enabled) {
                            R.string.html_card_external_enabled_toast
                        } else {
                            R.string.html_card_external_disabled_toast
                        }
                        Toast.makeText(context, context.getString(toastRes), Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = FeatherIcons.Globe,
                        contentDescription = stringResource(
                            if (allowExternal) R.string.html_card_disable_external
                            else R.string.html_card_allow_external
                        ),
                        tint = if (allowExternal) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(15.dp)
                    )
                }
                IconButton(
                    onClick = { showSource = !showSource },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = FeatherIcons.Code,
                        contentDescription = stringResource(
                            if (showSource) R.string.html_card_show_preview
                            else R.string.html_card_view_source
                        ),
                        tint = if (showSource) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(15.dp)
                    )
                }
                if (pool != null) {
                    IconButton(
                        onClick = { pool.openFullscreen(spec) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = FeatherIcons.Maximize,
                            contentDescription = stringResource(R.string.html_card_fullscreen),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }

            HorizontalDivider(color = subtleBorder)

            // 主体内容区
            when {
                fileExists == false -> {
                    HtmlCardEmptyOrErrorBox(
                        message = stringResource(R.string.html_card_file_missing),
                        actionLabel = null,
                        onAction = null
                    )
                }
                showSource -> {
                    HtmlCardSourceView(
                        localPath = spec.localPath,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(260.dp),
                        onCopy = { sourceText ->
                            copyScope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText(spec.title, sourceText))
                                )
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.html_card_source_copied),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                }
                !isActive -> {
                    HtmlCardPlaceholderBox(
                        summary = spec.summary,
                        sourcePath = spec.sourcePath,
                        onActivate = {
                            hasError = false
                            isLoading = true
                            pool?.activate(spec.cardId)
                        },
                        onFullscreen = pool?.let { p -> { p.openFullscreen(spec) } }
                    )
                }
                hasError -> {
                    HtmlCardEmptyOrErrorBox(
                        message = stringResource(R.string.html_card_load_failed),
                        actionLabel = stringResource(R.string.html_card_reload),
                        onAction = {
                            hasError = false
                            isLoading = true
                            reloadNonce++
                        }
                    )
                }
                else -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(animatedHeight)
                    ) {
                        SandboxedHtmlWebView(
                            spec = spec,
                            allowExternalResources = allowExternal,
                            lockInlineVerticalScroll = true,
                            reloadNonce = reloadNonce,
                            modifier = Modifier.fillMaxSize(),
                            onHeightReported = { heightCssPx ->
                                isOverflowing = heightCssPx > HtmlCardSpec.MAX_HEIGHT_DP
                                reportedHeightDp = heightCssPx.coerceIn(
                                    HtmlCardSpec.MIN_HEIGHT_DP,
                                    HtmlCardSpec.MAX_HEIGHT_DP
                                )
                            },
                            onSendMessage = { msg -> host?.onSendMessage?.invoke(msg) },
                            onFillDraft = { msg -> host?.onFillDraft?.invoke(msg) },
                            onToast = { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            },
                            onMainFrameError = {
                                isLoading = false
                                hasError = true
                            },
                            onPageReady = { isLoading = false }
                        )

                        if (isLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(cardSurface.copy(alpha = 0.72f)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }

                        if (isOverflowing && pool != null && !isLoading) {
                            Surface(
                                color = cardSurface.copy(alpha = 0.92f),
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .clickable { pool.openFullscreen(spec) }
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    HorizontalDivider(color = subtleBorder)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = Spacing.xs, horizontal = Spacing.md),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            imageVector = FeatherIcons.Maximize,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(Modifier.width(Spacing.xs))
                                        Text(
                                            text = stringResource(R.string.html_card_expand_hint),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 底部快捷确认操作栏
            if (spec.actions.isNotEmpty() && host != null) {
                HorizontalDivider(color = subtleBorder)
                HtmlCardActionsBar(
                    actions = spec.actions,
                    onAction = { action ->
                        when (action.mode) {
                            HtmlCardActionMode.SEND -> host.onSendMessage(action.message)
                            HtmlCardActionMode.DRAFT -> host.onFillDraft(action.message)
                        }
                    }
                )
            }
        }
    }
}

/**
 * 全屏 HTML 交互视图 Dialog：允许完整纵向滚动、手机/宽屏视口切换、外链资源开关、刷新与源码查看。
 */
@Composable
internal fun HtmlCardFullscreenHost(
    host: HtmlCardHost
) {
    val spec = host.pool.fullscreenCard ?: return
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val copyScope = rememberCoroutineScope()

    val allowExternal = host.pool.isExternalAllowed(spec.cardId)
    var showSource by remember(spec.cardId) { mutableStateOf(false) }
    var mobileViewport by remember(spec.cardId) { mutableStateOf(false) }
    var hasError by remember(spec.cardId) { mutableStateOf(false) }
    var isLoading by remember(spec.cardId) { mutableStateOf(true) }
    var reloadNonce by remember(spec.cardId) { mutableIntStateOf(0) }

    Dialog(
        onDismissRequest = { host.pool.closeFullscreen() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val subtleBorder = MaterialTheme.semanticColors.subtleBorder
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .systemBarsPadding()
        ) {
            // 全屏顶栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { host.pool.closeFullscreen() }) {
                    Icon(
                        imageVector = FeatherIcons.X,
                        contentDescription = stringResource(R.string.common_close),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = spec.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = spec.sourcePath ?: stringResource(
                        if (allowExternal) R.string.html_card_mode_external
                        else R.string.html_card_mode_offline
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { mobileViewport = !mobileViewport }) {
                    Icon(
                        imageVector = if (mobileViewport) FeatherIcons.Monitor else FeatherIcons.Smartphone,
                        contentDescription = stringResource(
                            if (mobileViewport) R.string.html_card_viewport_full
                            else R.string.html_card_viewport_mobile
                        ),
                        tint = if (mobileViewport) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = {
                        val enabled = host.pool.toggleExternalAllowed(spec.cardId)
                        hasError = false
                        isLoading = true
                        reloadNonce++
                        val toastRes = if (enabled) {
                            R.string.html_card_external_enabled_toast
                        } else {
                            R.string.html_card_external_disabled_toast
                        }
                        Toast.makeText(context, context.getString(toastRes), Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Icon(
                        imageVector = FeatherIcons.Globe,
                        contentDescription = stringResource(
                            if (allowExternal) R.string.html_card_disable_external
                            else R.string.html_card_allow_external
                        ),
                        tint = if (allowExternal) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = {
                        hasError = false
                        isLoading = true
                        reloadNonce++
                    }
                ) {
                    Icon(
                        imageVector = FeatherIcons.RefreshCw,
                        contentDescription = stringResource(R.string.html_card_reload),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = { showSource = !showSource }) {
                    Icon(
                        imageVector = FeatherIcons.Code,
                        contentDescription = stringResource(
                            if (showSource) R.string.html_card_show_preview
                            else R.string.html_card_view_source
                        ),
                        tint = if (showSource) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            HorizontalDivider(color = subtleBorder)

            // 主体区域
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(MaterialTheme.semanticColors.pageBackground),
                contentAlignment = Alignment.TopCenter
            ) {
                when {
                    showSource -> {
                        HtmlCardSourceView(
                            localPath = spec.localPath,
                            modifier = Modifier.fillMaxSize(),
                            onCopy = { sourceText ->
                                copyScope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(ClipData.newPlainText(spec.title, sourceText))
                                    )
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.html_card_source_copied),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                    }
                    hasError -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            HtmlCardEmptyOrErrorBox(
                                message = stringResource(R.string.html_card_load_failed),
                                actionLabel = stringResource(R.string.html_card_reload),
                                onAction = {
                                    hasError = false
                                    isLoading = true
                                    reloadNonce++
                                }
                            )
                        }
                    }
                    else -> {
                        val contentModifier = if (mobileViewport) {
                            Modifier
                                .widthIn(max = 390.dp)
                                .fillMaxSize()
                        } else {
                            Modifier.fillMaxSize()
                        }
                        Box(modifier = contentModifier) {
                            SandboxedHtmlWebView(
                                spec = spec,
                                allowExternalResources = allowExternal,
                                lockInlineVerticalScroll = false,
                                reloadNonce = reloadNonce,
                                modifier = Modifier.fillMaxSize(),
                                onHeightReported = {},
                                onSendMessage = { msg ->
                                    host.pool.closeFullscreen()
                                    host.onSendMessage(msg)
                                },
                                onFillDraft = { msg ->
                                    host.pool.closeFullscreen()
                                    host.onFillDraft(msg)
                                },
                                onToast = { msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                },
                                onMainFrameError = {
                                    isLoading = false
                                    hasError = true
                                },
                                onPageReady = { isLoading = false }
                            )
                            if (isLoading) {
                                Box(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(24.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 底部快捷操作按钮
            if (spec.actions.isNotEmpty()) {
                HorizontalDivider(color = subtleBorder)
                HtmlCardActionsBar(
                    actions = spec.actions,
                    onAction = { action ->
                        host.pool.closeFullscreen()
                        when (action.mode) {
                            HtmlCardActionMode.SEND -> host.onSendMessage(action.message)
                            HtmlCardActionMode.DRAFT -> host.onFillDraft(action.message)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun SandboxedHtmlWebView(
    spec: HtmlCardSpec,
    allowExternalResources: Boolean,
    lockInlineVerticalScroll: Boolean,
    reloadNonce: Int,
    modifier: Modifier = Modifier,
    onHeightReported: (Int) -> Unit,
    onSendMessage: (String) -> Unit,
    onFillDraft: (String) -> Unit,
    onToast: (String) -> Unit,
    onMainFrameError: () -> Unit,
    onPageReady: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.semanticColors
    val fontScale = LocalDensity.current.fontScale
    val isDark = PluginThemeTokens.isDark(colorScheme)
    val themeVars = remember(colorScheme, semantic, fontScale) {
        PluginThemeTokens.variables(colorScheme, semantic, fontScale)
    }
    val bgColorArgb = semantic.cardSurface.toArgb()

    val latestThemeVars = rememberUpdatedState(themeVars)
    val latestHeightCb = rememberUpdatedState(onHeightReported)
    val latestSendCb = rememberUpdatedState(onSendMessage)
    val latestDraftCb = rememberUpdatedState(onFillDraft)
    val latestToastCb = rememberUpdatedState(onToast)
    val latestErrorCb = rememberUpdatedState(onMainFrameError)
    val latestReadyCb = rememberUpdatedState(onPageReady)

    var webViewRef by remember(spec.cardId, allowExternalResources, reloadNonce) {
        mutableStateOf<WebView?>(null)
    }

    // 主题切换时通过 JS 动态更新 CSS 变量，无需重新加载 HTML
    LaunchedEffect(webViewRef, themeVars, isDark) {
        val wv = webViewRef ?: return@LaunchedEffect
        wv.setBackgroundColor(bgColorArgb)
        wv.evaluateJavascript(
            HtmlCardSandboxPolicy.buildApplyThemeScript(themeVars, isDark),
            null
        )
    }

    key(spec.cardId, allowExternalResources, reloadNonce) {
        DisposableEffect(Unit) {
            onDispose {
                val wv = webViewRef
                webViewRef = null
                if (wv != null) {
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    runCatching {
                        wv.removeJavascriptInterface(HtmlCardSandboxPolicy.NATIVE_BRIDGE_NAME)
                        wv.stopLoading()
                        wv.destroy()
                    }
                }
            }
        }

        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                HtmlCardWebViewFactory.create(
                    context = ctx,
                    spec = spec,
                    dark = isDark,
                    backgroundColor = bgColorArgb,
                    allowExternalResources = allowExternalResources,
                    lockInlineVerticalScroll = lockInlineVerticalScroll,
                    themeVariables = { latestThemeVars.value },
                    onHeightReported = { h -> latestHeightCb.value(h) },
                    onSendMessage = { msg -> latestSendCb.value(msg) },
                    onFillDraft = { msg -> latestDraftCb.value(msg) },
                    onToast = { msg -> latestToastCb.value(msg) },
                    onMainFrameError = { latestErrorCb.value() },
                    onPageReady = { latestReadyCb.value() }
                ).also { webViewRef = it }
            },
            onRelease = { wv ->
                if (webViewRef === wv) webViewRef = null
                (wv.parent as? ViewGroup)?.removeView(wv)
                runCatching {
                    wv.removeJavascriptInterface(HtmlCardSandboxPolicy.NATIVE_BRIDGE_NAME)
                    wv.stopLoading()
                    wv.destroy()
                }
            }
        )
    }
}

@Composable
private fun HtmlCardPlaceholderBox(
    summary: String?,
    sourcePath: String?,
    onActivate: () -> Unit,
    onFullscreen: (() -> Unit)?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Text(
            text = summary ?: stringResource(R.string.html_card_paused_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        if (!sourcePath.isNullOrBlank()) {
            Text(
                text = sourcePath,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.semanticColors.subtleText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onActivate,
                contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs),
                shape = RoundedCornerShape(Radius.sm)
            ) {
                Icon(
                    imageVector = FeatherIcons.Play,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(Spacing.xs))
                Text(
                    text = stringResource(R.string.html_card_load_preview),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            if (onFullscreen != null) {
                OutlinedButton(
                    onClick = onFullscreen,
                    contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs),
                    shape = RoundedCornerShape(Radius.sm)
                ) {
                    Icon(
                        imageVector = FeatherIcons.Maximize,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        text = stringResource(R.string.html_card_fullscreen),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun HtmlCardEmptyOrErrorBox(
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(Spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Icon(
            imageVector = FeatherIcons.AlertCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun HtmlCardSourceView(
    localPath: String,
    modifier: Modifier = Modifier,
    onCopy: (String) -> Unit
) {
    val source by produceState<String?>(initialValue = null, key1 = localPath) {
        value = withContext(Dispatchers.IO) {
            runCatching { File(localPath).readText(Charsets.UTF_8) }.getOrNull()
        }
    }
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
    ) {
        val content = source
        if (content == null) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp
                )
            }
        } else {
            val vScroll = rememberScrollState()
            val hScroll = rememberScrollState()
            SelectionContainer {
                Text(
                    text = content,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(vScroll)
                        .horizontalScroll(hScroll)
                        .padding(Spacing.md)
                )
            }
            Surface(
                shape = RoundedCornerShape(Radius.sm),
                color = MaterialTheme.semanticColors.cardSurface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, MaterialTheme.semanticColors.subtleBorder),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(Spacing.sm)
                    .clip(RoundedCornerShape(Radius.sm))
                    .clickable { onCopy(content) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Icon(
                        imageVector = FeatherIcons.Copy,
                        contentDescription = stringResource(R.string.html_card_copy_source),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.html_card_copy_source),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HtmlCardActionsBar(
    actions: List<HtmlCardAction>,
    onAction: (HtmlCardAction) -> Unit
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        actions.forEach { action ->
            when (action.mode) {
                HtmlCardActionMode.SEND -> {
                    Button(
                        onClick = { onAction(action) },
                        shape = RoundedCornerShape(Radius.sm),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = action.label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HtmlCardActionMode.DRAFT -> {
                    OutlinedButton(
                        onClick = { onAction(action) },
                        shape = RoundedCornerShape(Radius.sm),
                        contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = action.label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
