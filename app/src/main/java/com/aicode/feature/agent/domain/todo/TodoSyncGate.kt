package com.aicode.feature.agent.domain.todo

import com.aicode.feature.agent.data.local.dao.TodoItemDao
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 轮内待办同步门。
 *
 * 轮末提醒 [TodoReminderStore] 只在下一轮开头的 system prompt 里出现，本轮执行多次
 * 工具调用的过程中模型看不到「待办还是旧状态」——只要本轮开头调过一次 `todo`，
 * 中途完成多少项都可能一直不更新。
 *
 * 这里按工具调用步数检测：连续 [THRESHOLD] 次没有调 `todo`、且清单里还有未完成项时，
 * 把提醒写进当批最后一条工具回执的顶层 `todoReminder` 字段。模型下一次请求必然读到；
 * UI 只读 data/message，不受影响。触发后计数清零，直到真的同步进度。
 */
@Singleton
class TodoSyncGate @Inject constructor(
    private val todoItemDao: TodoItemDao
) {
    private val callsSinceTodo = ConcurrentHashMap<String, Int>()

    /**
     * 一批工具调用执行完时调用。达到阈值且还有未完成待办就返回提醒，否则返回 null。
     */
    suspend fun afterBatch(sessionId: String, toolNames: List<String>): String? {
        if (toolNames.isEmpty()) return null
        if (toolNames.any { it == TODO_TOOL_NAME }) {
            callsSinceTodo.remove(sessionId)
            return null
        }
        val count = (callsSinceTodo[sessionId] ?: 0) + toolNames.size
        if (count < THRESHOLD) {
            callsSinceTodo[sessionId] = count
            return null
        }
        callsSinceTodo.remove(sessionId)
        val items = runCatching { todoItemDao.getBySessionOnce(sessionId) }.getOrNull().orEmpty()
        val pending = items.filter { it.status == "PENDING" || it.status == "IN_PROGRESS" }
        if (pending.isEmpty()) return null
        val listed = pending.take(LISTED_LIMIT).joinToString("\n") { "- ${it.subject}（${it.status.lowercase()}）" }
        return buildString {
            appendLine("【待办同步提醒】清单还有 ${pending.size} 项未完成，而最近 $count 次工具调用没有更新 `todo`：")
            appendLine(listed)
            append("每完成一项就立刻调用 `todo` 提交完整快照更新状态；全部完成后传 `todo(items=[])` 清空，不要等轮末。")
        }
    }

    companion object {
        const val TODO_TOOL_NAME = "todo"
        const val THRESHOLD = 4
        private const val LISTED_LIMIT = 8

        private val json = Json

        /** 把提醒写进 transport JSON 顶层字段；非 JSON 结果退回文本追加。 */
        fun attachReminder(transportJson: String, reminder: String): String {
            val obj = runCatching { json.parseToJsonElement(transportJson).jsonObject }.getOrNull()
                ?: return transportJson + "\n\n" + reminder
            return JsonObject(obj + ("todoReminder" to JsonPrimitive(reminder))).toString()
        }

        /**
         * 文件类工具给模型的是精简投影文本（modelResult），不走原始 result；
         * 把提醒拼到投影后面，避免 editFile/writeFile 的结果把提醒吃掉。
         */
        fun withReminder(projected: String?, transportJson: String): String? {
            val reminder = reminderOf(transportJson) ?: return projected
            return if (projected.isNullOrBlank()) projected else "$projected\n\n$reminder"
        }

        fun reminderOf(transportJson: String): String? = runCatching {
            (json.parseToJsonElement(transportJson).jsonObject["todoReminder"] as? JsonPrimitive)?.contentOrNull
        }.getOrNull()
    }
}
