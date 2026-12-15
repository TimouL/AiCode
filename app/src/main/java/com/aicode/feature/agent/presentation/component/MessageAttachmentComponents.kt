package com.aicode.feature.agent.presentation.component

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.aicode.R
import com.aicode.core.theme.Brand
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.ImageViewerRequest
import com.aicode.core.ui.LocalImageViewer
import com.aicode.core.ui.LocalVideoPlayer
import com.aicode.core.ui.ThumbnailCache
import com.aicode.core.util.ApkInstaller
import com.aicode.feature.agent.presentation.AgentAttachment
import com.aicode.feature.workspace.domain.FileAccessProvider
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Download
import compose.icons.feathericons.FileText
import compose.icons.feathericons.Image
import compose.icons.feathericons.Play
import compose.icons.feathericons.Share2
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 附件缩略图边长：一行一个文件时左侧的小图，够看清是截图还是照片即可。 */
private val AttachmentThumbSize = 44.dp

/**
 * 已发送 / 已生成附件的列表：**一行一个文件**。
 *
 * 每行是「左侧缩略图（图片放真缩略图，其余按类型给图标）+ 文件名 + 大小 · 容器路径」，
 * 整行可点。不再用横向滚动的方形卡片带：76dp 的格子里文件名必被截断，多个文件还得左右滑，
 * 一行一个才能一眼看清发的是哪几份。
 *
 * 点击语义：图片走内置全屏查看器、视频走内置播放器（隐式依赖组合树上层提供 [LocalImageViewer] /
 * [LocalVideoPlayer]，聊天区都满足，宿主没挂时静默无反应）；其余文件用调用方给的 [onClick] ——
 * 工具卡片传的是「系统 app 打开」，助手气泡不传即不可点。
 */
