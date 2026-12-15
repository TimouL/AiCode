package com.aicode.feature.agent.presentation.component

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 剪贴板图片提示条的状态与收起动作。 */
internal data class ClipboardImageHintState(
    val available: Boolean,
    val dismiss: () -> Unit
)

/**
 * 提示条自动收起超时（ms）：足够用户看到并决定插不插，又不至于长期占着输入框上方。
 * 超时后同一张图标记为已处理，新截图仍照常提示。
 */
private const val CLIPBOARD_HINT_TIMEOUT_MS = 3 * 60 * 1000L

/**
 * 监听恢复前台、窗口重新获焦与首次进入时的剪贴板图片变化。
 *
 * 三重触发兜底系统截图写入剪贴板（含悬浮截图不触发 ON_RESUME 的场景），并在获焦瞬间做短延迟重试，
 * 避免轮询剪贴板服务；以内容指纹去重，确保插入 / 点 X / 3 分钟超时后同一张图不会反复弹出。
 */
@Composable
internal fun rememberClipboardImageHintState(): ClipboardImageHintState {
    val context = LocalContext.current
    var available by remember { mutableStateOf(false) }
    var handledSignature by remember { mutableStateOf<String?>(null) }
    val retryScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    fun refreshClipboardHint() {
        // 无图片时只收起提示、不清空 handledSignature，避免系统短暂清空剪贴板后再复现同一张图。
        if (!clipboardHasImage(context)) {
            available = false
            return
        }
        val signature = clipboardImageSignature(context)
        available = signature != null && signature != handledSignature
    }

    fun dismissClipboardHint() {
        clipboardImageSignature(context)?.let { handledSignature = it }
        available = false
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshClipboardHint()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val rootView = LocalView.current
    DisposableEffect(rootView) {
        val listener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) return@OnFocusChangeListener
            refreshClipboardHint()
            if (!available) {
                retryScope.launch {
                    repeat(3) {
                        delay(300)
                        refreshClipboardHint()
                        if (available) return@launch
                    }
                }
            }
        }
        rootView.onFocusChangeListener = listener
        onDispose { rootView.onFocusChangeListener = null }
    }

    LaunchedEffect(Unit) {
        refreshClipboardHint()
    }

    LaunchedEffect(available) {
        if (!available) return@LaunchedEffect
        delay(CLIPBOARD_HINT_TIMEOUT_MS)
        dismissClipboardHint()
    }

    return ClipboardImageHintState(available = available) {
        dismissClipboardHint()
    }
}
