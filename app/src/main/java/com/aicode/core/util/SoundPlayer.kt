package com.aicode.core.util

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 轻量提示音播放器：使用 MediaPlayer 播放自定义音频或内置 assets 提示音，
 * 播放完成或出错后立即释放资源。
 */
object SoundPlayer {
    private const val TAG = "SoundPlayer"
    private const val DEFAULT_NOTIFY_ASSET = "sounds/notify.wav"

    suspend fun play(context: Context, soundPath: String?) {
        withContext(Dispatchers.IO) {
            var player: MediaPlayer? = null
            try {
                val customFile = soundPath?.trim()?.takeIf { it.isNotEmpty() }?.let(::File)
                player = if (customFile != null && customFile.isFile) {
                    MediaPlayer().apply {
                        setDataSource(context, Uri.fromFile(customFile))
                    }
                } else {
                    context.assets.openFd(DEFAULT_NOTIFY_ASSET).use { afd ->
                        MediaPlayer().apply {
                            setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                        }
                    }
                }
                player.apply {
                    isLooping = false
                    prepare()
                    setOnCompletionListener { it.release() }
                    setOnErrorListener { mp, _, _ ->
                        mp.release()
                        true
                    }
                    start()
                }
            } catch (e: Exception) {
                FileLogger.e(TAG, "播放提醒音失败: ${e.message}", e)
                player?.release()
            }
        }
    }
}