@Composable
internal fun MessageAttachmentList(
    attachments: List<AgentAttachment>,
    onClick: ((AgentAttachment) -> Unit)? = null
) {
    val viewerPages = remember(attachments) {
        attachments.map { attachment ->
            if (attachment.isImage && !attachment.hasExternalSource) attachment.toViewerPage() else null
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        attachments.forEachIndexed { index, attachment ->
            MessageAttachmentRow(
                attachment = attachment,
                onClick = onClick,
                viewerRequest = viewerPages[index]?.let { page ->
                    val pages = viewerPages.filterNotNull()
                    // 一条消息里只有一张图时不必分页；多张时点哪张就定位到哪张，可左右滑浏览
                    if (pages.size == 1) {
                        ImageViewerRequest.single(page)
                    } else {
                        ImageViewerRequest(
                            pages = pages,
                            initialIndex = viewerPages.subList(0, index).count { it != null }
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun MessageAttachmentRow(
    attachment: AgentAttachment,
    onClick: ((AgentAttachment) -> Unit)? = null,
    viewerRequest: ImageViewerRequest? = null
) {
    // 非外部源的图片附件单独走 4:3 大图块 + 保存/分享操作行；外部会话源仍走原行式布局以保留 externalOpener 语义。
    if (attachment.isImage && !attachment.hasExternalSource) {
        ImageAttachmentBlock(attachment = attachment, viewerRequest = viewerRequest)
        return
    }

    val viewer = LocalImageViewer.current
    val videoPlayer = LocalVideoPlayer.current
    val externalOpener = LocalAttachmentOpener.current
    val isVideo = attachment.isVideoFile()
    val handler: (() -> Unit)? = when {
        attachment.hasExternalSource -> {
            { externalOpener.open(attachment) }
        }
        attachment.isImage && viewerRequest != null -> {
            { viewer.show(viewerRequest) }
        }
        // 视频交给内置播放器：生成或收到的视频不再弹「用哪个应用打开」。
        isVideo -> {
            { videoPlayer.show(attachment.toVideoRequest()) }
        }
        onClick != null -> {
            { onClick(attachment) }
        }
        else -> null
    }
    val fallbackName = stringResource(R.string.common_file)
    val name = attachment.fileName.ifBlank { fallbackName }
    // 读屏与长按提示用：图片是「预览」、视频是「播放」、其它是「打开」，三者落到的地方不一样。
    val actionLabel = when {
        attachment.isImage -> stringResource(R.string.chat_attachment_preview, name)
        isVideo -> stringResource(R.string.chat_video_play, name)
        else -> stringResource(R.string.chat_attachment_open, name)
    }
    // 次要信息：大小 + 容器路径。路径对「AI 发过来的文件」是关键信息（能直接在终端/编辑器里找到），
    // 整行放不下时靠省略号截断，不换行。
    val meta = remember(attachment.sizeBytes, attachment.containerPath) {
        listOf(formatBytes(attachment.sizeBytes), attachment.containerPath)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }
    Surface(
        shape = RoundedCornerShape(Radius.md),
        color = chatMutedSurfaceColor(),
        modifier = Modifier
            .fillMaxWidth()
            // 先裁圆角再挂 clickable：涟漪才会被裁在圆角内，不会溢出成直角方块
            .clip(RoundedCornerShape(Radius.md))
            .then(
                if (handler != null) {
                    Modifier.clickable(onClickLabel = actionLabel, onClick = handler)
                } else {
                    Modifier
                }
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            AttachmentThumb(attachment = attachment)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // 有动作才给指示箭头：不可点的行不该长得像能点（如助手气泡里的非图片附件）
            if (handler != null) {
                Icon(
                    FeatherIcons.ChevronRight,
                    contentDescription = null,
                    tint = Brand.IconGray,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun AttachmentThumb(attachment: AgentAttachment) {
    Surface(
        shape = RoundedCornerShape(Radius.sm),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.size(AttachmentThumbSize)
    ) {
        if (attachment.isImage) {
            AttachmentImageThumb(attachment = attachment)
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    // 视频用播放三角，非视频仍是文件图标：一眼区分「点开会播」和「点开交给系统」。
                    if (attachment.isVideoFile()) FeatherIcons.Play else FeatherIcons.FileText,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun AttachmentImageThumb(attachment: AgentAttachment) {
    // 读盘 + 解码放 IO 线程：以前在 remember 里同步 decodeFile，滚到带图消息时会卡主线程。
    // 外部历史附件本地尚无文件，等用户点击回读后再展示缩略图占位。
    val path = attachment.localPath
    if (path.isBlank()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                FeatherIcons.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
        return
    }
    val bitmap by produceState<ImageBitmap?>(ThumbnailCache.peek(path), path) {
        value = ThumbnailCache.peek(path) ?: withContext(Dispatchers.IO) { ThumbnailCache.load(path) }
    }
    val loaded = bitmap
    if (loaded != null) {
        ComposeImage(
            bitmap = loaded,
            contentDescription = attachment.fileName.ifBlank { stringResource(R.string.common_image_preview) },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                FeatherIcons.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * 打开已发送的非图片附件（用系统 app）。默认空实现，与 `LocalImageViewer` 同一套路 ——
 * 卡片渲染在 `ToolMessageBody` 这类中间层，用 CompositionLocal 避免一路加回调参数、
 * 免去中间层为转发 lambda 改签名。
 */
fun interface AttachmentOpener {
    fun open(attachment: AgentAttachment)
}

internal val LocalAttachmentOpener = staticCompositionLocalOf<AttachmentOpener> { AttachmentOpener { } }

/**
 * 用系统对应 app 打开附件文件（FileProvider 授权 URI）。
 *
 * 卡片记录的 [AgentAttachment.localPath] 不保证仍然有效：远程 SSH 模式下它是 `copyToLocal` 的临时副本
 * （进程重启或系统清缓存后消失），外部本地目录工作区、自定义挂载源的文件又落在 FileProvider 声明的目录树之外。
 * 因此失效时退回 [AgentAttachment.containerPath] 经 [fileAccess] 重取，重取到的路径仍无法授权时
 * 再复制进 cacheDir（已由 cache-path 覆盖）分享。文件确实不存在与最终无法分享分别提示，不再混用一句文案。
 */
internal suspend fun openSentAttachment(
    context: Context,
    attachment: AgentAttachment,
    fileAccess: FileAccessProvider
) {
    val local = withContext(Dispatchers.IO) { resolveLocalFile(attachment, fileAccess) }
    if (local == null) {
        Toast.makeText(context, context.getString(R.string.chat_open_file_missing), Toast.LENGTH_SHORT).show()
        return
    }
    // APK 安装包：统一走 ApkInstaller（含「允许安装未知应用」的授权判定与设置页引导）。
    // 外部本地目录工作区、自定义挂载源的文件不在 FileProvider 目录树内，先拷进 cacheDir 再授权。
    if (isApk(attachment)) {
        val installable = withContext(Dispatchers.IO) {
            if (isShareable(context, local)) local else copyToShareCache(context, local)
        }
        if (installable == null) {
            Toast.makeText(context, context.getString(R.string.chat_open_file_unshareable), Toast.LENGTH_SHORT).show()
            return
        }
        when (ApkInstaller.install(context, installable)) {
            ApkInstaller.Result.STARTED -> Unit
            ApkInstaller.Result.NEED_PERMISSION -> {
                Toast.makeText(context, context.getString(R.string.chat_open_apk_permission), Toast.LENGTH_LONG).show()
                if (!ApkInstaller.openInstallPermissionSettings(context)) {
                    Toast.makeText(context, context.getString(R.string.chat_open_file_no_app), Toast.LENGTH_SHORT).show()
                }
            }
            ApkInstaller.Result.NO_HANDLER ->
                Toast.makeText(context, context.getString(R.string.chat_open_file_no_app), Toast.LENGTH_SHORT).show()
        }
        return
    }
    val shareable = withContext(Dispatchers.IO) {
        if (isShareable(context, local)) local else copyToShareCache(context, local)
    }
    val uri = shareable?.let {
        runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }.getOrNull()
    }
    if (uri == null) {
        Toast.makeText(context, context.getString(R.string.chat_open_file_unshareable), Toast.LENGTH_SHORT).show()
        return
    }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, attachment.mimeType.ifBlank { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (e: Exception) {
        Toast.makeText(context, context.getString(R.string.chat_open_file_no_app), Toast.LENGTH_SHORT).show()
    }
}

/** 卡片记录的宿主路径失效（远程临时副本被清、文件被删或移动）时，退回容器路径重取。 */
private suspend fun resolveLocalFile(attachment: AgentAttachment, fileAccess: FileAccessProvider): File? {
    attachment.localPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }?.let { return it }
    val containerPath = attachment.containerPath
    if (containerPath.isBlank()) return null
    return runCatching { fileAccess.copyToLocal(containerPath) }.getOrNull()?.takeIf { it.isFile }
}

/** 路径落在 FileProvider 声明的目录树内时可直接授权；不能就抛异常，故按能否取到 URI 判定。 */
private fun isShareable(context: Context, file: File): Boolean =
    runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }.isSuccess

/**
 * 把无法直接授权的文件（外部本地目录工作区、自定义挂载源、SD 卡等）复制进 cacheDir 再分享。
 * 目标目录按源路径散列分隔：既避开同名文件互相覆盖，也不把散列值挂进分享出去的文件名。
 */
private fun copyToShareCache(context: Context, source: File): File? = runCatching {
    val dir = File(File(context.cacheDir, SHARE_CACHE_DIR), source.absolutePath.hashCode().toString())
    dir.mkdirs()
    val target = File(dir, source.name.ifBlank { "file" })
    source.copyTo(target, overwrite = true)
    target
}.getOrNull()

private const val SHARE_CACHE_DIR = "sent_files"

private fun isApk(attachment: AgentAttachment): Boolean {
    if (attachment.mimeType.equals("application/vnd.android.package-archive", ignoreCase = true)) return true
    val name = attachment.fileName.lowercase()
    return name.endsWith(".apk") || name.endsWith(".apks") || name.endsWith(".xapk")
}

/**
 * 图片附件：4:3 大图块 + 保存/分享操作行。
 *
 * 固定 4:3 + ContentScale.Crop 让同消息多图拥有统一视觉重量，点开全屏查看器按原比例缩放与左右翻页。
 */
@Composable
private fun ImageAttachmentBlock(
    attachment: AgentAttachment,
    viewerRequest: ImageViewerRequest?
) {
    val context = LocalContext.current
    val viewer = LocalImageViewer.current
    val scope = rememberCoroutineScope()
    val file = remember(attachment.localPath) {
        attachment.localPath.takeIf { it.isNotBlank() }?.let { File(it) }
    }

    val bitmap by produceState<ImageBitmap?>(initialValue = null, attachment.localPath) {
        val path = attachment.localPath
        if (path.isBlank()) return@produceState
        value = ThumbnailCache.peek(path)
            ?: withContext(Dispatchers.IO) { ThumbnailCache.load(path) }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Surface(
            shape = RoundedCornerShape(Radius.md),
            color = chatMutedSurfaceColor(),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radius.md))
                .clickable(
                    onClickLabel = stringResource(R.string.chat_attachment_preview, attachment.fileName)
                ) {
                    viewer.show(viewerRequest ?: ImageViewerRequest.single(attachment.toViewerPage()))
                }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f),
                contentAlignment = Alignment.Center
            ) {
                val current = bitmap
                if (current != null) {
                    ComposeImage(
                        bitmap = current,
                        contentDescription = attachment.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        FeatherIcons.Image,
                        contentDescription = null,
                        tint = Brand.IconGray,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(Spacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AttachmentAction(
                icon = FeatherIcons.Download,
                label = stringResource(R.string.chat_attachment_save),
                onClick = {
                    val src = file
                    if (src == null || !src.exists()) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.chat_attachment_missing),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        scope.launch {
                            val ok = ImageAttachmentActions.saveToGallery(
                                context = context,
                                source = src,
                                displayName = attachment.fileName.ifBlank { "aicode-image.jpg" },
                                mimeType = attachment.mimeType
                            ) != null
                            Toast.makeText(
                                context,
                                context.getString(
                                    if (ok) R.string.chat_attachment_saved
                                    else R.string.chat_attachment_save_failed
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            )
            AttachmentAction(
                icon = FeatherIcons.Share2,
                label = stringResource(R.string.chat_attachment_share),
                onClick = {
                    val src = file
                    if (src == null || !src.exists()) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.chat_attachment_missing),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        scope.launch {
                            ImageAttachmentActions.share(
                                context = context,
                                source = src,
                                mimeType = attachment.mimeType,
                                chooserTitle = context.getString(R.string.chat_attachment_share)
                            )
                        }
                    }
                }
            )
        }
    }
}

/** 图片下方的轻量文字操作按钮：图标 + 短标签。 */
@Composable
private fun AttachmentAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(Radius.sm))
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
