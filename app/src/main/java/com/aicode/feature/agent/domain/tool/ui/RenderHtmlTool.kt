package com.aicode.feature.agent.domain.tool.ui

import android.content.Context
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ParameterType
import com.aicode.feature.agent.domain.tool.ToolCapability
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolPermissionPolicy
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.workspace.domain.FileAccessProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.util.UUID
import javax.inject.Inject

/**
 * 在聊天消息流中内嵌渲染可交互的沙箱 HTML/CSS/JS 预览卡片。
 *
 * 用于原型确认、页面布局演示、交互方案对比、参数配置器或数据可视化卡片。
 * HTML 源码保存在应用私有目录（`filesDir/aicode/html-cards/`），工具结果只向模型返回精简元数据，
 * 避免大段 HTML 占满上下文窗口或膨胀数据库记录。
 */
class RenderHtmlTool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fileAccess: FileAccessProvider
) : AgentTool() {

    override val name: String = TOOL_NAME

    override val permissionPolicy: ToolPermissionPolicy = ToolPermissionPolicy.AUTO_APPROVE

    override val capabilities: Set<ToolCapability> = setOf(ToolCapability.USER_INTERACTION)

    override fun effectiveCapabilities(args: Map<String, JsonElement>): Set<ToolCapability> {
        val filePath = (args["filePath"] as? JsonPrimitive)?.contentOrNull?.trim()
        return if (!filePath.isNullOrEmpty()) {
            setOf(ToolCapability.USER_INTERACTION, ToolCapability.READ_WORKSPACE)
        } else {
            capabilities
        }
    }

    override val description: String =
        "在聊天消息流中直接渲染一张可交互的沙箱 HTML/CSS/JS 预览卡片（支持全屏展开、自动测高、主题变量与双向交互回调）。" +
            "适合在写业务代码前向用户展示页面原型、交互草图、配色方案或可视化组件以确认设计。" +
            "支持直接传入自包含 html 源码，或传入工作区内的 filePath（.html 文件）。" +
            "默认离线沙箱运行（禁止外网脚本与外跳）；页面内可调用 window.aicodeCard.send(text, data?) 直接向你发回用户操作，或调用 window.aicodeCard.draft(text) 填入输入框草稿，或 window.aicodeCard.toast(msg) 显示提示。"

    override val parameters: Map<String, ToolParameter> = mapOf(
        "title" to ToolParameter(
            name = "title",
            type = ParameterType.STRING,
            description = "卡片标题（简洁明了，建议 2~24 字，如「登录页交互原型」）。",
            required = true
        ),
        "html" to ToolParameter(
            name = "html",
            type = ParameterType.STRING,
            description = "自包含的 HTML/CSS/JS 源码（与 filePath 二选一，上限 1MB）。优先内联样式与脚本，适配移动端宽度，并可使用 --aicode-* 主题 CSS 变量。",
            required = false
        ),
        "filePath" to ToolParameter(
            name = "filePath",
            type = ParameterType.STRING,
            description = "工作区内的 .html 文件路径（与 html 二选一，上限 2MB，如 ~/workspace/preview.html）。本地模式下支持同目录相对静态资源。",
            required = false
        ),
        "summary" to ToolParameter(
            name = "summary",
            type = ParameterType.STRING,
            description = "可选的一两句说明或设计要点，供卡片折叠/历史占位时展示。",
            required = false
        ),
        "height" to ToolParameter(
            name = "height",
            type = ParameterType.INTEGER,
            description = "可选的初始高度（dp，范围 140~440，默认 280）；页面加载后也会根据内容自动调整高度。",
            required = false
        ),
        "actions" to ToolParameter(
            name = "actions",
            type = ParameterType.ARRAY,
            description = "可选的卡片底部快捷操作按钮（最多 3 个），方便用户一键确认或提出调整。",
            required = false,
            itemsSchema = mapOf(
                "type" to "object",
                "properties" to mapOf(
                    "label" to mapOf(
                        "type" to "string",
                        "description" to "按钮文案（简短，如「确认采用此方案」或「微调配色」）。"
                    ),
                    "message" to mapOf(
                        "type" to "string",
                        "description" to "点击后发送给 AI 或填入输入框草稿的文本。"
                    ),
                    "mode" to mapOf(
                        "type" to "string",
                        "enum" to listOf("send", "draft"),
                        "description" to "send 为直接发送给 AI（默认），draft 为填入聊天输入框供用户补充。"
                    )
                ),
                "required" to listOf("label", "message")
            )
        )
    )

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult = withContext(Dispatchers.IO) {
        try {
            val title = (args["title"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(MAX_TITLE_CHARS)
                ?: return@withContext ToolResult.Error("缺少必需参数：title", "MISSING_TITLE")

            val inlineHtml = (args["html"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() }
            val filePath = (args["filePath"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }

            if (inlineHtml == null && filePath == null) {
                return@withContext ToolResult.Error(
                    "必须提供 html 或 filePath 参数之一",
                    "MISSING_SOURCE"
                )
            }
            if (inlineHtml != null && filePath != null) {
                return@withContext ToolResult.Error(
                    "html 与 filePath 不能同时提供，请二选一",
                    "CONFLICTING_SOURCE"
                )
            }

            val summary = (args["summary"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(MAX_SUMMARY_CHARS)

            val heightDp = ((args["height"] as? JsonPrimitive)?.intOrNull
                ?: HtmlCardSpec.DEFAULT_HEIGHT_DP)
                .coerceIn(HtmlCardSpec.MIN_HEIGHT_DP, HtmlCardSpec.MAX_HEIGHT_DP)

            val parsedActions = parseActions(args["actions"])

            val cardsDir = File(context.filesDir, CARDS_DIR_REL_PATH).apply { mkdirs() }
            val cardId = UUID.randomUUID().toString().replace("-", "").take(16)
            val snapshotFile = File(cardsDir, "$cardId.html")

            val sourceType: HtmlCardSourceType
            var displaySourcePath: String? = null
            var sourceDir: String? = null

            if (inlineHtml != null) {
                val bytes = inlineHtml.toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_INLINE_BYTES) {
                    return@withContext ToolResult.Error(
                        "内联 html 体积超过 1MB 上限（当前 ${bytes.size / 1024}KB），请精简或写入文件后改用 filePath",
                        "HTML_TOO_LARGE"
                    )
                }
                snapshotFile.writeBytes(bytes)
                sourceType = HtmlCardSourceType.INLINE
            } else {
                val path = filePath!!
                if (!fileAccess.exists(path)) {
                    return@withContext ToolResult.Error("文件不存在：$path", "FILE_NOT_FOUND")
                }
                if (!fileAccess.isFile(path)) {
                    return@withContext ToolResult.Error("路径不是文件：$path", "NOT_A_FILE")
                }
                val fileSize = fileAccess.fileSize(path)
                if (fileSize > MAX_FILE_BYTES) {
                    return@withContext ToolResult.Error(
                        "HTML 文件超过 2MB 上限：$path（${fileSize / 1024}KB）",
                        "FILE_TOO_LARGE"
                    )
                }
                val localFile = fileAccess.copyToLocal(path)
                localFile.inputStream().use { input ->
                    snapshotFile.outputStream().use { output -> input.copyTo(output) }
                }
                sourceType = HtmlCardSourceType.FILE
                displaySourcePath = fileAccess.toDisplayPath(path)

                // 本地工作区文件（非 SFTP 临时缓存）保留其 canonical 父目录，支持同目录相对静态资源
                val canonicalParent = runCatching { localFile.parentFile?.canonicalFile }.getOrNull()
                val canonicalCacheDir = runCatching { context.cacheDir.canonicalFile }.getOrNull()
                val isTempCache = canonicalParent != null && canonicalCacheDir != null &&
                    canonicalParent.path.startsWith(canonicalCacheDir.path)
                if (canonicalParent != null && canonicalParent.isDirectory && !isTempCache) {
                    sourceDir = canonicalParent.path
                }
            }

            pruneOldCards(cardsDir)

            val actionsJson = JsonArray(
                parsedActions.map { action ->
                    JsonObject(
                        mapOf(
                            "label" to JsonPrimitive(action.label),
                            "message" to JsonPrimitive(action.message),
                            "mode" to JsonPrimitive(action.mode.wireValue)
                        )
                    )
                }
            )

            val payload = buildMap<String, JsonElement> {
                put(
                    "content",
                    JsonPrimitive(
                        buildString {
                            append("已在聊天中渲染交互 HTML 卡片：「$title」")
                            if (displaySourcePath != null) {
                                append("（来源：$displaySourcePath）")
                            }
                            if (!summary.isNullOrBlank()) {
                                append(" — $summary")
                            }
                        }
                    )
                )
                put("card_id", JsonPrimitive(cardId))
                put("title", JsonPrimitive(title))
                if (summary != null) put("summary", JsonPrimitive(summary))
                put("local_path", JsonPrimitive(snapshotFile.absolutePath))
                put("source_type", JsonPrimitive(sourceType.wireValue))
                if (displaySourcePath != null) put("source_path", JsonPrimitive(displaySourcePath))
                if (sourceDir != null) put("source_dir", JsonPrimitive(sourceDir))
                put("height_dp", JsonPrimitive(heightDp))
                if (parsedActions.isNotEmpty()) put("actions", actionsJson)
            }

            FileLogger.i(TAG, "renderHtml 成功: id=$cardId, title=$title, source=${sourceType.wireValue}")
            ToolResult.Success(JsonObject(payload))
        } catch (e: Exception) {
            FileLogger.e(TAG, "renderHtml 执行异常", e)
            ToolResult.Error(e.message ?: "渲染 HTML 卡片失败", "RENDER_HTML_ERROR")
        }
    }

    private fun parseActions(element: JsonElement?): List<HtmlCardAction> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val label = (obj["label"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(MAX_ACTION_LABEL_CHARS)
                ?: return@mapNotNull null
            val message = (obj["message"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(MAX_ACTION_MESSAGE_CHARS)
                ?: return@mapNotNull null
            val mode = HtmlCardActionMode.fromWire(
                (obj["mode"] as? JsonPrimitive)?.contentOrNull
            )
            HtmlCardAction(label = label, message = message, mode = mode)
        }.take(HtmlCardSpec.MAX_ACTIONS)
    }

    private fun pruneOldCards(dir: File) {
        runCatching {
            val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".html") }
                ?: return
            if (files.size <= MAX_STORED_CARDS) return
            files.sortByDescending { it.lastModified() }
            files.drop(MAX_STORED_CARDS).forEach { it.delete() }
        }
    }

    companion object {
        const val TOOL_NAME = "renderHtml"
        private const val TAG = "RenderHtmlTool"
        private const val CARDS_DIR_REL_PATH = "aicode/html-cards"
        private const val MAX_INLINE_BYTES = 1024 * 1024 // 1 MB
        private const val MAX_FILE_BYTES = 2 * 1024 * 1024 // 2 MB
        private const val MAX_STORED_CARDS = 120
        private const val MAX_TITLE_CHARS = 60
        private const val MAX_SUMMARY_CHARS = 240
        private const val MAX_ACTION_LABEL_CHARS = 32
        private const val MAX_ACTION_MESSAGE_CHARS = 1000
    }
}
