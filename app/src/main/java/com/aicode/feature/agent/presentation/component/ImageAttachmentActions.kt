package com.aicode.feature.agent.presentation.component

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.aicode.core.util.FileLogger
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 图片附件的「保存到相册」与「分享」。
 *
 * 两者都需要把容器/工作区内的文件变成别的应用能读的内容，但路径不同：
 * - 保存：走 MediaStore 写入系统相册 `Pictures/AiCode/`，用户能在系统相册中直接找到；
 * - 分享：走 FileProvider 授权临时读权限（不在 FileProvider 目录树内的文件先拷进 cacheDir）。
 */
internal object ImageAttachmentActions {

    private const val TAG = "ImageAttachmentActions"

    /** MediaStore 里的相册相对路径。按应用分子目录，避免和相机照片混在一起。 */
    private const val ALBUM_DIR = "AiCode"
    private const val SHARE_CACHE_DIR = "shared_images"

    /**
     * 保存到系统相册。
     *
     * Android 10 起走 MediaStore（不需要存储权限）；9 及以下写公共 Pictures 目录并触发媒体扫描。
     *
     * @return 保存成功返回相册 Uri，失败返回 null。
     */
    suspend fun saveToGallery(
        context: Context,
        source: File,
        displayName: String,
        mimeType: String
    ): Uri? = withContext(Dispatchers.IO) {
        runCatching {
            if (!source.exists() || source.length() == 0L) return@withContext null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveViaMediaStore(context, source, displayName, mimeType)
            } else {
                saveLegacy(context, source, displayName)
            }
        }.onFailure {
            FileLogger.w(TAG, "saveToGallery failed: ${it.message}")
        }.getOrNull()
    }

    private fun saveViaMediaStore(
        context: Context,
        source: File,
        displayName: String,
        mimeType: String
    ): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType.ifBlank { "image/*" })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/" + ALBUM_DIR
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return null
        runCatching {
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            } ?: error("openOutputStream returned null")
        }.onFailure {
            // 写失败必须把占位记录删掉，否则相册里会留下 0 字节坏图。
            runCatching { resolver.delete(uri, null, null) }
            throw it
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                null,
                null
            )
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, source: File, displayName: String): Uri {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            ALBUM_DIR
        )
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, displayName)
        source.copyTo(target, overwrite = true)
        MediaScannerConnection.scanFile(
            context, arrayOf(target.absolutePath), null, null
        )
        return Uri.fromFile(target)
    }

    /**
     * 分享图片：交给系统选择器。
     *
     * 用 FileProvider 而不是 `Uri.fromFile`（Android 7+ 会抛 FileUriExposedException）；
     * 若源文件落在外部存储等 FileProvider 未声明的路径，先复制到 cacheDir 再授权。
     */
    suspend fun share(context: Context, source: File, mimeType: String, chooserTitle: String): Boolean {
        val uri = withContext(Dispatchers.IO) {
            runCatching {
                if (!source.exists()) return@withContext null
                val authority = "${context.packageName}.fileprovider"
                runCatching { FileProvider.getUriForFile(context, authority, source) }.getOrElse {
                    val dir = File(File(context.cacheDir, SHARE_CACHE_DIR), source.absolutePath.hashCode().toString())
                    dir.mkdirs()
                    val cached = File(dir, source.name.ifBlank { "aicode-image.jpg" })
                    source.copyTo(cached, overwrite = true)
                    FileProvider.getUriForFile(context, authority, cached)
                }
            }.onFailure {
                FileLogger.w(TAG, "share prepare failed: ${it.message}")
            }.getOrNull()
        } ?: return false

        return runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "image/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, chooserTitle))
            true
        }.onFailure {
            FileLogger.w(TAG, "share failed: ${it.message}")
        }.getOrDefault(false)
    }
}
