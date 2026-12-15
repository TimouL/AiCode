package com.aicode.feature.agent.presentation.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri

/**
 * 剪贴板图片读取与指纹工具。
 *
 * 提示条与实际粘贴的 MIME 策略略有区分：提示条要求明确图片类型（含 ROM 仅标 `text/uri-list`
 * 时逐项查询 ContentResolver），避免误提示非图片内容；实际粘贴放宽未知 MIME 的 Uri 交给上传链路校验。
 */
internal object ClipboardImageReader {
    private fun primaryClip(context: Context): ClipData? =
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip

    fun hasImage(context: Context): Boolean {
        val clip = primaryClip(context) ?: return false
        if (clip.itemCount == 0) return false
        if (clip.description.hasMimeType("image/*")) return true
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i).uri ?: continue
            if (context.contentResolver.getType(uri)?.startsWith("image/") == true) return true
        }
        return false
    }

    fun imageUri(context: Context): Uri? {
        val clip = primaryClip(context) ?: return null
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i).uri ?: continue
            val type = context.contentResolver.getType(uri)
            if (type == null || type.startsWith("image/")) return uri
        }
        return null
    }

    fun signature(context: Context): String? {
        val clip = primaryClip(context) ?: return null
        val uri = imageUri(context) ?: return null
        return "${clip.description.timestamp}@$uri"
    }
}
