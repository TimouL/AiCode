package com.aicode.core.share

import android.net.Uri
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 一次从其他应用分享进来的内容：图片走图片附件流程（会压缩），其余按普通文件处理；
 * 纯文本分享（没有文件、只有 `EXTRA_TEXT`）视为待发送的输入。
 */
data class SharedFileRequest(
    val images: List<Uri> = emptyList(),
    val files: List<Uri> = emptyList(),
    val text: String = ""
) {
    val isEmpty: Boolean get() = images.isEmpty() && files.isEmpty() && text.isBlank()
}

/**
 * 跨 Activity / ViewModel 的分享接收缓冲区。
 *
 * 分享 Intent 由 `MainActivity` 接收，附件却由聊天面板处理，两者生命周期不同；
 * 用进程级单例保存待处理内容，聊天面板组合后自取，避免把 URI 列表沿导航参数层层透传。
 */
@Singleton
class SharedFileReceiver @Inject constructor() {
    private val _pending = MutableStateFlow<SharedFileRequest?>(null)
    val pending: StateFlow<SharedFileRequest?> = _pending.asStateFlow()

    /** 连续多次分享合并到同一条待处理请求，不丢弃先到的内容。 */
    fun submit(request: SharedFileRequest) {
        if (request.isEmpty) return
        _pending.update { current ->
            if (current == null) {
                request
            } else {
                SharedFileRequest(
                    images = current.images + request.images,
                    files = current.files + request.files,
                    text = listOf(current.text, request.text)
                        .filter { it.isNotBlank() }
                        .joinToString("\n\n")
                )
            }
        }
    }

    fun consume() {
        _pending.value = null
    }
}
