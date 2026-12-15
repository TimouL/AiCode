package com.aicode.feature.agent.domain.container

import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 容器命令完整输出的旁路落盘器。
 *
 * 喂给模型的文本仍按头尾限幅，避免超大输出撑爆上下文；但被省略的中段会逐行写进
 * `~/.aicode/tool-output/`，模型需要时可用 `readFile` 工具按行回看全文。
 * 未发生截断时文件会被自动删除，不留冗余文件；并带单文件体积上限与旧文件清理，防止撑爆磁盘。
 */
internal class CommandOutputSpool private constructor(
    private val file: File,
    private val writer: BufferedWriter,
    private val maxChars: Long
) {
    private var writtenChars: Long = 0L
    private var capReached: Boolean = false

    fun writeLine(text: String) {
        if (capReached) return
        runCatching {
            val projected = writtenChars + text.length + 1L
            if (projected > maxChars) {
                val remain = (maxChars - writtenChars).coerceAtLeast(0L).toInt()
                if (remain > 0) {
                    writer.write(text, 0, remain.coerceAtMost(text.length))
                    writer.newLine()
                }
                writer.write("[完整输出超过落盘上限，后续内容已省略]")
                writer.newLine()
                writtenChars = maxChars
                capReached = true
                return
            }
            writer.write(text)
            writer.newLine()
            writtenChars = projected
        }
    }

    /** 按需保留：未截断则删除临时文件并返回 null；截断时关闭流并返回容器内可读路径。 */
    fun finish(truncated: Boolean): String? {
        runCatching { writer.flush() }
        runCatching { writer.close() }
        if (!truncated) {
            file.delete()
            return null
        }
        return "~/.aicode/tool-output/${file.name}"
    }

    fun discard() {
        runCatching { writer.close() }
        file.delete()
    }

    companion object {
        internal const val DEFAULT_MAX_CHARS = 8L * 1024L * 1024L
        internal const val MAX_RETAINED_FILES = 30
        private val sequence = AtomicLong(0L)

        fun create(
            aicodeDir: File,
            prefix: String,
            maxChars: Long = DEFAULT_MAX_CHARS,
            maxRetainedFiles: Int = MAX_RETAINED_FILES
        ): CommandOutputSpool? = runCatching {
            val dir = File(aicodeDir, "tool-output")
            if (!dir.exists() && !dir.mkdirs()) return@runCatching null
            pruneOldFiles(dir, maxRetainedFiles)
            val seq = sequence.incrementAndGet()
            val file = File(dir, "$prefix-${System.currentTimeMillis()}-$seq.log")
            CommandOutputSpool(file, file.bufferedWriter(), maxChars.coerceAtLeast(1L))
        }.getOrNull()

        private fun pruneOldFiles(dir: File, maxRetainedFiles: Int) {
            if (maxRetainedFiles <= 0) return
            val existing = dir.listFiles { f -> f.isFile && f.name.endsWith(".log") }.orEmpty()
            if (existing.size < maxRetainedFiles) return
            existing
                .sortedBy { it.lastModified() }
                .take(existing.size - maxRetainedFiles + 1)
                .forEach { runCatching { it.delete() } }
        }
    }
}
